@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.mymusic.download

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.scheduler.Requirements
import app.mymusic.AppContainer
import app.mymusic.subsonic.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

data class DownloadSnapshot(
    /** trackId → Media3 Download.STATE_* */
    val states: Map<String, Int> = emptyMap(),
    val bytesOnDevice: Long = 0,
) {
    val completed: Int get() = states.values.count { it == Download.STATE_COMPLETED }
    val pending: Int get() = states.values.count { it == Download.STATE_QUEUED || it == Download.STATE_DOWNLOADING || it == Download.STATE_RESTARTING }
    val failed: Int get() = states.values.count { it == Download.STATE_FAILED }
    fun isOffline(trackId: String) = states[trackId] == Download.STATE_COMPLETED
}

/**
 * One on-device store for offline music. Downloads write into it; playback reads from it first and
 * only goes to the server for what isn't there. Cache keys are the stable internal URIs
 * (mymusic://track/ID), so a download stays valid although every server URL carries a fresh token.
 */
@OptIn(UnstableApi::class)
class Downloads(private val context: Context, private val container: AppContainer) {
    private val databaseProvider = StandaloneDatabaseProvider(context)

    val cache: SimpleCache by lazy {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "offline-music")
        SimpleCache(dir, NoOpCacheEvictor(), databaseProvider) // never evicts: offline music stays until you remove it
    }

    /** Server access with the auth token added at the last moment. */
    val upstream: DataSource.Factory by lazy {
        val callFactory = object : Call.Factory {
            // Your server: pinned trust, no automatic redirects. Everything else (podcast CDNs, which redirect a lot):
            // a normal client that follows redirects.
            override fun newCall(request: Request): Call {
                val config = container.config()
                val isServer = config != null && runCatching { Uri.parse(config.baseUrl).host }.getOrNull() == request.url.host
                return if (isServer) container.http(config).newCall(request) else SubsonicClient.defaultHttp.newCall(request)
            }
        }
        // DefaultDataSource: http(s) through OkHttp, file:// for songs that are only on the phone yet.
        ResolvingDataSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(context, OkHttpDataSource.Factory(callFactory))) { spec ->
            val url = container.resolve(spec.uri) ?: throw IOException("Kein Server eingerichtet")
            spec.withUri(Uri.parse(url))
        }
    }

    /** For the player: offline copy first, server otherwise. Streaming does not fill the offline store. */
    val playbackDataSource: DataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    private val _snapshot = MutableStateFlow(DownloadSnapshot())
    val snapshot: StateFlow<DownloadSnapshot> = _snapshot.asStateFlow()

    @Volatile private var managerInstance: DownloadManager? = null

    /** The DownloadManager lives on the main thread; always obtain it there. */
    suspend fun manager(): DownloadManager = managerInstance ?: withContext(Dispatchers.Main) { managerOnMain() }

    fun managerOnMain(): DownloadManager {
        managerInstance?.let { return it }
        val m = DownloadManager(context, databaseProvider, cache, upstream, Executors.newFixedThreadPool(3))
        m.maxParallelDownloads = 3
        m.addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) {
                _snapshot.value = _snapshot.value.copy(states = _snapshot.value.states + (download.request.id to download.state), bytesOnDevice = cache.cacheSpace)
            }
            override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
                _snapshot.value = _snapshot.value.copy(states = _snapshot.value.states - download.request.id, bytesOnDevice = cache.cacheSpace)
            }
        })
        managerInstance = m
        container.appScope.launch(Dispatchers.IO) { loadIndex(m) }
        return m
    }

    private fun loadIndex(m: DownloadManager) {
        val map = HashMap<String, Int>()
        m.downloadIndex.getDownloads().use { c -> while (c.moveToNext()) map[c.download.request.id] = c.download.state }
        _snapshot.value = DownloadSnapshot(map + _snapshot.value.states, cache.cacheSpace)
    }

    @Volatile private var wifiOnly = true

    /** Wi-Fi only, or also mobile data – but while roaming only Wi-Fi (Media3 itself knows no roaming rule). */
    suspend fun setWifiOnly(wifiOnly: Boolean) {
        this.wifiOnly = wifiOnly
        val m = manager()
        app.mymusic.sync.NetPolicy.watchRoaming(context) { container.appScope.launch { setWifiOnly(this@Downloads.wifiOnly) } }
        val unmetered = wifiOnly || app.mymusic.sync.NetPolicy.roaming.value
        withContext(Dispatchers.Main) {
            m.requirements = Requirements(if (unmetered) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)
        }
    }
}
