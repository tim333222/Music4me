package app.mymusic.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// ---------------------------------------------------------------- RAW: exactly what the server said

/** A song as reported by the server. Upserted on sync; never deleted, only marked [missing]. */
@Entity(tableName = "track", indices = [Index("albumId"), Index("missing"), Index("syncGeneration")])
data class TrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artistCredit: String?,
    val albumId: String?,
    val albumTitle: String?,
    val albumArtistCredit: String?,
    /** OpenSubsonic arrays as compact JSON, parsed only when the resolver runs. */
    val artistsJson: String?,
    val albumArtistsJson: String?,
    val contributorsJson: String?,
    val genresJson: String?,
    val durationSec: Int?,
    val year: Int?,
    val bpm: Int?,
    val trackNumber: Int?,
    val discNumber: Int?,
    val musicBrainzId: String?,
    val coverArt: String?,
    val suffix: String?,
    val bitRate: Int?,
    val sizeBytes: Long?,
    val path: String?,
    val playCount: Int?,
    val createdAtMs: Long?,
    val starred: Boolean,
    val userRating: Int?,
    /** Hash of the metadata that matters; a sync only rewrites rows whose hash changed. */
    val contentHash: String,
    val syncGeneration: Long,
    /** The server no longer lists this track. Kept so history, playlists and downloads survive. */
    val missing: Boolean = false,
)

@Entity(tableName = "album", indices = [Index("missing")])
data class AlbumEntity(
    @PrimaryKey val id: String,
    val name: String,
    val artistCredit: String?,
    val year: Int?,
    val coverArt: String?,
    val songCount: Int?,
    val durationSec: Int?,
    val createdAtMs: Long?,
    val syncGeneration: Long,
    val missing: Boolean = false,
)

@Entity(tableName = "server_artist")
data class ServerArtistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val musicBrainzId: String?,
    val albumCount: Int?,
    val coverArt: String?,
)

// ---------------------------------------------------------------- DERIVED: rebuilt after every sync

@Entity(tableName = "artist", indices = [Index("sortKey")])
data class ArtistEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val sortKey: String,
    val musicBrainzId: String?,
    val primaryCount: Int,
    val featuredCount: Int,
    val remixCount: Int,
    val albumCount: Int,
    /** Server artist image if Navidrome has one, else the most used cover of the artist's own tracks (v3). */
    val coverArt: String? = null,
    /** Server plays + your own listens + favourites, for "Meistgehört" (v4). */
    @androidx.room.ColumnInfo(defaultValue = "0") val popularity: Int = 0,
)

@Entity(tableName = "artist_name", primaryKeys = ["artistId", "nameKey"], indices = [Index("nameKey")])
data class ArtistNameEntity(val artistId: String, val nameKey: String, val name: String)

@Entity(
    tableName = "track_artist",
    primaryKeys = ["trackId", "artistId", "role"],
    indices = [Index(value = ["artistId", "role", "status"]), Index("trackId")],
)
data class TrackArtistEntity(
    val trackId: String,
    val artistId: String,
    /** core.artist.CreditRole name */
    val role: String,
    val originalCredit: String,
    val parsedName: String,
    /** core.artist.EvidenceSource name */
    val source: String,
    val confidence: Double,
    /** core.artist.AssociationStatus name */
    val status: String,
)

@Entity(tableName = "album_artist", primaryKeys = ["albumId", "artistId"], indices = [Index("artistId")])
data class AlbumArtistEntity(val albumId: String, val artistId: String, val originalCredit: String, val source: String, val confidence: Double)

@Entity(tableName = "artist_suggestion")
data class SuggestionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val artistIds: String,
    val trackIds: String,
    val description: String,
    val confidence: Double,
)

// ---------------------------------------------------------------- USER: never touched by a sync

@Entity(tableName = "artist_override")
data class OverrideEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** core.artist.OverrideCodec payload */
    val payload: String,
    val createdAtMs: Long,
)

@Entity(tableName = "listening_event", indices = [Index(value = ["trackId", "startedAtMs"])])
data class ListeningEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackId: String,
    val startedAtMs: Long,
    val listenedMs: Long,
    val durationMs: Long,
    val skippedByUser: Boolean,
)

// ---------------------------------------------------------------- v2: playlists and offline rules

/** A server playlist (raw layer). Entries are replaced only when the server's "changed" stamp moves. */
@Entity(tableName = "playlist", indices = [Index("missing")])
data class PlaylistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val comment: String?,
    val songCount: Int?,
    val durationSec: Int?,
    val changedAt: String?,
    val coverArt: String?,
    val syncGeneration: Long,
    val missing: Boolean = false,
)

@Entity(tableName = "playlist_entry", primaryKeys = ["playlistId", "position"], indices = [Index("trackId")])
data class PlaylistEntryEntity(val playlistId: String, val position: Int, val trackId: String)

/** What the user wants offline (user layer). kind: LIBRARY | ARTIST | PLAYLIST. */
@Entity(tableName = "offline_rule")
data class OfflineRuleEntity(
    @PrimaryKey val key: String,
    val kind: String,
    val refId: String?,
    val label: String,
    val createdAtMs: Long,
)

// ---------------------------------------------------------------- v5: offline outbox and collection check

/**
 * A server action waiting to be sent (playlist created offline, favourite, scrobble). Kept until the server
 * confirms it, so nothing is lost while the server is unreachable.
 */
@Entity(tableName = "pending_op")
data class PendingOpEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** CREATE_PLAYLIST | STAR | UNSTAR | SCROBBLE */
    val type: String,
    /** JSON payload */
    val payload: String,
    val createdAtMs: Long,
    val attempts: Int = 0,
    val lastError: String? = null,
)

/** What MusicBrainz / Cover Art Archive know about one of your albums. */
@Entity(tableName = "album_check")
data class AlbumCheckEntity(
    @PrimaryKey val albumId: String,
    val mbReleaseId: String?,
    val mbTitle: String?,
    val mbArtist: String?,
    val mbYear: Int?,
    val mbTrackCount: Int?,
    /** Cover Art Archive front cover, if there is one. */
    val coverUrl: String?,
    val score: Double,
    val checkedAtMs: Long,
    /** The user chose to show the MusicBrainz cover instead of the server's. */
    val useMbCover: Boolean = false,
    /** v11: the checked correction for this album (track by track), as JSON — see CollectionFixer. */
    val proposalJson: String? = null,
)

// ---------------------------------------------------------------- v6: podcasts

@Entity(tableName = "podcast")
data class PodcastEntity(
    @PrimaryKey val id: String,
    val feedUrl: String,
    val title: String,
    val author: String?,
    val description: String?,
    val imageUrl: String?,
    val subscribedAtMs: Long,
    val lastRefreshMs: Long,
    /** HTTP caching: refreshes only download the feed when it changed. */
    val etag: String?,
    val lastModified: String?,
    /** Download new episodes automatically (Wi-Fi rules of the download settings apply). */
    val autoDownload: Boolean = false,
)

@Entity(tableName = "podcast_episode", indices = [Index("podcastId"), Index("publishedAtMs")])
data class EpisodeEntity(
    @PrimaryKey val id: String,
    val podcastId: String,
    val guid: String,
    val title: String,
    val description: String?,
    val audioUrl: String,
    val mimeType: String?,
    val publishedAtMs: Long?,
    val durationSec: Int?,
    val imageUrl: String?,
    /** Where you stopped listening; kept across feed refreshes. */
    val positionMs: Long = 0,
    val played: Boolean = false,
    val addedAtMs: Long,
)

// ---------------------------------------------------------------- v7: artist knowledge

/** What MusicBrainz knows about an artist, by normalised name — kept on the device, used offline by the DJ. */
@Entity(tableName = "artist_info")
data class ArtistInfoEntity(
    @PrimaryKey val nameKey: String,
    val mbid: String?,
    val name: String,
    /** ISO country of origin, e.g. "DE", "US" (null if unknown or not found). */
    val country: String?,
    val type: String?,
    val beginYear: Int?,
    /** Top MusicBrainz tags, comma separated. */
    val tags: String?,
    val checkedAtMs: Long,
)

// ---------------------------------------------------------------- v8: what you told the DJ

/** "passt" (+1) / "passt nicht" (-1) for a song, in the theme of the mix it played in (null = in general). */
@Entity(tableName = "track_feedback", indices = [Index("trackId")])
data class TrackFeedbackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackId: String,
    val value: Int,
    val context: String?,
    val atMs: Long,
)

// ---------------------------------------------------------------- v9: the app's own, corrected song data

/**
 * What the app found out about a song (via MusicBrainz) when its tags were poor — e.g. "she's so high tal bachmann"
 * → title "She's So High", artist "Tal Bachman". Applied to the library after every sync; originals are kept.
 */
@Entity(tableName = "track_meta")
data class TrackMetaEntity(
    @PrimaryKey val trackId: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    val year: Int?,
    val mbRecordingId: String?,
    val releaseGroupId: String?,
    val origTitle: String,
    val origArtist: String?,
    val confidence: Double,
    val checkedAtMs: Long,
    /** v11: corrections from a checked album (track list from MusicBrainz). */
    val trackNo: Int? = null,
    val discNo: Int? = null,
    val albumArtist: String? = null,
    /** Genres as a JSON array (only used where the song has none). */
    val genre: String? = null,
    /** v12: classical — the composer (from MusicBrainz work relations). */
    val composer: String? = null,
)

/**
 * v12: your own choice which world an album belongs to ("Klassik" or the rest). Without a row the app decides
 * from the songs. Synced to the hub (collection "world"), so every device sorts the same way.
 */
@Entity(tableName = "album_world")
data class AlbumWorldEntity(
    @PrimaryKey val albumId: String,
    val classical: Boolean,
    val atMs: Long,
)

// ---------------------------------------------------------------- v10: home sync with the MyMusic Hub

/** A local change waiting to go to the hub (newest per record; data null = deleted). */
@Entity(tableName = "sync_change", primaryKeys = ["collection", "id"])
data class SyncChangeEntity(val collection: String, val id: String, val data: String?, val updatedAt: Long)

/** A song you deleted on this device: hidden here, and its file is removed on the NAS at the next sync. */
@Entity(tableName = "deleted_track")
data class DeletedTrackEntity(@PrimaryKey val trackId: String, val path: String?, val atMs: Long)
