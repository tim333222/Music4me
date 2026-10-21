package app.mymusic.data.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mymusic.MyMusicApp
import app.mymusic.subsonic.SubsonicClient
import java.util.concurrent.TimeUnit

/**
 * Keeps two playlists on your server up to date every week: "Weekly Top Hits" and "Long Time No Hear".
 * The same playlist is updated each time (no duplicates); if it was deleted on the server, it is recreated.
 */
class WeeklyPlaylistsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MyMusicApp).container
        val prefs = container.settings.currentPrefs()
        if (!prefs.weeklyPlaylists) return Result.success()
        val config = container.settings.current() ?: return Result.success()
        return try {
            val b = container.brain.get()
            val top = b.mixes.weeklyTopHits(30)
            val ltnh = b.engine.generate(b.mixes.longTimeNoHear()).trackIds
            if (container.hub != null) {
                container.outbox.savePlaylistOnHub("weekly-top", TOP_NAME, top)
                container.outbox.savePlaylistOnHub("weekly-ltnh", LTNH_NAME, ltnh)
                container.settings.updatePrefs { it.copy(weeklyTopId = "weekly-top", weeklyLtnhId = "weekly-ltnh", weeklyUpdatedAtMs = System.currentTimeMillis()) }
                return Result.success()
            }
            val client = container.client(config)
            val topId = upsert(client, TOP_NAME, prefs.weeklyTopId, top)
            val ltnhId = upsert(client, LTNH_NAME, prefs.weeklyLtnhId, ltnh)
            container.settings.updatePrefs { it.copy(weeklyTopId = topId ?: it.weeklyTopId, weeklyLtnhId = ltnhId ?: it.weeklyLtnhId, weeklyUpdatedAtMs = System.currentTimeMillis()) }
            SyncWorker.start(applicationContext) // bring the new playlists into the library
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    private suspend fun upsert(client: SubsonicClient, name: String, existingId: String?, trackIds: List<String>): String? {
        if (trackIds.isEmpty()) return existingId
        val songs = trackIds.map { "songId" to it }
        if (existingId != null) {
            // Updating with playlistId replaces the songs; a missing playlist (deleted on the server) falls through to "create".
            if (runCatching { client.call("createPlaylist", listOf("playlistId" to existingId) + songs) }.isSuccess) return existingId
        }
        val created = client.call("createPlaylist", listOf("name" to name) + songs)
        created.optJSONObject("playlist")?.optString("id")?.takeIf { it.isNotEmpty() }?.let { return it }
        // Older servers don't return the new playlist: look it up by name.
        val all = client.call("getPlaylists").optJSONObject("playlists")?.optJSONArray("playlist") ?: return null
        return (0 until all.length()).map { all.getJSONObject(it) }.filter { it.optString("name") == name }.maxByOrNull { it.optString("created") }?.optString("id")
    }

    companion object {
        const val TOP_NAME = "MyMusic · Weekly Top Hits"
        const val LTNH_NAME = "MyMusic · Long Time No Hear"
        private const val PERIODIC = "weekly-playlists"
        private const val NOW = "weekly-playlists-now"

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) { wm.cancelUniqueWork(PERIODIC); return }
            val req = PeriodicWorkRequestBuilder<WeeklyPlaylistsWorker>(7, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<WeeklyPlaylistsWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
