package app.mymusic.core.meta

import java.security.MessageDigest

/**
 * How songs become albums — the same rules on the phone and on the hub, so an album has the same ID everywhere.
 * One album = one folder (CD sub-folders included) + album title; loose folders ("Importiert") also use the artist.
 */
object AlbumKeys {
    private val DISC = Regex("(?i)^(cd|disc|disk|dvd|teil|part|vol\\.?|volume)\\s*[-_.]?\\s*\\d{1,2}\\b.*")

    /** Album folder of a file: "CD 1", "Disc 2" … count as the album above them. */
    fun albumFolder(path: String): String {
        val dir = path.substringBeforeLast('/', "")
        val last = dir.substringAfterLast('/')
        return if (DISC.matches(last) && dir.contains('/')) dir.substringBeforeLast('/') else dir
    }

    fun discFromPath(path: String): Int? = path.substringBeforeLast('/', "").substringAfterLast('/')
        .let { DISC.find(it) }?.value?.let { Regex("\\d{1,2}").find(it)?.value?.toIntOrNull() }

    /** The app's album ID: album folder + album title (disc suffixes removed). */
    fun albumIdFor(path: String, albumTitle: String, artist: String?): String {
        val folder = albumFolder(path)
        val title = albumTitle.lowercase().replace(Regex("[\\(\\[]?\\b(cd|disc|disk)\\s*\\d+[\\)\\]]?"), "").replace(Regex("[^\\p{L}\\p{N}]+"), "")
        val loose = folder.isEmpty() || folder.substringAfterLast('/').equals("Importiert", ignoreCase = true)
        return "alb-" + idOf(folder + "\u0000" + title + if (loose) "\u0000" + mainArtist(artist ?: "").lowercase() else "").take(16)
    }

    /** The album's ID in the sync (artist + title): what "albumcheck" records are keyed by. */
    fun syncId(artist: String?, album: String) = "hub-" + idOf((artist ?: "").lowercase() + "\u0000" + album.lowercase()).take(16)

    /** "Drake feat. Rihanna" → "Drake". Band names with "/", "&" or "," stay whole ("AC/DC", "Simon & Garfunkel", "Earth, Wind & Fire"). */
    fun mainArtist(credit: String): String =
        credit.split(Regex("(?i)\\s+(feat\\.?|ft\\.?|featuring|vs\\.?)\\s+|\\s*[(\\[](feat|ft)\\.?\\s|\\s*;\\s*")).first().trim().ifEmpty { credit }

    fun idOf(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)

    /** One song as the album rules need it. */
    data class Song(val id: String, val path: String, val title: String, val artist: String?, val album: String?, val albumArtist: String?,
                    val composer: String?, val year: Int?, val trackNo: Int?, val discNo: Int?, val durationSec: Int?, val genre: String? = null)

    data class Album(val id: String, val name: String, val artist: String?, val year: Int?, val songs: List<Song>) {
        val syncId: String get() = syncId(artist, name)
    }

    /** Groups songs into albums exactly like the app does (title of most songs, album artist rule below). */
    fun group(songs: List<Song>): List<Album> =
        songs.groupBy { albumIdFor(it.path, it.album ?: "Unbekanntes Album", it.albumArtist ?: it.artist) }.map { (id, ts) ->
            val ordered = ts.sortedWith(compareBy<Song>({ it.discNo ?: 1 }, { it.trackNo ?: 999 }))
            Album(id, ts.groupingBy { it.album ?: "Unbekanntes Album" }.eachCount().maxBy { it.value }.key, albumArtist(ts), ts.mapNotNull { it.year }.minOrNull(), ordered)
        }

    /** Who an album is by: its album-artist tag, else the one main artist of most songs, else their composer, else "Verschiedene". */
    fun albumArtist(ts: List<Song>): String? {
        ts.mapNotNull { it.albumArtist }.distinct().singleOrNull()?.let { return it }
        ts.mapNotNull { it.artist?.let(::mainArtist) }.groupingBy { it }.eachCount().maxByOrNull { it.value }
            ?.takeIf { it.value >= ts.size * 0.7 }?.let { return it.key }
        ts.mapNotNull { it.composer }.distinct().singleOrNull()?.let { return it }
        return if (ts.any { it.artist != null }) "Verschiedene Interpreten" else null
    }
}
