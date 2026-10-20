package app.mymusic.musicbrainz

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.mymusic.MyMusicApp
import app.mymusic.data.db.AlbumCheckEntity
import app.mymusic.subsonic.SubsonicClient
import kotlinx.coroutines.delay

/**
 * Checks your albums against MusicBrainz in the background, one request per second as MusicBrainz asks.
 * Runs in stages (a few hundred albums each) and continues by itself; checked albums are re-checked after 90 days.
 */
class AlbumCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MyMusicApp).container
        val mb = MusicBrainz(SubsonicClient.defaultHttp)
        val albums = container.db.library().presentAlbums()
            .filter { it.artistCredit?.let { a -> app.mymusic.core.text.TextNormalizer.matchKey(a) !in setOf("variousartists", "various", "va") } ?: true }
        val done = container.db.checks().checkedSince(System.currentTimeMillis() - 90 * 86_400_000L).toHashSet()
        val todo = albums.filter { it.id !in done }
        val batch = todo.take(BATCH)
        batch.forEachIndexed { i, a ->
            setProgress(workDataOf(KEY_DONE to albums.size - todo.size + i, KEY_TOTAL to albums.size))
            try {
                val match = mb.findRelease(a.name, a.artistCredit, a.songCount)
                delay(1100) // MusicBrainz: max. 1 request per second
                val cover = match?.let { runCatching { mb.frontCover(it.release.id) }.getOrNull() }
                container.db.checks().upsert(AlbumCheckEntity(
                    albumId = a.id, mbReleaseId = match?.release?.id, mbTitle = match?.release?.title, mbArtist = match?.release?.artist,
                    mbYear = match?.release?.year, mbTrackCount = match?.release?.trackCount, coverUrl = cover,
                    score = match?.confidence ?: 0.0, checkedAtMs = System.currentTimeMillis(),
                ))
            } catch (e: Exception) {
                return Result.retry() // network / MusicBrainz busy: continue later where we left off
            }
        }
        if (todo.size > batch.size) start(applicationContext, append = true) // next stage
        return Result.success()
    }

    companion object {
        const val NAME = "album-check"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        private const val BATCH = 300

        fun start(context: Context, append: Boolean = false) {
            val req = OneTimeWorkRequestBuilder<AlbumCheckWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, if (append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, req)
        }
    }
}
