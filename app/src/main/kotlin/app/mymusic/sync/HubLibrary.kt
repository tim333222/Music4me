package app.mymusic.sync

import app.mymusic.AppContainer
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.data.db.TrackFile
import androidx.room.withTransaction
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Turns the hub's library ("track" records) into the app's library. Songs the phone already knew keep their
 * internal ID — matched by the file path they were uploaded under — so history, ratings, corrections, playlists
 * and offline downloads stay valid. New songs (e.g. imported purchases) get the hub's ID.
 */
class HubLibrary(private val container: AppContainer) {
    private val lib get() = container.db.library()

    suspend fun apply(changed: List<JSONObject>, removedHubIds: Set<String>) {
        if (changed.isEmpty() && removedHubIds.isEmpty()) return
        val known = lib.allTracks()
        val byPath = HashMap<String, TrackEntity>()
        for (t in known) byPath[container.hubSync.relativePath(TrackFile(t.id, t.path, t.title, t.artistCredit, t.albumTitle, t.trackNumber, t.suffix, t.sizeBytes))] = t
        val gen = System.currentTimeMillis()
        // Loudness information (ReplayGain) for even volume — kept beside the library.
        container.replayGains.putAll(changed.filter { it.has("rg") }.associate { it.getString("id") to it.getDouble("rg") })
        val rows = changed.map { o ->
            val path = o.getString("path")
            val old = byPath[path]
            val album = o.optString("album").ifBlank { "Unbekanntes Album" }
            val albumArtist = o.optString("albumArtist").ifBlank { null } // only a real album-artist tag; otherwise worked out per album
            val composer = o.optString("composer").ifBlank { null }
            val title = o.optString("title").ifBlank { path.substringAfterLast('/') }
            // Classical: "Goldberg-Variationen, BWV 988: Aria" instead of a bare "Aria" (the work tag, when the title lacks it).
            val work = o.optString("work").ifBlank { null }?.takeIf { w -> !title.contains(w, ignoreCase = true) }
            TrackEntity(
                id = old?.id ?: o.getString("id"),
                title = work?.let { "$it: $title" } ?: title,
                artistCredit = o.optString("artist").ifBlank { null },
                albumId = albumIdFor(path, album, albumArtist ?: o.optString("artist")),
                albumTitle = album, albumArtistCredit = albumArtist,
                artistsJson = null, albumArtistsJson = null,
                contributorsJson = composer?.let { c -> JSONArray().put(org.json.JSONObject().put("role", "composer").put("artist", org.json.JSONObject().put("name", c))).toString() },
                genresJson = o.optString("genre").ifBlank { null }?.let { JSONArray(it.split(';', '/').map(String::trim).filter(String::isNotEmpty)).toString() },
                durationSec = o.optInt("duration").takeIf { it > 0 }, year = o.optInt("year").takeIf { it > 0 }, bpm = null,
                trackNumber = o.optInt("track").takeIf { it > 0 }, discNumber = o.optInt("disc").takeIf { it > 0 } ?: discFromPath(path), musicBrainzId = null,
                coverArt = if (o.optBoolean("cover")) o.getString("id") else null,
                suffix = o.optString("suffix").ifBlank { null }, bitRate = o.optInt("bitrate").takeIf { it > 0 },
                sizeBytes = o.optLong("size").takeIf { it > 0 }, path = path,
                playCount = old?.playCount, createdAtMs = old?.createdAtMs ?: o.optLong("mtime").takeIf { it > 0 } ?: gen,
                starred = old?.starred ?: false, userRating = old?.userRating,
                contentHash = "hub:${o.optLong("size")}:${o.optLong("mtime")}", syncGeneration = gen, missing = false,
            )
        }
        if (rows.isNotEmpty()) lib.upsertTracks(rows)
        // A changed song may bring a new cover (new file, new cover.jpg): the stored picture is fetched again.
        if (known.isNotEmpty()) container.covers.invalidate(rows.filter { byPath.containsKey(it.path) }.mapNotNull { it.coverArt })
        if (removedHubIds.isNotEmpty()) {
            val gone = known.filter { t -> t.path?.let { idOf(it) in removedHubIds } == true }.map { it.id }
            if (gone.isNotEmpty()) lib.setMissing(gone)
        }
        rebuildAlbums()
        container.refreshTrackPaths()
        // NAS only from now on: once the hub's library is here, the old Navidrome login is removed.
        if (rows.isNotEmpty() && container.config() != null) container.settings.forgetServer()
        runCatching { app.mymusic.data.sync.LibrarySync(container.db, null).resolveArtists() }
        container.brain.catalogChanged()
    }

    /**
     * Albums from the folders on your NAS: one folder = one album (CD sub-folders included), whatever artist each
     * track names — so classical recordings stay together. Album-keyed data (offline albums, MusicBrainz results,
     * cover choices) moves along when an album gets its new ID. Albums without songs disappear.
     */
    suspend fun rebuildAlbums() {
        val lib = container.db.library()
        // Your corrections first (e.g. an accepted album title) — the albums are built from the corrected songs.
        container.db.trackMeta().matched().forEach { m ->
            lib.applyMeta(m.trackId, m.title, m.artist, m.album, m.year)
            if (m.trackNo != null || m.discNo != null || m.albumArtist != null || m.genre != null) lib.applyMetaExtra(m.trackId, m.trackNo, m.discNo, m.albumArtist, m.genre)
        }
        val present = lib.presentTracks()
        val moves = HashMap<String, String>()
        val changes = ArrayList<Pair<String, String>>()
        for (t in present) {
            val p = t.path ?: continue
            val n = albumIdFor(p, t.albumTitle ?: "Unbekanntes Album", t.albumArtistCredit ?: t.artistCredit)
            if (t.albumId != n) { t.albumId?.let { moves[it] = n }; changes += t.id to n }
        }
        if (changes.isNotEmpty()) container.db.withTransaction { changes.forEach { (id, a) -> lib.setAlbumId(id, a) } }
        if (moves.isNotEmpty()) moveAlbumData(moves)
        val gen = System.currentTimeMillis()
        val albums = lib.presentTracks().filter { it.albumId != null }.groupBy { it.albumId!! }.map { (id, ts) ->
            val ordered = ts.sortedWith(compareBy<TrackEntity>({ it.discNumber ?: 1 }, { it.trackNumber ?: 999 }))
            AlbumEntity(id, ts.groupingBy { it.albumTitle ?: "Unbekanntes Album" }.eachCount().maxBy { it.value }.key, albumArtist(ts),
                ts.mapNotNull { it.year }.minOrNull(), ordered.firstNotNullOfOrNull { it.coverArt }, ts.size, ts.sumOf { it.durationSec ?: 0 },
                ts.mapNotNull { it.createdAtMs }.minOrNull(), gen)
        }
        lib.upsertAlbums(albums)
        lib.hideAlbumsWithoutSongs()
    }

    /** Offline albums, MusicBrainz results and cover choices follow their album to its new ID. */
    private suspend fun moveAlbumData(moves: Map<String, String>) {
        val offline = container.db.offline()
        offline.allRules().filter { it.kind == "ALBUM" && it.refId in moves }.forEach { r ->
            val n = moves.getValue(r.refId!!)
            offline.delete(r.key)
            offline.upsert(r.copy(key = app.mymusic.download.OfflineManager.key("ALBUM", n), refId = n))
        }
        val checks = container.db.checks()
        for ((old, n) in moves) {
            val c = checks.get(old) ?: continue
            if (checks.get(n) == null) checks.upsert(c.copy(albumId = n))
            checks.deleteFor(old)
        }
    }

    /** Who an album is by: its album-artist tag, else the one artist of all songs, else their composer, else "Verschiedene". */
    private fun albumArtist(ts: List<TrackEntity>): String? {
        ts.mapNotNull { it.albumArtistCredit }.distinct().singleOrNull()?.let { return it }
        // The main artist (without "feat. …") of most songs: a pop album with guests stays the artist's album.
        ts.mapNotNull { it.artistCredit?.let(::mainArtist) }.groupingBy { it }.eachCount().maxByOrNull { it.value }
            ?.takeIf { it.value >= ts.size * 0.7 }?.let { return it.key }
        ts.mapNotNull { composerOf(it.contributorsJson) }.distinct().singleOrNull()?.let { return it }
        return if (ts.any { it.artistCredit != null }) "Verschiedene Interpreten" else null
    }

    private fun composerOf(json: String?): String? = json?.let { runCatching { JSONArray(it) }.getOrNull() }?.let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("role") == "composer" }?.optJSONObject("artist")?.optString("name")?.ifBlank { null }
    }

    companion object {
        /** Album folder of a file (same rule as the hub): "CD 1", "Disc 2" … count as the album above them. */
        fun albumFolder(path: String): String {
            val dir = path.substringBeforeLast('/', "")
            val last = dir.substringAfterLast('/')
            return if (DISC.matches(last) && dir.contains('/')) dir.substringBeforeLast('/') else dir
        }
        private val DISC = Regex("(?i)^(cd|disc|disk|dvd|teil|part|vol\\.?|volume)\\s*[-_.]?\\s*\\d{1,2}\\b.*")
        fun discFromPath(path: String): Int? = path.substringBeforeLast('/', "").substringAfterLast('/')
            .let { DISC.find(it) }?.value?.let { Regex("\\d{1,2}").find(it)?.value?.toIntOrNull() }

        /**
         * The same ID on every device: album folder + album title (disc suffixes removed). Loose folders like
         * "Importiert" also use the artist, so two different "Greatest Hits" there stay apart.
         */
        fun albumIdFor(path: String, albumTitle: String, artist: String?): String {
            val folder = albumFolder(path)
            val title = albumTitle.lowercase().replace(Regex("[\\(\\[]?\\b(cd|disc|disk)\\s*\\d+[\\)\\]]?"), "").replace(Regex("[^\\p{L}\\p{N}]+"), "")
            val loose = folder.isEmpty() || folder.substringAfterLast('/').equals("Importiert", ignoreCase = true)
            return "alb-" + idOf(folder + "\u0000" + title + if (loose) "\u0000" + mainArtist(artist ?: "").lowercase() else "").take(16)
        }

        /** "Drake feat. Rihanna" → "Drake". */
        fun mainArtist(credit: String): String =
            credit.split(Regex("(?i)\\s+(feat\\.?|ft\\.?|featuring|with|vs\\.?|x)\\s+|\\s*[,;/&]\\s*")).first().trim().ifEmpty { credit }

        /** The hub's song ID for a path (same rule as on the hub). */
        fun idOf(path: String) = MessageDigest.getInstance("SHA-1").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
        fun albumId(artist: String?, album: String) = "hub-" + idOf((artist ?: "").lowercase() + "\u0000" + album.lowercase()).take(16)
    }
}
