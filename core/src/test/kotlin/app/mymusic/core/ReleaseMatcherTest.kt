package app.mymusic.core

import app.mymusic.core.meta.ReleaseCandidate
import app.mymusic.core.meta.ReleaseMatcher
import app.mymusic.core.meta.ReleaseMatcher.Level
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseMatcherTest {
    private val bib = ReleaseCandidate("1", "Back in Black", "AC/DC", listOf("AC/DC"), 100, 10, 1980)
    private val nevermind = ReleaseCandidate("2", "Nevermind", "Nirvana", listOf("Nirvana"), 100, 12, 1991)
    private val other = ReleaseCandidate("3", "Highway to Hell", "AC/DC", listOf("AC/DC"), 100, 10, 1979)

    @Test
    fun cleansMessyAlbumTitles() {
        assertEquals("Back In Black", ReleaseMatcher.cleanTitle("Back In Black [Remastered] CD1"))
        assertEquals("Thriller 25", ReleaseMatcher.cleanTitle("Thriller 25 (Deluxe Edition)"))
        assertEquals("Nevermind", ReleaseMatcher.cleanTitle("Nevermind - 2011 Remaster"))
        assertEquals("Hounds of Love", ReleaseMatcher.cleanTitle("Hounds of Love (2018 Remaster) [Explicit]"))
        assertEquals("1989", ReleaseMatcher.cleanTitle("1989"), "a title that IS a year stays")
    }

    @Test
    fun generousWithBadTagsButNeverWrong() {
        val m1 = assertNotNull(ReleaseMatcher.match("Back In Black [Remastered] CD1", "AC-DC", 10, null, listOf(other, bib)))
        assertEquals("1", m1.candidate.id); assertEquals(Level.SURE, m1.level)
        val typo = assertNotNull(ReleaseMatcher.match("Nevermnd", "nirvana ", 12, null, listOf(nevermind)), "typos in title")
        assertEquals("2", typo.candidate.id)
        assertNotNull(ReleaseMatcher.match("Nevermind", "Nirvana feat. Someone", 13, null, listOf(nevermind)), "feat. and a bonus track")
        assertNull(ReleaseMatcher.match("Back in Black", "Nirvana", 10, null, listOf(bib)), "same title, different artist")
        assertNull(ReleaseMatcher.match("In Utero", "Nirvana", 12, null, listOf(nevermind)), "different album of the same artist")
    }

    @Test
    fun unknownArtistNeedsMoreProof() {
        val ok = assertNotNull(ReleaseMatcher.match("Nevermind", "Unknown Artist", 12, null, listOf(nevermind)))
        assertEquals("2", ok.candidate.id)
        assertNull(ReleaseMatcher.match("Nevermind", "Unknown Artist", 4, null, listOf(nevermind)), "track count must fit when the artist is unknown")
        assertTrue(ReleaseMatcher.isPlaceholderArtist("Various Artists") && ReleaseMatcher.isPlaceholderArtist(null))
    }

    @Test
    fun searchQueriesGoFromPreciseToGenerous() {
        val q = ReleaseMatcher.queries("Back In Black [Remastered] CD1", "AC/DC feat. X")
        assertTrue(q.first().contains("AND artist:"), "most precise first: $q")
        assertTrue(q.any { it == "release:\"Back In Black\"" }, "title only: $q")
        assertTrue(q.last().contains("~1"), "fuzzy last: $q")
        assertTrue(q.filter { it.contains("~") }.none { f -> listOf("[", "]", "/", "\"").any { f.contains(it) } }, "no syntax characters in fuzzy queries: $q")
        assertTrue(q.any { it.contains("artist:\"AC/DC\"") }, "band names stay whole, only guests are removed: $q")
        assertEquals("Simon & Garfunkel", ReleaseMatcher.withoutGuests("Simon & Garfunkel"))
        assertEquals(2, ReleaseMatcher.queries("Nevermind", "Unknown Artist").size, "no artist part for placeholder artists")
    }
}
