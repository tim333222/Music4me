package app.mymusic.hub

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class CoverCacheTest {
    private fun png(w: Int, h: Int): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        img.createGraphics().apply { color = java.awt.Color(200, 40, 90); fillRect(0, 0, w, h); dispose() }
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    @Test fun bigCoversAreScaledDownKeepingTheirShape() {
        val out = assertNotNull(CoverCache.resize(png(3000, 2000), 600))
        val img = ImageIO.read(ByteArrayInputStream(out))
        assertEquals(600, img.width)
        assertEquals(400, img.height)
    }

    @Test fun smallCoversAreNeverEnlarged() {
        val img = ImageIO.read(ByteArrayInputStream(assertNotNull(CoverCache.resize(png(300, 300), 600))))
        assertEquals(300, img.width)
    }
}
