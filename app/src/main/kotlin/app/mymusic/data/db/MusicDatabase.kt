package app.mymusic.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        TrackEntity::class, AlbumEntity::class, ServerArtistEntity::class,
        ArtistEntity::class, ArtistNameEntity::class, TrackArtistEntity::class, AlbumArtistEntity::class, SuggestionEntity::class,
        OverrideEntity::class, ListeningEventEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class MusicDatabase : RoomDatabase() {
    abstract fun library(): LibraryDao
    abstract fun derived(): DerivedDao
    abstract fun user(): UserDao

    companion object {
        fun create(context: Context): MusicDatabase =
            Room.databaseBuilder(context, MusicDatabase::class.java, "mymusic.db").build()
    }
}
