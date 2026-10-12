package app.mymusic.download

import android.app.Notification
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Scheduler
import app.mymusic.MyMusicApp
import app.mymusic.R

/** Keeps downloads running in the background with a progress notification; resumes them when the network returns. */
@OptIn(UnstableApi::class)
class MusicDownloadService : DownloadService(
    NOTIFICATION_ID, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL, CHANNEL_ID, R.string.download_channel_name, 0,
) {
    override fun getDownloadManager(): DownloadManager = (application as MyMusicApp).container.downloads.managerOnMain()

    override fun getScheduler(): Scheduler = PlatformScheduler(this, JOB_ID)

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification =
        DownloadNotificationHelper(this, CHANNEL_ID).buildProgressNotification(
            this, android.R.drawable.stat_sys_download, null, null, downloads, notMetRequirements,
        )

    companion object {
        private const val NOTIFICATION_ID = 4711
        private const val JOB_ID = 4712
        const val CHANNEL_ID = "downloads"
    }
}
