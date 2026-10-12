package app.mymusic.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class IdHash(val id: String, val contentHash: String)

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
}

@Dao
interface UserDao {
    @Query("SELECT * FROM artist_override ORDER BY id")
    suspend fun overrides(): List<OverrideEntity>

    @Insert
    suspend fun insertOverride(o: OverrideEntity)

    @Insert
    suspend fun insertListeningEvent(e: ListeningEventEntity)
}
