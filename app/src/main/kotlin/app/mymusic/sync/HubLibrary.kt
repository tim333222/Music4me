package app.mymusic.sync

import app.mymusic.AppContainer
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.data.db.TrackFile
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
        val rows = changed.map { o ->
            val path = o.getString("path")
            val old = byPath[path]
            val album = o.optString("album").ifBlank { "Unbekanntes Album" }
            val albumArtist = o.optString("albumArtist").ifBlank { o.optString("artist") }.ifBlank { null }
            TrackEntity(
                id = old?.id ?: o.getString("id"),
                title = o.optString("title").ifBlank { path.substringAfterLast('/') },
                artistCredit = o.optString("artist").ifBlank { null },
                albumId = old?.albumId ?: albumId(albumArtist, album),
                albumTitle = album, albumArtistCredit = albumArtist,
                artistsJson = null, albumArtistsJson = null, contributorsJson = null,
                genresJson = o.optString("genre").ifBlank { null }?.let { JSONArray(it.split(';', '/').map(String::trim).filter(String::isNotEmpty)).toString() },
                durationSec = o.optInt("duration").takeIf { it > 0 }, year = o.optInt("year").takeIf { it > 0 }, bpm = null,
                trackNumber = o.optInt("track").takeIf { it > 0 }, discNumber = o.optInt("disc").takeIf { it > 0 }, musicBrainzId = null,
                coverArt = if (o.optBoolean("cover")) o.getString("id") else null,
                suffix = o.optString("suffix").ifBlank { null }, bitRate = o.optInt("bitrate").takeIf { it > 0 },
                sizeBytes = o.optLong("size").takeIf { it > 0 }, path = path,
                playCount = old?.playCount, createdAtMs = old?.createdAtMs ?: o.optLong("mtime").takeIf { it > 0 } ?: gen,
                starred = old?.starred ?: false, userRating = old?.userRating,
                contentHash = "hub:${o.optLong("size")}:${o.optLong("mtime")}", syncGeneration = gen, missing = false,
            )
        }
        if (rows.isNotEmpty()) lib.upsertTracks(rows)
        if (removedHubIds.isNotEmpty()) {
            val gone = known.filter { t -> t.path?.let { idOf(it) in removedHubIds } == true }.map { it.id }
            if (gone.isNotEmpty()) lib.setMissing(gone)
        }
        // Your corrections first (e.g. an accepted album title) — the albums are built from the corrected songs.
        container.db.trackMeta().matched().forEach { m -> lib.applyMeta(m.trackId, m.title, m.artist, m.album, m.year) }
        // Albums: one row per album, its cover from the first song that has one.
        val present = lib.presentTracks()
        val albums = present.filter { it.albumId != null }.groupBy { it.albumId!! }.map { (id, ts) ->
            val first = ts.minWith(compareBy<TrackEntity>({ it.discNumber ?: 1 }, { it.trackNumber ?: 999 }))
            AlbumEntity(id, first.albumTitle ?: "Unbekanntes Album", first.albumArtistCredit ?: first.artistCredit, ts.mapNotNull { it.year }.minOrNull(),
                ts.firstNotNullOfOrNull { it.coverArt }, ts.size, ts.sumOf { it.durationSec ?: 0 }, ts.mapNotNull { it.createdAtMs }.minOrNull(), gen)
        }
        lib.upsertAlbums(albums)
        container.refreshTrackPaths()
        // NAS only from now on: once the hub's library is here, the old Navidrome login is removed.
        if (rows.isNotEmpty() && container.config() != null) container.settings.forgetServer()
        runCatching { app.mymusic.data.sync.LibrarySync(container.db, null).resolveArtists() }
        container.brain.catalogChanged()
    }

    companion object {
        /** The hub's song ID for a path (same rule as on the hub). */
        fun idOf(path: String) = MessageDigest.getInstance("SHA-1").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
        fun albumId(artist: String?, album: String) = "hub-" + idOf((artist ?: "").lowercase() + "\u0000" + album.lowercase()).take(16)
    }
}
