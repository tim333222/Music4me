package app.mymusic.core.lyrics

import app.mymusic.core.catalog.TitleParser
import app.mymusic.core.text.TextNormalizer
import kotlin.math.abs

/** One result from an online lyrics database (e.g. LRCLIB), independent of any HTTP/JSON library. */
data class LyricsCandidate(
    val id: Long,
    val artist: String,
    val title: String,
    val album: String?,
    val durationSec: Double?,
    val synced: String?,
    val plain: String?,
    val instrumental: Boolean,
) {
    val hasText: Boolean get() = !synced.isNullOrBlank() || !plain.isNullOrBlank()
}

/**
 * Picks the right lyrics among online results. Tags are messy ("A feat. B", "Song (2011 Remaster)",
 * slightly different durations), so every candidate is scored on title, artist, duration and whether it
 * is synchronized — and clearly different songs are rejected instead of showing wrong lyrics.
 */
object LyricsMatcher {
    data class Query(val artist: String, val title: String, val album: String?, val durationSec: Int?)
    data class Match(val candidate: LyricsCandidate, val score: Double)

    private val featSplit = Regex("\\s+(?:feat\\.?|ft\\.?|featuring|with|x|&|,|vs\\.?)\\s+|\\s*[(\\[](?:feat|ft)", RegexOption.IGNORE_CASE)

    fun mainArtist(artist: String): String = artist.split(featSplit).first().trim().ifEmpty { artist }
    fun cleanTitle(title: String): String = TitleParser.parse(title).baseTitle

    fun best(q: Query, candidates: List<LyricsCandidate>): Match? =
        candidates.mapNotNull { c -> score(q, c)?.let { Match(c, it) } }.maxByOrNull { it.score }

    /** Null = not this song. Higher = better. */
    fun score(q: Query, c: LyricsCandidate): Double? {
        if (!c.hasText && !c.instrumental) return null
        val qt = TextNormalizer.matchKey(cleanTitle(q.title))
        val ct = TextNormalizer.matchKey(cleanTitle(c.title))
        val title = when {
            qt.isEmpty() || ct.isEmpty() -> 0.0
            qt == ct -> 1.0
            qt.length >= 4 && (ct.contains(qt) || qt.contains(ct)) -> 0.75
            TextNormalizer.editDistance(qt, ct, 3) <= TextNormalizer.typoTolerance(minOf(qt.length, ct.length)).coerceAtLeast(1) -> 0.7
            else -> 0.0
        }
        if (title < 0.5) return null

        val qa = TextNormalizer.matchKey(mainArtist(q.artist))
        val ca = TextNormalizer.matchKey(c.artist)
        val fullQa = TextNormalizer.matchKey(q.artist)
        val artist = when {
            qa.isEmpty() || ca.isEmpty() -> 0.3
            ca == qa || ca == fullQa -> 1.0
            ca.contains(qa) || qa.contains(ca) || fullQa.contains(ca) -> 0.8
            else -> {
                val qWords = TextNormalizer.clean(q.artist).lowercase().split(' ', ',', '&').filter { it.length > 2 }.toSet()
                val cWords = TextNormalizer.clean(c.artist).lowercase().split(' ', ',', '&').filter { it.length > 2 }.toSet()
                if (qWords.isNotEmpty() && (qWords intersect cWords).isNotEmpty()) 0.55 else 0.1
            }
        }
        val duration = when {
            q.durationSec == null || q.durationSec <= 0 || c.durationSec == null || c.durationSec <= 0 -> 0.5
            else -> when (abs(q.durationSec - c.durationSec)) {
                in 0.0..2.0 -> 1.0
                in 2.0..5.0 -> 0.75
                in 5.0..10.0 -> 0.4
                in 10.0..20.0 -> 0.1
                else -> -1.0 // a clearly different version (e.g. extended mix): its timing would be wrong
            }
        }
        // Wrong artist is only acceptable when everything else fits very well (covers, alias spellings).
        if (artist < 0.5 && (title < 1.0 || duration < 0.75)) return null
        if (duration < 0 && !c.synced.isNullOrBlank() && c.plain.isNullOrBlank()) return null

        val album = if (!q.album.isNullOrBlank() && !c.album.isNullOrBlank() &&
            TextNormalizer.matchKey(q.album) == TextNormalizer.matchKey(c.album)) 0.3 else 0.0
        val syncedBonus = if (!c.synced.isNullOrBlank() && duration >= 0.4) 0.6 else 0.0
        return title * 2.0 + artist * 1.5 + duration * 1.5 + album + syncedBonus
    }

    /** Lyrics to show for a chosen candidate: synced if usable, else plain. Null for instrumentals/empty. */
    fun toLyrics(c: LyricsCandidate, q: Query?): Lyrics? {
        val durationOk = q?.durationSec == null || c.durationSec == null || abs(q.durationSec - c.durationSec) <= 10
        val text = (if (durationOk) c.synced?.takeIf { it.isNotBlank() } else null) ?: c.plain?.takeIf { it.isNotBlank() } ?: c.synced ?: return null
        return LrcParser.parse(text, LyricsSourceKind.USER_PROVIDER).takeIf { !it.isEmpty }
    }
}
