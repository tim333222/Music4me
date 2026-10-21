package app.mymusic.ui.components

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
                        val s = vm.identify(t.id, title, artist)
                        busy = false
                        if (s == null) note = "Nichts Sicheres gefunden – trag die Angaben einfach selbst ein."
                        else { title = s.title; artist = s.artist; s.album?.let { album = it }; s.year?.let { year = it.toString() }; note = "Bei MusicBrainz gefunden ✓ – prüfen und speichern." }
                    }
                }, enabled = !busy) { Text("Automatisch erkennen (MusicBrainz)") }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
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
