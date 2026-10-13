package app.mymusic.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mymusic.data.db.TrackEntity

/** What can be done with a single track, provided once for the whole app. */
class TrackActions(
    val playNext: (TrackEntity) -> Unit,
    val enqueue: (TrackEntity) -> Unit,
    val radio: (TrackEntity) -> Unit,
    val openAlbum: (String) -> Unit,
    val toggleFavorite: (TrackEntity) -> Unit,
)

val LocalTrackActions = staticCompositionLocalOf<TrackActions?> { null }

@Composable
fun TrackMenuButton(t: TrackEntity) {
    val actions = LocalTrackActions.current ?: return
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(AppIcons.More, "Mehr zu „${t.title}“", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Als Nächstes spielen") }, leadingIcon = { Icon(AppIcons.Next, null) }, onClick = { open = false; actions.playNext(t) })
            DropdownMenuItem(text = { Text("Zur Warteschlange") }, leadingIcon = { Icon(AppIcons.Queue, null) }, onClick = { open = false; actions.enqueue(t) })
            DropdownMenuItem(text = { Text("Radio ab diesem Titel") }, leadingIcon = { Icon(AppIcons.Spark, null) }, onClick = { open = false; actions.radio(t) })
            t.albumId?.let { album ->
                DropdownMenuItem(text = { Text("Zum Album") }, leadingIcon = { Icon(AppIcons.Album, null) }, onClick = { open = false; actions.openAlbum(album) })
            }
            DropdownMenuItem(
                text = { Text(if (t.starred) "Aus Favoriten entfernen" else "Als Favorit markieren") },
                leadingIcon = { Icon(if (t.starred) AppIcons.Favorite else AppIcons.FavoriteBorder, null) },
                onClick = { open = false; actions.toggleFavorite(t) },
            )
        }
    }
}
