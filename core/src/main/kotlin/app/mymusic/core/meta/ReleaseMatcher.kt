package app.mymusic.core.meta

import app.mymusic.core.text.TextNormalizer
import kotlin.math.abs
import kotlin.math.max

/** One album ("release") as an online database (MusicBrainz) describes it. */
data class ReleaseCandidate(
    val id: String,
    val title: String,
    val artistCredit: String,
    val artistNames: List<String> = emptyList(),
    /** The database's own relevance score, 0..100. */
    val score: Int = 100,
    val trackCount: Int? = null,
    val year: Int? = null,
    /** The "release group" (all editions of an album) — the Cover Art Archive often has a cover there. */
    val groupId: String? = null,
)

/**
 * Generous but careful album matching: badly tagged music ("nevermnd", "Back In Black [Remastered] CD1",
 * "Unknown Artist") is still recognised, wrong albums are not. Every match says how sure it is.
 */
object ReleaseMatcher {
    enum class Level { SURE, LIKELY }
    data class Match(val candidate: ReleaseCandidate, val confidence: Double, val level: Level)

    private val placeholderArtists = setOf("unknownartist", "unbekannterkunstler", "unbekannt", "unknown", "variousartists", "various", "va",
        "diverse", "diverseinterpreten", "artist", "interpret", "")

    private val editionNotes = Regex(
        "(?i)\\s*[(\\[{][^)\\]}]*(remaster|deluxe|edition|expanded|anniversary|bonus|special|explicit|clean|version|reissue|" +
            "mono|stereo|cd\\s*\\d|disc\\s*\\d|disk\\s*\\d|\\d{4})[^)\\]}]*[)\\]}]"
    )
    private val trailingNotes = Regex("(?i)\\s*[-–:]\\s*(single|ep|remaster(ed)?(\\s+\\d{4})?|\\d{4}\\s+remaster(ed)?|deluxe( edition)?|cd\\s*\\d|disc\\s*\\d)\\s*$")
    private val discSuffix = Regex("(?i)\\s+(cd|disc|disk)\\s*\\d+\\s*$")

    /** "Back In Black [Remastered] CD1" → "Back In Black". */
    fun cleanTitle(title: String): String {
        var t = TextNormalizer.clean(title)
        repeat(3) {
            t = editionNotes.replace(t, "").let { trailingNotes.replace(it, "") }.let { discSuffix.replace(it, "") }.trim()
        }
        return t.ifBlank { TextNormalizer.clean(title) }
    }

    fun isPlaceholderArtist(artist: String?): Boolean = artist == null || TextNormalizer.matchKey(artist) in placeholderArtists

    /** Only the guests removed ("AC/DC feat. X" → "AC/DC"); band names with & or / stay whole. For search queries. */
    fun withoutGuests(artist: String): String =
        artist.split(Regex("(?i)\\s+(feat\\.?|ft\\.?|featuring)\\s+|\\s*[(\\[](feat|ft)")).first().trim().ifEmpty { artist }

    /** The first, main artist of a credit ("A feat. B & C" → "A"). Only used for comparing, never for searching. */
    fun mainArtist(artist: String): String =
        artist.split(Regex("(?i)\\s+(feat\\.?|ft\\.?|featuring|with|vs\\.?|x)\\s+|\\s*[,;/&]\\s*|\\s+(und|and)\\s+")).first().trim().ifEmpty { artist }

    private fun words(s: String) = TextNormalizer.clean(s).lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
        .map { TextNormalizer.matchKey(it) }.filter { it.isNotEmpty() && it !in setOf("the", "a", "an", "der", "die", "das", "le", "la") }

    /** 0..1 — word overlap, tolerant to small typos in each word. */
    fun similarity(a: String, b: String): Double {
        val ka = TextNormalizer.matchKey(a); val kb = TextNormalizer.matchKey(b)
        if (ka.isEmpty() || kb.isEmpty()) return 0.0
        if (ka == kb) return 1.0
        val wa = words(a); val wb = words(b)
        if (wa.isEmpty() || wb.isEmpty()) return 0.0
        fun close(x: String, y: String) = x == y || (minOf(x.length, y.length) >= 4 &&
            TextNormalizer.editDistance(x, y, 2) <= TextNormalizer.typoTolerance(minOf(x.length, y.length)).coerceAtLeast(1))
        val matched = wa.count { x -> wb.any { y -> close(x, y) } }
        val wordScore = matched.toDouble() / max(wa.size, wb.size)
        val whole = if (minOf(ka.length, kb.length) >= 4 &&
            TextNormalizer.editDistance(ka, kb, 3) <= TextNormalizer.typoTolerance(minOf(ka.length, kb.length)).coerceAtLeast(1)) 0.92 else 0.0
        val contains = if (minOf(ka.length, kb.length) >= 5 && (ka.contains(kb) || kb.contains(ka))) 0.8 else 0.0
        return maxOf(wordScore, whole, contains)
    }

    fun match(album: String, artist: String?, songCount: Int?, year: Int?, candidates: List<ReleaseCandidate>): Match? =
        candidates.mapNotNull { score(album, artist, songCount, year, it) }.maxByOrNull { it.confidence }

    fun score(album: String, artist: String?, songCount: Int?, year: Int?, c: ReleaseCandidate): Match? {
        val title = maxOf(similarity(cleanTitle(album), cleanTitle(c.title)), similarity(album, c.title))
        if (title < 0.6) return null
        val noArtist = isPlaceholderArtist(artist)
        val artistSim = if (noArtist) 0.5 else maxOf(
            similarity(artist!!, c.artistCredit),
            similarity(mainArtist(artist), mainArtist(c.artistCredit)),
            c.artistNames.maxOfOrNull { n -> maxOf(similarity(artist, n), similarity(mainArtist(artist), n)) } ?: 0.0,
        )
        if (!noArtist && artistSim < 0.5) return null
        val count = if (songCount != null && songCount > 0 && c.trackCount != null && c.trackCount > 0)
            1.0 - abs(songCount - c.trackCount).toDouble() / max(songCount, c.trackCount) else 0.5
        val yearFit = if (year != null && c.year != null) (if (abs(year - c.year) <= 1) 1.0 else 0.3) else 0.5
        // Without an artist we need more proof from the album itself (title, track count).
        if (noArtist && (title < 0.85 || count < 0.75)) return null
        val confidence = title * 0.45 + artistSim * 0.3 + count * 0.15 + yearFit * 0.05 + (c.score / 100.0) * 0.05
        val level = when {
            confidence >= 0.82 && title >= 0.85 && (noArtist || artistSim >= 0.8) -> Level.SURE
            confidence >= 0.6 -> Level.LIKELY
            else -> return null
        }
        return Match(c, confidence, level)
    }

    /** Characters with special meaning in the MusicBrainz search syntax. */
    private val luceneSpecial = Regex("[+\\-&|!(){}\\[\\]^\"~*?:\\\\/]")

    /** Search queries from precise to generous — tried in order until one gives a sure match. */
    fun queries(album: String, artist: String?): List<String> {
        val quote = { s: String -> "\"" + s.replace("\"", " ").replace("\\", " ").trim() + "\"" }
        val clean = cleanTitle(album)
        val withArtist = !isPlaceholderArtist(artist)
        val main = artist?.let(::withoutGuests)
        val fuzzy = { s: String -> words(s.replace(luceneSpecial, " ")).filter { it.length >= 2 }.take(6)
            .joinToString(" ") { if (it.length >= 4) "$it~1" else it } }
        return buildList {
            if (withArtist) add("release:${quote(album)} AND artist:${quote(artist!!)}")
            if (withArtist && (clean != album || main != artist)) add("release:${quote(clean)} AND artist:${quote(main!!)}")
            add("release:${quote(clean)}")
            fuzzy(clean).takeIf { it.isNotBlank() }?.let { f ->
                add(if (withArtist && fuzzy(main!!).isNotBlank()) "release:($f) AND artist:(${fuzzy(main)})" else "release:($f)")
            }
        }.distinct()
    }
}
