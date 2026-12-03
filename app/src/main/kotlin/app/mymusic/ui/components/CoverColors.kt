package app.mymusic.ui.components

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import app.mymusic.AppContainer
import app.mymusic.MyMusicApp
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** The most characteristic colour of a cover (vivid but not neon), for tinting the player. */
object CoverColors {
    suspend fun accent(context: Context, coverArt: String): Color? = withContext(Dispatchers.IO) {
        val container = (context.applicationContext as MyMusicApp).container
        val url = container.resolve(AppContainer.coverUri(coverArt, 128)) ?: return@withContext null
        val key = "hub2-cover-$coverArt-128"
        val request = ImageRequest.Builder(context).data(url).memoryCacheKey(key).diskCacheKey(key).allowHardware(false).build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@withContext null
        vivid(result.image.toBitmap())
    }

    private fun vivid(b: Bitmap): Color {
        val hsv = FloatArray(3)
        var r = 0.0; var g = 0.0; var bl = 0.0; var w = 0.0
        var ar = 0.0; var ag = 0.0; var ab = 0.0; var n = 0
        val stepX = (b.width / 24).coerceAtLeast(1); val stepY = (b.height / 24).coerceAtLeast(1)
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val p = b.getPixel(x, y)
                val pr = (p shr 16) and 0xFF; val pg = (p shr 8) and 0xFF; val pb = p and 0xFF
                android.graphics.Color.RGBToHSV(pr, pg, pb, hsv)
                val weight = hsv[1] * (1f - abs(hsv[2] - 0.65f)).coerceAtLeast(0f)
                r += pr * weight; g += pg * weight; bl += pb * weight; w += weight
                ar += pr; ag += pg; ab += pb; n++
                x += stepX
            }
            y += stepY
        }
        return if (w > n * 0.05) Color((r / w).toInt(), (g / w).toInt(), (bl / w).toInt())
        else Color((ar / n).toInt(), (ag / n).toInt(), (ab / n).toInt())
    }
}
