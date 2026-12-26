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

    /** One song as the album assignment needs it. */
    data class Placed(val id: String, val path: String, val title: String, val album: String, val albumArtistTag: String?, val artist: String?,
                      val disc: Int?, val no: Int?, val durationSec: Int?)

    /**
     * Which album each song belongs to. First by folder and album title (CD sub-folders count as one album); then parts
     * of the same album that ended up in different folders — or under "Sido" in one and "Sido feat. …" in another —
     * are joined: same album title (editions like "Deluxe" ignored) and the same main artist. Two parts are never joined
     * when they both claim a track position with a different song (two recordings or editions of the same title stay apart;
     * an identical copy of a song counts as the same song). Returns song ID → album ID; a joined album keeps the ID
     * of its biggest part, so most album data stays where it is.
     */
    fun assign(songs: List<Placed>): Map<String, String> {
        val base = songs.groupBy { albumIdFor(it.path, it.album, it.albumArtistTag ?: it.artist) }
        data class Part(val id: String, val songs: List<Placed>, val key: String?)
        val parts = base.map { (id, ss) ->
            val title = ss.groupingBy { it.album }.eachCount().maxBy { it.value }.key
            val tKey = app.mymusic.core.text.TextNormalizer.matchKey(ReleaseMatcher.cleanTitle(title))
            val key = if (AlbumIdentifier.isJunkAlbum(title) || tKey.isEmpty()) null else tKey + "\u0000" + mergeArtist(ss)
            Part(id, ss, key)
        }
        val out = HashMap<String, String>()
        parts.filter { it.key == null }.forEach { p -> p.songs.forEach { out[it.id] = p.id } }
        parts.filter { it.key != null }.groupBy { it.key }.values.forEach { bucket ->
            val ordered = bucket.sortedWith(compareByDescending<Part> { it.songs.size }.thenBy { it.id })
            val albums = ArrayList<Pair<String, MutableList<Placed>>>()
            for (p in ordered) {
                // Real albums (even box sets) stay below a few hundred songs: nothing is joined beyond that.
                val target = albums.firstOrNull { (_, have) -> have.size + p.songs.size <= MAX_JOINED && !conflicts(have, p.songs) }
                if (target != null) target.second += p.songs else albums += p.id to p.songs.toMutableList()
            }
            albums.forEach { (id, ss) -> ss.forEach { out[it.id] = id } }
        }
        return out
    }

    const val MAX_JOINED = 150

    /** The artist that makes an album "the same album": album-artist tag, else the main artist of most songs, else "various". */
    private fun mergeArtist(ss: List<Placed>): String {
        fun k(a: String) = app.mymusic.core.text.TextNormalizer.matchKey(ReleaseMatcher.mainArtist(a))
        ss.mapNotNull { it.albumArtistTag?.takeIf { a -> a.isNotBlank() } }.groupingBy { k(it) }.eachCount().maxByOrNull { it.value }?.let { return it.key }
        val main = ss.mapNotNull { it.artist?.takeIf { a -> !ReleaseMatcher.isPlaceholderArtist(a) } }.groupingBy { k(it) }.eachCount().maxByOrNull { it.value }
        return if (main != null && main.value * 2 >= ss.size) main.key else "various"
    }

    /** Do two parts claim the same place (disc + number) — or the same title — with different songs? */
    private fun conflicts(a: List<Placed>, b: List<Placed>): Boolean {
        fun same(x: Placed, y: Placed) = TracklistMatcher.titleSimilarity(x.title, y.title) >= 0.85 &&
            (x.durationSec == null || y.durationSec == null || kotlin.math.abs(x.durationSec - y.durationSec) <= 4)
        val byPos = a.filter { it.no != null }.groupBy { (it.disc ?: 1) to it.no }
        for (y in b) {
            val n = y.no
            if (n != null) byPos[(y.disc ?: 1) to n]?.let { xs -> if (xs.none { same(it, y) }) return true }
            // Without track numbers: the same song title in both parts but clearly another recording (length differs) — another edition.
            a.firstOrNull { (it.no == null || y.no == null) && TracklistMatcher.titleSimilarity(it.title, y.title) >= 0.95 }?.let { x ->
                if (x.durationSec != null && y.durationSec != null && kotlin.math.abs(x.durationSec - y.durationSec) > 8) return true
            }
        }
        return false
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

    /** Who an album is by (see [albumArtistOf]). */
    fun albumArtist(ts: List<Song>): String? = albumArtistOf(ts.map { it.albumArtist }, ts.map { it.artist }, ts.map { it.composer })

    /**
     * Who an album is by — the way Apple Music shows it:
     *  1. the album-artist tag (when the songs disagree, the one most of them carry);
     *  2. the artist of most songs without guests ("Sido feat. X" → "Sido"; "Simon & Garfunkel" stays whole);
     *  3. the lead artist of most songs ("Sido & Haftbefehl", "Sido x Bushido" → "Sido"): an album full of collaborations is still Sido's;
     *  4. the composer (classical), else "Verschiedene Interpreten".
     */
    fun albumArtistOf(tags: List<String?>, artists: List<String?>, composers: List<String?>): String? {
        val n = maxOf(tags.size, artists.size)
        val t = tags.filterNotNull().filter { it.isNotBlank() }
        if (t.isNotEmpty()) {
            t.distinct().singleOrNull()?.let { return it }
            t.groupingBy { it }.eachCount().maxBy { it.value }.takeIf { it.value * 2 > t.size }?.let { return it.key }
        }
        val real = artists.filterNotNull().filter { it.isNotBlank() && !ReleaseMatcher.isPlaceholderArtist(it) }
        real.map(::mainArtist).groupingBy { it }.eachCount().maxByOrNull { it.value }?.takeIf { it.value >= n * 0.7 }?.let { return it.key }
        // Lead artist: first name of each credit, but shown as written ("Sido", not "sido").
        val leads = real.map { ReleaseMatcher.mainArtist(it).trim() }.filter { it.isNotBlank() }
        leads.groupingBy { app.mymusic.core.text.TextNormalizer.matchKey(it) }.eachCount().maxByOrNull { it.value }?.takeIf { it.value >= n * 0.6 }?.let { best ->
            return leads.filter { app.mymusic.core.text.TextNormalizer.matchKey(it) == best.key }.groupingBy { it }.eachCount().maxBy { it.value }.key
        }
        composers.filterNotNull().filter { it.isNotBlank() }.distinct().singleOrNull()?.let { return it }
        return if (real.isNotEmpty()) "Verschiedene Interpreten" else null
    }
}
