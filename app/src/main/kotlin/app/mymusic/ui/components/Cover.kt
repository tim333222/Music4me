package app.mymusic.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.mymusic.AppContainer
import app.mymusic.MyMusicApp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade

/**
 * Cover art for a Subsonic coverArt ID. The signed URL is created in-process; the cache keys are
 * stable ("cover-ID-SIZE"), so covers come from the disk cache next time — also offline.
 */
@Composable
fun Cover(coverArt: String?, modifier: Modifier = Modifier, size: Int = 300, shape: Shape = MaterialTheme.shapes.small) {
    val context = LocalContext.current
    val container = remember { (context.applicationContext as MyMusicApp).container }
    val placeholder = @Composable {
        Box(
            Modifier.fillMaxSize().background(
                Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.secondaryContainer))
            ),
            contentAlignment = Alignment.Center,
        ) { Icon(AppIcons.Note, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(28.dp)) }
    }
    Box(modifier.clip(shape)) {
        if (coverArt == null) { placeholder(); return@Box }
        val request = remember(coverArt, size) {
            // Either a server cover ID or a direct URL (e.g. a MusicBrainz cover chosen by the user).
            val isUrl = coverArt.startsWith("https://") || coverArt.startsWith("http://")
            val key = if (isUrl) "url-$coverArt" else "cover-$coverArt-$size"
            ImageRequest.Builder(context)
                .data(if (isUrl) coverArt else container.resolve(AppContainer.coverUri(coverArt, size)))
                .memoryCacheKey(key)
                .diskCacheKey(key)
                .crossfade(true)
                .build()
        }
        placeholder()
        AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

/** Album covers the user chose from MusicBrainz (albumId → URL), provided once for the whole UI. */
val LocalCoverOverrides = androidx.compose.runtime.compositionLocalOf<Map<String, String>> { emptyMap() }

@Composable
fun albumCover(albumId: String?, coverArt: String?): String? = albumId?.let { LocalCoverOverrides.current[it] } ?: coverArt
