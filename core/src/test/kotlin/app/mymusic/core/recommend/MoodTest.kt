package app.mymusic.core.recommend

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The cases that went wrong in real use: "Musik zum Einschlafen" gave dance-pop because the user's classical
 * music had no genre tags and pop counted as "calm enough".
 */
class MoodTest {
    private val now = 1_790_000_000_000L
    private fun t(id: String, title: String, artist: String, genres: Set<String> = emptySet(), album: String? = null, composer: String? = null) =
        CatalogTrack(id, title, title.lowercase(), album, null, null, setOf(artist), emptySet(), genres = genres, albumTitle = album,
            artistCredit = artist, composer = composer)

    private val library = listOf(
        // what the user loves and plays a lot
        t("pop1", "Dynamite", "taio", setOf("pop")), t("pop2", "Break Your Heart", "taio", setOf("pop")),
        t("pop3", "Only Girl", "rihanna", setOf("pop", "dance")), t("pop4", "Higher", "taio", setOf("pop")),
        t("rock1", "Highway to Hell", "acdc", setOf("rock")),
        // classical without any genre tag — recognised from the music itself
        t("c1", "Nocturne in E-flat major, Op. 9 No. 2", "Arthur Rubinstein", album = "Chopin: Nocturnes"),
        t("c2", "Gymnopédie No. 1", "Erik Satie"),
        t("c3", "Clair de Lune", "Lang Lang", composer = "Claude Debussy"),
        t("c4", "Symphony No. 5 in C minor, Op. 67: I. Allegro con brio", "Wiener Philharmoniker"),
        t("c5", "Air on the G String (Orchestral Suite No. 3, BWV 1068)", "Berliner Philharmoniker"),
        t("c6", "Adagio for Strings", "Leonard Bernstein", album = "Barber: Adagio", composer = "Samuel Barber"),
        // tagged calm music
        t("a1", "Weightless", "marconi", setOf("ambient")), t("a2", "Experience", "einaudi", setOf("piano")),
        t("a3", "Saturn", "sleeping", setOf("ambient")), t("a4", "Night Owl", "lofi", setOf("lofi")),
    )
    private val catalog = Catalog(library)
    private val events = (1..40).map { ListeningEvent(listOf("pop1", "pop2", "pop3", "pop4")[it % 4], now - it * 3_600_000L, 200_000, 200_000, false) }
    private val engine = PlaylistEngine(catalog, TasteProfile(catalog, events, now))
    private val parser = LocalIntentParser(catalog, emptyList())
    private fun mix(text: String) = engine.generate(assertNotNull(parser.parse(text, IntentContext(now)).spec, "no spec for $text"))

    @Test
    fun classicalIsRecognisedWithoutGenreTags() {
        listOf("c1", "c2", "c3", "c4", "c5", "c6").forEach { id ->
            assertTrue("classical" in catalog.effectiveGenres(catalog.byId[id]!!).first, "$id should count as classical")
        }
        listOf("pop1", "rock1", "a4").forEach { id -> assertTrue("classical" !in catalog.effectiveGenres(catalog.byId[id]!!).first, "$id is not classical") }
        assertTrue(!MusicCharacter.isClassical("Adagio", null, "DJ Something", null, setOf("dance")), "a dance track named Adagio stays dance")
        assertTrue(catalog.energy(catalog.byId["c4"]!!)!!.value > catalog.energy(catalog.byId["c1"]!!)!!.value, "Allegro con brio is livelier than a Nocturne")
    }

    @Test
    fun sleepMeansCalmNeverDancePop() {
        val sleep = mix("Musik zum Einschlafen").trackIds.toSet()
        assertTrue(sleep.none { it.startsWith("pop") || it.startsWith("rock") }, "no pop/rock however loved: $sleep")
        assertTrue("c4" !in sleep, "no Allegro con brio for falling asleep: $sleep")
        assertTrue(sleep.containsAll(listOf("c1", "c2", "c3")), "the calm classical pieces are in: $sleep")
        assertTrue(sleep.any { it.startsWith("a") }, "ambient/piano too: $sleep")
        val spec = parser.parse("ich will einschlafen", IntentContext(now)).spec!!
        assertEquals("Zum Einschlafen", spec.title)
        assertEquals(0.32, spec.maxEnergy)
    }

    @Test
    fun relaxAndClassicalRequests() {
        val relax = mix("etwas zum Entspannen").trackIds.toSet()
        assertTrue(relax.none { it.startsWith("pop") || it.startsWith("rock") }, "relax: $relax")
        val klassik = mix("klassische Musik").trackIds.toSet()
        assertTrue(klassik.isNotEmpty() && klassik.all { it.startsWith("c") || it == "a2" }, "classical even without tags: $klassik")
        assertTrue(mix("Party").trackIds.any { it.startsWith("pop") }, "party still finds the hits")
    }

    @Test
    fun tooLittleCalmMusicIsSaidHonestly() {
        val small = Catalog(library.filter { it.id.startsWith("pop") || it.id == "c2" })
        val r = PlaylistEngine(small, TasteProfile(small, events, now)).generate(LocalIntentParser(small, emptyList()).parse("Musik zum Einschlafen", IntentContext(now)).spec!!)
        assertTrue(r.trackIds.none { it.startsWith("pop") }, "never filled up with pop: ${r.trackIds}")
        assertTrue(r.trackIds.contains("c2"))
    }
}
