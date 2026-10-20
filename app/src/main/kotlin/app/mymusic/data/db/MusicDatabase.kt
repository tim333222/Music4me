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
    ],
    version = 5,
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

        fun create(context: Context): MusicDatabase =
            Room.databaseBuilder(context, MusicDatabase::class.java, "mymusic.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .build()
    }
}
