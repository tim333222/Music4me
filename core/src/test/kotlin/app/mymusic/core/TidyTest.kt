package app.mymusic.core

import app.mymusic.core.tidy.SongFile
import app.mymusic.core.tidy.Tidy
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TidyTest {
    private fun s(id: String, title: String, artist: String, dur: Int, suffix: String = "mp3", br: Int? = 320, album: String? = "Back in Black") =
        SongFile(id, "x/$id.$suffix", title, artist, album, "AC/DC", 1, 1, 1, 1980, dur, suffix, br)

    @Test fun theBestCopyStaysAndLiveTakesAreNoDuplicates() {
        val groups = Tidy.duplicates(listOf(
            s("a", "Hells Bells", "AC/DC", 312, "mp3", 128),
            s("b", "Hells Bells (Remastered)", "AC/DC", 313, "flac", null),
            s("c", "Hells Bells", "AC/DC", 401, "mp3", 320), // live: much longer
            s("d", "Shoot to Thrill", "AC/DC", 317),
        ))
        assertEquals(1, groups.size)
        assertEquals("b", groups[0].first().id)
        assertEquals(listOf("a"), groups[0].drop(1).map { it.id })
    }

    @Test fun tidyPaths() {
        assertEquals("AC_DC/1980 – Back in Black/01 Hells Bells.mp3".replace("AC_DC", "AC DC"), Tidy.targetPath(s("a", "Hells Bells", "AC/DC", 312)))
        assertNull(Tidy.targetPath(s("a", "Hells Bells", "AC/DC", 312, album = null)))
        val va = SongFile("v", "x/v.flac", "Yellow", "Coldplay", "Hits 2000", "Various Artists", 3, 2, 2, 2001, 260, "flac", null)
        assertEquals("Various Artists/2001 – Hits 2000/2-03 Coldplay – Yellow.flac", Tidy.targetPath(va))
    }

    @Test fun weakFilesAndHealth() {
        assertTrue(Tidy.isWeak(s("a", "x", "y", 200, "mp3", 128)))
        assertTrue(!Tidy.isWeak(s("a", "x", "y", 200, "flac", null)))
        assertEquals(100, Tidy.health(10, 10, 10, 100, 0, 0).score)
        assertTrue(Tidy.health(10, 5, 8, 100, 20, 5).score in 60..80)
    }
}
