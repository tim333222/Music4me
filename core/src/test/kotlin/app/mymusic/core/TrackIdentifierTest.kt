package app.mymusic.core

import app.mymusic.core.meta.RecordingCandidate
import app.mymusic.core.meta.TrackIdentifier
import app.mymusic.core.meta.TrackIdentifier.Split
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackIdentifierTest {
    private val real = RecordingCandidate("r1", "She's So High", "Tal Bachman", 213, "Tal Bachman", 1999, "g1", listOf("pop rock"))

    @Test
    fun findsTitleAndArtistWithoutSeparator() {
        val s = TrackIdentifier.splits("she's so high tal bachmann")
        assertTrue(Split("she's so high", "tal bachmann") in s.take(3), "the right reading is among the first: $s")
        assertEquals(Split("she's so high", "tal bachmann"), TrackIdentifier.splits("she's so high tal bachmann", setOf("talbachmann")).first(), "known artists first")
        val m = assertNotNull(TrackIdentifier.best(Split("she's so high", "tal bachmann"), 212, listOf(real)), "typo 'bachmann' vs 'Bachman' is fine")
        assertEquals("She's So High", m.candidate.title)
    }

    @Test
    fun fileNamesAndSeparators() {
        assertEquals(Split("She's So High", "Tal Bachman"), TrackIdentifier.splits("03 - Tal Bachman - She's So High.mp3").first())
        assertEquals(Split("Hey Jude", "The Beatles"), TrackIdentifier.splits("Hey Jude by The Beatles").first())
        assertTrue(TrackIdentifier.needsIdentification("she's so high tal bachmann", "Unknown Artist", null))
        assertTrue(TrackIdentifier.needsIdentification("01_track_name", "Someone", "Album"))
        assertTrue(!TrackIdentifier.needsIdentification("She's So High", "Tal Bachman", "Tal Bachman"), "good tags are left alone")
    }

    @Test
    fun neverAcceptsTheWrongSong() {
        assertNull(TrackIdentifier.best(Split("she's so high", "tal bachmann"), 212, listOf(real.copy(artistCredit = "Kurt Vile"))), "same title, other artist")
        assertNull(TrackIdentifier.best(Split("she's so high", "tal bachmann"), 420, listOf(real)), "much longer: another version")
        assertNull(TrackIdentifier.best(Split("so high", "tal"), 212, listOf(real.copy(title = "Something Else"))))
        assertTrue(TrackIdentifier.query(Split("she's \"so\" high", "tal")).count { it == '"' } == 4, "quotes inside are removed")
    }
}
