package app.mymusic.core

import app.mymusic.core.recommend.IntentContext
import app.mymusic.core.recommend.LocalIntentParser
import app.mymusic.core.recommend.Fixtures
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Guards against code that works on the JVM (where tests run) but breaks on Android.
 * Android's java.util.regex is ICU-based and rejects some JVM-only syntax such as the (?U) flag.
 */
class PortabilityTest {
    private fun sources(): List<File> {
        val root = listOf(File("src/main/kotlin"), File("core/src/main/kotlin")).firstOrNull { it.isDirectory }
            ?: return emptyList()
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    @Test
    fun noJvmOnlyRegexFlags() {
        val files = sources()
        assertTrue(files.isNotEmpty(), "core sources found")
        val forbidden = listOf("(?U)", "UNICODE_CHARACTER_CLASS", "(?<name>")
        val hits = files.flatMap { f -> f.readLines().mapIndexedNotNull { i, line ->
            forbidden.firstOrNull { line.contains(it) && !line.trimStart().startsWith("*") && !line.trimStart().startsWith("//") }?.let { "${f.name}:${i + 1}: $it" }
        } }
        assertTrue(hits.isEmpty(), "Android-incompatible regex syntax: $hits")
    }

    @Test
    fun unicodeWordsStillMatchWithoutTheFlag() {
        val p = LocalIntentParser(Fixtures.catalog, Fixtures.resolution.artists.values)
        assertEquals(app.mymusic.core.recommend.MixMode.SURPRISE, p.parse("Überrasch mich", IntentContext(Fixtures.NOW)).spec!!.mode)
        assertEquals(app.mymusic.core.recommend.EnergyPreference.HIGH, p.parse("etwas fröhliches", IntentContext(Fixtures.NOW)).spec!!.energyPreference)
        assertEquals(2700, p.parse("45-minütige playlist", IntentContext(Fixtures.NOW)).spec!!.targetDurationSec)
        assertEquals(null, p.parse("spiel nova pulse wieder", IntentContext(Fixtures.NOW)).spec!!.seedArtistIds.firstOrNull(), "'wieder' must not count as 'wie'")
    }
}
