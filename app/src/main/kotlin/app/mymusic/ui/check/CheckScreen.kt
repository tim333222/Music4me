package app.mymusic.ui.check

import androidx.compose.runtime.setValue
import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.mymusic.MyMusicApp
import app.mymusic.core.text.TextNormalizer
import app.mymusic.data.db.AlbumCheckEntity
import app.mymusic.data.db.AlbumEntity
import app.mymusic.musicbrainz.AlbumCheckWorker
import app.mymusic.musicbrainz.MusicBrainz
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.net.URLEncoder

data class CheckUi(
    val totalAlbums: Int = 0,
    val checked: Int = 0,
    val matched: Int = 0,
    val covers: List<Pair<AlbumEntity, AlbumCheckEntity>> = emptyList(),
    val incomplete: List<Pair<AlbumEntity, AlbumCheckEntity>> = emptyList(),
    val differences: List<Triple<AlbumEntity, AlbumCheckEntity, String>> = emptyList(),
)

class CheckViewModel(private val application: Application) : AndroidViewModel(application) {
    private val container = (application as MyMusicApp).container

    val ui: StateFlow<CheckUi> = combine(container.db.albums().albumsByName(), container.db.checks().all()) { albums, checks ->
        val byId = checks.associateBy { it.albumId }
        val pairs = albums.mapNotNull { a -> byId[a.id]?.let { a to it } }
        val matched = pairs.filter { it.second.mbReleaseId != null }
        CheckUi(
            totalAlbums = albums.size,
            checked = pairs.size,
            matched = matched.size,
            covers = matched.filter { it.second.coverUrl != null },
            incomplete = matched.filter { (a, c) -> c.mbTrackCount != null && a.songCount != null && a.songCount < c.mbTrackCount },
            differences = matched.mapNotNull { (a, c) ->
                val notes = buildList {
                    if (a.year != null && c.mbYear != null && a.year != c.mbYear) add("Jahr: ${a.year} → ${c.mbYear}")
                    if (c.mbTitle != null && TextNormalizer.clean(a.name) != TextNormalizer.clean(c.mbTitle)) add("Titel: „${a.name}“ → „${c.mbTitle}“")
                    if (a.year == null && c.mbYear != null) add("Jahr fehlt → ${c.mbYear}")
                }
                if (notes.isEmpty()) null else Triple(a, c, notes.joinToString(" · "))
            },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CheckUi())

    /** Running: phase + done/total. Waiting: queued for Wi-Fi or a later retry. */
    data class Work(val running: Boolean, val waiting: Boolean, val phase: String, val done: Int, val total: Int)

    val work: StateFlow<Work> = WorkManager.getInstance(application).getWorkInfosForUniqueWorkFlow(AlbumCheckWorker.NAME).map { infos ->
        val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
        Work(
            running = running != null,
            waiting = running == null && infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED },
            phase = running?.progress?.getString(AlbumCheckWorker.KEY_PHASE) ?: "Alben",
            done = running?.progress?.getInt(AlbumCheckWorker.KEY_DONE, 0) ?: 0,
            total = running?.progress?.getInt(AlbumCheckWorker.KEY_TOTAL, 0) ?: 0,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Work(false, false, "", 0, 0))

    val status: StateFlow<String> = container.settings.prefs.map { it.mbStatus }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")
    val knownArtists: StateFlow<Int> = container.db.artistInfo().knownCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val identified: StateFlow<Int> = container.db.trackMeta().matchedCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val recentIdentified = container.db.trackMeta().recent(30).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun start() { viewModelScope.launch { AlbumCheckWorker.startNow(application) } }
    /**
     * "Übernehmen": MusicBrainz's album title and year become yours — for every song of the album, kept across
     * syncs and sent to the hub (every device gets it). The album then counts as surely identified.
     */
    fun acceptMb(items: List<Pair<AlbumEntity, AlbumCheckEntity>>) = viewModelScope.launch {
        val lib = container.db.library(); val metas = container.db.trackMeta(); val now = System.currentTimeMillis()
        for ((a, c) in items) {
            for (t in lib.albumTracksOnce(a.id)) {
                val old = metas.get(t.id)
                val m = app.mymusic.data.db.TrackMetaEntity(t.id, old?.title, old?.artist, c.mbTitle ?: old?.album, c.mbYear ?: old?.year,
                    old?.mbRecordingId ?: "release:${c.mbReleaseId}", c.mbReleaseId, old?.origTitle ?: t.title, old?.origArtist ?: t.artistCredit, 1.0, now)
                metas.upsert(m)
                lib.applyMeta(t.id, m.title, m.artist, m.album, m.year)
                container.hubSync.recordMeta(m)
            }
            lib.correctAlbum(a.id, c.mbTitle, c.mbYear)
            val sure = c.copy(score = if (c.score >= 1.0) c.score else 1.0 + c.score) // ≥ 1 = surely identified
            container.db.checks().upsert(sure)
            container.hubSync.recordAlbumCheck(sure)
        }
        runCatching { app.mymusic.data.sync.LibrarySync(container.db, null).resolveArtists() }
        container.brain.catalogChanged()
    }

    fun useMbCover(albumId: String, use: Boolean) = viewModelScope.launch {
        container.db.checks().setUseMbCover(albumId, use)
        container.db.checks().get(albumId)?.let { container.hubSync.recordAlbumCheck(it) } // your choice reaches every device
    }
    fun useMbCoverForAll(use: Boolean) = viewModelScope.launch {
        container.db.checks().setUseMbCoverForAll(use)
        container.db.checks().allOnce().filter { it.coverUrl != null }.forEach { container.hubSync.recordAlbumCheck(it) }
    }

    /** Progress/result of saving covers to the NAS (null = idle). */
    val nasSave = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val nasBusy = kotlinx.coroutines.flow.MutableStateFlow(false)

    /** Writes every selected MusicBrainz cover as cover.jpg into its album folder on the NAS. */
    fun saveCoversToNas(replace: Boolean) = viewModelScope.launch {
        if (nasBusy.value) return@launch
        nasBusy.value = true
        val chosen = ui.value.covers.filter { it.second.useMbCover && it.second.coverUrl != null }
        val counts = HashMap<app.mymusic.sources.NasImport.CoverResult, Int>()
        try {
            for ((i, pair) in chosen.withIndex()) {
                nasSave.value = "Speichere ${i + 1} von ${chosen.size}: ${pair.first.name}"
                val r = try { container.nasImport.saveCover(pair.first.id, pair.second.coverUrl!!, replace) }
                    catch (e: Exception) { nasSave.value = "Abgebrochen: ${e.message}"; return@launch }
                counts.merge(r, 1, Int::plus)
                if (r == app.mymusic.sources.NasImport.CoverResult.FOLDER_NOT_FOUND && i == 0 && chosen.size > 3) {
                    nasSave.value = "Album-Ordner auf dem NAS nicht gefunden. Bitte Bibliothek aktualisieren (↻) und nochmals versuchen."
                    return@launch
                }
            }
            if ((counts[app.mymusic.sources.NasImport.CoverResult.SAVED] ?: 0) + (counts[app.mymusic.sources.NasImport.CoverResult.REPLACED] ?: 0) > 0) container.nasImport.rescan()
            fun n(r: app.mymusic.sources.NasImport.CoverResult) = counts[r] ?: 0
            nasSave.value = listOfNotNull(
                "${n(app.mymusic.sources.NasImport.CoverResult.SAVED)} gespeichert ✓",
                n(app.mymusic.sources.NasImport.CoverResult.REPLACED).takeIf { it > 0 }?.let { "$it ersetzt (alte als cover.vorher.jpg)" },
                n(app.mymusic.sources.NasImport.CoverResult.ALREADY_THERE).takeIf { it > 0 }?.let { "$it hatten schon ein Cover" },
                (n(app.mymusic.sources.NasImport.CoverResult.FOLDER_NOT_FOUND) + n(app.mymusic.sources.NasImport.CoverResult.NO_PATH)).takeIf { it > 0 }?.let { "$it Ordner nicht gefunden" },
                n(app.mymusic.sources.NasImport.CoverResult.FAILED).takeIf { it > 0 }?.let { "$it fehlgeschlagen" },
            ).joinToString(" · ") + " – Navidrome scannt neu."
        } finally { nasBusy.value = false }
    }
}

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

@Composable
fun CheckScreen(onBack: () -> Unit, open: (String) -> Unit, vm: CheckViewModel = viewModel()) {
    BackHandler(onBack = onBack)
    val ui by vm.ui.collectAsStateWithLifecycle()
    val work by vm.work.collectAsStateWithLifecycle()
    var tab by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("cover") }
    val nasSave by vm.nasSave.collectAsStateWithLifecycle()
    val nasBusy by vm.nasBusy.collectAsStateWithLifecycle()
    var replaceExisting by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val status by vm.status.collectAsStateWithLifecycle()
    val knownArtists by vm.knownArtists.collectAsStateWithLifecycle()
    val identified by vm.identified.collectAsStateWithLifecycle()
    val recentIdentified by vm.recentIdentified.collectAsStateWithLifecycle()
    val uri = LocalUriHandler.current

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item {
            Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(AppIcons.Back, "Zurück") }
                Text("Sammlung prüfen", style = MaterialTheme.typography.headlineMedium)
            }
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Gleicht deine Alben mit MusicBrainz ab, der größten freien Musik-Datenbank, und holt Cover aus dem Cover Art Archive. " +
                    "Gesendet werden nur Albumtitel und Künstler. Deine Dateien werden nicht verändert.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${ui.checked} von ${ui.totalAlbums} Alben geprüft · ${ui.matched} eindeutig erkannt", style = MaterialTheme.typography.titleMedium)
                Text("Künstler-Wissen für den DJ: $knownArtists Künstler mit Herkunftsland", style = MaterialTheme.typography.bodyMedium)
                Text("Schlecht beschriftete Titel erkannt und korrigiert: $identified", style = MaterialTheme.typography.bodyMedium)
                if (work.running) {
                    LinearProgressIndicator(progress = { if (work.total > 0) work.done.toFloat() / work.total else 0f }, modifier = Modifier.fillMaxWidth())
                    Text("Läuft: ${work.phase} ${work.done} / ${work.total} · eine Anfrage pro Sekunde, wie MusicBrainz es wünscht", style = MaterialTheme.typography.bodySmall)
                } else {
                    if (work.waiting) Text("Wartet auf WLAN oder den nächsten Versuch.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    Button(onClick = vm::start) { Text(if (ui.checked == 0) "Prüfung starten" else "Jetzt fortsetzen") }
                }
                if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        item {
            // Overview: one tap shows the matching list — never everything at once.
            val tabs = listOf("cover" to "Cover (${ui.covers.size})", "incomplete" to "Unvollständig (${ui.incomplete.size})",
                "diff" to "Abweichungen (${ui.differences.size})", "titles" to "Erkannte Titel ($identified)")
            androidx.compose.foundation.lazy.LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(tabs, key = { it.first }) { (k, label) -> androidx.compose.material3.FilterChip(selected = tab == k, onClick = { tab = k }, label = { Text(label) }) }
            }
        }
        if (tab == "titles" && recentIdentified.isNotEmpty()) {
            item { Section("Erkannte Titel ($identified)", "Aus schlecht beschrifteten Titeln über MusicBrainz ermittelt – in der App korrigiert, deine Dateien bleiben unverändert.") }
            items(recentIdentified, key = { "t-${it.trackId}" }) { m ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text("${m.title} · ${m.artist ?: ""}", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("vorher: ${m.origTitle}" + (m.origArtist?.let { " · $it" } ?: "") + (m.album?.let { " → Album: $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (tab == "cover" && ui.covers.isNotEmpty()) {
            item {
                Section("Cover von MusicBrainz (${ui.covers.size})", "Links dein Cover, rechts das aus dem Cover Art Archive. Schalter an = in der App das MusicBrainz-Cover zeigen.")
                val selected = ui.covers.count { it.second.useMbCover }
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { vm.useMbCoverForAll(true) }, enabled = selected < ui.covers.size) { Text("Alle auswählen") }
                    TextButton(onClick = { vm.useMbCoverForAll(false) }, enabled = selected > 0) { Text("Alle abwählen") }
                    Text("$selected von ${ui.covers.size}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // Permanent: as cover.jpg into the album folders on the NAS (music files stay untouched).
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(checked = replaceExisting, onCheckedChange = { replaceExisting = it })
                        Text("Vorhandene Cover ersetzen (alte bleiben als cover.vorher.jpg)", style = MaterialTheme.typography.bodySmall)
                    }
                    androidx.compose.material3.FilledTonalButton(onClick = { vm.saveCoversToNas(replaceExisting) }, enabled = selected > 0 && !nasBusy) {
                        Text("Ausgewählte dauerhaft aufs NAS speichern")
                    }
                    if (nasBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    nasSave?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            items(ui.covers, key = { "c-${it.first.id}" }) { (a, c) ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(a.coverArt, Modifier.size(56.dp), size = 128)
                    Spacer(Modifier.width(6.dp))
                    Cover(c.coverUrl, Modifier.size(56.dp), size = 128)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text((a.artistCredit ?: "") + if (c.score in 0.01..0.999) " · wahrscheinlich" else "",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    Switch(checked = c.useMbCover, onCheckedChange = { vm.useMbCover(a.id, it) })
                }
            }
        }

        if (tab == "incomplete" && ui.incomplete.isNotEmpty()) {
            item { Section("Unvollständige Alben (${ui.incomplete.size})", "Laut MusicBrainz fehlen Titel. Fehlendes kannst du legal kaufen, in deinen NAS-Ordner legen – beim nächsten Abgleich ist es überall.") }
            items(ui.incomplete, key = { "i-${it.first.id}" }) { (a, c) ->
                Column(Modifier.fillMaxWidth().clickable { open("album:${a.id}") }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Cover(a.coverArt, Modifier.size(48.dp), size = 128)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${a.artistCredit ?: ""} · ${a.songCount} von ${c.mbTrackCount} Titeln", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                    Row {
                        val q = enc("${a.artistCredit ?: ""} ${a.name}")
                        TextButton(onClick = { uri.openUri(MusicBrainz.releaseUrl(c.mbReleaseId!!)) }) { Text("Titelliste") }
                        TextButton(onClick = { uri.openUri("https://bandcamp.com/search?q=$q") }) { Text("Bandcamp") }
                        TextButton(onClick = { uri.openUri("https://www.qobuz.com/ch-de/search?q=$q") }) { Text("Qobuz") }
                    }
                }
            }
        }

        if (tab == "diff" && ui.differences.isNotEmpty()) {
            item {
                Section("Abweichungen (${ui.differences.size})",
                    "So steht es bei MusicBrainz. „Übernehmen“ speichert Album-Titel und Jahr für alle Songs des Albums – auf allen Geräten.")
                androidx.compose.material3.FilledTonalButton(onClick = { vm.acceptMb(ui.differences.map { it.first to it.second }) },
                    modifier = Modifier.padding(horizontal = 16.dp)) { Text("Alle übernehmen") }
            }
            items(ui.differences, key = { "d-${it.first.id}" }) { (a, c, note) ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { uri.openUri(MusicBrainz.releaseUrl(c.mbReleaseId!!)) }) {
                        Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    androidx.compose.material3.TextButton(onClick = { vm.acceptMb(listOf(a to c)) }) { Text("Übernehmen") }
                }
            }
        }
        if (ui.checked > 0 && ui.covers.isEmpty() && ui.incomplete.isEmpty() && ui.differences.isEmpty()) {
            item { Text("Bisher alles in Ordnung 👍", modifier = Modifier.padding(16.dp)) }
        }
        item { Spacer(Modifier.height(32.dp)) }
    }
}

@Composable
private fun Section(title: String, hint: String) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
