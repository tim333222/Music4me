package app.mymusic.ui.cleanup

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.mymusic.MyMusicApp
import app.mymusic.core.tidy.SongFile
import app.mymusic.core.tidy.Tidy
import app.mymusic.data.db.DeletedTrackEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.data.db.TrackFile
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.design.Ds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

/** Everything the tidy-up page shows, worked out from the library in one go. */
data class CleanupUi(
    val loading: Boolean = true,
    val health: Tidy.Health = Tidy.Health(0, 0.0, 0.0, 0.0, 0.0),
    val tagsToWrite: Int = 0,
    val moves: List<Pair<String, String>> = emptyList(),
    val duplicates: List<List<SongFile>> = emptyList(),
    val weak: List<SongFile> = emptyList(),
    val withoutCover: Int = 0,
    val lyricsToExport: Int = 0,
    val songs: Int = 0,
)

class CleanupViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as MyMusicApp).container
    val ui = MutableStateFlow(CleanupUi())
    val busy = MutableStateFlow<String?>(null)
    val progress = MutableStateFlow(0f)
    val note = MutableStateFlow<String?>(null)
    private val written = File(app.filesDir, "tags-written.txt")

    init { refresh() }

    private fun TrackEntity.isOnHub() = contentHash.startsWith("hub:") && !path.isNullOrBlank()

    private suspend fun songFiles(): List<Pair<TrackEntity, SongFile>> {
        val tracks = c.db.library().presentTracks().filter { it.isOnHub() }
        val discs = tracks.groupBy { it.albumId }.mapValues { (_, ts) -> ts.maxOfOrNull { it.discNumber ?: 1 } ?: 1 }
        return tracks.map { t ->
            t to SongFile(t.id, t.path!!, t.title, t.artistCredit, t.albumTitle, t.albumArtistCredit, t.trackNumber, t.discNumber, discs[t.albumId],
                t.year, t.durationSec, t.suffix, t.bitRate, t.playCount ?: 0, t.coverArt != null)
        }
    }

    private fun writtenKeys(): Set<String> = runCatching { written.readLines().toSet() }.getOrDefault(emptySet())
    private fun key(t: TrackEntity) = listOf(t.id, t.title, t.artistCredit, t.albumTitle, t.albumArtistCredit, t.trackNumber, t.discNumber, t.year).joinToString("|")

    fun refresh() = viewModelScope.launch(Dispatchers.Default) {
        val files = songFiles()
        val songs = files.map { it.second }
        val dups = Tidy.duplicates(songs)
        val weak = songs.filter(Tidy::isWeak).sortedByDescending { it.playCount }
        // Moves: only where the target is free and unique.
        val taken = songs.map { it.path.lowercase() }.toMutableSet()
        val moves = ArrayList<Pair<String, String>>()
        for (s in songs) {
            val to = Tidy.targetPath(s) ?: continue
            if (to == s.path || to.lowercase() in taken) continue
            taken += to.lowercase(); moves += s.path to to
        }
        val metaIds = c.db.trackMeta().matched().map { it.trackId }.toSet()
        val done = writtenKeys()
        val toWrite = files.count { (t, _) -> t.id in metaIds && key(t) !in done }
        val albums = c.db.library().presentAlbums()
        val checks = c.db.checks().allOnce().associateBy { it.albumId }
        val recognised = albums.count { checks[it.id]?.mbReleaseId != null }
        val lyrics = c.lyrics.cachedIds().toSet()
        val lyricsCount = files.count { (t, _) -> t.id in lyrics }
        ui.value = CleanupUi(false, Tidy.health(albums.size, recognised, albums.count { it.coverArt != null || checks[it.id]?.useMbCover == true },
            songs.size, weak.size, dups.sumOf { it.size - 1 }), toWrite, moves, dups, weak, albums.count { it.coverArt == null && checks[it.id]?.useMbCover != true },
            lyricsCount, songs.size)
    }

    private fun job(label: String, block: suspend () -> String) = viewModelScope.launch {
        if (busy.value != null) return@launch
        busy.value = label; progress.value = 0f
        note.value = try { withContext(Dispatchers.IO) { block() } } catch (e: Exception) { "Hat nicht geklappt: ${e.message ?: e.javaClass.simpleName}" }
        busy.value = null
        refresh()
    }

    /** Your corrections go into the music files on the NAS (each untouched file is kept 30 days in the recycle bin). */
    fun writeTags() = job("Schreibe in die Dateien …") {
        val metaIds = c.db.trackMeta().matched().associateBy { it.trackId }
        val done = writtenKeys().toMutableSet()
        val todo = songFiles().map { it.first }.filter { it.id in metaIds && key(it) !in done }
        var ok = 0; var failed = 0
        todo.chunked(40).forEachIndexed { i, chunk ->
            val ops = JSONArray()
            chunk.forEach { t ->
                val genre = t.genresJson?.let { runCatching { JSONArray(it).optString(0) }.getOrNull() }?.ifBlank { null }
                val mbid = metaIds[t.id]?.mbRecordingId?.takeIf { it.length == 36 }
                ops.put(JSONObject().put("op", "tags").put("path", t.path).put("title", t.title).put("artist", t.artistCredit ?: JSONObject.NULL)
                    .put("album", t.albumTitle ?: JSONObject.NULL).put("albumArtist", t.albumArtistCredit ?: JSONObject.NULL).put("track", t.trackNumber ?: 0)
                    .put("disc", t.discNumber ?: 0).put("year", t.year ?: 0).put("genre", genre ?: JSONObject.NULL).put("mbid", mbid ?: ""))
                // Classical: composer, work and movement in their own tags (hub 4).
                val composer = app.mymusic.data.db.composerOf(t.contributorsJson)
                if (composer != null) {
                    val ct = app.mymusic.core.classical.Classical.parseTitle(t.title)
                    ops.getJSONObject(ops.length() - 1).put("composer", composer).apply {
                        ct.movement?.let { mv -> put("work", ct.work).put("movement", mv.replace(Regex("^\\s*[IVXL]{1,5}[.:)]\\s+|^\\s*\\d{1,2}[.)]\\s+"), ""))
                            .put("movementNo", ct.movementNo ?: 0) }
                    }
                }
            }
            c.hubSync.organize(ops).forEachIndexed { j, err -> if (err == null) { ok++; done += key(chunk[j]) } else failed++ }
            progress.value = (i + 1) * 40f / todo.size.coerceAtLeast(1)
        }
        written.writeText(done.joinToString("\n"))
        app.mymusic.sync.HubSyncWorker.kickLater(getApplication())
        "$ok Dateien aktualisiert ✓" + (if (failed > 0) " · $failed nicht möglich" else "") + " – die alten Fassungen liegen 30 Tage im Papierkorb des NAS."
    }

    /** Files move to "Künstler/Jahr – Album/01 Titel" — songs keep their IDs, likes and playlists stay. */
    fun reorganize() = job("Räume die Ordner auf …") {
        val moves = ui.value.moves
        var ok = 0; var failed = 0
        moves.chunked(100).forEachIndexed { i, chunk ->
            val ops = JSONArray(); chunk.forEach { (from, to) -> ops.put(JSONObject().put("op", "move").put("from", from).put("to", to)) }
            c.hubSync.organize(ops).forEach { if (it == null) ok++ else failed++ }
            progress.value = (i + 1) * 100f / moves.size.coerceAtLeast(1)
        }
        app.mymusic.sync.HubSyncWorker.kickLater(getApplication())
        "$ok Dateien einsortiert ✓" + (if (failed > 0) " · $failed übersprungen" else "") + " – die Bibliothek aktualisiert sich in etwa einer Minute."
    }

    /** The extra copies go (into the NAS recycle bin, 30 days); the best copy stays. */
    fun removeDuplicates() = job("Entferne doppelte Songs …") {
        val extra = ui.value.duplicates.flatMap { it.drop(1) }.map { it.id }.toSet()
        val tracks = c.db.library().tracksByIds(extra.toList())
        for (t in tracks) {
            val rel = c.hubSync.relativePath(TrackFile(t.id, t.path, t.title, t.artistCredit, t.albumTitle, t.trackNumber, t.suffix, t.sizeBytes))
            c.db.sync().markDeleted(DeletedTrackEntity(t.id, rel, System.currentTimeMillis()))
            c.hubSync.record("deleted", t.id, JSONObject().put("path", rel).toString())
            c.hubSync.record("file", rel, null)
        }
        c.db.library().hideDeleted()
        c.brain.catalogChanged()
        "${tracks.size} doppelte Songs entfernt ✓ – auf dem NAS liegen sie 30 Tage im Papierkorb."
    }

    /** Lyrics found on the internet are saved as .lrc next to the song: they stay, for every device. */
    fun exportLyrics() = job("Speichere Songtexte aufs NAS …") {
        val ids = c.lyrics.cachedIds().toSet()
        val tracks = songFiles().map { it.first }.filter { it.id in ids }
        var n = 0
        tracks.forEachIndexed { i, t ->
            val lrc = c.lyrics.cachedAsLrc(t.id) ?: return@forEachIndexed
            val tmp = File.createTempFile("lrc", ".lrc", getApplication<Application>().cacheDir)
            try { tmp.writeText(lrc); if (c.hubSync.uploadFile(t.path!!.substringBeforeLast('.') + ".lrc", tmp, overwrite = false)) n++ } finally { tmp.delete() }
            progress.value = (i + 1f) / tracks.size
        }
        "$n Songtexte aufs NAS gespeichert ✓"
    }
}

@Composable
fun CleanupScreen(onBack: () -> Unit, open: (String) -> Unit, vm: CleanupViewModel = viewModel()) {
    var page by rememberSaveable { mutableStateOf("home") }
    BackHandler { if (page != "home") page = "home" else onBack() }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val note by vm.note.collectAsStateWithLifecycle()
    var confirm by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(note) { if (note != null) { kotlinx.coroutines.delay(6000); vm.note.value = null } }

    confirm?.let { what ->
        val (title, text, action) = when (what) {
            "tags" -> Triple("In die Dateien schreiben?", "${ui.tagsToWrite} Musikdateien auf dem NAS bekommen deine korrigierten Angaben. Jede Datei wird vorher in den Papierkorb des NAS kopiert (30 Tage).", vm::writeTags)
            "move" -> Triple("Ordner aufräumen?", "${ui.moves.size} Dateien werden einsortiert. Likes, Playlists und Verlauf bleiben erhalten.", vm::reorganize)
            "dups" -> Triple("Doppelte entfernen?", "${ui.duplicates.sumOf { it.size - 1 }} Kopien gehen in den Papierkorb des NAS. Die beste Fassung bleibt jeweils.", vm::removeDuplicates)
            else -> Triple("Songtexte speichern?", "${ui.lyricsToExport} Songtexte werden als .lrc neben die Songs gelegt.", vm::exportLyrics)
        }
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text(title) }, text = { Text(text) },
            confirmButton = { TextButton(onClick = { confirm = null; action() }) { Text("Los", fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Abbrechen") } })
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
            item { app.mymusic.ui.design.BackBar(if (page == "home") null else "Aufräumen", onBack = { if (page != "home") page = "home" else onBack() }) }
            when (page) {
                "home" -> {
                    item { app.mymusic.ui.design.LargeTitle("Aufräumen") }
                    item { HealthCard(ui) }
                    busy?.let { b ->
                        item {
                            Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                                Text(b, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                                LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                            }
                        }
                    }
                    item { app.mymusic.ui.design.SectionHeader("Auf dem NAS") }
                    item {
                        app.mymusic.ui.design.InsetGroup {
                            app.mymusic.ui.design.NavRow(AppIcons.Check, "In die Dateien schreiben", "Deine Korrekturen – damit die Sammlung überall sauber ist",
                                value = "${ui.tagsToWrite}", badge = Ds.Green) { if (ui.tagsToWrite > 0 && busy == null) confirm = "tags" }
                            app.mymusic.ui.design.NavRow(AppIcons.Library, "Ordner aufräumen", "Künstler / Jahr – Album / 01 Titel", value = "${ui.moves.size}", badge = Ds.Blue) { page = "moves" }
                            app.mymusic.ui.design.NavRow(AppIcons.Lyrics, "Songtexte aufs NAS", "Gefundene Texte dauerhaft neben die Songs legen", value = "${ui.lyricsToExport}",
                                badge = Ds.Purple, divider = false) { if (ui.lyricsToExport > 0 && busy == null) confirm = "lyrics" }
                        }
                    }
                    item { app.mymusic.ui.design.SectionHeader("Prüfen") }
                    item {
                        app.mymusic.ui.design.InsetGroup {
                            app.mymusic.ui.design.NavRow(AppIcons.Queue, "Doppelte Songs", "Die beste Fassung bleibt", value = "${ui.duplicates.size}", badge = Ds.Orange) { page = "dups" }
                            app.mymusic.ui.design.NavRow(AppIcons.Speaker, "Schwache Qualität", "Unter 192 kbit/s oder abgeschnitten", value = "${ui.weak.size}", badge = Ds.Red) { page = "weak" }
                            app.mymusic.ui.design.NavRow(AppIcons.Album, "Alben ohne Cover", "Cover finden und aufs NAS speichern", value = "${ui.withoutCover}", badge = Ds.Pink,
                                divider = false) { open("check") }
                        }
                    }
                    item { Spacer(Modifier.height(32.dp)) }
                }
                "moves" -> {
                    item { app.mymusic.ui.design.LargeTitle("Ordner aufräumen") }
                    item { Hint("${ui.moves.size} Dateien bekommen einen ordentlichen Platz. Likes, Playlists und Hörverlauf bleiben, Songtexte und Cover ziehen mit um.") }
                    if (ui.moves.isNotEmpty()) item {
                        Button(onClick = { confirm = "move"; page = "home" }, enabled = busy == null, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { Text("Alle ${ui.moves.size} einsortieren") }
                    }
                    items(ui.moves.take(300), key = { "m-" + it.first }) { (from, to) ->
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                            Text(to, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("vorher: $from", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                "dups" -> {
                    item { app.mymusic.ui.design.LargeTitle("Doppelte Songs") }
                    item { Hint("Grün bleibt (beste Qualität), die anderen sind Kopien. Live-Aufnahmen und andere Fassungen zählen nicht als doppelt.") }
                    if (ui.duplicates.isNotEmpty()) item {
                        Button(onClick = { confirm = "dups"; page = "home" }, enabled = busy == null, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                            Text("${ui.duplicates.sumOf { it.size - 1 }} Kopien entfernen")
                        }
                    }
                    items(ui.duplicates, key = { "d-" + it.first().id }) { g ->
                        app.mymusic.ui.design.InsetGroup {
                            g.forEachIndexed { i, s ->
                                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(10.dp).background(if (i == 0) Ds.Green else Ds.Gray, CircleShape))
                                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                        Text(s.title + (s.artist?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(quality(s) + " · " + s.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
                "weak" -> {
                    item { app.mymusic.ui.design.LargeTitle("Schwache Qualität") }
                    item { Hint("Sortiert nach dem, was du am meisten hörst – dort lohnt sich eine bessere Fassung zuerst.") }
                    items(ui.weak.take(300), key = { "w-" + it.id }) { s -> WeakRow(s) }
                }
            }
            item { Spacer(Modifier.height(40.dp).navigationBarsPadding()) }
        }
        note?.let {
            Surface(color = MaterialTheme.colorScheme.inverseSurface, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp).navigationBarsPadding()) {
                Text(it, color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            }
        }
    }
}

private fun quality(s: SongFile) = (s.suffix?.uppercase() ?: "?") + (s.bitRate?.let { " $it kbit/s" } ?: "")

@Composable
private fun WeakRow(s: SongFile) {
    val uri = LocalUriHandler.current
    val q = URLEncoder.encode(listOfNotNull(s.artist, s.album ?: s.title).joinToString(" "), "UTF-8")
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Text(s.title + (s.artist?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(quality(s) + " · ${s.playCount}× gehört", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { uri.openUri("https://www.qobuz.com/ch-de/search?q=$q") }) { Text("Qobuz") }
            TextButton(onClick = { uri.openUri("https://bandcamp.com/search?q=$q") }) { Text("Bandcamp") }
            TextButton(onClick = { uri.openUri("https://music.apple.com/ch/search?term=$q") }) { Text("iTunes") }
        }
    }
}

/** The collection's health at a glance: one big number and what it's made of. */
@Composable
private fun HealthCard(ui: CleanupUi) {
    app.mymusic.ui.design.InsetGroup {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(contentAlignment = Alignment.Center) {
                val color = when { ui.health.score >= 85 -> Ds.Green; ui.health.score >= 60 -> Ds.Orange; else -> Ds.Red }
                CircularProgressIndicator(progress = { if (ui.loading) 0f else ui.health.score / 100f }, modifier = Modifier.size(84.dp), strokeWidth = 8.dp,
                    color = color, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
                Text(if (ui.loading) "…" else "${ui.health.score}", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.weight(1f).padding(start = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (ui.loading) "Wird berechnet …" else "Sammlung zu ${ui.health.score} % sauber", style = MaterialTheme.typography.titleMedium)
                Bar("Erkannt", ui.health.recognised, Ds.Blue)
                Bar("Cover", ui.health.covers, Ds.Pink)
                Bar("Qualität", ui.health.quality, Ds.Green)
                Bar("Ohne Doppelte", ui.health.unique, Ds.Orange)
            }
        }
    }
}

@Composable
private fun Bar(label: String, value: Double, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(86.dp))
        Box(Modifier.weight(1f).height(6.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(3.dp))) {
            Box(Modifier.fillMaxWidth(value.toFloat().coerceIn(0f, 1f)).height(6.dp).background(color, RoundedCornerShape(3.dp)))
        }
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))

