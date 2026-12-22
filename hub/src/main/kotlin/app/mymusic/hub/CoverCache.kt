package app.mymusic.hub

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/**
 * Covers in the size a device asks for (e.g. 600 px for the player instead of a 3000 px original), as JPEG,
 * cached on disk. A cached size is renewed when the song or its folder cover changes. Without a size
 * the original is served, exactly as before.
 */
class CoverCache(private val dir: File, private val library: Library) {
    init { dir.mkdirs() }

    fun get(id: String, size: Int?): Pair<ByteArray, String>? {
        if (size == null) return library.cover(id)
        val px = size.coerceIn(64, 1600)
        val safe = id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80)
        val cached = File(dir, "$safe-$px.jpg")
        val sourceTime = library.coverTime(id) ?: return null
        if (cached.isFile && cached.length() > 0 && cached.lastModified() >= sourceTime) return cached.readBytes() to "image/jpeg"
        val original = library.cover(id) ?: return null
        val out = runCatching { resize(original.first, px) }.getOrNull() ?: return original
        runCatching {
            val tmp = File(dir, "$safe-$px.tmp"); tmp.writeBytes(out); tmp.renameTo(cached)
            prune()
        }
        return out to "image/jpeg"
    }

    private var writes = 0
    private fun prune() {
        if (++writes % 200 != 0) return
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size > 20_000) files.sortedBy { it.lastModified() }.take(files.size - 16_000).forEach { it.delete() }
    }

    companion object {
        /** Scales so the longer side is at most [px] (never enlarges) and encodes a good-quality JPEG. */
        fun resize(bytes: ByteArray, px: Int): ByteArray? {
            val src = ImageIO.read(ByteArrayInputStream(bytes)) ?: return null
            var img: BufferedImage = toRgb(src)
            val target = px.toDouble() / maxOf(img.width, img.height)
            if (target < 1.0) {
                // Halve step by step first: much smoother than one big jump.
                while (maxOf(img.width, img.height) / 2 >= px) img = scale(img, img.width / 2, img.height / 2)
                val f = px.toDouble() / maxOf(img.width, img.height)
                if (f < 1.0) img = scale(img, (img.width * f).toInt().coerceAtLeast(1), (img.height * f).toInt().coerceAtLeast(1))
            }
            val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
            val out = ByteArrayOutputStream()
            ImageIO.createImageOutputStream(out).use { ios ->
                writer.output = ios
                val p = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = 0.88f }
                writer.write(null, IIOImage(img, null, null), p)
                writer.dispose()
            }
            return out.toByteArray()
        }

        private fun toRgb(src: BufferedImage): BufferedImage {
            if (src.type == BufferedImage.TYPE_INT_RGB) return src
            val rgb = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB)
            rgb.createGraphics().apply { color = java.awt.Color.BLACK; fillRect(0, 0, src.width, src.height); drawImage(src, 0, 0, null); dispose() }
            return rgb
        }

        private fun scale(src: BufferedImage, w: Int, h: Int): BufferedImage {
            val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            out.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                drawImage(src, 0, 0, w, h, null); dispose()
            }
            return out
        }
    }
}
