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


/** Largest JSON kept in one row (a cursor window holds 2 MB; one oversized row used to crash every list). */
const val MAX_JSON = 400000
/**
 * Album check columns for lists: WITHOUT the proposal. Rows of very different size (a few bytes vs. a big proposal)
 * make Android's cursor window skip rows ("Couldn't read row 820") — so lists never carry proposals; they are read
 * one album at a time ([AlbumCheckDao.proposal], [withProposals]).
 */
const val CHECK_COLS = "albumId, mbReleaseId, mbTitle, mbArtist, mbYear, mbTrackCount, coverUrl, score, checkedAtMs, useMbCover, NULL AS proposalJson"
/** One album's full row (single rows always fit). */
const val CHECK_COLS_FULL = "albumId, mbReleaseId, mbTitle, mbArtist, mbYear, mbTrackCount, coverUrl, score, checkedAtMs, useMbCover, " +
    "CASE WHEN length(proposalJson) > $MAX_JSON THEN NULL ELSE proposalJson END AS proposalJson"

/** Rows of a list with their proposals, each read on its own. */
suspend fun AlbumCheckDao.withProposals(rows: List<AlbumCheckEntity>): List<AlbumCheckEntity> {
    val has = idsWithProposal().toHashSet()
    return rows.map { r -> if (r.albumId in has) r.copy(proposalJson = proposal(r.albumId)) else r }
}

/** Every album check including its proposal. */
suspend fun AlbumCheckDao.allFull(): List<AlbumCheckEntity> = withProposals(allOnce())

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

    /** The album's cover first (the same picture everywhere, already stored for the album grid), then the song's own. */
    @Query("""SELECT COALESCE((SELECT c.coverUrl FROM album_check c WHERE c.albumId = t.albumId AND c.useMbCover = 1 AND c.coverUrl IS NOT NULL),
              a.coverArt, t.coverArt) FROM track t LEFT JOIN album a ON a.id = t.albumId WHERE t.id = :id""")
    suspend fun coverArtFor(id: String): String?

    /** Every album cover in the library (for storing them on the phone in advance). */
    @Query("SELECT DISTINCT coverArt FROM album WHERE coverArt IS NOT NULL AND missing = 0")
    suspend fun allCoverIds(): List<String>

    /** "Lieblingssongs": everything you hearted. */
    @Query("SELECT * FROM track WHERE starred = 1 AND missing = 0 ORDER BY artistCredit COLLATE NOCASE, albumTitle COLLATE NOCASE, trackNumber")
    fun starredTracks(): Flow<List<TrackEntity>>

    /** A file path of the album (Navidrome reports the real one when "Report Real Path" is on). */
    @Query("SELECT path FROM track WHERE albumId = :albumId AND path IS NOT NULL AND missing = 0 LIMIT 1")
    suspend fun anyPathForAlbum(albumId: String): String?

    @Query("SELECT id, title, artistCredit, albumTitle, durationSec FROM track WHERE missing = 0")
    suspend fun trackBasics(): List<TrackBasic>

    /** Puts corrected data into the library; a corrected artist also replaces the server's structured artist list. */
    @Query("""UPDATE track SET title = COALESCE(:title, title), artistCredit = COALESCE(:artist, artistCredit),
              artistsJson = CASE WHEN :artist IS NULL THEN artistsJson ELSE NULL END,
              albumTitle = COALESCE(:album, albumTitle), year = COALESCE(:year, year) WHERE id = :id""")
    suspend fun applyMeta(id: String, title: String?, artist: String?, album: String?, year: Int?)

    /** The rest of a checked correction: track/disc number, album artist, genres (only where the song has none). */
    @Query("""UPDATE track SET trackNumber = COALESCE(:trackNo, trackNumber), discNumber = COALESCE(:disc, discNumber),
              albumArtistCredit = COALESCE(:albumArtist, albumArtistCredit), albumArtistsJson = CASE WHEN :albumArtist IS NULL THEN albumArtistsJson ELSE NULL END,
              genresJson = COALESCE(genresJson, :genres), contributorsJson = COALESCE(:contributors, contributorsJson) WHERE id = :id""")
    suspend fun applyMetaExtra(id: String, trackNo: Int?, disc: Int?, albumArtist: String?, genres: String?, contributors: String? = null)

    /** Undo: the song's own values again. */
    @Query("""UPDATE track SET title = :title, artistCredit = :artist, artistsJson = NULL, trackNumber = :trackNo, discNumber = :disc,
              albumTitle = COALESCE(:album, albumTitle), albumArtistCredit = :albumArtist, year = :year,
              contributorsJson = CASE WHEN :restoreContributors THEN :contributors ELSE contributorsJson END WHERE id = :id""")
    suspend fun restoreMeta(id: String, title: String, artist: String?, trackNo: Int?, disc: Int?, album: String?, albumArtist: String?, year: Int?,
                            restoreContributors: Boolean = false, contributors: String? = null)

    @Query("SELECT * FROM track WHERE starred = 1 AND missing = 0 ORDER BY artistCredit COLLATE NOCASE, albumTitle COLLATE NOCASE, trackNumber")
    suspend fun starredTracksOnce(): List<TrackEntity>

    @Query("UPDATE track SET missing = 1 WHERE id IN (SELECT trackId FROM deleted_track)")
    suspend fun hideDeleted()

    @Query("SELECT * FROM track")
    suspend fun allTracks(): List<TrackEntity>

    @Query("UPDATE track SET albumId = :albumId WHERE id = :id")
    suspend fun setAlbumId(id: String, albumId: String)

    /** Albums no present song belongs to anymore (old IDs, deleted music) are hidden. */
    @Query("UPDATE album SET missing = 1 WHERE missing = 0 AND id NOT IN (SELECT DISTINCT albumId FROM track WHERE missing = 0 AND albumId IS NOT NULL)")
    suspend fun hideAlbumsWithoutSongs()

    @Query("SELECT * FROM track WHERE albumId = :albumId AND missing = 0")
    suspend fun albumTracksOnce(albumId: String): List<TrackEntity>

    /** Your accepted MusicBrainz data for an album (title, year). */
    @Query("UPDATE album SET name = COALESCE(:name, name), year = COALESCE(:year, year) WHERE id = :id")
    suspend fun correctAlbum(id: String, name: String?, year: Int?)

    @Query("SELECT * FROM track WHERE missing = 0 ORDER BY createdAtMs DESC")
    fun songsByAdded(): Flow<List<TrackEntity>>
    @Query("SELECT * FROM track WHERE missing = 0 ORDER BY title COLLATE NOCASE")
    fun songsByTitle(): Flow<List<TrackEntity>>
    @Query("SELECT * FROM track WHERE missing = 0 ORDER BY artistCredit COLLATE NOCASE, albumTitle COLLATE NOCASE, discNumber, trackNumber")
    fun songsByArtist(): Flow<List<TrackEntity>>
    @Query("SELECT * FROM track WHERE missing = 0 ORDER BY albumTitle COLLATE NOCASE, discNumber, trackNumber")
    fun songsByAlbum(): Flow<List<TrackEntity>>
    @Query("SELECT t.* FROM track t LEFT JOIN (SELECT trackId, COUNT(*) AS n FROM listening_event WHERE skippedByUser = 0 GROUP BY trackId) l ON l.trackId = t.id WHERE t.missing = 0 ORDER BY COALESCE(l.n, 0) DESC, t.title COLLATE NOCASE")
    fun songsByPlays(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM playlist WHERE missing = 0")
    suspend fun playlistsOnce(): List<PlaylistEntity>

    @Query("SELECT trackId FROM playlist_entry WHERE playlistId = :id ORDER BY position")
    suspend fun playlistTrackIds(id: String): List<String>

    @Query("UPDATE track SET missing = 1 WHERE id IN (:ids)")
    suspend fun setMissing(ids: List<String>)

    @Query("SELECT id, path FROM track WHERE missing = 0 AND path IS NOT NULL")
    suspend fun trackPaths(): List<TrackPath>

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

    @Query("SELECT * FROM track WHERE albumId = :id AND missing = 0 ORDER BY COALESCE(discNumber, 1), COALESCE(trackNumber, 9999), title COLLATE NOCASE")
    fun albumTracks(id: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM track WHERE albumId = :id AND missing = 0 ORDER BY COALESCE(discNumber, 1), COALESCE(trackNumber, 9999), title COLLATE NOCASE")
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

    /** "Erscheint auf": other artists' albums and compilations with songs by (or with) this artist. */
    @Query("""SELECT DISTINCT a.* FROM album a JOIN track t ON t.albumId = a.id JOIN track_artist ta ON ta.trackId = t.id
              WHERE ta.artistId = :artistId AND ta.status != 'SUGGESTED' AND a.missing = 0 AND t.missing = 0
                AND a.id NOT IN (SELECT albumId FROM album_artist WHERE artistId = :artistId)
              ORDER BY a.year DESC, a.name""")
    fun appearsOn(artistId: String): Flow<List<AlbumEntity>>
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

    /** Main artists, most present first (for building artist knowledge). */
    @Query("SELECT * FROM artist WHERE primaryCount + albumCount > 0 ORDER BY primaryCount + albumCount DESC")
    abstract suspend fun mainArtistsByPresence(): List<ArtistEntity>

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

    @Query("SELECT COUNT(*) FROM listening_event WHERE trackId = :trackId AND startedAtMs = :startedAtMs")
    suspend fun listeningExists(trackId: String, startedAtMs: Long): Int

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

    @Query("SELECT $CHECK_COLS FROM album_check")
    fun all(): Flow<List<AlbumCheckEntity>>

    @Query("UPDATE album_check SET useMbCover = 1 WHERE coverUrl IS NOT NULL AND albumId IN (:ids)")
    suspend fun useMbCoverFor(ids: List<String>)

    /** Everything is checked again with the track-list matcher (your cover choices stay). */
    /** Proposals of absurd size (a "folder album" with thousands of songs) are dropped so no list can overflow. */
    @Query("UPDATE album_check SET proposalJson = NULL WHERE length(proposalJson) > $MAX_JSON")
    suspend fun dropHugeProposals()

    @Query("UPDATE album_check SET checkedAtMs = 0 WHERE proposalJson IS NULL")
    suspend fun recheckAll()

    @Query("UPDATE album_check SET proposalJson = :json WHERE albumId = :albumId")
    suspend fun setProposal(albumId: String, json: String?)

    @Query("SELECT DISTINCT coverUrl FROM album_check WHERE useMbCover = 1 AND coverUrl IS NOT NULL")
    suspend fun chosenCoverUrls(): List<String>

    @Query("SELECT $CHECK_COLS FROM album_check WHERE mbReleaseId IS NOT NULL AND coverUrl IS NULL")
    suspend fun matchedWithoutCover(): List<AlbumCheckEntity>

    @Query("UPDATE album_check SET coverUrl = :url WHERE albumId = :albumId")
    suspend fun setCover(albumId: String, url: String)

    @Query("DELETE FROM album_check WHERE mbReleaseId IS NULL")
    suspend fun clearUnmatched()

    @Query("SELECT CASE WHEN length(proposalJson) > $MAX_JSON THEN NULL ELSE proposalJson END FROM album_check WHERE albumId = :id")
    suspend fun proposal(id: String): String?

    @Query("SELECT albumId FROM album_check WHERE proposalJson IS NOT NULL AND length(proposalJson) <= $MAX_JSON")
    suspend fun idsWithProposal(): List<String>

    @Query("SELECT $CHECK_COLS_FULL FROM album_check WHERE albumId = :id")
    suspend fun get(id: String): AlbumCheckEntity?

    @Query("DELETE FROM album_check WHERE albumId = :id")
    suspend fun deleteFor(id: String)

    @Query("SELECT $CHECK_COLS FROM album_check")
    suspend fun allOnce(): List<AlbumCheckEntity>

    @Query("SELECT albumId FROM album_check WHERE checkedAtMs > :since")
    suspend fun checkedSince(since: Long): List<String>

    @Query("SELECT albumId, coverUrl FROM album_check WHERE useMbCover = 1 AND coverUrl IS NOT NULL")
    fun coverOverrides(): Flow<List<CoverOverride>>

    @Query("UPDATE album_check SET useMbCover = :use WHERE albumId = :albumId")
    suspend fun setUseMbCover(albumId: String, use: Boolean)

    @Query("UPDATE album_check SET useMbCover = :use WHERE coverUrl IS NOT NULL AND mbReleaseId IS NOT NULL")
    suspend fun setUseMbCoverForAll(use: Boolean)
}

data class CoverOverride(val albumId: String, val coverUrl: String)

data class EpisodeRow(
    @Embedded val episode: EpisodeEntity,
    val podcastTitle: String,
    val podcastImage: String?,
)

data class PodcastCount(val podcastId: String, val n: Int)

@Dao
interface PodcastDao {
    @Upsert
    suspend fun upsertPodcast(p: PodcastEntity)

    @Query("SELECT * FROM podcast ORDER BY title COLLATE NOCASE")
    fun podcasts(): Flow<List<PodcastEntity>>

    @Query("SELECT * FROM podcast")
    suspend fun allPodcasts(): List<PodcastEntity>

    @Query("SELECT * FROM podcast WHERE id = :id")
    fun podcast(id: String): Flow<PodcastEntity?>

    @Query("SELECT * FROM podcast WHERE id = :id")
    suspend fun podcastOnce(id: String): PodcastEntity?

    @Query("DELETE FROM podcast WHERE id = :id")
    suspend fun deletePodcast(id: String)

    @Query("DELETE FROM podcast_episode WHERE podcastId = :podcastId")
    suspend fun deleteEpisodes(podcastId: String)

    /** New episodes are added; existing ones keep their listening progress. */
    @Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    suspend fun insertEpisodes(e: List<EpisodeEntity>)

    @Query("SELECT * FROM podcast_episode WHERE podcastId = :podcastId ORDER BY publishedAtMs DESC")
    fun episodes(podcastId: String): Flow<List<EpisodeEntity>>

    @Query("""SELECT e.*, p.title AS podcastTitle, p.imageUrl AS podcastImage FROM podcast_episode e
              JOIN podcast p ON p.id = e.podcastId WHERE e.played = 0 ORDER BY e.publishedAtMs DESC LIMIT :limit""")
    fun newEpisodes(limit: Int): Flow<List<EpisodeRow>>

    @Query("""SELECT e.*, p.title AS podcastTitle, p.imageUrl AS podcastImage FROM podcast_episode e
              JOIN podcast p ON p.id = e.podcastId WHERE e.played = 0 ORDER BY e.publishedAtMs DESC LIMIT :limit""")
    suspend fun newEpisodesOnce(limit: Int): List<EpisodeRow>

    @Query("""SELECT e.*, p.title AS podcastTitle, p.imageUrl AS podcastImage FROM podcast_episode e
              JOIN podcast p ON p.id = e.podcastId WHERE e.podcastId = :podcastId ORDER BY e.publishedAtMs DESC LIMIT :limit""")
    suspend fun episodesOnce(podcastId: String, limit: Int): List<EpisodeRow>

    /** Episodes you started but didn't finish — shown first, like "Weiterhören". */
    @Query("""SELECT e.*, p.title AS podcastTitle, p.imageUrl AS podcastImage FROM podcast_episode e
              JOIN podcast p ON p.id = e.podcastId WHERE e.played = 0 AND e.positionMs > 0 ORDER BY e.publishedAtMs DESC LIMIT :limit""")
    fun inProgress(limit: Int): Flow<List<EpisodeRow>>

    @Query("SELECT podcastId, COUNT(*) AS n FROM podcast_episode WHERE played = 0 GROUP BY podcastId")
    fun unplayedCounts(): Flow<List<PodcastCount>>

    @Query("""SELECT e.*, p.title AS podcastTitle, p.imageUrl AS podcastImage FROM podcast_episode e
              JOIN podcast p ON p.id = e.podcastId WHERE e.id IN (:ids)""")
    suspend fun episodeRows(ids: List<String>): List<EpisodeRow>

    @Query("UPDATE podcast_episode SET positionMs = :positionMs WHERE id = :id")
    suspend fun setProgress(id: String, positionMs: Long)

    @Query("UPDATE podcast_episode SET played = :played, positionMs = 0 WHERE id = :id")
    suspend fun setPlayed(id: String, played: Boolean)

    @Query("UPDATE podcast SET autoDownload = :on WHERE id = :id")
    suspend fun setAutoDownload(id: String, on: Boolean)

    @Query("SELECT * FROM podcast_episode WHERE played = 1 OR positionMs > 0")
    suspend fun progressed(): List<EpisodeEntity>

    @Query("SELECT * FROM podcast_episode WHERE podcastId = :podcastId AND played = 0 ORDER BY publishedAtMs DESC LIMIT :n")
    suspend fun latestUnplayed(podcastId: String, n: Int): List<EpisodeEntity>
}

data class NameCountry(val nameKey: String, val country: String)
data class ArtistKnowledge(val nameKey: String, val country: String?, val tags: String?)

@Dao
interface ArtistInfoDao {
    @Upsert
    suspend fun upsert(a: ArtistInfoEntity)

    @Query("SELECT nameKey, country FROM artist_info WHERE country IS NOT NULL")
    suspend fun countries(): List<NameCountry>

    @Query("SELECT nameKey FROM artist_info WHERE checkedAtMs > :since")
    suspend fun knownSince(since: Long): List<String>

    @Query("SELECT * FROM artist_info")
    suspend fun allOnce(): List<ArtistInfoEntity>

    @Query("SELECT nameKey, country, tags FROM artist_info")
    suspend fun knowledge(): List<ArtistKnowledge>

    @Query("SELECT COUNT(*) FROM artist_info WHERE country IS NOT NULL")
    fun knownCount(): Flow<Int>
}

@Dao
interface FeedbackDao {
    @Insert
    suspend fun insert(f: TrackFeedbackEntity)

    @Query("SELECT * FROM track_feedback ORDER BY atMs")
    suspend fun all(): List<TrackFeedbackEntity>

    @Query("SELECT COUNT(*) FROM track_feedback")
    fun count(): Flow<Int>

    @Query("SELECT value FROM track_feedback WHERE trackId = :trackId AND ((:context IS NULL AND context IS NULL) OR context = :context) ORDER BY atMs DESC LIMIT 1")
    suspend fun latest(trackId: String, context: String?): Int?

    @Query("SELECT COUNT(*) FROM track_feedback WHERE trackId = :trackId AND atMs = :atMs")
    suspend fun existsAt(trackId: String, atMs: Long): Int

    @Query("DELETE FROM track_feedback")
    suspend fun clear()
}

data class TrackBasic(val id: String, val title: String, val artistCredit: String?, val albumTitle: String?, val durationSec: Int?)

@Dao
interface WorldDao {
    @Query("SELECT * FROM album_world")
    fun all(): Flow<List<AlbumWorldEntity>>

    @Query("SELECT * FROM album_world")
    suspend fun allOnce(): List<AlbumWorldEntity>

    @Upsert
    suspend fun upsert(w: AlbumWorldEntity)

    @Query("DELETE FROM album_world WHERE albumId = :albumId")
    suspend fun delete(albumId: String)
}

@Dao
interface TrackMetaDao {
    @Upsert
    suspend fun upsert(m: TrackMetaEntity)

    @Query("DELETE FROM track_meta WHERE trackId IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("SELECT trackId FROM track_meta WHERE checkedAtMs > :since")
    suspend fun checkedSince(since: Long): List<String>

    @Query("SELECT * FROM track_meta WHERE trackId = :id")
    suspend fun get(id: String): TrackMetaEntity?

    @Query("SELECT * FROM track_meta WHERE mbRecordingId IS NOT NULL")
    suspend fun matched(): List<TrackMetaEntity>

    @Query("SELECT COUNT(*) FROM track_meta WHERE mbRecordingId IS NOT NULL")
    fun matchedCount(): Flow<Int>

    @Query("SELECT * FROM track_meta WHERE mbRecordingId IS NOT NULL ORDER BY checkedAtMs DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<TrackMetaEntity>>
}

data class TrackFile(val id: String, val path: String?, val title: String, val artistCredit: String?, val albumTitle: String?,
                     val trackNumber: Int?, val suffix: String?, val sizeBytes: Long?)

@Dao
interface SyncDao {
    @Upsert
    suspend fun put(c: SyncChangeEntity)

    @Query("DELETE FROM sync_change WHERE length(data) > $MAX_JSON")
    suspend fun dropHuge()

    /** Keys only (rows differ wildly in size — see CHECK_COLS); the data is read one change at a time. */
    @Query("SELECT collection, id, NULL AS data, updatedAt FROM sync_change ORDER BY updatedAt LIMIT :limit")
    suspend fun pendingKeys(limit: Int): List<SyncChangeEntity>

    @Query("SELECT data FROM sync_change WHERE collection = :collection AND id = :id AND updatedAt = :updatedAt")
    suspend fun dataOf(collection: String, id: String, updatedAt: Long): String?

    @Query("SELECT * FROM sync_change ORDER BY updatedAt LIMIT :limit")
    suspend fun pending(limit: Int): List<SyncChangeEntity>

    @Query("DELETE FROM sync_change WHERE collection = :collection AND id = :id AND updatedAt = :updatedAt")
    suspend fun sent(collection: String, id: String, updatedAt: Long)

    @Query("SELECT COUNT(*) FROM sync_change")
    fun pendingCount(): Flow<Int>

    @Upsert
    suspend fun markDeleted(d: DeletedTrackEntity)

    @Query("SELECT trackId FROM deleted_track")
    suspend fun deletedIds(): List<String>

    @Query("SELECT id, path, title, artistCredit, albumTitle, trackNumber, suffix, sizeBytes FROM track WHERE missing = 0")
    suspend fun files(): List<TrackFile>
}

data class TrackPath(val id: String, val path: String)
