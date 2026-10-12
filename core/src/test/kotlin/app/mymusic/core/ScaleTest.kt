package app.mymusic.core

import app.mymusic.core.artist.ArtistResolver
import app.mymusic.core.artist.RawTrack
import app.mymusic.core.artist.ServerArtistRef
import app.mymusic.core.recommend.Catalog
import app.mymusic.core.recommend.ListeningEvent
import app.mymusic.core.recommend.PlaylistEngine
import app.mymusic.core.recommend.PlaylistSpec
import app.mymusic.core.recommend.TasteProfile
import app.mymusic.core.search.SearchIndex
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 50,000 tracks, 4,000 artists, messy credits. Generous budgets: catches accidental O(n²), not micro-perf. */
class ScaleTest {
    @Test
    fun fiftyThousandTracks() {
        val rnd = Random(7)
        val artists = (1..4000).map { "Artist ${it.toString(36).uppercase()} ${listOf("Band", "Project", "", "Collective")[it % 4]}".trim() }
        val genres = listOf("Electronic", "House", "Pop", "Rock", "Hip-Hop", "Jazz", "Ambient", "Metal", "Soul", "Techno")
        val raw = (1..50_000).map { i ->
            val a = artists[rnd.nextInt(artists.size)]
            val credit = when (rnd.nextInt(10)) {
                0 -> "$a feat. ${artists[rnd.nextInt(artists.size)]}"
                1 -> "$a & ${artists[rnd.nextInt(artists.size)]}"
                2 -> "$a, ${artists[rnd.nextInt(artists.size)]}"
                else -> a
            }
            RawTrack("t$i", "Song $i" + if (i % 17 == 0) " (Live)" else "", credit, albumId = "al${i / 12}", albumArtistCredit = a,
                durationSec = 150 + rnd.nextInt(250), year = if (i % 9 == 0) null else 1970 + rnd.nextInt(55),
                genres = if (i % 6 == 0) emptyList() else listOf(genres[rnd.nextInt(genres.size)]), bpm = if (i % 3 == 0) 70 + rnd.nextInt(110) else null,
                trackNumber = i % 12 + 1)
        }
        val server = artists.mapIndexed { i, n -> ServerArtistRef("s$i", n) }
        fun <T> timed(label: String, budgetMs: Long, f: () -> T): T {
            val t0 = System.nanoTime(); val r = f(); val ms = (System.nanoTime() - t0) / 1_000_000
            println("      [scale] $label: $ms ms (budget $budgetMs ms)")
            assertTrue(ms < budgetMs, "$label took $ms ms")
            return r
        }
        val res = timed("resolve 50k tracks", 30_000) { ArtistResolver().resolve(raw, server) }
        assertEquals(50_000, res.titles.size)
        val catalog = timed("build catalogue", 10_000) { Catalog.from(raw, res) }
        val now = 1_790_000_000_000L
        val events = (1..20_000).map { val t = catalog.tracks[rnd.nextInt(catalog.tracks.size)]; ListeningEvent(t.id, now - rnd.nextLong(400L * 86_400_000), t.durationSec * 1000L, t.durationSec * 1000L, rnd.nextInt(8) == 0) }
        val taste = timed("taste profile (20k events)", 10_000) { TasteProfile(catalog, events, now) }
        val engine = PlaylistEngine(catalog, taste)
        timed("generate 1-hour mix", 10_000) { engine.generate(PlaylistSpec("x", targetDurationSec = 3600, genreWeights = mapOf("electronic" to 1.0))) }
        timed("track radio", 15_000) { engine.generate(PlaylistSpec("r", app.mymusic.core.recommend.MixMode.TRACK_RADIO, seedTrackIds = listOf("t42"), maxTracks = 50)) }
        val idx = timed("build search index", 10_000) { SearchIndex(catalog, res, raw.associate { it.albumId!! to "Album ${it.albumId}" }) }
        timed("search keystroke", 2_000) { idx.search("artist 1a") }
    }
}
