package app.mymusic.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class IdHash(val id: String, val contentHash: String)

data class TrackPlays(val trackId: String, val plays: Int)

data class ArtistTrackRow(
    @Embedded val track: TrackEntity,
    val role: String,
)

@Dao
interface LibraryDao {
    @Query("SELECT id, contentHash FROM track")
    suspend fun trackHashes(): List<IdHash>

    @Upsert
    suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Query("UPDATE track SET syncGeneration = :generation, missing = 0 WHERE id IN (:ids)")
    suspend fun touchTracks(ids: List<String>, generation: Long)

    /** Everything the server did not list in this sync is marked missing (not deleted). */
    @Query("UPDATE track SET missing = (syncGeneration != :generation)")
    suspend fun markMissingTracks(generation: Long)

    @Query("SELECT COUNT(*) FROM track WHERE missing = 1")
    suspend fun missingTrackCount(): Int

    @Query("SELECT * FROM track WHERE missing = 0")
    suspend fun presentTracks(): List<TrackEntity>

    @Upsert
    suspend fun upsertAlbums(albums: List<AlbumEntity>)

    @Query("UPDATE album SET missing = (syncGeneration != :generation)")
    suspend fun markMissingAlbums(generation: Long)

    @Query("SELECT * FROM album WHERE missing = 0")
    suspend fun presentAlbums(): List<AlbumEntity>

    @Query("DELETE FROM server_artist")
    suspend fun clearServerArtists()

    @Insert
    suspend fun insertServerArtists(artists: List<ServerArtistEntity>)

    @Query("SELECT * FROM server_artist")
    suspend fun serverArtists(): List<ServerArtistEntity>

    @Query("SELECT COUNT(*) FROM track WHERE missing = 0")
    fun trackCount(): Flow<Int>

    @Query("SELECT coverArt FROM track WHERE id = :id")
    suspend fun coverArtFor(id: String): String?

    @Query("SELECT starred FROM track WHERE id = :id")
    fun starred(id: String): Flow<Boolean?>

    @Query("UPDATE track SET starred = :starred WHERE id = :id")
    suspend fun setStarred(id: String, starred: Boolean)

    @Query("SELECT id FROM track WHERE missing = 0")
    suspend fun presentTrackIds(): List<String>

    @Query("SELECT * FROM track WHERE id IN (:ids)")
    suspend fun tracksByIds(ids: List<String>): List<TrackEntity>

    @Query("SELECT DISTINCT trackId FROM track_artist WHERE artistId = :artistId AND status != 'SUGGESTED' AND role IN ('PRIMARY', 'FEATURED', 'REMIXER')")
    suspend fun trackIdsForArtist(artistId: String): List<String>

    // ---- playlists
    @Query("SELECT id, changedAt FROM playlist")
    suspend fun playlistStamps(): List<PlaylistStamp>

    @Upsert
    suspend fun upsertPlaylists(p: List<PlaylistEntity>)

    @Query("UPDATE playlist SET syncGeneration = :generation, missing = 0 WHERE id = :id")
    suspend fun touchPlaylist(id: String, generation: Long)

    /** Playlists created offline ("local:…") are not on the server yet and must not be marked missing. */
    @Query("UPDATE playlist SET missing = (syncGeneration != :generation) WHERE id NOT LIKE 'local:%'")
    suspend fun markMissingPlaylists(generation: Long)

    @Query("DELETE FROM playlist WHERE id = :id")
    suspend fun deletePlaylist(id: String)

    @Query("DELETE FROM playlist_entry WHERE playlistId = :id")
    suspend fun clearPlaylistEntries(id: String)

    @Insert
    suspend fun insertPlaylistEntries(e: List<PlaylistEntryEntity>)

    @Transaction
    suspend fun replacePlaylistEntries(id: String, entries: List<PlaylistEntryEntity>) {
        clearPlaylistEntries(id)
        insertPlaylistEntries(entries)
    }

    @Query("SELECT * FROM playlist WHERE missing = 0 ORDER BY name COLLATE NOCASE")
    fun playlists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlist WHERE id = :id")
    fun playlist(id: String): Flow<PlaylistEntity?>

    @Query("""SELECT t.* FROM playlist_entry e JOIN track t ON t.id = e.trackId
              WHERE e.playlistId = :id ORDER BY e.position""")
    fun playlistTracks(id: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM playlist WHERE missing = 0")
    suspend fun allPlaylists(): List<PlaylistEntity>

    @Query("SELECT t.* FROM playlist_entry e JOIN track t ON t.id = e.trackId WHERE e.playlistId = :id ORDER BY e.position")
    suspend fun playlistTracksOnce(id: String): List<TrackEntity>

    @Query("SELECT * FROM playlist WHERE id = :id")
    suspend fun playlistOnce(id: String): PlaylistEntity?

    @Query("SELECT trackId FROM playlist_entry WHERE playlistId = :id")
    suspend fun trackIdsForPlaylist(id: String): List<String>
}

data class PlaylistStamp(val id: String, val changedAt: String?)

@Dao
interface AlbumDao {
    @Query("SELECT * FROM album WHERE missing = 0 ORDER BY name COLLATE NOCASE")
    fun albumsByName(): Flow<List<AlbumEntity>>

    @Query("SELECT * FROM album WHERE missing = 0 ORDER BY createdAtMs DESC")
    fun albumsByAdded(): Flow<List<AlbumEntity>>

    @Query("SELECT * FROM album WHERE missing = 0 ORDER BY artistCredit COLLATE NOCASE, year, name COLLATE NOCASE")
    fun albumsByArtist(): Flow<List<AlbumEntity>>

    /** Newest releases first; albums without a year at the end (portable to old SQLite: no NULLS LAST). */
    @Query("SELECT * FROM album WHERE missing = 0 ORDER BY year IS NULL, year DESC, name COLLATE NOCASE")
    fun albumsByYear(): Flow<List<AlbumEntity>>

    @Query("SELECT * FROM album WHERE id = :id")
    fun album(id: String): Flow<AlbumEntity?>

    @Query("SELECT * FROM track WHERE albumId = :id AND missing = 0 ORDER BY discNumber, trackNumber, title")
    fun albumTracks(id: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM track WHERE albumId = :id AND missing = 0 ORDER BY discNumber, trackNumber, title")
    suspend fun albumTracksOnce(id: String): List<TrackEntity>

    @Query("SELECT * FROM album WHERE missing = 0 ORDER BY name COLLATE NOCASE LIMIT :limit OFFSET :offset")
    suspend fun albumsPage(limit: Int, offset: Int): List<AlbumEntity>

    @Query("SELECT * FROM album WHERE id = :id")
    suspend fun albumOnce(id: String): AlbumEntity?

    @Query("SELECT * FROM album WHERE id IN (:ids)")
    suspend fun albumsByIds(ids: List<String>): List<AlbumEntity>

    @Query("SELECT * FROM album WHERE missing = 0 ORDER BY createdAtMs DESC LIMIT :limit")
    fun newestAlbums(limit: Int): Flow<List<AlbumEntity>>

    @Query("SELECT id FROM track WHERE albumId = :id AND missing = 0")
    suspend fun trackIdsForAlbum(id: String): List<String>

    @Query("""SELECT a.* FROM album a JOIN album_artist aa ON aa.albumId = a.id
              WHERE aa.artistId = :artistId AND a.missing = 0 ORDER BY a.year, a.name""")
    fun albumsForArtist(artistId: String): Flow<List<AlbumEntity>>
}

@Dao
interface OfflineDao {
    @Query("SELECT * FROM offline_rule ORDER BY createdAtMs")
    fun rules(): Flow<List<OfflineRuleEntity>>

    @Query("SELECT * FROM offline_rule")
    suspend fun allRules(): List<OfflineRuleEntity>

    @Upsert
    suspend fun upsert(rule: OfflineRuleEntity)

    @Query("DELETE FROM offline_rule WHERE `key` = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM offline_rule")
    suspend fun deleteAll()
}

@Dao
abstract class DerivedDao {
    @Query("DELETE FROM artist") abstract suspend fun clearArtists()
    @Query("DELETE FROM artist_name") abstract suspend fun clearNames()
    @Query("DELETE FROM track_artist") abstract suspend fun clearTrackArtists()
    @Query("DELETE FROM album_artist") abstract suspend fun clearAlbumArtists()
    @Query("DELETE FROM artist_suggestion") abstract suspend fun clearSuggestions()

    @Insert abstract suspend fun insertArtists(rows: List<ArtistEntity>)
    @Insert abstract suspend fun insertNames(rows: List<ArtistNameEntity>)
    @Insert abstract suspend fun insertTrackArtists(rows: List<TrackArtistEntity>)
    @Insert abstract suspend fun insertAlbumArtists(rows: List<AlbumArtistEntity>)
    @Insert abstract suspend fun insertSuggestions(rows: List<SuggestionEntity>)

    /** The derived layer is replaced atomically: readers see either the old or the new view, never a mix. */
    @Transaction
    open suspend fun replaceAll(
        artists: List<ArtistEntity>,
        names: List<ArtistNameEntity>,
        trackArtists: List<TrackArtistEntity>,
        albumArtists: List<AlbumArtistEntity>,
        suggestions: List<SuggestionEntity>,
    ) {
        clearArtists(); clearNames(); clearTrackArtists(); clearAlbumArtists(); clearSuggestions()
        insertArtists(artists); insertNames(names); insertTrackArtists(trackArtists)
        insertAlbumArtists(albumArtists); insertSuggestions(suggestions)
    }

    @Query("SELECT * FROM artist WHERE primaryCount + featuredCount + remixCount + albumCount > 0 ORDER BY sortKey")
    abstract fun artists(): Flow<List<ArtistEntity>>

    @Query("""SELECT * FROM artist WHERE primaryCount + featuredCount + remixCount + albumCount > 0
              AND (:mainOnly = 0 OR primaryCount > 0 OR albumCount > 0) ORDER BY sortKey""")
    abstract fun artistsByName(mainOnly: Boolean): Flow<List<ArtistEntity>>

    @Query("""SELECT * FROM artist WHERE primaryCount + featuredCount + remixCount + albumCount > 0
              AND (:mainOnly = 0 OR primaryCount > 0 OR albumCount > 0) ORDER BY popularity DESC, sortKey""")
    abstract fun artistsByPopularity(mainOnly: Boolean): Flow<List<ArtistEntity>>

    @Query("""SELECT * FROM artist WHERE primaryCount + featuredCount + remixCount + albumCount > 0
              AND (:mainOnly = 0 OR primaryCount > 0 OR albumCount > 0) ORDER BY primaryCount + featuredCount DESC, sortKey""")
    abstract fun artistsByTrackCount(mainOnly: Boolean): Flow<List<ArtistEntity>>

    /** "Beliebt": your listens weigh most, then server plays, favourites and ratings. */
    @Query("""SELECT t.* FROM track t
              JOIN track_artist ta ON ta.trackId = t.id
              LEFT JOIN (SELECT trackId, COUNT(*) AS plays FROM listening_event WHERE skippedByUser = 0 GROUP BY trackId) e ON e.trackId = t.id
              WHERE ta.artistId = :artistId AND ta.status != 'SUGGESTED' AND t.missing = 0 AND ta.role IN ('PRIMARY', 'FEATURED')
              GROUP BY t.id
              ORDER BY (COALESCE(e.plays, 0) * 3 + COALESCE(t.playCount, 0) + t.starred * 10 + COALESCE(t.userRating, 0) * 3) DESC, t.year DESC
              LIMIT :limit""")
    abstract fun topTracksForArtist(artistId: String, limit: Int): Flow<List<TrackEntity>>

    @Query("SELECT * FROM artist WHERE id = :id")
    abstract fun artist(id: String): Flow<ArtistEntity?>

    @Query(
        """SELECT t.*, ta.role AS role FROM track t
           JOIN track_artist ta ON ta.trackId = t.id
           WHERE ta.artistId = :artistId AND ta.status != 'SUGGESTED' AND t.missing = 0
           AND ta.role IN ('PRIMARY', 'FEATURED', 'REMIXER')
           ORDER BY t.year, t.albumTitle, t.discNumber, t.trackNumber, t.title"""
    )
    abstract fun tracksForArtist(artistId: String): Flow<List<ArtistTrackRow>>

    @Query("SELECT COUNT(*) FROM artist_suggestion")
    abstract fun suggestionCount(): Flow<Int>

    @Query(
        """SELECT t.*, ta.role AS role FROM track t
           JOIN track_artist ta ON ta.trackId = t.id
           WHERE ta.artistId = :artistId AND ta.status != 'SUGGESTED' AND t.missing = 0
           AND ta.role IN ('PRIMARY', 'FEATURED', 'REMIXER')
           ORDER BY t.year, t.albumTitle, t.discNumber, t.trackNumber, t.title"""
    )
    abstract suspend fun tracksForArtistOnce(artistId: String): List<ArtistTrackRow>

    @Query("SELECT * FROM artist WHERE primaryCount + featuredCount + remixCount + albumCount > 0 ORDER BY sortKey LIMIT :limit OFFSET :offset")
    abstract suspend fun artistsPage(limit: Int, offset: Int): List<ArtistEntity>

    @Query("SELECT * FROM artist WHERE id = :id")
    abstract suspend fun artistOnce(id: String): ArtistEntity?

    @Query("SELECT a.* FROM artist a JOIN album_artist aa ON aa.artistId = a.id WHERE aa.albumId = :albumId ORDER BY a.sortKey")
    abstract fun artistsForAlbum(albumId: String): Flow<List<ArtistEntity>>

    @Query("SELECT * FROM track_artist")
    abstract suspend fun allTrackArtists(): List<TrackArtistEntity>

    @Query("SELECT * FROM artist")
    abstract suspend fun allArtists(): List<ArtistEntity>

    @Query("SELECT * FROM artist_name")
    abstract suspend fun allNames(): List<ArtistNameEntity>
}

@Dao
interface UserDao {
    @Query("SELECT * FROM artist_override ORDER BY id")
    suspend fun overrides(): List<OverrideEntity>

    @Insert
    suspend fun insertOverride(o: OverrideEntity)

    @Insert
    suspend fun insertListeningEvent(e: ListeningEventEntity)

    @Query("SELECT * FROM listening_event")
    suspend fun allListeningEvents(): List<ListeningEventEntity>

    @Insert
    suspend fun insertListeningEvents(events: List<ListeningEventEntity>)

    @Query("DELETE FROM listening_event")
    suspend fun deleteListeningEvents()

    @Query("SELECT COUNT(*) FROM listening_event")
    fun listeningEventCount(): Flow<Int>

    @Query("SELECT trackId, COUNT(*) AS plays FROM listening_event WHERE skippedByUser = 0 GROUP BY trackId")
    suspend fun playsPerTrack(): List<TrackPlays>

    /** "Zuletzt gehört": distinct tracks by most recent listen. */
    @Query("""SELECT t.* FROM track t
              JOIN (SELECT trackId, MAX(startedAtMs) AS lastPlayedMs FROM listening_event GROUP BY trackId) e ON e.trackId = t.id
              WHERE t.missing = 0 ORDER BY e.lastPlayedMs DESC LIMIT :limit""")
    fun recentlyPlayed(limit: Int): Flow<List<TrackEntity>>

    @Query("""SELECT t.* FROM track t
              JOIN (SELECT trackId, MAX(startedAtMs) AS lastPlayedMs FROM listening_event GROUP BY trackId) e ON e.trackId = t.id
              WHERE t.missing = 0 ORDER BY e.lastPlayedMs DESC LIMIT :limit""")
    suspend fun recentlyPlayedOnce(limit: Int): List<TrackEntity>
}

@Dao
interface OutboxDao {
    @Insert
    suspend fun insert(op: PendingOpEntity): Long

    @Query("SELECT * FROM pending_op ORDER BY id")
    suspend fun all(): List<PendingOpEntity>

    @Query("SELECT COUNT(*) FROM pending_op")
    fun count(): Flow<Int>

    @Query("DELETE FROM pending_op WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE pending_op SET attempts = attempts + 1, lastError = :error WHERE id = :id")
    suspend fun failed(id: Long, error: String?)
}

@Dao
interface AlbumCheckDao {
    @Upsert
    suspend fun upsert(c: AlbumCheckEntity)

    @Query("SELECT * FROM album_check")
    fun all(): Flow<List<AlbumCheckEntity>>

    @Query("SELECT albumId FROM album_check WHERE checkedAtMs > :since")
    suspend fun checkedSince(since: Long): List<String>

    @Query("SELECT albumId, coverUrl FROM album_check WHERE useMbCover = 1 AND coverUrl IS NOT NULL")
    fun coverOverrides(): Flow<List<CoverOverride>>

    @Query("UPDATE album_check SET useMbCover = :use WHERE albumId = :albumId")
    suspend fun setUseMbCover(albumId: String, use: Boolean)
}

data class CoverOverride(val albumId: String, val coverUrl: String)
