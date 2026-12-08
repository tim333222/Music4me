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
fun Cover(coverArt: String?, modifier: Modifier = Modifier, size: Int = 300, shape: Shape = MaterialTheme.shapes.small, title: String? = null) {
    val context = LocalContext.current
    // Null in previews and screenshot tests: then the generated cover is shown.
    val container = remember { (context.applicationContext as? MyMusicApp)?.container }
    val placeholder = @Composable { GeneratedCover(title) }
    Box(modifier.clip(shape)) {
        if (coverArt == null || container == null) { placeholder(); return@Box }
        val hubUrl = container.hub?.url
        val request = remember(coverArt, size, hubUrl) {
            // Either a server cover ID or a direct URL (e.g. a MusicBrainz cover chosen by the user).
            val isUrl = coverArt.startsWith("https://") || coverArt.startsWith("http://")
            val key = if (isUrl) "url-$coverArt" else "hub2-$coverArt-$size"
            val data = if (isUrl) coverArt else container.resolve(AppContainer.coverUri(coverArt, size))
            if (data == null) null else ImageRequest.Builder(context)
                .data(data)
                .memoryCacheKey(key)
                .diskCacheKey(key)
                .crossfade(true)
                .build()
        }
        placeholder()
        if (request != null) AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

/** Album covers the user chose from MusicBrainz (albumId → URL), provided once for the whole UI. */
val LocalCoverOverrides = androidx.compose.runtime.compositionLocalOf<Map<String, String>> { emptyMap() }

@Composable
fun albumCover(albumId: String?, coverArt: String?): String? {
    val override = albumId?.let { LocalCoverOverrides.current[it] }
    if (override != null) return override
    return if (albumId != null && albumId in LocalMissingCovers.current) null else coverArt
}

/** Albums whose server cover is only Navidrome's placeholder — shown with MusicBrainz or a generated cover instead. */
val LocalMissingCovers = androidx.compose.runtime.compositionLocalOf<Set<String>> { emptySet() }

private val coverPalette = listOf(
    androidx.compose.ui.graphics.Color(0xFF5B3CC4) to androidx.compose.ui.graphics.Color(0xFFE13300),
    androidx.compose.ui.graphics.Color(0xFF1E3264) to androidx.compose.ui.graphics.Color(0xFF509BF5),
    androidx.compose.ui.graphics.Color(0xFF148A08) to androidx.compose.ui.graphics.Color(0xFF1E3264),
    androidx.compose.ui.graphics.Color(0xFFDC148C) to androidx.compose.ui.graphics.Color(0xFF8D67AB),
    androidx.compose.ui.graphics.Color(0xFFBA5D07) to androidx.compose.ui.graphics.Color(0xFFDC148C),
    androidx.compose.ui.graphics.Color(0xFF477D95) to androidx.compose.ui.graphics.Color(0xFF148A08),
    androidx.compose.ui.graphics.Color(0xFFB8336A) to androidx.compose.ui.graphics.Color(0xFFFFB45C),
    androidx.compose.ui.graphics.Color(0xFF27856A) to androidx.compose.ui.graphics.Color(0xFF5B3CC4),
)

/** A colourful cover with the initials of the album — always the same for the same name. */
@Composable
fun GeneratedCover(title: String?) {
    val (from, to) = coverPalette[((title ?: "").hashCode() and 0x7fffffff) % coverPalette.size]
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.fillMaxSize().background(Brush.linearGradient(listOf(from, to))), contentAlignment = Alignment.Center,
    ) {
        val initials = title?.split(Regex("[^\\p{L}\\p{N}]+"))?.filter { it.isNotBlank() }?.take(2)?.joinToString("") { it.take(1).uppercase() }
        if (initials.isNullOrEmpty()) Icon(AppIcons.Note, null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(maxWidth * 0.4f))
        else androidx.compose.material3.Text(initials, color = androidx.compose.ui.graphics.Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold,
            fontSize = with(androidx.compose.ui.platform.LocalDensity.current) { (maxWidth * 0.36f).toSp() })
    }
}
