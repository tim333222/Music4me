package app.mymusic.ui.check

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

    val progress: StateFlow<Pair<Int, Int>?> = WorkManager.getInstance(application).getWorkInfosForUniqueWorkFlow(AlbumCheckWorker.NAME).map { infos ->
        infos.firstOrNull { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }?.let {
            it.progress.getInt(AlbumCheckWorker.KEY_DONE, 0) to it.progress.getInt(AlbumCheckWorker.KEY_TOTAL, 0)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun start() = AlbumCheckWorker.start(application)
    fun useMbCover(albumId: String, use: Boolean) = viewModelScope.launch { container.db.checks().setUseMbCover(albumId, use) }
    fun useMbCoverForAll(use: Boolean) = viewModelScope.launch { container.db.checks().setUseMbCoverForAll(use) }
}

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

@Composable
fun CheckScreen(onBack: () -> Unit, open: (String) -> Unit, vm: CheckViewModel = viewModel()) {
    BackHandler(onBack = onBack)
    val ui by vm.ui.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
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
                progress?.let { (done, total) ->
                    LinearProgressIndicator(progress = { if (total > 0) done.toFloat() / total else 0f }, modifier = Modifier.fillMaxWidth())
                    Text("Läuft im Hintergrund (MusicBrainz erlaubt eine Anfrage pro Sekunde, nur im WLAN).", style = MaterialTheme.typography.bodySmall)
                } ?: Button(onClick = vm::start) { Text(if (ui.checked == 0) "Prüfung starten" else "Prüfung fortsetzen / aktualisieren") }
            }
        }

        if (ui.covers.isNotEmpty()) {
            item {
                Section("Cover von MusicBrainz (${ui.covers.size})", "Links dein Cover, rechts das aus dem Cover Art Archive. Schalter an = in der App das MusicBrainz-Cover zeigen.")
                val selected = ui.covers.count { it.second.useMbCover }
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { vm.useMbCoverForAll(true) }, enabled = selected < ui.covers.size) { Text("Alle auswählen") }
                    TextButton(onClick = { vm.useMbCoverForAll(false) }, enabled = selected > 0) { Text("Alle abwählen") }
                    Text("$selected von ${ui.covers.size}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(ui.covers, key = { "c-${it.first.id}" }) { (a, c) ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(a.coverArt, Modifier.size(56.dp), size = 128)
                    Spacer(Modifier.width(6.dp))
                    Cover(c.coverUrl, Modifier.size(56.dp), size = 128)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(a.artistCredit ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    Switch(checked = c.useMbCover, onCheckedChange = { vm.useMbCover(a.id, it) })
                }
            }
        }

        if (ui.incomplete.isNotEmpty()) {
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

        if (ui.differences.isNotEmpty()) {
            item {
                Section("Abweichungen (${ui.differences.size})",
                    "So steht es bei MusicBrainz. Dauerhaft in den Dateien korrigieren geht am bequemsten mit dem kostenlosen „MusicBrainz Picard“ am PC, direkt auf deinem NAS-Ordner.")
            }
            items(ui.differences, key = { "d-${it.first.id}" }) { (a, c, note) ->
                Column(Modifier.fillMaxWidth().clickable { uri.openUri(MusicBrainz.releaseUrl(c.mbReleaseId!!)) }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
