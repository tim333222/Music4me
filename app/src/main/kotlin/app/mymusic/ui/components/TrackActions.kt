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

@Composable
fun TrackMenuSheet() {
    val menu = LocalTrackMenu.current ?: return
    val actions = LocalTrackActions.current ?: return
    val t = menu.track ?: return
    val close = { menu.track = null }
    app.mymusic.ui.design.ActionSheet(close, listOf(
        listOf(
            app.mymusic.ui.design.SheetAction("Als Nächstes spielen", AppIcons.Next) { actions.playNext(t) },
            app.mymusic.ui.design.SheetAction("Zur Warteschlange", AppIcons.Queue) { actions.enqueue(t) },
        ),
        listOfNotNull(
            app.mymusic.ui.design.SheetAction("Zu Playlist hinzufügen", AppIcons.PlaylistAdd) { actions.addToPlaylist(t) },
            t.albumId?.let { album -> app.mymusic.ui.design.SheetAction("Zum Album", AppIcons.Album) { actions.openAlbum(album) } },
            app.mymusic.ui.design.SheetAction("Mix aus diesem Titel", AppIcons.Spark) { actions.radio(t) },
        ),
        listOf(
            app.mymusic.ui.design.SheetAction("Angaben bearbeiten", AppIcons.Settings) { actions.editInfo(t) },
            app.mymusic.ui.design.SheetAction("Song löschen", AppIcons.Close, destructive = true) { actions.delete(t) },
        ),
    )) {
        app.mymusic.ui.design.SongSheetHeader(albumCover(t.albumId, t.coverArt), t.title, listOfNotNull(t.artistCredit, t.albumTitle).joinToString(" · ").ifBlank { null },
            favorite = t.starred) { close(); actions.toggleFavorite(t) }
    }
}
