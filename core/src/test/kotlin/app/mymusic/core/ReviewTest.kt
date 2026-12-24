package app.mymusic.core

import app.mymusic.core.tidy.Listen
import app.mymusic.core.tidy.Review
import app.mymusic.core.tidy.ReviewSong
import org.junit.jupiter.api.Test
import java.time.ZoneOffset
import kotlin.test.assertEquals

class ReviewTest {
    @Test fun countsTopsAndDiscoveries() {
        val songs = mapOf("a" to ReviewSong("a", "Yellow", "Coldplay", "Parachutes", "p", null, listOf("rock")),
            "b" to ReviewSong("b", "Clocks", "Coldplay", "Rush", "r", null, listOf("rock")),
            "c" to ReviewSong("c", "Teardrop", "Massive Attack", "Mezzanine", "m", null, listOf("trip hop")))
        val day = 86_400_000L
        val l = listOf(Listen("a", 10 * day, 200_000, false), Listen("a", 11 * day, 200_000, false), Listen("b", 11 * day, 200_000, false),
            Listen("c", 1 * day, 200_000, false), Listen("c", 12 * day, 200_000, false), Listen("c", 12 * day + 1, 10_000, false))
        val r = Review.of(l, songs, 5 * day, 20 * day, ZoneOffset.UTC)
        assertEquals(4, r.plays)
        assertEquals("Coldplay", r.topArtists.first().first)
        assertEquals(listOf("a"), r.discoveries.map { it.id }) // c was known before, b only once
        assertEquals(13, r.minutes)
    }
}
