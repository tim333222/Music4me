package app.mymusic.core.recommend

import app.mymusic.core.recommend.Fixtures.catalog
import app.mymusic.core.recommend.Fixtures.engine
import app.mymusic.core.recommend.Fixtures.resolution
import app.mymusic.core.search.SearchIndex
import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertTrue

/** Nothing a user can type may crash the DJ, the engine or the search. */
class RobustnessTest {
    private val parser = LocalIntentParser(catalog, resolution.artists.values)
    private val search = SearchIndex(catalog, resolution, Fixtures.raw.associate { it.albumId!! to it.albumTitle!! })

    private val inputs = buildList {
        addAll(listOf("Jazz", "jazz", "JAZZ", "Rock", "Pop", "Techno", "Klassik", "Schlager", "Metal", "", " ", "a", "?", "!!!", "😀🎵", "🎷 jazz 🎷",
            "%", "100%", "100 % jazz", "0 % pop", "999 minuten", "0 minuten", "-5 minuten", "1,5 stunden", "1.5.2 stunden", "von 3000 bis 1000",
            "the 00s", "20er", "2020er", "2010 bis", "bis 2010", "seit", "wie", "wie das", "mehr", "radio", "remix", "feat", "ohne", "ohne alles",
            "Spiel", "spiel spiel spiel", "Nova", "Pulse", "Nova Pulse Nova Pulse", "Earth, Wind", "\"\"\"", "'", "\\", "(", "[feat. x]", "a & b & c",
            "😀".repeat(500), "x".repeat(5000), "jazz ".repeat(400), "Ä Ö Ü ß", "ﾅｲﾄ", "坂本", "مرحبا", "\u0000", "\t\n", "45-minütige", "minütige",
            "Mach mir eine 45-minütige Jazz Playlist ohne Nova Pulse von gestern", "70 % jazz und 30 % rock und 50 % pop", "%%%%", "1 2 3 4 5"))
        val words = listOf("jazz", "spiel", "wie", "das", "hier", "ohne", "gestern", "2010", "bis", "%", "70", "minuten", "nova", "pulse", "ruhig", "remix",
            "workout", "radio", "ähnlich", "künstler", "von", "und", "😀", "feat.", "&", ",", "stunde", "eine", "90er", "vergessene", "überrasch", "dieses", "album")
        val rnd = Random(42)
        repeat(400) { add((1..rnd.nextInt(1, 9)).joinToString(" ") { words[rnd.nextInt(words.size)] }) }
    }

    @Test
    fun djNeverCrashes() {
        val ctxs = listOf(IntentContext(Fixtures.NOW), IntentContext(Fixtures.NOW, Fixtures.track("Kite Line").id))
        for (text in inputs) for (ctx in ctxs) {
            val r = try { parser.parse(text, ctx) } catch (e: Throwable) { throw AssertionError("parse crashed on \"${text.take(60)}\": $e", e) }
            r.spec?.let { spec ->
                val p = try { engine.generate(spec) } catch (e: Throwable) { throw AssertionError("generate crashed on \"${text.take(60)}\": $e", e) }
                assertTrue(p.trackIds.all { it in catalog.byId })
            }
        }
    }

    @Test
    fun searchNeverCrashes() {
        for (text in inputs) {
            try { search.search(text) } catch (e: Throwable) { throw AssertionError("search crashed on \"${text.take(60)}\": $e", e) }
        }
    }

    @Test
    fun singleGenreWordsBuildAMix() {
        val p = engine.generate(parser.parse("House", IntentContext(Fixtures.NOW)).spec!!)
        assertTrue(p.trackIds.isNotEmpty())
        val jazz = parser.parse("Jazz", IntentContext(Fixtures.NOW))
        assertTrue(jazz.spec != null, "a genre word is understood even if the library has none of it")
        assertTrue(engine.generate(jazz.spec!!).warnings.isNotEmpty(), "…and the result says so instead of crashing")
    }
}
