package app.mymusic.ui.check

import app.mymusic.util.safeFlow
import app.mymusic.data.db.allFull
import app.mymusic.data.db.withProposals
import androidx.compose.runtime.setValue
import app.mymusic.sync.NetPolicy
import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.navigationBarsPadding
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
import app.mymusic.musicbrainz.CollectionFixer
import app.mymusic.musicbrainz.AlbumCheckWorker
import app.mymusic.musicbrainz.MusicBrainz
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.net.URLEncoder

/** An album with its checked correction. */
data class FixItem(val album: AlbumEntity, val check: AlbumCheckEntity, val proposal: app.mymusic.musicbrainz.CollectionFixer.Proposal)

data class CheckUi(
    val totalAlbums: Int = 0,
    val checked: Int = 0,
    val matched: Int = 0,
    /** Corrections waiting for you (sure ones first). */
    val proposals: List<FixItem> = emptyList(),
    val applied: List<FixItem> = emptyList(),
    val unmatched: List<Pair<AlbumEntity, AlbumCheckEntity>> = emptyList(),
    val covers: List<Pair<AlbumEntity, AlbumCheckEntity>> = emptyList(),
    val incomplete: List<Pair<AlbumEntity, AlbumCheckEntity>> = emptyList(),
    val differences: List<Triple<AlbumEntity, AlbumCheckEntity, String>> = emptyList(),
)

/** The check results are worked out off the main thread (hundreds of albums with their corrections). */
private fun <T> kotlinx.coroutines.flow.Flow<T>.offMain() = this.flowOn(kotlinx.coroutines.Dispatchers.Default)

class CheckViewModel(private val application: Application) : AndroidViewModel(application) {
    private val container = (application as MyMusicApp).container

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    val ui: StateFlow<CheckUi> = combine(container.db.albums().albumsByName(), container.db.checks().all().debounce(600)) { albums, lite ->
        val checks = container.db.checks().withProposals(lite)
        val byId = checks.associateBy { it.albumId }
        val pairs = albums.mapNotNull { a -> byId[a.id]?.let { a to it } }
        val matched = pairs.filter { it.second.mbReleaseId != null }
        val decoded = matched.mapNotNull { (a, c) -> app.mymusic.musicbrainz.CollectionFixer.decode(c.proposalJson)?.let { FixItem(a, c, it) } }
        CheckUi(
            totalAlbums = albums.size,
            checked = pairs.count { it.second.checkedAtMs > 0 },
            matched = matched.size,
            proposals = decoded.filter { !it.proposal.applied && !it.proposal.ignored && it.proposal.fix.changeCount > 0 }
                .sortedWith(compareByDescending<FixItem> { it.proposal.fix.sure && it.check.score >= 1.0 }.thenBy { it.album.name.lowercase() }),
            applied = decoded.filter { it.proposal.applied },
            unmatched = pairs.filter { it.second.mbReleaseId == null && it.second.checkedAtMs > 0 },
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
    }.offMain().safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CheckUi())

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
    }.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Work(false, false, "", 0, 0))

    val status: StateFlow<String> = container.settings.prefs.map { it.mbStatus }.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")
    val knownArtists: StateFlow<Int> = container.db.artistInfo().knownCount().safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val identified: StateFlow<Int> = container.db.trackMeta().matchedCount().safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val recentIdentified = container.db.trackMeta().recent(30).safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun start() { viewModelScope.launch { AlbumCheckWorker.startNow(application) } }

    /** "Alles neu prüfen": albums rebuilt (joined across folders), then every album that you didn't ignore is checked again. */
    fun recheckEverything() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            app.mymusic.sync.HubLibrary(container).rebuildAlbums()
            container.brain.catalogChanged()
            val checks = container.db.checks()
            checks.allFull().forEach { c -> if (app.mymusic.musicbrainz.CollectionFixer.decode(c.proposalJson)?.ignored != true) checks.upsert(c.copy(checkedAtMs = 0)) }
            AlbumCheckWorker.startNow(application)
        }
    }

    private val fixer = app.mymusic.musicbrainz.CollectionFixer(container)
    val busy = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val note = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val autoApply: StateFlow<Boolean> = container.settings.prefs.map { it.mbAutoApply }.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    fun setAutoApply(on: Boolean) = viewModelScope.launch { container.settings.updatePrefs { it.copy(mbAutoApply = on) } }

    private fun job(label: String, block: suspend () -> String) = viewModelScope.launch {
        if (busy.value != null) return@launch
        busy.value = label
        note.value = try { block() } catch (e: Exception) { "Hat nicht geklappt: ${e.message ?: e.javaClass.simpleName}" } finally { busy.value = null }
    }

    fun applyAllSure() = job("Korrigiere …") { val n = fixer.applyAllSure(); "$n Songs korrigiert ✓ – auf allen Geräten" }
    fun apply(albumId: String) = job("Übernehme …") { val n = fixer.apply(albumId); "Übernommen ✓ ($n Songs)" }
    fun undo(albumId: String) = job("Mache rückgängig …") { fixer.undo(albumId); "Rückgängig gemacht – das Album ist wieder wie vorher" }
    fun ignore(albumId: String) = viewModelScope.launch { fixer.ignore(albumId); note.value = "Ignoriert – wird nicht mehr vorgeschlagen" }

    /** Your own search ("Künstler Album") for an album that wasn't recognised — or to pick another edition. */
    fun searchFor(album: AlbumEntity, query: String) = job("Suche …") {
        val tracks = container.db.library().albumTracksOnce(album.id).filter { !it.missing }
        // A pasted Deezer/Apple Music/MusicBrainz link checks exactly that album; otherwise your words are searched everywhere.
        val link = CollectionFixer.releaseFromLink(query)
        val out = if (link != null) fixer.identify(album, tracks, onlyRelease = link) else fixer.identify(album, tracks, query = query.trim())
        val found = out.best
        val cover = found?.let { f -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fixer.coverFor(f) } }
        when {
            found != null -> { fixer.store(album, found, cover, container.db.checks().get(album.id)); "Gefunden: „${found.details.title}“ – ${found.result.pairs.size} von ${tracks.size} Songs passen" }
            out.incomplete -> "Ein Musikdienst antwortet gerade nicht – versuch es gleich noch einmal."
            link != null -> "Dieses Album passt nicht zu deinen Songs."
            else -> "Nichts gefunden, das zu deinen Songs passt. Versuch es mit Künstler und Albumtitel – oder füge einen Link von Deezer, Apple Music oder MusicBrainz ein."
        }
    }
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
        container.db.checks().allFull().filter { it.coverUrl != null }.forEach { container.hubSync.recordAlbumCheck(it) }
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
            ).joinToString(" · ") + " "
        } finally { nasBusy.value = false }
    }
}

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

@Composable
fun CheckScreen(onBack: () -> Unit, open: (String) -> Unit, vm: CheckViewModel = viewModel()) {
    var page by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("home") }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val note by vm.note.collectAsStateWithLifecycle()
    BackHandler { when { page.startsWith("album:") -> page = "proposals"; page != "home" -> page = "home"; else -> onBack() } }
    androidx.compose.runtime.LaunchedEffect(note) { if (note != null) { kotlinx.coroutines.delay(4000); vm.note.value = null } }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        when {
            page == "home" -> CheckHome(ui, vm, onBack) { page = it }
            page.startsWith("album:") -> {
                val id = page.removePrefix("album:")
                val item = (ui.proposals + ui.applied).firstOrNull { it.album.id == id }
                val un = ui.unmatched.firstOrNull { it.first.id == id }
                if (item != null) FixReview(item, vm, open, onBack = { page = "proposals" })
                else if (un != null) ManualSearch(un.first, vm, onBack = { page = "unmatched" })
                else androidx.compose.runtime.LaunchedEffect(Unit) { page = "proposals" }
            }
            else -> CheckList(page, ui, vm, open, onBack = { page = "home" }) { page = it }
        }
        note?.let {
            androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.inverseSurface, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp).androidx_navigationBars()) {
                Text(it, color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            }
        }
    }
}

private fun Modifier.androidx_navigationBars() = this.then(Modifier.navigationBarsPadding())

@Composable
private fun CheckHome(ui: CheckUi, vm: CheckViewModel, onBack: () -> Unit, go: (String) -> Unit) {
    val work by vm.work.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val identified by vm.identified.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val auto by vm.autoApply.collectAsStateWithLifecycle()
    val sure = ui.proposals.filter { it.proposal.fix.sure && it.check.score >= 1.0 }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item { app.mymusic.ui.design.BackBar(null, onBack) }
        item { app.mymusic.ui.design.LargeTitle("Sammlung prüfen") }
        item {
            Text("Läuft auf deinem Handy: Jedes Album wird bei Deezer, Apple Music und MusicBrainz gesucht – stimmt der Albumname nicht, finden es seine Songs. " +
                "Dann wird Song für Song verglichen (Titel, Länge, Reihenfolge); nur was eindeutig passt, wird vorgeschlagen. " +
                "Ergebnisse gehen zum NAS, sobald der Hub läuft. Deine Dateien bleiben unverändert; jede Korrektur lässt sich rückgängig machen.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        }
        item {
            app.mymusic.ui.design.InsetGroup {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val progress = if (ui.totalAlbums > 0) ui.checked.toFloat() / ui.totalAlbums else 0f
                        androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                            androidx.compose.material3.CircularProgressIndicator(progress = { if (work.running && work.total > 0) work.done.toFloat() / work.total else progress },
                                modifier = Modifier.size(56.dp), strokeWidth = 5.dp, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
                            Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                        }
                        Column(Modifier.weight(1f).padding(start = 16.dp)) {
                            Text("${ui.checked} von ${ui.totalAlbums} Alben geprüft", style = MaterialTheme.typography.titleMedium)
                            Text("${ui.matched} erkannt · ${ui.applied.size} korrigiert · $identified Einzeltitel", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (work.running) {
                        Text(if (work.phase == "Bibliothek") "Durchsucht zuerst deine ganze Bibliothek auf dem Handy …"
                            else "Läuft: ${work.phase} ${work.done} / ${work.total} – auch mit gesperrtem Bildschirm", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp))
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.FilledTonalButton(onClick = vm::start, modifier = Modifier.padding(top = 12.dp)) {
                                Text(if (ui.checked == 0) "Prüfung starten" else if (ui.checked < ui.totalAlbums) "Prüfung fortsetzen" else "Neue Alben prüfen")
                            }
                            if (ui.checked > 0) TextButton(onClick = vm::recheckEverything, modifier = Modifier.padding(top = 12.dp, start = 4.dp)) { Text("Alles neu prüfen") }
                        }
                        if (work.waiting) Text(if (NetPolicy.mobileData) "Wartet auf eine Verbindung (nicht im Roaming) oder den nächsten Versuch." else "Wartet auf WLAN oder den nächsten Versuch.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (status.isNotBlank() && !work.running) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        item { BatteryCard() }
        if (sure.isNotEmpty()) item {
            // The one big button that makes a messy collection clean.
            androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("${sure.size} ${if (sure.size == 1) "Album kann" else "Alben können"} sicher korrigiert werden", style = MaterialTheme.typography.titleMedium)
                    Text("${sure.sumOf { it.proposal.fix.changeCount }} Korrekturen: alle Songs gefunden, Längen passen.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = vm::applyAllSure, enabled = busy == null) { Text(busy ?: "Alle übernehmen") }
                        TextButton(onClick = { go("proposals") }) { Text("Ansehen") }
                    }
                }
            }
        }
        item { app.mymusic.ui.design.SectionHeader("Ergebnisse") }
        item {
            app.mymusic.ui.design.InsetGroup {
                app.mymusic.ui.design.NavRow(AppIcons.Check, "Korrekturvorschläge", "Titel, Nummern, Künstler, Jahr – Song für Song", value = "${ui.proposals.size}",
                    badge = app.mymusic.ui.design.Ds.Green) { go("proposals") }
                app.mymusic.ui.design.NavRow(AppIcons.Album, "Cover", "Fehlende oder bessere Cover", value = "${ui.covers.size}", badge = app.mymusic.ui.design.Ds.Purple) { go("cover") }
                app.mymusic.ui.design.NavRow(AppIcons.Warning, "Unvollständige Alben", "Laut MusicBrainz fehlen Songs", value = "${ui.incomplete.size}", badge = app.mymusic.ui.design.Ds.Orange) { go("incomplete") }
                app.mymusic.ui.design.NavRow(AppIcons.Search, "Nicht erkannt", "Selbst suchen", value = "${ui.unmatched.size}", badge = app.mymusic.ui.design.Ds.Gray) { go("unmatched") }
                app.mymusic.ui.design.NavRow(AppIcons.Note, "Erkannte Einzeltitel", "Schlecht beschriftete Songs", value = "$identified", badge = app.mymusic.ui.design.Ds.Blue) { go("titles") }
                app.mymusic.ui.design.NavRow(AppIcons.Replay, "Bereits korrigiert", "Ansehen oder rückgängig machen", value = "${ui.applied.size}", badge = app.mymusic.ui.design.Ds.Indigo,
                    divider = false) { go("applied") }
            }
        }
        item {
            app.mymusic.ui.design.InsetGroup {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Sichere Korrekturen automatisch", style = MaterialTheme.typography.bodyLarge)
                        Text("Wenn alle Songs eines Albums eindeutig passen, wird es während der Prüfung gleich korrigiert.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = auto, onCheckedChange = vm::setAutoApply)
                }
            }
        }
        item { Spacer(Modifier.height(40.dp)) }
    }
}

@Composable
private fun CheckList(page: String, ui: CheckUi, vm: CheckViewModel, open: (String) -> Unit, onBack: () -> Unit, go: (String) -> Unit) {
    val uri = LocalUriHandler.current
    val recentIdentified by vm.recentIdentified.collectAsStateWithLifecycle()
    val nasSave by vm.nasSave.collectAsStateWithLifecycle()
    val nasBusy by vm.nasBusy.collectAsStateWithLifecycle()
    var replaceExisting by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val title = when (page) { "proposals" -> "Vorschläge"; "cover" -> "Cover"; "incomplete" -> "Unvollständig"; "unmatched" -> "Nicht erkannt"; "titles" -> "Einzeltitel"; else -> "Korrigiert" }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item { app.mymusic.ui.design.BackBar("Sammlung prüfen", onBack) }
        item { app.mymusic.ui.design.LargeTitle(title) }
        when (page) {
            "proposals", "applied" -> {
                val list = if (page == "proposals") ui.proposals else ui.applied
                if (list.isEmpty()) item { Empty(if (page == "proposals") "Keine offenen Vorschläge 👍" else "Noch nichts korrigiert.") }
                items(list, key = { "p-${it.album.id}" }) { f ->
                    val fix = f.proposal.fix
                    Row(Modifier.fillMaxWidth().clickable { go("album:${f.album.id}") }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(app.mymusic.ui.components.albumCover(f.album.id, f.album.coverArt), Modifier.size(52.dp), size = 128, title = f.album.name)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(f.album.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(f.album.artistCredit, "${fix.changeCount} Korrekturen").joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Confidence(fix.sure && f.check.score >= 1.0)
                    }
                }
            }
            "unmatched" -> {
                item { Hint("MusicBrainz kennt diese Alben nicht unter ihrem Namen. Tipp auf eins und such selbst – z. B. mit Künstler und richtigem Titel.") }
                if (ui.unmatched.isEmpty()) item { Empty("Alles erkannt 👍") }
                items(ui.unmatched, key = { "u-${it.first.id}" }) { (a, _) ->
                    Row(Modifier.fillMaxWidth().clickable { go("album:${a.id}") }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(a.coverArt, Modifier.size(48.dp), size = 128, title = a.name)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${a.artistCredit ?: "Unbekannt"} · ${a.songCount ?: 0} Songs", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        Icon(AppIcons.Search, "Selbst suchen", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            "titles" -> {
                item { Hint("Aus schlecht beschrifteten Songs über MusicBrainz ermittelt – in der App korrigiert, deine Dateien bleiben unverändert.") }
                items(recentIdentified, key = { "t-${it.trackId}" }) { m ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                        Text("${m.title} · ${m.artist ?: ""}", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("vorher: ${m.origTitle}" + (m.origArtist?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            "cover" -> {
                item {
                    Hint("Links dein Cover, rechts das aus dem Cover Art Archive. Schalter an = in der App das MusicBrainz-Cover zeigen.")
                    val selected = ui.covers.count { it.second.useMbCover }
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { vm.useMbCoverForAll(true) }, enabled = selected < ui.covers.size) { Text("Alle auswählen") }
                        TextButton(onClick = { vm.useMbCoverForAll(false) }, enabled = selected > 0) { Text("Keine") }
                        Text("$selected von ${ui.covers.size}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Checkbox(checked = replaceExisting, onCheckedChange = { replaceExisting = it })
                            Text("Vorhandene Cover ersetzen (alte bleiben als cover.vorher.jpg)", style = MaterialTheme.typography.bodySmall)
                        }
                        androidx.compose.material3.FilledTonalButton(onClick = { vm.saveCoversToNas(replaceExisting) }, enabled = selected > 0 && !nasBusy) {
                            Text("Ausgewählte als cover.jpg aufs NAS")
                        }
                        if (nasBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        nasSave?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
                items(ui.covers, key = { "c-${it.first.id}" }) { (a, c) ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(a.coverArt, Modifier.size(52.dp), size = 128, title = a.name)
                        Spacer(Modifier.width(6.dp))
                        Cover(c.coverUrl, Modifier.size(52.dp), size = 128, title = a.name)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(a.artistCredit ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        Switch(checked = c.useMbCover, onCheckedChange = { vm.useMbCover(a.id, it) })
                    }
                }
            }
            "incomplete" -> {
                item { Hint("Laut MusicBrainz fehlen Songs. Fehlendes kannst du legal kaufen und hinzufügen – es landet automatisch auf deinem NAS.") }
                if (ui.incomplete.isEmpty()) item { Empty("Alle Alben vollständig 👍") }
                items(ui.incomplete, key = { "i-${it.first.id}" }) { (a, c) ->
                    Column(Modifier.fillMaxWidth().clickable { open("album:${a.id}") }.padding(horizontal = 20.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Cover(a.coverArt, Modifier.size(48.dp), size = 128, title = a.name)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${a.artistCredit ?: ""} · ${a.songCount} von ${c.mbTrackCount} Songs", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        }
        item { Spacer(Modifier.height(40.dp)) }
    }
}

/** One album's correction, before → after, song by song. */
@Composable
private fun FixReview(item: FixItem, vm: CheckViewModel, open: (String) -> Unit, onBack: () -> Unit) {
    val fix = item.proposal.fix
    val uri = LocalUriHandler.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    var searching by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (searching) { ManualSearch(item.album, vm, onBack = { searching = false }); return }
    val strike = androidx.compose.ui.text.TextStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough)
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item { app.mymusic.ui.design.BackBar("Vorschläge", onBack) }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(app.mymusic.ui.components.albumCover(item.album.id, item.album.coverArt), Modifier.size(84.dp), size = 300,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp), title = item.album.name)
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(fix.album, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(fix.albumArtist, fix.year?.toString()).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.padding(top = 6.dp)) { Confidence(fix.sure && item.check.score >= 1.0) }
                }
            }
        }
        item {
            val r = fix.tracks.size; val all = r + fix.extraIds.size
            Hint("$r von $all deiner Songs auf diesem Album gefunden" + (if (fix.missing.isNotEmpty()) " · ${fix.missing.size} fehlen dir" else "") +
                (if (fix.genres.isNotEmpty()) " · Genre: ${fix.genres.take(3).joinToString(", ")}" else ""))
        }
        item {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (item.proposal.applied) Button(onClick = { vm.undo(item.album.id) }, enabled = busy == null) { Text(busy ?: "Rückgängig machen") }
                else {
                    Button(onClick = { vm.apply(item.album.id); onBack() }, enabled = busy == null) { Text(busy ?: "Übernehmen") }
                    TextButton(onClick = { searching = true }) { Text("Andere Ausgabe") }
                    TextButton(onClick = { vm.ignore(item.album.id); onBack() }) { Text("Ignorieren") }
                }
            }
        }
        if (fix.albumChanged || fix.artistChanged || fix.yearChanged) {
            item { app.mymusic.ui.design.SectionHeader("Album") }
            item {
                app.mymusic.ui.design.InsetGroup {
                    if (fix.albumChanged) Change("Titel", fix.oldAlbum, fix.album, strike)
                    if (fix.artistChanged) Change("Interpret", fix.oldAlbumArtist ?: "–", fix.albumArtist, strike)
                    if (fix.yearChanged) Change("Jahr", fix.oldYear?.toString() ?: "–", fix.year.toString(), strike)
                }
            }
        }
        item { app.mymusic.ui.design.SectionHeader("Songs") }
        item {
            app.mymusic.ui.design.InsetGroup {
                fix.tracks.sortedWith(compareBy({ it.disc ?: it.oldDisc ?: 1 }, { it.trackNo ?: it.oldTrackNo ?: 999 })).forEach { t ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
                        val no = t.trackNo ?: t.oldTrackNo
                        Text(no?.toString() ?: "–", style = MaterialTheme.typography.bodyMedium, color = if (t.trackNo != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(28.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.title ?: t.oldTitle, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                color = if (t.title != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            if (t.title != null) Text(t.oldTitle, style = MaterialTheme.typography.bodySmall.merge(strike), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (t.artist != null) Text("${t.oldArtist ?: "–"} → ${t.artist}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (!t.changes) Icon(AppIcons.Check, "Stimmt schon", Modifier.size(18.dp), tint = app.mymusic.ui.design.Ds.Green)
                    }
                }
            }
        }
        if (fix.missing.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Fehlt dir") }
            item {
                app.mymusic.ui.design.InsetGroup {
                    fix.missing.forEach { m ->
                        Text("${m.position}  ${m.title}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        item {
            TextButton(onClick = { uri.openUri(MusicBrainz.releaseUrl(fix.releaseId)) }, modifier = Modifier.padding(horizontal = 12.dp)) {
                Text(when { fix.releaseId.startsWith("dz:") -> "Bei Deezer ansehen"; fix.releaseId.startsWith("it:") -> "Bei Apple Music ansehen"; else -> "Bei MusicBrainz ansehen" })
            }
        }
        item { Spacer(Modifier.height(40.dp)) }
    }
}

@Composable
private fun Change(label: String, old: String, new: String, strike: androidx.compose.ui.text.TextStyle) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(84.dp))
        Column(Modifier.weight(1f)) {
            Text(new, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
            Text(old, style = MaterialTheme.typography.bodySmall.merge(strike), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Search MusicBrainz yourself: the found release is checked song by song like any other. */
@Composable
private fun ManualSearch(album: AlbumEntity, vm: CheckViewModel, onBack: () -> Unit) {
    var q by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(listOfNotNull(album.artistCredit?.takeIf { it != "Verschiedene Interpreten" }, album.name).joinToString(" ")) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        app.mymusic.ui.design.BackBar(album.name, onBack)
        app.mymusic.ui.design.LargeTitle("Selbst suchen")
        Hint("Künstler und Albumtitel, so wie sie wirklich heißen – oder einen Link von Deezer, Apple Music oder MusicBrainz einfügen. Gefundenes wird Song für Song mit deinem Album verglichen.")
        androidx.compose.material3.OutlinedTextField(value = q, onValueChange = { q = it }, singleLine = true, label = { Text("Künstler und Album oder Link") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { vm.searchFor(album, q) }))
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { vm.searchFor(album, q) }, enabled = busy == null && q.isNotBlank()) { Text("Suchen") }
            if (busy != null) { Spacer(Modifier.width(12.dp)); androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
        }
        Hint("Ein Treffer erscheint danach unter „Korrekturvorschläge“.")
    }
}

@Composable
private fun Confidence(sure: Boolean) {
    val c = if (sure) app.mymusic.ui.design.Ds.Green else app.mymusic.ui.design.Ds.Orange
    Text(if (sure) "Sicher" else "Prüfen", style = MaterialTheme.typography.labelMedium, color = c,
        modifier = Modifier.background(c.copy(alpha = 0.15f), androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
}

@Composable
private fun Empty(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp))
}

/** OnePlus & Co. stop background work aggressively: one tap lets the check run through. */
@Composable
private fun BatteryCard() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun free() = ctx.getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true
    var ok by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(free()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { ok = free(); onPauseOrDispose { } }
    if (ok) return
    androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text("Damit die Prüfung durchläuft", style = MaterialTheme.typography.titleMedium)
            Text("Dein Handy bremst Apps im Hintergrund. Erlaube MyMusic, ohne Akku-Optimierung zu laufen – dann prüft es auch bei gesperrtem Bildschirm weiter.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = {
                val direct = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + ctx.packageName))
                runCatching { ctx.startActivity(direct) }.onFailure { runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
            }, modifier = Modifier.padding(top = 10.dp)) { Text("Erlauben") }
        }
    }
}
