package app.mymusic.playback

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import java.io.ByteArrayOutputStream

/**
 * A colourful cover with initials — the same look as in the app — for places outside it (notification, lock screen,
 * watch, car) when a song has no artwork at all. Always the same picture for the same name.
 */
object GeneratedArt {
    private val palette = listOf(
        0xFF5B3CC4 to 0xFFE13300, 0xFF1E3264 to 0xFF509BF5, 0xFF148A08 to 0xFF1E3264, 0xFFDC148C to 0xFF8D67AB,
        0xFFBA5D07 to 0xFFDC148C, 0xFF477D95 to 0xFF148A08, 0xFFB8336A to 0xFFFFB45C, 0xFF27856A to 0xFF5B3CC4,
    )

    fun png(title: String?, size: Int = 512): ByteArray {
        val (from, to) = palette[((title ?: "").hashCode() and 0x7fffffff) % palette.size]
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), from.toInt(), to.toInt(), Shader.TileMode.CLAMP)
        })
        val initials = title?.split(Regex("[^\\p{L}\\p{N}]+"))?.filter { it.isNotBlank() }?.take(2)?.joinToString("") { it.take(1).uppercase() }
            ?.ifEmpty { null } ?: "♪"
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE; textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); textSize = size * 0.36f
        }
        c.drawText(initials, size / 2f, size / 2f - (text.descent() + text.ascent()) / 2f, text)
        return ByteArrayOutputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out); bmp.recycle(); out.toByteArray() }
    }
}
