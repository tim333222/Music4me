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
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mymusic.data.db.ArtistTrackRow
import app.mymusic.data.db.TrackEntity
import java.text.DateFormat
import java.util.Date

@Composable
fun LibraryScreen(vm: LibraryViewModel, onArtist: (String) -> Unit) {
    val artists by vm.artists.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val summary by vm.lastSync.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()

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
            OutlinedTextField(
                value = query, onValueChange = { vm.query.value = it }, singleLine = true,
                label = { Text("Künstler suchen") }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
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
}

@Composable
fun ArtistScreen(vm: LibraryViewModel, artistId: String, onBack: () -> Unit, onPlay: (List<TrackEntity>, Int, Boolean) -> Unit) {
    BackHandler(onBack = onBack)
    val artist by remember(artistId) { vm.artist(artistId) }.collectAsStateWithLifecycle(initialValue = null)
    val rows by remember(artistId) { vm.tracks(artistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val sections = listOf("PRIMARY" to "Eigene Titel", "FEATURED" to "Als Gast", "REMIXER" to "Remixe")

    Scaffold { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onBack) { Text("← Zurück") }
                }
                Text(artist?.displayName ?: "", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 8.dp))
                val all = rows.map { it.track }.distinctBy { it.id }
                if (all.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onPlay(all, 0, false) }) { Text("▶ Alle abspielen") }
                    OutlinedButton(onClick = { onPlay(all, 0, true) }) { Text("🔀 Zufall") }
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
                    TrackRow(row, showCredit = role != "PRIMARY", onClick = { onPlay(tracks, i, false) })
                }
            }
        }
    }
}

@Composable
private fun TrackRow(row: ArtistTrackRow, showCredit: Boolean, onClick: () -> Unit) {
    val t = row.track
    val meta = listOfNotNull(
        if (showCredit) t.artistCredit else null,
        t.albumTitle,
        t.year?.toString(),
        t.durationSec?.let { "%d:%02d".format(it / 60, it % 60) },
    ).joinToString(" · ")
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp)) {
        Text(t.title, style = MaterialTheme.typography.bodyLarge)
        Text(meta, style = MaterialTheme.typography.bodySmall)
    }
}
