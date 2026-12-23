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
import androidx.compose.material3.Icon
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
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

/** "Angaben bearbeiten" like Apple Music's info sheet: fields in a card, automatic fill-in from Deezer and MusicBrainz. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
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
    val changed = title != t.title || artist != t.artistCredit.orEmpty() || album != t.albumTitle.orEmpty() || year != t.year?.toString().orEmpty()
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true), dragHandle = null) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding().padding(bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
                Text("Angaben", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.saveMeta(t, title, artist, album, year.toIntOrNull()); onDone("Angaben gespeichert ✓") }, enabled = title.isNotBlank() && changed) {
                    Text("Fertig", fontWeight = FontWeight.Bold)
                }
            }
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(albumCover(t.albumId, t.coverArt), Modifier.size(96.dp), size = 300, shape = RoundedCornerShape(10.dp), title = t.albumTitle ?: t.title)
                Text(title.ifBlank { t.title }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 10.dp, start = 24.dp, end = 24.dp))
                Text(artist.ifBlank { "Unbekannter Künstler" }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            Card {
                Field("Titel", title) { title = it }
                Line()
                Field("Künstler", artist) { artist = it }
                Line()
                Field("Album", album) { album = it }
                Line()
                Field("Jahr", year, KeyboardOptions(keyboardType = KeyboardType.Number)) { year = it.filter(Char::isDigit).take(4) }
            }
            Card {
                Row(Modifier.fillMaxWidth().clickable(enabled = !busy && title.isNotBlank()) {
                    busy = true; note = null
                    scope.launch {
                        options = vm.candidates(t.id, title, artist)
                        busy = false
                        note = if (options.isEmpty()) "Nichts gefunden – prüf die Schreibweise oder trag die Angaben selbst ein." else null
                    }
                }.padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Automatisch ausfüllen", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                        Text("Sucht bei Deezer und MusicBrainz – der Titel genügt", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (busy) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(AppIcons.Spark, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (options.isNotEmpty()) {
                Text("TREFFER – ANTIPPEN ZUM ÜBERNEHMEN", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 32.dp, top = 14.dp, bottom = 2.dp))
                Card {
                    options.forEachIndexed { i, o ->
                        Row(Modifier.fillMaxWidth().clickable {
                            title = o.title; artist = o.artist; o.album?.let { album = it }; o.year?.let { year = it.toString() }
                            options = emptyList(); note = "Übernommen ✓ – tippe auf „Fertig“."
                        }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(o.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOfNotNull(o.artist, o.album, o.year?.toString()).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(AppIcons.Add, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                        if (i < options.lastIndex) Line()
                    }
                }
            }
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp)) }
            Text("Gilt sofort in der ganzen App und auf allen Geräten. Die Musikdatei bleibt unverändert.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp))
        }
    }
}

@Composable
private fun Card(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) { Column(content = content) }

@Composable
private fun Line() = androidx.compose.material3.HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

/** A label on the left, the value editable on the right — like the fields in iOS. */
@Composable
private fun Field(label: String, value: String, keyboard: KeyboardOptions = KeyboardOptions.Default, onChange: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(84.dp))
        androidx.compose.foundation.text.BasicTextField(value, onChange, singleLine = true, keyboardOptions = keyboard,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary), modifier = Modifier.weight(1f))
    }
}

/** "Zu Playlist hinzufügen": a sheet with "Neue Playlist" on top and your playlists below. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistDialog(t: TrackEntity, vm: LibraryViewModel, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    var newName by remember { mutableStateOf("") }
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding().padding(bottom = 16.dp)) {
            Text("Zu Playlist hinzufügen", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp))
            Text(t.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp))
            Card {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Add, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                    Box(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp)) {
                        if (newName.isEmpty()) Text("Neue Playlist …", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                        androidx.compose.foundation.text.BasicTextField(newName, { newName = it }, singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary), modifier = Modifier.fillMaxWidth())
                    }
                    if (newName.isNotBlank()) TextButton(onClick = { vm.addToPlaylist(t, null, newName) { onDone(it) } }) { Text("Anlegen", fontWeight = FontWeight.Bold) }
                }
            }
            val mine = playlists.filter { !it.id.startsWith("local:") }
            if (mine.isNotEmpty()) Card {
                mine.forEachIndexed { i, p ->
                    Row(Modifier.fillMaxWidth().clickable { vm.addToPlaylist(t, p.id, null) { onDone(it) } }.padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(AppIcons.Playlist, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp))
                    }
                    if (i < mine.lastIndex) Line()
                }
            }
        }
    }
}
