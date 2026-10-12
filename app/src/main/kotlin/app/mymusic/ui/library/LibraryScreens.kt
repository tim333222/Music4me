package app.mymusic.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.exoplayer.offline.Download
import app.mymusic.data.db.TrackEntity
import app.mymusic.download.OfflineManager
import java.text.DateFormat
import java.util.Date

private fun bytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
    else -> "${b / 1024} KB"
}

@Composable
fun LibraryScreen(vm: LibraryViewModel, onArtist: (String) -> Unit, onPlaylist: (String) -> Unit) {
    val sync by vm.sync.collectAsStateWithLifecycle()
    val summary by vm.lastSync.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(0) }

    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Deine Bibliothek", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                if (sync.running) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else TextButton(onClick = vm::startSync) { Text("Aktualisieren") }
            }
            when {
                sync.running -> Text("${sync.phase}${sync.done?.let { " · $it" } ?: ""}", style = MaterialTheme.typography.bodyMedium)
                sync.error != null -> {
                    Text(sync.error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    sync.details?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                summary != null -> summary?.let { s ->
                    Text(
                        "${s.tracks} Titel · ${s.artists} Künstler · zuletzt ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.lastSyncAtMs))}" +
                            (if (s.changed > 0) " · ${s.changed} neu/geändert" else "") +
                            (if (s.missing > 0) " · ${s.missing} nicht mehr auf dem Server" else ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Künstler", "Playlists", "Offline").forEachIndexed { i, label ->
                    FilterChip(selected = tab == i, onClick = { tab = i }, label = { Text(label) })
                }
            }
            when (tab) {
                0 -> ArtistsTab(vm, onArtist)
                1 -> PlaylistsTab(vm, onPlaylist)
                else -> OfflineTab(vm)
            }
        }
    }
}

@Composable
private fun ArtistsTab(vm: LibraryViewModel, onArtist: (String) -> Unit) {
    val artists by vm.artists.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    Column {
        OutlinedTextField(
            value = query, onValueChange = { vm.query.value = it }, singleLine = true,
            label = { Text("Künstler suchen") }, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        )
        LazyColumn(Modifier.fillMaxSize()) {
            items(artists, key = { it.id }) { a ->
                val parts = buildList {
                    if (a.primaryCount > 0) add("${a.primaryCount} Titel")
                    if (a.featuredCount > 0) add("${a.featuredCount}× als Gast")
                    if (a.remixCount > 0) add("${a.remixCount} Remixe")
                    if (a.primaryCount == 0 && a.albumCount > 0) add("${a.albumCount} Alben")
                }
                ListItem(
                    headlineContent = { Text(a.displayName) },
                    supportingContent = { Text(parts.joinToString(" · ")) },
                    modifier = Modifier.clickable { onArtist(a.id) },
                )
            }
        }
    }
}

@Composable
private fun PlaylistsTab(vm: LibraryViewModel, onPlaylist: (String) -> Unit) {
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    if (playlists.isEmpty()) {
        Text("Keine Playlists auf dem Server gefunden. Nach dem nächsten Aktualisieren erscheinen sie hier.", style = MaterialTheme.typography.bodyMedium)
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(playlists, key = { it.id }) { p ->
            val offline = rules.any { it.key == OfflineManager.key(OfflineManager.PLAYLIST, p.id) }
            ListItem(
                headlineContent = { Text(p.name) },
                supportingContent = { Text(listOfNotNull(p.songCount?.let { "$it Titel" }, if (offline) "⬇ offline" else null).joinToString(" · ")) },
                modifier = Modifier.clickable { onPlaylist(p.id) },
            )
        }
    }
}

@Composable
private fun OfflineTab(vm: LibraryViewModel) {
    val snap by vm.downloads.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    val wifi by vm.wifiOnly.collectAsStateWithLifecycle()
    val total by vm.trackCount.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Alle Offline-Daten löschen?") },
            text = { Text("Alle heruntergeladenen Titel werden vom Gerät entfernt (${bytes(snap.bytesOnDevice)}). Auf deinem Server bleibt alles erhalten.") },
            confirmButton = { TextButton(onClick = { confirm = false; vm.removeAllOffline() }) { Text("Löschen") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen") } },
        )
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("${snap.completed} von $total Titeln offline · ${bytes(snap.bytesOnDevice)} auf dem Gerät", style = MaterialTheme.typography.titleMedium)
        if (snap.pending > 0) Text("${snap.pending} Titel werden geladen …", style = MaterialTheme.typography.bodyMedium)
        if (snap.failed > 0) Text("${snap.failed} fehlgeschlagen – werden beim nächsten Aktualisieren erneut versucht.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = wifi, onCheckedChange = vm::setWifiOnly)
            Text("  Nur über WLAN laden", style = MaterialTheme.typography.bodyLarge)
        }
        if (rules.none { it.kind == OfflineManager.LIBRARY }) {
            Button(onClick = { vm.setOffline(OfflineManager.LIBRARY, null, "Ganze Bibliothek", true) }, modifier = Modifier.fillMaxWidth()) {
                Text("⬇ Ganze Bibliothek offline speichern")
            }
        }
        Text("Offline gespeichert", style = MaterialTheme.typography.titleMedium)
        if (rules.isEmpty()) {
            Text("Noch nichts. Tippe bei einem Künstler oder einer Playlist auf „⬇ Offline“ – oder speichere oben die ganze Bibliothek. Neue Titel werden bei jedem Aktualisieren automatisch nachgeladen.",
                style = MaterialTheme.typography.bodyMedium)
        }
        rules.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.removeRule(r.key) }) { Text("Entfernen") }
            }
        }
        if (snap.states.isNotEmpty()) {
            OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Alle Offline-Daten löschen") }
        }
    }
}

@Composable
fun ArtistScreen(vm: LibraryViewModel, artistId: String, onBack: () -> Unit, onPlay: (List<TrackEntity>, Int, Boolean) -> Unit) {
    BackHandler(onBack = onBack)
    val artist by remember(artistId) { vm.artist(artistId) }.collectAsStateWithLifecycle(initialValue = null)
    val rows by remember(artistId) { vm.tracks(artistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val rules by vm.rules.collectAsStateWithLifecycle()
    val snap by vm.downloads.collectAsStateWithLifecycle()
    val offline = rules.any { it.key == OfflineManager.key(OfflineManager.ARTIST, artistId) || it.kind == OfflineManager.LIBRARY }
    val sections = listOf("PRIMARY" to "Eigene Titel", "FEATURED" to "Als Gast", "REMIXER" to "Remixe")

    Scaffold { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            item {
                TextButton(onClick = onBack) { Text("← Zurück") }
                Text(artist?.displayName ?: "", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 8.dp))
                val all = rows.map { it.track }.distinctBy { it.id }
                if (all.isNotEmpty()) {
                    PlayButtons(all, onPlay)
                    OfflineToggle(offline, all, snap.states) {
                        vm.setOffline(OfflineManager.ARTIST, artistId, artist?.displayName ?: "Künstler", !offline)
                    }
                }
            }
            for ((role, label) in sections) {
                val list = rows.filter { it.role == role }
                if (list.isEmpty()) continue
                item(key = "h-$role") {
                    Text("$label (${list.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                }
                val tracks = list.map { it.track }
                itemsIndexed(list, key = { _, r -> "$role-${r.track.id}" }) { i, row ->
                    TrackRow(row.track, showCredit = role != "PRIMARY", offlineState = snap.states[row.track.id], onClick = { onPlay(tracks, i, false) })
                }
            }
        }
    }
}

@Composable
fun PlaylistScreen(vm: LibraryViewModel, playlistId: String, onBack: () -> Unit, onPlay: (List<TrackEntity>, Int, Boolean) -> Unit) {
    BackHandler(onBack = onBack)
    val playlist by remember(playlistId) { vm.playlist(playlistId) }.collectAsStateWithLifecycle(initialValue = null)
    val tracks by remember(playlistId) { vm.playlistTracks(playlistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val rules by vm.rules.collectAsStateWithLifecycle()
    val snap by vm.downloads.collectAsStateWithLifecycle()
    val offline = rules.any { it.key == OfflineManager.key(OfflineManager.PLAYLIST, playlistId) || it.kind == OfflineManager.LIBRARY }

    Scaffold { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            item {
                TextButton(onClick = onBack) { Text("← Zurück") }
                Text(playlist?.name ?: "", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 8.dp))
                playlist?.comment?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (tracks.isNotEmpty()) {
                    PlayButtons(tracks, onPlay)
                    OfflineToggle(offline, tracks, snap.states) {
                        vm.setOffline(OfflineManager.PLAYLIST, playlistId, "Playlist: ${playlist?.name ?: ""}", !offline)
                    }
                }
            }
            itemsIndexed(tracks, key = { i, t -> "$i-${t.id}" }) { i, t ->
                TrackRow(t, showCredit = true, offlineState = snap.states[t.id], onClick = { onPlay(tracks, i, false) })
            }
        }
    }
}

@Composable
private fun PlayButtons(tracks: List<TrackEntity>, onPlay: (List<TrackEntity>, Int, Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onPlay(tracks, 0, false) }) { Text("▶ Alle abspielen") }
        OutlinedButton(onClick = { onPlay(tracks, 0, true) }) { Text("🔀 Zufall") }
    }
}

@Composable
private fun OfflineToggle(enabled: Boolean, tracks: List<TrackEntity>, states: Map<String, Int>, onToggle: () -> Unit) {
    val done = tracks.count { states[it.id] == Download.STATE_COMPLETED }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
        OutlinedButton(onClick = onToggle) { Text(if (enabled) "✓ Offline gespeichert" else "⬇ Offline speichern") }
        if (done > 0 || enabled) Text("  $done / ${tracks.size} auf dem Gerät", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun TrackRow(t: TrackEntity, showCredit: Boolean, offlineState: Int?, onClick: () -> Unit) {
    val marker = when (offlineState) {
        Download.STATE_COMPLETED -> "✓ "
        Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING -> "↓ "
        else -> ""
    }
    val meta = listOfNotNull(
        if (showCredit) t.artistCredit else null,
        t.albumTitle,
        t.year?.toString(),
        t.durationSec?.let { "%d:%02d".format(it / 60, it % 60) },
    ).joinToString(" · ")
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp)) {
        Text(t.title, style = MaterialTheme.typography.bodyLarge)
        Text(marker + meta, style = MaterialTheme.typography.bodySmall)
    }
}
