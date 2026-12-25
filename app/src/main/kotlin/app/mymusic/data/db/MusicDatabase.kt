package app.mymusic.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TrackEntity::class, AlbumEntity::class, ServerArtistEntity::class,
        ArtistEntity::class, ArtistNameEntity::class, TrackArtistEntity::class, AlbumArtistEntity::class, SuggestionEntity::class,
        OverrideEntity::class, ListeningEventEntity::class,
        PlaylistEntity::class, PlaylistEntryEntity::class, OfflineRuleEntity::class,
        PendingOpEntity::class, AlbumCheckEntity::class,
        PodcastEntity::class, EpisodeEntity::class,
        ArtistInfoEntity::class,
        TrackFeedbackEntity::class,
        TrackMetaEntity::class,
        SyncChangeEntity::class, DeletedTrackEntity::class,
        AlbumWorldEntity::class,
    ],
    version = 12,
    exportSchema = true,
)
abstract class MusicDatabase : RoomDatabase() {
    abstract fun library(): LibraryDao
    abstract fun derived(): DerivedDao
    abstract fun user(): UserDao
    abstract fun offline(): OfflineDao
    abstract fun albums(): AlbumDao
    abstract fun outbox(): OutboxDao
    abstract fun checks(): AlbumCheckDao
    abstract fun podcasts(): PodcastDao
    abstract fun artistInfo(): ArtistInfoDao
    abstract fun feedback(): FeedbackDao
    abstract fun trackMeta(): TrackMetaDao
    abstract fun sync(): SyncDao
    abstract fun world(): WorldDao

    companion object {
        /** v1 → v2: playlists and offline rules. Additive only; no existing data is touched. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlist` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `comment` TEXT, " +
                        "`songCount` INTEGER, `durationSec` INTEGER, `changedAt` TEXT, `coverArt` TEXT, " +
                        "`syncGeneration` INTEGER NOT NULL, `missing` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_missing` ON `playlist` (`missing`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlist_entry` (`playlistId` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                        "`trackId` TEXT NOT NULL, PRIMARY KEY(`playlistId`, `position`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_entry_trackId` ON `playlist_entry` (`trackId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `offline_rule` (`key` TEXT NOT NULL, `kind` TEXT NOT NULL, `refId` TEXT, " +
                        "`label` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL, PRIMARY KEY(`key`))"
                )
            }
        }

        /** v2 → v3: artist images. Additive column on a derived table. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `artist` ADD COLUMN `coverArt` TEXT")
            }
        }

        /** v3 → v4: artist popularity for smarter sorting. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `artist` ADD COLUMN `popularity` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v4 → v5: offline outbox and MusicBrainz collection check. Additive only. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pending_op` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `type` TEXT NOT NULL, " +
                        "`payload` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL, `attempts` INTEGER NOT NULL, `lastError` TEXT)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `album_check` (`albumId` TEXT NOT NULL, `mbReleaseId` TEXT, `mbTitle` TEXT, `mbArtist` TEXT, " +
                        "`mbYear` INTEGER, `mbTrackCount` INTEGER, `coverUrl` TEXT, `score` REAL NOT NULL, `checkedAtMs` INTEGER NOT NULL, " +
                        "`useMbCover` INTEGER NOT NULL, PRIMARY KEY(`albumId`))"
                )
            }
        }

        /** v5 → v6: podcasts. Additive only. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `podcast` (`id` TEXT NOT NULL, `feedUrl` TEXT NOT NULL, `title` TEXT NOT NULL, `author` TEXT, " +
                        "`description` TEXT, `imageUrl` TEXT, `subscribedAtMs` INTEGER NOT NULL, `lastRefreshMs` INTEGER NOT NULL, `etag` TEXT, " +
                        "`lastModified` TEXT, `autoDownload` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `podcast_episode` (`id` TEXT NOT NULL, `podcastId` TEXT NOT NULL, `guid` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, `description` TEXT, `audioUrl` TEXT NOT NULL, `mimeType` TEXT, `publishedAtMs` INTEGER, " +
                        "`durationSec` INTEGER, `imageUrl` TEXT, `positionMs` INTEGER NOT NULL, `played` INTEGER NOT NULL, " +
                        "`addedAtMs` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_podcast_episode_podcastId` ON `podcast_episode` (`podcastId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_podcast_episode_publishedAtMs` ON `podcast_episode` (`publishedAtMs`)")
            }
        }

        /** v6 → v7: artist knowledge from MusicBrainz. Additive only. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `artist_info` (`nameKey` TEXT NOT NULL, `mbid` TEXT, `name` TEXT NOT NULL, `country` TEXT, " +
                        "`type` TEXT, `beginYear` INTEGER, `tags` TEXT, `checkedAtMs` INTEGER NOT NULL, PRIMARY KEY(`nameKey`))"
                )
            }
        }

        /** v7 → v8: your ratings ("passt" / "passt nicht"). Additive only. */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `track_feedback` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackId` TEXT NOT NULL, " +
                        "`value` INTEGER NOT NULL, `context` TEXT, `atMs` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_feedback_trackId` ON `track_feedback` (`trackId`)")
            }
        }

        /** v8 → v9: corrected song data (title/artist identified via MusicBrainz). Additive only. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `track_meta` (`trackId` TEXT NOT NULL, `title` TEXT, `artist` TEXT, `album` TEXT, `year` INTEGER, " +
                        "`mbRecordingId` TEXT, `releaseGroupId` TEXT, `origTitle` TEXT NOT NULL, `origArtist` TEXT, `confidence` REAL NOT NULL, " +
                        "`checkedAtMs` INTEGER NOT NULL, PRIMARY KEY(`trackId`))"
                )
            }
        }

        /** v9 → v10: home sync (pending changes, deleted songs). Additive only. */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `sync_change` (`collection` TEXT NOT NULL, `id` TEXT NOT NULL, `data` TEXT, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`collection`, `id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `deleted_track` (`trackId` TEXT NOT NULL, `path` TEXT, `atMs` INTEGER NOT NULL, PRIMARY KEY(`trackId`))")
            }
        }

        /** v10 → v11: checked album corrections (track numbers, album artist, genres). Additive only. */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `album_check` ADD COLUMN `proposalJson` TEXT")
                db.execSQL("ALTER TABLE `track_meta` ADD COLUMN `trackNo` INTEGER")
                db.execSQL("ALTER TABLE `track_meta` ADD COLUMN `discNo` INTEGER")
                db.execSQL("ALTER TABLE `track_meta` ADD COLUMN `albumArtist` TEXT")
                db.execSQL("ALTER TABLE `track_meta` ADD COLUMN `genre` TEXT")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `track_meta` ADD COLUMN `composer` TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS `album_world` (`albumId` TEXT NOT NULL, `classical` INTEGER NOT NULL, `atMs` INTEGER NOT NULL, PRIMARY KEY(`albumId`))")
            }
        }

        fun create(context: Context): MusicDatabase =
            Room.databaseBuilder(context, MusicDatabase::class.java, "mymusic.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12)
                .build()
    }
}
