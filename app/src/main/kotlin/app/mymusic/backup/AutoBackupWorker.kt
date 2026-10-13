package app.mymusic.backup

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mymusic.MyMusicApp
import java.util.concurrent.TimeUnit

/** Writes a backup to the user's chosen folder on a schedule (daily or weekly). */
class AutoBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MyMusicApp).container
        val prefs = container.settings.currentPrefs()
        val folder = prefs.autoBackupFolder ?: return Result.success()
        return try {
            container.backup.exportToFolder(Uri.parse(folder))
            container.settings.updatePrefs { it.copy(lastBackupAtMs = System.currentTimeMillis(), lastBackupError = null) }
            Result.success()
        } catch (e: Exception) {
            container.settings.updatePrefs { it.copy(lastBackupError = e.message ?: e.javaClass.simpleName) }
            Result.retry()
        }
    }

    companion object {
        private const val NAME = "auto-backup"
        fun schedule(context: Context, mode: String) {
            val wm = WorkManager.getInstance(context)
            val days = when (mode) { "daily" -> 1L; "weekly" -> 7L; else -> 0L }
            if (days == 0L) { wm.cancelUniqueWork(NAME); return }
            val req = PeriodicWorkRequestBuilder<AutoBackupWorker>(days, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
