package app.mymusic.core

import app.mymusic.core.lyrics.LyricsCandidate
import app.mymusic.core.lyrics.LyricsMatcher
import app.mymusic.core.lyrics.LyricsMatcher.Query
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricsMatcherTest {
    private fun c(id: Long, artist: String, title: String, dur: Double?, synced: Boolean = true, plain: Boolean = true, album: String? = null, instrumental: Boolean = false) =
        LyricsCandidate(id, artist, title, album, dur, if (synced) "[00:01.00]la" else null, if (plain) "la" else null, instrumental)

    @Test
    fun messyTagsStillMatch() {
        val q = Query("Avicii feat. Aloe Blacc", "Wake Me Up (Radio Edit)", "True", 247)
        val best = LyricsMatcher.best(q, listOf(c(1, "Avicii", "Wake Me Up", 247.0), c(2, "Someone Else", "Wake Up", 247.0)))
        assertEquals(1L, assertNotNull(best).candidate.id)
        assertEquals("Avicii", LyricsMatcher.mainArtist("Avicii feat. Aloe Blacc"))
        assertEquals("Hotel California", LyricsMatcher.cleanTitle("Hotel California - 2013 Remaster"))
    }

    @Test
    fun prefersSyncedAndCloserDuration() {
        val q = Query("Nova Pulse", "Pulse", null, 210)
        val list = listOf(c(1, "Nova Pulse", "Pulse", 211.0, synced = false), c(2, "Nova Pulse", "Pulse", 214.0, synced = true), c(3, "Nova Pulse", "Pulse", 365.0, synced = true))
        assertEquals(2L, LyricsMatcher.best(q, list)!!.candidate.id, "synced within a few seconds beats plain exact")
        assertNull(LyricsMatcher.score(q, c(9, "Nova Pulse", "Pulse", 365.0, synced = true, plain = false)), "extended mix timing would be wrong")
    }

    @Test
    fun rejectsDifferentSongsAndWrongArtists() {
        val q = Query("Daft Punk", "One More Time", null, 320)
        assertNull(LyricsMatcher.best(q, listOf(c(1, "Daft Punk", "Around the World", 320.0))), "different title")
        assertNull(LyricsMatcher.best(q, listOf(c(2, "Some Cover Band", "One More Time", 200.0))), "different artist and length")
        assertNotNull(LyricsMatcher.best(q, listOf(c(3, "Daft Punk", "One More Time", null))), "missing duration is fine")
    }

    @Test
    fun accentsCaseAndUmlautsDontMatter() {
        val q = Query("Die Ärzte", "Schrei nach Liebe", null, 252)
        assertNotNull(LyricsMatcher.best(q, listOf(c(1, "Die Arzte", "SCHREI NACH LIEBE", 253.0))))
    }

    @Test
    fun instrumentalAndLyricsSelection() {
        val q = Query("A", "Intro", null, 60)
        val inst = c(1, "A", "Intro", 60.0, synced = false, plain = false, instrumental = true)
        assertEquals(1L, LyricsMatcher.best(q, listOf(inst))!!.candidate.id)
        assertNull(LyricsMatcher.toLyrics(inst, q))
        val l = LyricsMatcher.toLyrics(c(2, "A", "Intro", 60.0), q)!!
        assertTrue(l.synced)
        val far = LyricsMatcher.toLyrics(c(3, "A", "Intro", 200.0), q)!!
        assertTrue(!far.synced, "for a very different length, plain text is safer than wrong timing")
    }
}
