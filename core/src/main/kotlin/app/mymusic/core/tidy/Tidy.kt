package app.mymusic.core.tidy

import app.mymusic.core.meta.ReleaseMatcher
import app.mymusic.core.text.TextNormalizer
import kotlin.math.abs

/** What the tidy-up rules need to know about one song file. */
data class SongFile(
    val id: String,
    val path: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val albumArtist: String?,
    val trackNo: Int?,
    val disc: Int?,
    val discCount: Int?,
    val year: Int?,
    val durationSec: Int?,
    val suffix: String?,
    val bitRate: Int?,
    val playCount: Int = 0,
    val hasCover: Boolean = true,
)

/** Rules for a clean music folder: duplicates, weak files, tidy paths, and one number for the whole collection. */
object Tidy {
    private val lossless = setOf("flac", "alac", "wav", "aiff", "aif", "ape", "wv")

    fun isLossless(s: SongFile) = s.suffix?.lowercase() in lossless

    /** Higher is better: lossless first, then bitrate, then the one with a cover and the one you play. */
    fun qualityScore(s: SongFile): Double =
        (if (isLossless(s)) 10_000.0 else (s.bitRate ?: 128).toDouble().coerceAtMost(9_999.0)) + (if (s.hasCover) 5 else 0) + minOf(s.playCount, 50) * 0.01

    /** "Weak": lossy below 192 kbit/s (or unknown and small), or so short it's likely cut off. */
    fun isWeak(s: SongFile): Boolean {
        if (isLossless(s)) return false
        val br = s.bitRate
        return (br != null && br in 1..191) || (s.durationSec != null && s.durationSec in 1..29)
    }

    /**
     * Groups of the same recording more than once: same cleaned title and main artist, lengths within 3 s.
     * The best file comes first in each group (it stays), the rest are the extra copies.
     */
    fun duplicates(songs: List<SongFile>): List<List<SongFile>> {
        val byKey = songs.groupBy { s ->
            TextNormalizer.matchKey(ReleaseMatcher.cleanTitle(s.title)) + "\u0000" + TextNormalizer.matchKey(mainArtist(s.artist ?: s.albumArtist ?: ""))
        }
        val out = ArrayList<List<SongFile>>()
        for ((key, group) in byKey) {
            if (group.size < 2 || key.startsWith("\u0000")) continue
            // Within a title+artist, only songs of (nearly) the same length are the same recording (a live take isn't).
            val left = group.sortedByDescending(::qualityScore).toMutableList()
            while (left.size > 1) {
                val head = left.removeAt(0)
                val same = left.filter { o -> head.durationSec == null || o.durationSec == null || abs(head.durationSec - o.durationSec) <= 3 }
                if (same.isNotEmpty()) { out += listOf(head) + same; left.removeAll(same) }
            }
        }
        return out.sortedBy { it.first().title.lowercase() }
    }

    private fun mainArtist(a: String) = a.split(Regex("(?i)\\s+(feat\\.?|ft\\.?|featuring|with|&|x)\\s+|,")).first().trim()

    private fun clean(s: String?, fallback: String) = (s ?: "").replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), " ")
        .replace(Regex("\\s+"), " ").trim().trim('.').take(100).ifEmpty { fallback }

    /**
     * Where a song belongs: "Album artist/Year – Album/01 Title.flac" (with "2-01" on multi-disc albums).
     * Compilations go under "Verschiedene Interpreten". Returns null if the song lacks what a good path needs.
     */
    fun targetPath(s: SongFile): String? {
        val album = s.album?.takeIf { it.isNotBlank() && TextNormalizer.matchKey(it) !in setOf("unbekanntesalbum", "unknownalbum") } ?: return null
        val vaNames = setOf("verschiedeneinterpreten", "variousartists", "various")
        val artist = (s.albumArtist ?: s.artist)?.takeIf { it.isNotBlank() && (TextNormalizer.matchKey(it) in vaNames || !ReleaseMatcher.isPlaceholderArtist(it)) } ?: return null
        val ext = s.suffix?.lowercase()?.takeIf { it.isNotBlank() } ?: s.path.substringAfterLast('.', "").lowercase().ifEmpty { return null }
        val folder = clean(artist, "Unbekannt") + "/" + (s.year?.let { "$it – " } ?: "") + clean(album, "Album")
        val no = s.trackNo?.let { n -> (if ((s.discCount ?: 1) > 1 || (s.disc ?: 1) > 1) "${s.disc ?: 1}-" else "") + "%02d ".format(n) } ?: ""
        val name = no + clean(s.title, "Titel")
        // Compilations: the song artist belongs in the file name.
        val va = TextNormalizer.matchKey(artist) in vaNames
        val file = if (va && !s.artist.isNullOrBlank()) "$no${clean(s.artist, "")} – ${clean(s.title, "Titel")}" else name
        return "$folder/$file.$ext"
    }

    /** One number for the whole collection, 0–100, and what it's made of. */
    data class Health(val score: Int, val recognised: Double, val covers: Double, val quality: Double, val unique: Double)

    fun health(albums: Int, recognisedAlbums: Int, albumsWithCover: Int, songs: Int, weakSongs: Int, duplicateCopies: Int): Health {
        fun ratio(a: Int, b: Int) = if (b <= 0) 1.0 else (a.toDouble() / b).coerceIn(0.0, 1.0)
        val r = ratio(recognisedAlbums, albums); val c = ratio(albumsWithCover, albums)
        val q = 1.0 - ratio(weakSongs, songs); val u = 1.0 - ratio(duplicateCopies, songs)
        return Health((100 * (r * 0.4 + c * 0.25 + q * 0.15 + u * 0.2)).toInt(), r, c, q, u)
    }
}
