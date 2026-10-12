package app.mymusic.data.sync

import app.mymusic.core.artist.Contributor
import app.mymusic.core.artist.CreditRole
import app.mymusic.core.artist.RawTrack
import app.mymusic.core.artist.ServerArtistRef
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.ServerArtistEntity
import app.mymusic.data.db.TrackEntity
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant

/** JSON from the Subsonic/OpenSubsonic API ↔ database rows ↔ core models. Missing fields stay null. */
object SubsonicMapping {

    private fun JSONObject.str(name: String): String? = if (has(name) && !isNull(name)) optString(name).ifEmpty { null } else null
    private fun JSONObject.int(name: String): Int? = if (has(name) && !isNull(name)) optInt(name, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE } else null
    private fun JSONObject.long(name: String): Long? = if (has(name) && !isNull(name)) optLong(name, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE } else null
    private fun date(s: String?): Long? = s?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

    fun song(o: JSONObject, generation: Long): TrackEntity {
        val genres: String? = o.optJSONArray("genres")?.let { arr ->
            JSONArray((0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.str("name") }).toString()
        } ?: o.str("genre")?.let { JSONArray(listOf(it)).toString() }
        val t = TrackEntity(
            id = o.getString("id"),
            title = o.str("title") ?: o.getString("id"),
            artistCredit = o.str("displayArtist") ?: o.str("artist"),
            albumId = o.str("albumId"),
            albumTitle = o.str("album"),
            albumArtistCredit = o.str("displayAlbumArtist"),
            artistsJson = o.optJSONArray("artists")?.toString(),
            albumArtistsJson = o.optJSONArray("albumArtists")?.toString(),
            contributorsJson = o.optJSONArray("contributors")?.toString(),
            genresJson = genres,
            durationSec = o.int("duration"),
            year = o.int("year")?.takeIf { it > 0 },
            bpm = o.int("bpm")?.takeIf { it > 0 },
            trackNumber = o.int("track"),
            discNumber = o.int("discNumber"),
            musicBrainzId = o.str("musicBrainzId"),
            coverArt = o.str("coverArt"),
            suffix = o.str("suffix"),
            bitRate = o.int("bitRate"),
            sizeBytes = o.long("size"),
            path = o.str("path"),
            playCount = o.int("playCount"),
            createdAtMs = date(o.str("created")),
            starred = o.has("starred"),
            userRating = o.int("userRating")?.takeIf { it > 0 },
            contentHash = "",
            syncGeneration = generation,
        )
        return t.copy(contentHash = hash(t))
    }

    /** Only fields that matter for the library; play counts are excluded so listening doesn't count as a change. */
    private fun hash(t: TrackEntity): String {
        val s = listOf(t.title, t.artistCredit, t.albumId, t.albumTitle, t.albumArtistCredit, t.artistsJson, t.albumArtistsJson,
            t.contributorsJson, t.genresJson, t.durationSec, t.year, t.bpm, t.trackNumber, t.discNumber, t.musicBrainzId,
            t.coverArt, t.suffix, t.bitRate, t.sizeBytes, t.path, t.starred, t.userRating).joinToString("\u001F")
        return MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun album(o: JSONObject, generation: Long) = AlbumEntity(
        id = o.getString("id"),
        name = o.str("name") ?: o.str("album") ?: o.getString("id"),
        artistCredit = o.str("displayArtist") ?: o.str("artist"),
        year = o.int("year")?.takeIf { it > 0 },
        coverArt = o.str("coverArt"),
        songCount = o.int("songCount"),
        durationSec = o.int("duration"),
        createdAtMs = date(o.str("created")),
        syncGeneration = generation,
    )

    fun playlist(o: JSONObject, generation: Long) = app.mymusic.data.db.PlaylistEntity(
        id = o.getString("id"), name = o.str("name") ?: o.getString("id"), comment = o.str("comment"),
        songCount = o.int("songCount"), durationSec = o.int("duration"), changedAt = o.str("changed"),
        coverArt = o.str("coverArt"), syncGeneration = generation,
    )

    fun artist(o: JSONObject) = ServerArtistEntity(
        id = o.getString("id"), name = o.str("name") ?: o.getString("id"),
        musicBrainzId = o.str("musicBrainzId"), albumCount = o.int("albumCount"), coverArt = o.str("coverArt"),
    )

    private fun refs(json: String?): List<ServerArtistRef> {
        if (json == null) return emptyList()
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.str("name") ?: return@mapNotNull null
            ServerArtistRef(o.str("id"), name, o.str("musicBrainzId"))
        }
    }

    private fun contributors(json: String?): List<Contributor> {
        if (json == null) return emptyList()
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val role = when (o.str("role")?.lowercase()) {
                "composer" -> CreditRole.COMPOSER
                "remixer" -> CreditRole.REMIXER
                else -> return@mapNotNull null // other roles (producer, engineer ...) are not shown yet
            }
            val a = o.optJSONObject("artist") ?: return@mapNotNull null
            val name = a.str("name") ?: return@mapNotNull null
            Contributor(role, ServerArtistRef(a.str("id"), name, a.str("musicBrainzId")), o.str("subRole"))
        }
    }

    private fun genres(json: String?): List<String> =
        json?.let { runCatching { JSONArray(it) }.getOrNull() }?.let { arr -> (0 until arr.length()).mapNotNull { arr.optString(it).ifEmpty { null } } } ?: emptyList()

    fun toRaw(t: TrackEntity, albumArtistFallback: String?) = RawTrack(
        serverId = t.id, title = t.title, artistCredit = t.artistCredit, albumId = t.albumId, albumTitle = t.albumTitle,
        albumArtistCredit = t.albumArtistCredit ?: albumArtistFallback,
        structuredArtists = refs(t.artistsJson), structuredAlbumArtists = refs(t.albumArtistsJson), contributors = contributors(t.contributorsJson),
        durationSec = t.durationSec, year = t.year, genres = genres(t.genresJson), bpm = t.bpm, trackNumber = t.trackNumber,
        discNumber = t.discNumber, musicBrainzRecordingId = t.musicBrainzId, starred = t.starred, userRating = t.userRating,
        serverPlayCount = t.playCount, createdAtEpochMs = t.createdAtMs,
    )
}
