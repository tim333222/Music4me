@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.mymusic.download

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import app.mymusic.AppContainer
import app.mymusic.data.db.OfflineRuleEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * Offline as *rules* ("whole library", "artist X", "playlist Y"), reconciled after every sync:
 * new tracks are fetched, files that changed on the server are re-fetched, tracks no rule wants any
 * more are removed. Downloads of tracks that disappeared from the server are kept.
 */
@OptIn(UnstableApi::class)
class OfflineManager(private val context: Context, private val container: AppContainer) {
    private val dao get() = container.db.offline()
    private val downloads get() = container.downloads

    suspend fun addRule(kind: String, refId: String?, label: String) {
        dao.upsert(OfflineRuleEntity(key = key(kind, refId), kind = kind, refId = refId, label = label, createdAtMs = System.currentTimeMillis()))
        reconcile()
    }

    suspend fun removeRule(key: String) {
        dao.delete(key)
        reconcile()
    }

    /** Deletes every offline copy and rule. */
    suspend fun removeAll() {
        dao.deleteAll()
        val m = downloads.manager()
        withContext(Dispatchers.Main) { m.removeAllDownloads() }
    }

    private suspend fun desiredTrackIds(): Set<String> {
        val lib = container.db.library()
        val out = HashSet<String>()
        for (r in dao.allRules()) when (r.kind) {
            LIBRARY -> out += lib.presentTrackIds()
            ARTIST -> r.refId?.let { out += lib.trackIdsForArtist(it) }
            PLAYLIST -> r.refId?.let { out += lib.trackIdsForPlaylist(it) }
            ALBUM -> r.refId?.let { out += container.db.albums().trackIdsForAlbum(it) }
        }
        return out
    }

    suspend fun reconcile(changedTrackIds: Collection<String> = emptyList()) {
        val m = downloads.manager()
        val desired = desiredTrackIds()
        val lib = container.db.library()
        val present = lib.presentTrackIds().toHashSet()
        val current = HashMap<String, Int>()
        withContext(Dispatchers.IO) {
            m.downloadIndex.getDownloads().use { c -> while (c.moveToNext()) current[c.download.request.id] = c.download.state }
        }
        val toRemove = current.keys.filter { it !in desired && it in present } // keep copies of tracks gone from the server
        val refresh = changedTrackIds.filter { it in desired && current[it] == Download.STATE_COMPLETED }
        val toAdd = desired.filter { it !in current || current[it] == Download.STATE_FAILED }
        withContext(Dispatchers.Main) {
            (toRemove + refresh).forEach { m.removeDownload(it) }
            (toAdd + refresh).forEachIndexed { i, id ->
                m.addDownload(DownloadRequest.Builder(id, AppContainer.downloadUri(id)).setCustomCacheKey(AppContainer.trackUri(id).toString()).build())
                if (i % 500 == 499) yield() // keep the UI responsive while queuing a whole library
            }
        }
        if (toAdd.isNotEmpty() || refresh.isNotEmpty()) startService()
    }

    /** Starts the foreground service if Android allows it right now; otherwise downloads continue in-process and resume via the scheduler. */
    fun startService() {
        runCatching { DownloadService.start(context, MusicDownloadService::class.java) }
    }

    companion object {
        const val LIBRARY = "LIBRARY"
        const val ARTIST = "ARTIST"
        const val PLAYLIST = "PLAYLIST"
        const val ALBUM = "ALBUM"
        fun key(kind: String, refId: String?) = if (refId == null) kind else "$kind:$refId"
    }

    /** Downloads that failed (e.g. NAS briefly unreachable) are started again. */
    suspend fun retryFailed() {
        val m = container.downloads.manager()
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            m.downloadIndex.getDownloads(Download.STATE_FAILED).use { c -> while (c.moveToNext()) m.addDownload(c.download.request) }
        }
    }
}
