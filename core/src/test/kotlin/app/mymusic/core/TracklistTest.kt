package app.mymusic.core

import app.mymusic.core.meta.AlbumFixer
import app.mymusic.core.meta.LocalTrack
import app.mymusic.core.meta.ReleaseDetails
import app.mymusic.core.meta.ReleaseTrack
import app.mymusic.core.meta.TracklistMatcher
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TracklistTest {
    private val backInBlack = ReleaseDetails("rel-bib", "Back in Black", "AC/DC", 1980, "rg-1", listOf(
        ReleaseTrack("r1", "Hells Bells", "AC/DC", 312, 1, 1),
        ReleaseTrack("r2", "Shoot to Thrill", "AC/DC", 317, 2, 1),
        ReleaseTrack("r3", "What Do You Do for Money Honey", "AC/DC", 215, 3, 1),
        ReleaseTrack("r4", "Givin the Dog a Bone", "AC/DC", 211, 4, 1),
        ReleaseTrack("r5", "Let Me Put My Love Into You", "AC/DC", 255, 5, 1),
        ReleaseTrack("r6", "Back in Black", "AC/DC", 255, 6, 1),
    ), listOf("hard rock"))

    @Test fun messyButCompleteAlbumIsSureAndGetsCleanTitles() {
        val mine = listOf(
            LocalTrack("a", "01 - hells bells", "ACDC", 313, 1, null),
            LocalTrack("b", "Shoot To Thrill (Remastered)", "AC/DC", 317, 2, null),
            LocalTrack("c", "what do you do for money honey", null, 214, 3, null),
            LocalTrack("d", "Track 04", "Unknown Artist", 211, 4, null),
            LocalTrack("e", "Let Me Put My Love Into You", "AC/DC", 256, 5, null),
            LocalTrack("f", "Back In Black", "AC/DC", 255, 6, null),
        )
        val r = TracklistMatcher.match(mine, backInBlack)
        assertEquals(6, r.pairs.size)
        assertTrue(r.sure, "confidence ${r.confidence}")
        val fix = AlbumFixer.propose(r, "Back In Black [Remastered] CD1", "ACDC", null, keepArtists = false)
        assertEquals("Givin the Dog a Bone", fix.tracks.first { it.trackId == "d" }.title) // "Track 04" found by place and length
        assertEquals("AC/DC", fix.tracks.first { it.trackId == "d" }.artist)
        assertNull(fix.tracks.first { it.trackId == "a" }.artist) // "ACDC" is the same artist
        assertEquals(1980, fix.year)
        assertTrue(fix.albumChanged)
    }

    @Test fun anotherAlbumWithTheSameNameIsNotSure() {
        val mine = listOf(
            LocalTrack("a", "Intro", "Someone", 61, 1, null),
            LocalTrack("b", "Black", "Someone", 200, 2, null),
            LocalTrack("c", "Outro", "Someone", 90, 3, null),
        )
        val r = TracklistMatcher.match(mine, backInBlack)
        assertFalse(r.sure)
        assertTrue(r.confidence < 0.6, "confidence ${r.confidence}")
    }

    @Test fun classicalMovementsMatchAndKeepThePerformers() {
        val rel = ReleaseDetails("rel-g", "Goldberg Variations", "Johann Sebastian Bach; Glenn Gould", 1981, null, listOf(
            ReleaseTrack("g1", "Goldberg Variations, BWV 988: Aria", "Johann Sebastian Bach", 186, 1, 1),
            ReleaseTrack("g2", "Goldberg Variations, BWV 988: Variatio 1 a 1 Clav.", "Johann Sebastian Bach", 64, 2, 1),
        ))
        val mine = listOf(LocalTrack("x", "Aria", "Glenn Gould", 187, 1, 1), LocalTrack("y", "Variatio 1 a 1 Clav.", "Glenn Gould", 64, 2, 1))
        val r = TracklistMatcher.match(mine, rel)
        assertEquals(2, r.pairs.size)
        val fix = AlbumFixer.propose(r, "Goldberg-Variationen", "Glenn Gould", 1981, keepArtists = true)
        assertTrue(fix.tracks.all { it.artist == null })
    }

    @Test fun missingSongsAreListed() {
        val mine = backInBlack.tracks.take(4).mapIndexed { i, t -> LocalTrack("l$i", t.title, "AC/DC", t.lengthSec, i + 1, 1) }
        val r = TracklistMatcher.match(mine, backInBlack)
        assertEquals(2, r.missing.size)
        assertTrue(r.coverage > 0.99)
    }
}
