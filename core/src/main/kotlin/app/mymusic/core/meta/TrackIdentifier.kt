package app.mymusic.core.meta

import app.mymusic.core.text.TextNormalizer
import kotlin.math.abs

/** A recording (one song) as MusicBrainz describes it, with the album it appeared on. */
data class RecordingCandidate(
    val id: String,
    val title: String,
    val artistCredit: String,
    val lengthSec: Int?,
    val album: String?,
    val year: Int?,
    val releaseGroupId: String?,
    val tags: List<String> = emptyList(),
    val score: Int = 100,
)

/**
 * Identifies songs with poor tags: "she's so high tal bachmann" (title and artist in one field, no separator),
 * "03 - Tal Bachmann - She's So High.mp3", "Unknown Artist". Proposes title/artist splits, and picks the
 * MusicBrainz recording that really matches — never a guess.
 */
object TrackIdentifier {
    data class Split(val title: String, val artist: String)
    data class Match(val candidate: RecordingCandidate, val confidence: Double)

    /** Does this song need identifying? (missing/placeholder artist, file-name style title, no album) */
    fun needsIdentification(title: String, artist: String?, album: String?): Boolean =
        ReleaseMatcher.isPlaceholderArtist(artist) ||
            Regex("\\s[-–|]\\s|_|\\.(mp3|flac|m4a|ogg|wav)$|^\\s*\\d{1,3}\\s*[-.)]", RegexOption.IGNORE_CASE).containsMatchIn(title) ||
            album.isNullOrBlank() || TextNormalizer.matchKey(album) in setOf("unknownalbum", "unbekanntesalbum", "unknown", "")

    private fun clean(raw: String) = TextNormalizer.clean(
        raw.replace(Regex("\\.(mp3|flac|m4a|ogg|opus|wav|aac)$", RegexOption.IGNORE_CASE), "")
            .replace('_', ' ')
            .replace(Regex("^\\s*(track\\s*)?\\d{1,3}\\s*[-.)]\\s*", RegexOption.IGNORE_CASE), "")
    ).trim()

    /**
     * Possible (title, artist) readings of a raw string, most likely first. Separators win; without them every
     * word boundary is tried (artist of 1–4 words at the end or the start). Known artist names jump to the front.
     */
    fun splits(raw: String, knownArtistKeys: Set<String> = emptySet()): List<Split> {
        val s = clean(raw)
        val out = LinkedHashSet<Split>()
        Regex("\\s+[-–|]\\s+|\\s+by\\s+", RegexOption.IGNORE_CASE).find(s)?.let { m ->
            val left = s.substring(0, m.range.first).trim(); val right = s.substring(m.range.last + 1).trim()
            if (left.isNotEmpty() && right.isNotEmpty()) {
                if (m.value.trim().equals("by", true)) out += Split(left, right)
                else { out += Split(right, left); out += Split(left, right) } // "Artist - Title" is the common order
            }
        }
        val words = s.split(Regex("\\s+")).filter { it.isNotBlank() }
        val bySize = mutableListOf<Split>()
        for (k in listOf(2, 1, 3, 4)) if (k < words.size) {
            bySize += Split(words.dropLast(k).joinToString(" "), words.takeLast(k).joinToString(" ")) // "title artist"
            bySize += Split(words.drop(k).joinToString(" "), words.take(k).joinToString(" "))         // "artist title"
        }
        val known = bySize.filter { TextNormalizer.matchKey(it.artist) in knownArtistKeys }
        out += known; out += bySize
        return out.toList().take(10)
    }

    fun score(split: Split, durationSec: Int?, c: RecordingCandidate): Match? {
        val t = ReleaseMatcher.similarity(ReleaseMatcher.cleanTitle(split.title), ReleaseMatcher.cleanTitle(c.title))
        val a = maxOf(ReleaseMatcher.similarity(split.artist, c.artistCredit), ReleaseMatcher.similarity(split.artist, ReleaseMatcher.mainArtist(c.artistCredit)))
        if (t < 0.8 || a < 0.75) return null
        val len = if (durationSec != null && durationSec > 0 && c.lengthSec != null && c.lengthSec > 0)
            (if (abs(durationSec - c.lengthSec) <= 4) 1.0 else if (abs(durationSec - c.lengthSec) <= 15) 0.6 else 0.0) else 0.5
        if (len == 0.0) return null // clearly another version
        return Match(c, t * 0.5 + a * 0.4 + len * 0.1)
    }

    fun best(split: Split, durationSec: Int?, candidates: List<RecordingCandidate>): Match? =
        candidates.filter { c ->
            // A pan-flute, karaoke or tribute version is never your song (unless your song says it is one).
            AlbumIdentifier.isImitation(split.title) || !AlbumIdentifier.isImitation(listOfNotNull(c.title, c.artistCredit, c.album).joinToString(" "))
        }.mapNotNull { score(split, durationSec, it) }.maxByOrNull { it.confidence }?.takeIf { it.confidence >= 0.82 }

    /** Search query for one reading (MusicBrainz search syntax, quotes escaped). */
    fun query(split: Split): String {
        val q = { s: String -> "\"" + s.replace("\"", " ").replace("\\", " ").trim() + "\"" }
        return "recording:${q(split.title)} AND artist:${q(split.artist)}"
    }
}
