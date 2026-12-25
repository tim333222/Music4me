package app.mymusic.sync

import app.mymusic.AppContainer
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.data.db.TrackFile
import androidx.room.withTransaction
import org.json.JSONArray
import org.json.JSONObject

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
            if (m.trackNo != null || m.discNo != null || m.albumArtist != null || m.genre != null || m.composer != null)
                lib.applyMetaExtra(m.trackId, m.trackNo, m.discNo, m.albumArtist, m.genre, m.composer?.let { app.mymusic.data.db.composerJson(it) })
        }
        val present = lib.presentTracks()
        val moves = HashMap<String, String>()
        val changes = ArrayList<Pair<String, String>>()
        // Folder + title first; parts of one album in different folders (or "Sido" / "Sido feat. …") are then joined.
        val assigned = app.mymusic.core.meta.AlbumKeys.assign(present.mapNotNull { t ->
            t.path?.let { p -> app.mymusic.core.meta.AlbumKeys.Placed(t.id, p, t.title, t.albumTitle ?: "Unbekanntes Album", t.albumArtistCredit, t.artistCredit,
                t.discNumber, t.trackNumber, t.durationSec) }
        })
        for (t in present) {
            val n = assigned[t.id] ?: continue
            if (t.albumId != n) { t.albumId?.let { moves.putIfAbsent(it, n) }; changes += t.id to n }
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
        for ((old, n) in moves) container.world.moveAlbum(old, n)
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
        // The album rules live in the core module: the hub groups songs exactly the same way.
        fun albumFolder(path: String): String = app.mymusic.core.meta.AlbumKeys.albumFolder(path)
        fun discFromPath(path: String): Int? = app.mymusic.core.meta.AlbumKeys.discFromPath(path)
        fun albumIdFor(path: String, albumTitle: String, artist: String?): String = app.mymusic.core.meta.AlbumKeys.albumIdFor(path, albumTitle, artist)
        fun mainArtist(credit: String): String = app.mymusic.core.meta.AlbumKeys.mainArtist(credit)
        /** The hub's song ID for a path (same rule as on the hub). */
        fun idOf(path: String) = app.mymusic.core.meta.AlbumKeys.idOf(path)
        fun albumId(artist: String?, album: String) = app.mymusic.core.meta.AlbumKeys.syncId(artist, album)
    }
}
