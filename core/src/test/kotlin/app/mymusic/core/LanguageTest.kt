package app.mymusic.core

import app.mymusic.core.recommend.Catalog
import app.mymusic.core.recommend.CatalogTrack
import app.mymusic.core.recommend.LanguageGuess
import app.mymusic.core.recommend.PlaylistEngine
import app.mymusic.core.recommend.PlaylistSpec
import app.mymusic.core.recommend.TasteProfile
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LanguageTest {
    private fun t(id: String, title: String, artist: String, genres: Set<String> = setOf("hiphop")) =
        CatalogTrack(id, title, title.lowercase(), null, null, null, setOf(artist), emptySet(), genres = genres)

    // A German rapper with some English-sounding titles, 2Pac, and a German band that sings in English.
    private val tracks = listOf(
        t("g1", "Fühlst du das auch", "apache"), t("g2", "Komet über der Stadt", "apache"), t("g3", "Roller", "apache"),
        t("g4", "Bad Boy", "apache"), t("g5", "Wieso tust du dir das an", "apache"),
        t("u1", "Changes", "2pac"), t("u2", "California Love", "2pac"), t("u3", "Dear Mama", "2pac"), t("u4", "Keep Ya Head Up", "2pac"),
        t("s1", "Wind of Change", "scorpions", setOf("rock")), t("s2", "Still Loving You", "scorpions", setOf("rock")),
        t("s3", "Rock You Like a Hurricane", "scorpions", setOf("rock")),
        t("m1", "Roller Disco", "mystery", setOf("hiphop")),
    )
    private val catalog = Catalog(tracks, artistCountry = mapOf("mystery" to "DE", "scorpions" to "DE", "2pac" to "US"))

    @Test
    fun deutschrapWithoutTwoPac() {
        val ids = { lang: String -> tracks.filter { catalog.languageOf(it) == lang }.map { it.id }.toSet() }
        assertTrue(setOf("g1", "g2", "g3", "g4", "g5").all { it in ids("de") }, "all of the German rapper's songs, even 'Roller' and 'Bad Boy': ${ids("de")}")
        assertTrue(setOf("u1", "u2", "u3", "u4").none { it in ids("de") }, "2Pac is never Deutschrap")
        assertTrue("s1" in ids("en"), "Scorpions are German, but sing in English: titles win over the country")
        assertEquals("de", catalog.languageOf(tracks.last()), "unknown title, artist from Germany → German")

        val engine = PlaylistEngine(catalog, TasteProfile(catalog, emptyList(), 1_790_000_000_000))
        val mix = engine.generate(PlaylistSpec("Deutschrap", language = "de", maxTracks = 20)).trackIds.toSet()
        assertTrue("g3" in mix && "u1" !in mix && "s1" !in mix, "Deutschrap mix: $mix")
    }

    @Test
    fun moreLanguagesAndScripts() {
        assertEquals("ko", LanguageGuess.fromText("사랑해")?.first)
        assertEquals("ja", LanguageGuess.fromText("さくら")?.first)
        assertEquals("fr", LanguageGuess.fromText("Je ne regrette rien")?.first)
        assertEquals("es", LanguageGuess.fromText("Bailando contigo en la noche")?.first)
        assertEquals("it", LanguageGuess.fromText("Il cuore è uno zingaro")?.first)
        assertNull(LanguageGuess.fromText("Pulse 7"))
        assertEquals("de", LanguageGuess.fromGenres(setOf("deutschrap")))
        assertEquals("fr", LanguageGuess.fromGenres(setOf("chanson")))
        assertEquals("de", LanguageGuess.ofCountry("AT"))
        assertNull(LanguageGuess.ofCountry("CH"), "Switzerland: several languages, no guess from the country alone")
    }

    @Test
    fun swissTraditionalMusic() {
        val songs = listOf(
            t("v1", "Ländler im Emmental", "oesch", setOf("volksmusik")), t("v2", "Jodlerklub", "oesch", setOf("jodel")),
            t("a1", "Zillertaler Hochzeitsmarsch", "zillertaler", setOf("volksmusik")),
            t("p1", "079", "lo", setOf("pop")), t("r1", "Hotel California", "eagles", setOf("rock")),
        )
        val c = Catalog(songs, artistCountry = mapOf("oesch" to "CH", "zillertaler" to "AT", "lo" to "CH", "eagles" to "US"))
        val engine = PlaylistEngine(c, TasteProfile(c, emptyList(), 1_790_000_000_000))
        val mix = engine.generate(PlaylistSpec("Schweizer Volksmusik", genreWeights = mapOf("volksmusik" to 1.0), countries = setOf("CH"))).trackIds.toSet()
        assertEquals(setOf("v1", "v2"), mix, "Swiss and traditional — not Austrian folk, not Swiss pop")
        val unknown = Catalog(songs)
        val loose = PlaylistEngine(unknown, TasteProfile(unknown, emptyList(), 1_790_000_000_000))
            .generate(PlaylistSpec("x", genreWeights = mapOf("volksmusik" to 1.0), countries = setOf("CH")))
        assertTrue(loose.trackIds.isNotEmpty() && loose.warnings.any { it.contains("Herkunft") }, "origin unknown: still music, with an honest note")
    }
}
