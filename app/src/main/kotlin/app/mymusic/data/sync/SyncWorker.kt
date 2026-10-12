package app.mymusic.data.sync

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
import app.mymusic.subsonic.SubsonicException

/** Runs the library sync in the background; survives leaving the app and reports progress. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MyMusicApp).container
        val config = container.settings.current() ?: return Result.failure(workDataOf(KEY_ERROR to "Kein Server eingerichtet."))
        return try {
            val summary = LibrarySync(container.db, container.client(config)).run { p ->
                setProgress(workDataOf(KEY_PHASE to p.phase, KEY_DONE to p.done, KEY_TOTAL to (p.total ?: -1)))
            }
            container.settings.saveSync(summary)
            Result.success()
        } catch (e: SubsonicException) {
            Result.failure(workDataOf(KEY_ERROR to (e.message ?: "Sync fehlgeschlagen"), KEY_DETAILS to e.details))
        } catch (e: Exception) {
            Result.failure(workDataOf(KEY_ERROR to "Sync fehlgeschlagen: ${e.javaClass.simpleName}", KEY_DETAILS to e.message))
        }
    }

    companion object {
        const val UNIQUE = "library-sync"
        const val KEY_PHASE = "phase"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_ERROR = "error"
        const val KEY_DETAILS = "details"

        fun start(context: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.KEEP, req)
        }
    }
}
