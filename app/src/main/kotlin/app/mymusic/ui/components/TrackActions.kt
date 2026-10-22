package app.mymusic.ui.components

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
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
    val editInfo: (TrackEntity) -> Unit = {},
    val delete: (TrackEntity) -> Unit = {},
    val addToPlaylist: (TrackEntity) -> Unit = {},
)

val LocalTrackActions = staticCompositionLocalOf<TrackActions?> { null }

/** Which track's menu is open; one sheet for the whole app (opened by ⋮ or by a long press on a row). */
class TrackMenuState { var track by androidx.compose.runtime.mutableStateOf<TrackEntity?>(null) }

val LocalTrackMenu = staticCompositionLocalOf<TrackMenuState?> { null }

@Composable
fun TrackMenuButton(t: TrackEntity) {
    val menu = LocalTrackMenu.current ?: return
    IconButton(onClick = { menu.track = t }) { Icon(AppIcons.More, "Mehr zu „${t.title}“", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun TrackMenuSheet() {
    val menu = LocalTrackMenu.current ?: return
    val actions = LocalTrackActions.current ?: return
    val t = menu.track ?: return
    val close = { menu.track = null }
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = close) {
        androidx.compose.foundation.layout.Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Cover(albumCover(t.albumId, t.coverArt), Modifier.size(56.dp), size = 128)
            androidx.compose.foundation.layout.Column(Modifier.padding(start = 14.dp)) {
                Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(listOfNotNull(t.artistCredit, t.albumTitle).joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
        androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 6.dp))
        @Composable
        fun item(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, action: () -> Unit) {
            androidx.compose.material3.ListItem(
                headlineContent = { Text(label) },
                leadingContent = { Icon(icon, null) },
                colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                modifier = Modifier.clickable { close(); action() },
            )
        }
        item(if (t.starred) AppIcons.Favorite else AppIcons.FavoriteBorder, if (t.starred) "Aus Lieblingssongs entfernen" else "Zu Lieblingssongs hinzufügen") { actions.toggleFavorite(t) }
        item(AppIcons.Next, "Als Nächstes spielen") { actions.playNext(t) }
        item(AppIcons.Queue, "Zur Warteschlange hinzufügen") { actions.enqueue(t) }
        item(AppIcons.Spark, "Mix aus diesem Titel") { actions.radio(t) }
        item(AppIcons.Add, "Zu Playlist hinzufügen") { actions.addToPlaylist(t) }
        t.albumId?.let { album -> item(AppIcons.Album, "Zum Album") { actions.openAlbum(album) } }
        item(AppIcons.Settings, "Angaben korrigieren") { actions.editInfo(t) }
        item(AppIcons.Close, "Song löschen") { actions.delete(t) }
        androidx.compose.foundation.layout.Spacer(Modifier.navigationBarsPadding().height(12.dp))
    }
}
