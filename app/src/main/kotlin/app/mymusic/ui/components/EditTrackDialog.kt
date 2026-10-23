package app.mymusic.ui.components

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.mymusic.data.db.TrackEntity
import app.mymusic.ui.library.LibraryViewModel
import kotlinx.coroutines.launch

/** "Angaben korrigieren": fix title, artist, album, year by hand — or let MusicBrainz fill them in. */
@Composable
fun EditTrackDialog(t: TrackEntity, vm: LibraryViewModel, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var title by remember { mutableStateOf(t.title) }
    var artist by remember { mutableStateOf(t.artistCredit.orEmpty()) }
    var album by remember { mutableStateOf(t.albumTitle.orEmpty()) }
    var year by remember { mutableStateOf(t.year?.toString().orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var options by remember { mutableStateOf(listOf<LibraryViewModel.Suggestion>()) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Angaben korrigieren") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Titel") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(artist, { artist = it }, label = { Text("Künstler") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(album, { album = it }, label = { Text("Album") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4) }, label = { Text("Jahr") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = {
                    busy = true; note = null
                    scope.launch {
                        options = vm.candidates(t.id, title, artist)
                        busy = false
                        note = if (options.isEmpty()) "Nichts gefunden – prüf die Schreibweise oder trag die Angaben selbst ein."
                            else "Wähle den passenden Treffer – dann „Speichern“:"
                    }
                }, enabled = !busy && title.isNotBlank()) { Text("Bei MusicBrainz suchen (Titel genügt)") }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                options.forEach { o ->
                    Column(Modifier.fillMaxWidth().clickable {
                        title = o.title; artist = o.artist; o.album?.let { album = it }; o.year?.let { year = it.toString() }
                        options = emptyList(); note = "Übernommen ✓ – jetzt „Speichern“, dann gilt es überall."
                    }.padding(vertical = 8.dp)) {
                        Text("${o.title} · ${o.artist}", style = MaterialTheme.typography.bodyMedium)
                        Text(listOfNotNull(o.album, o.year?.toString()).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text("Gilt sofort in der ganzen App und wird mit deinem Hub synchronisiert. Die Musikdatei bleibt unverändert.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.saveMeta(t, title, artist, album, year.toIntOrNull()); onDone("Angaben gespeichert ✓") }, enabled = title.isNotBlank()) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}


/** "Zu Playlist hinzufügen": pick a playlist or start a new one. */
@Composable
fun AddToPlaylistDialog(t: TrackEntity, vm: LibraryViewModel, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("„${t.title}“ hinzufügen zu …") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    OutlinedTextField(newName, { newName = it }, singleLine = true, label = { Text("Neue Playlist") }, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.addToPlaylist(t, null, newName) { onDone(it) } }, enabled = newName.isNotBlank()) { Text("Anlegen") }
                }
                playlists.filter { !it.id.startsWith("local:") }.forEach { p ->
                    Text(p.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth()
                        .clickable { vm.addToPlaylist(t, p.id, null) { onDone(it) } }.padding(vertical = 10.dp))
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
