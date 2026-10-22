package app.mymusic.data.sync

import kotlinx.coroutines.flow.first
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
        val c = (applicationContext as app.mymusic.MyMusicApp).container
        if (c.settings.hub.first() != null) {
            // NAS only: the library comes from the MyMusic Hub.
            return try { c.hubSync.syncNow(); c.offline.reconcile(); c.offline.retryFailed(); Result.success() } catch (e: Exception) { Result.retry() }
        }
        val container = (applicationContext as MyMusicApp).container
        val config = container.settings.current() ?: return Result.failure(workDataOf(KEY_ERROR to "Kein Server eingerichtet."))
        return try {
            val sync = LibrarySync(container.db, container.client(config))
            val summary = sync.run { p ->
                setProgress(workDataOf(KEY_PHASE to p.phase, KEY_DONE to p.done, KEY_TOTAL to (p.total ?: -1)))
            }
            container.settings.saveSync(summary)
            container.settings.setDerivedVersion(LibrarySync.DERIVED_VERSION)
            container.brain.catalogChanged()
            // Bring offline copies up to date: new tracks of offline rules, refreshed files, removed entries.
            setProgress(workDataOf(KEY_PHASE to "Offline-Musik wird abgeglichen", KEY_DONE to 0, KEY_TOTAL to -1))
            container.offline.reconcile(sync.changedExistingTrackIds)
            app.mymusic.data.outbox.OutboxWorker.kick(applicationContext) // the server is reachable: send waiting actions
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

        private const val PERIODIC = "library-sync-periodic"

        /** Background refresh every [hours] (0 = off). Runs only on unmetered networks while not low on battery. */
        fun schedule(context: Context, hours: Int) {
            val wm = WorkManager.getInstance(context)
            if (hours <= 0) { wm.cancelUniqueWork(PERIODIC); return }
            val req = androidx.work.PeriodicWorkRequestBuilder<SyncWorker>(hours.toLong(), java.util.concurrent.TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build())
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC, androidx.work.ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun start(context: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.KEEP, req)
        }
    }
}
