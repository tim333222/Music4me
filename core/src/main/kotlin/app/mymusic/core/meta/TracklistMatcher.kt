package app.mymusic.core.meta

import app.mymusic.core.text.TextNormalizer
import kotlin.math.abs
import kotlin.math.max

/** A song of one of your albums, as your files describe it. */
data class LocalTrack(
    val id: String,
    val title: String,
    val artist: String?,
    val durationSec: Int?,
    val trackNumber: Int?,
    val discNumber: Int?,
    /** Composer credit (classical). */
    val composer: String? = null,
)

/** One track of a MusicBrainz release (one edition of an album). */
data class ReleaseTrack(
    val recordingId: String,
    val title: String,
    val artistCredit: String,
    val lengthSec: Int?,
    /** Position on its disc, 1-based. */
    val position: Int,
    /** Disc ("medium") number, 1-based. */
    val disc: Int,
    /** Classical (MusicBrainz work relations): who wrote it … */
    val composer: String? = null,
    /** … and who plays it ("Berliner Philharmoniker, Herbert von Karajan"). */
    val performers: String? = null,
)

/** A MusicBrainz release with its full track list — what an album really contains. */
data class ReleaseDetails(
    val id: String,
    val title: String,
    val artistCredit: String,
    /** The album's original year (first release of the release group), else this edition's year. */
    val year: Int?,
    val groupId: String?,
    val tracks: List<ReleaseTrack>,
    val genres: List<String> = emptyList(),
    val discCount: Int = tracks.maxOfOrNull { it.disc } ?: 1,
    /** EAN/UPC of the CD — leads to the exact MusicBrainz release in one request. */
    val barcode: String? = null,
    /** Big cover straight from the source (Deezer, Apple), when it has one. */
    val coverUrl: String? = null,
)

/**
 * Compares an album's songs with a release's track list, song by song — title, length and position —
 * the way MusicBrainz Picard does it. This is what makes an identification trustworthy: an album with
 * 12 songs whose titles and lengths agree with the 12 tracks of a release is that release, even when the
 * album name in your files was "CD1" and the titles were "Track 03".
 */
object TracklistMatcher {
    data class Pairing(val local: LocalTrack, val track: ReleaseTrack, val score: Double, val titleSim: Double, val lengthFit: Double)

    data class Result(
        val release: ReleaseDetails,
        val pairs: List<Pairing>,
        /** Your songs that are not on this release (bonus tracks, other albums mixed in). */
        val extra: List<LocalTrack>,
        /** Tracks of the release you don't have. */
        val missing: List<ReleaseTrack>,
        /** 0..1 — how sure we are this album IS this release. */
        val confidence: Double,
    ) {
        val coverage: Double get() = if (pairs.isEmpty()) 0.0 else pairs.size.toDouble() / (pairs.size + extra.size)
        /** Every song found, titles agree, lengths fit: safe to apply without asking. */
        val sure: Boolean get() = confidence >= 0.8 && coverage >= 0.85
    }

    /** 1 for the same length (±2 s), falling to 0 at 20 s difference; 0.5 when a length is unknown. */
    fun lengthFit(a: Int?, b: Int?): Double {
        if (a == null || b == null || a <= 0 || b <= 0) return 0.5
        val d = abs(a - b)
        return when {
            d <= 2 -> 1.0
            d <= 5 -> 0.85
            d <= 10 -> 0.55
            d <= 20 -> 0.2
            else -> 0.0
        }
    }

    private val placeholderTitle = Regex("(?i)^\\s*(track|titel|title|piste|pista|audio\\s*track|unknown|unbekannt)?\\s*[-_#.]?\\s*\\d{0,3}\\s*$")

    /** "Track 03", "Titel 3", "03", "" — names that say nothing about the song. */
    fun isPlaceholderTitle(title: String) = placeholderTitle.matches(title)

    /** Title similarity that also understands classical titles ("Goldberg Variations, BWV 988: Aria" ~ "Aria"). */
    fun titleSimilarity(local: String, release: String): Double {
        if (isPlaceholderTitle(local)) return 0.0
        val a = TitleClean.strip(local); val b = TitleClean.strip(release)
        var best = ReleaseMatcher.similarity(a, b)
        // Classical: one side has "Work: Movement", the other only the movement (or the other way round).
        val la = a.substringAfterLast(':', a).trim(); val lb = b.substringAfterLast(':', b).trim()
        if (la != a || lb != b) best = maxOf(best, ReleaseMatcher.similarity(la, lb) * 0.95)
        // Classical in other languages and styles: catalogue number + movement number + tempo words decide.
        app.mymusic.core.classical.Classical.titleSimilarity(local, release)?.let { c -> best = if (c <= 0.2) minOf(best, c) else maxOf(best, c) }
        return best
    }

    fun match(local: List<LocalTrack>, release: ReleaseDetails): Result {
        if (local.isEmpty() || release.tracks.isEmpty()) return Result(release, emptyList(), local, release.tracks, 0.0)
        val multiDisc = release.discCount > 1
        data class Cell(val i: Int, val j: Int, val score: Double, val title: Double, val len: Double)
        val cells = ArrayList<Cell>(local.size * release.tracks.size)
        for ((i, l) in local.withIndex()) for ((j, t) in release.tracks.withIndex()) {
            val title = titleSimilarity(l.title, t.title)
            val len = lengthFit(l.durationSec, t.lengthSec)
            val pos = when {
                l.trackNumber == null -> 0.0
                l.trackNumber == t.position && (!multiDisc || (l.discNumber ?: 1) == t.disc) -> 1.0
                l.trackNumber == t.position -> 0.6
                else -> 0.0
            }
            val score = title * 0.6 + len * 0.28 + pos * 0.12
            // A pair needs a fitting title — or, for songs named "Track 3", the right place AND the right length.
            val plausible = (title >= 0.6 && len >= 0.2) || (title >= 0.85) || (isPlaceholderTitle(l.title) && pos >= 0.6 && len >= 0.85)
            if (plausible) cells += Cell(i, j, if (isPlaceholderTitle(l.title)) pos * 0.45 + len * 0.45 else score, title, len)
        }
        // Greedy assignment, best pairs first (good enough here: albums are short and the scores are clear).
        val usedL = BooleanArray(local.size); val usedR = BooleanArray(release.tracks.size)
        val pairs = ArrayList<Pairing>()
        for (c in cells.sortedByDescending { it.score }) {
            if (usedL[c.i] || usedR[c.j]) continue
            usedL[c.i] = true; usedR[c.j] = true
            pairs += Pairing(local[c.i], release.tracks[c.j], c.score, c.title, c.len)
        }
        val extra = local.filterIndexed { i, _ -> !usedL[i] }
        val missing = release.tracks.filterIndexed { j, _ -> !usedR[j] }
        val coverage = pairs.size.toDouble() / local.size
        val avg = if (pairs.isEmpty()) 0.0 else pairs.sumOf { it.score } / pairs.size
        val countFit = 1.0 - abs(local.size - release.tracks.size).toDouble() / max(local.size, release.tracks.size)
        // Lengths that agree across the whole album are the strongest proof there is.
        val lengths = pairs.filter { it.local.durationSec != null && it.track.lengthSec != null }
        val lengthAgree = if (lengths.isEmpty()) 0.5 else lengths.count { it.lengthFit >= 0.85 }.toDouble() / lengths.size
        val confidence = (coverage * 0.42 + avg * 0.28 + countFit * 0.12 + lengthAgree * 0.18).coerceIn(0.0, 1.0)
        return Result(release, pairs.sortedWith(compareBy({ it.track.disc }, { it.track.position })), extra, missing, confidence)
    }
}

/** Cleaning song titles for comparing (not for display): "(Remastered 2011)", "- Live", "[Explicit]" go. */
internal object TitleClean {
    private val notes = Regex("(?i)\\s*[(\\[][^)\\]]*(remaster|explicit|clean|edit|version|mono|stereo|bonus|single|album|\\d{4})[^)\\]]*[)\\]]")
    private val tail = Regex("(?i)\\s+-\\s+(\\d{4}\\s+)?(remaster(ed)?|single version|album version|radio edit|mono|stereo)(\\s+\\d{4})?\\s*$")
    private val leadingNumber = Regex("^\\s*\\d{1,3}\\s*[-._)]\\s*")
    fun strip(t: String): String = TextNormalizer.clean(t).replace(leadingNumber, "").let { notes.replace(it, "") }.let { tail.replace(it, "") }.trim().ifEmpty { t }
}
