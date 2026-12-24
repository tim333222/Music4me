package app.mymusic.sync

import android.content.Context
import app.mymusic.musicbrainz.AlbumCheckWorker
import app.mymusic.playback.CoverPrefetchWorker
import app.mymusic.discover.DiscoveryWorker
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.mymusic.MyMusicApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Which networks background work may use.
 *
 * Default: only Wi-Fi (unmetered). With "Mobile Daten nutzen" switched on, everything — sync, uploads,
 * downloads, covers, the collection check, Discover — also runs over mobile data, but never while roaming.
 */
object NetPolicy {
    @Volatile var mobileData: Boolean = false
        private set

    private val _roaming = MutableStateFlow(false)
    /** True while the phone's current network is a roaming mobile network. */
    val roaming: StateFlow<Boolean> = _roaming.asStateFlow()

    /** Network rule for WorkManager jobs. NOT_ROAMING includes Wi-Fi (Wi-Fi is never roaming). */
    val networkType: NetworkType get() = if (mobileData) NetworkType.NOT_ROAMING else NetworkType.UNMETERED

    fun constraints(batteryNotLow: Boolean = false): Constraints =
        Constraints.Builder().setRequiredNetworkType(networkType).setRequiresBatteryNotLow(batteryNotLow).build()

    /** Sets the rule at start-up (no rescheduling). */
    fun init(mobile: Boolean) { mobileData = mobile }

    private var watching = false

    /** Follows roaming on the default network (used to pause downloads while roaming). */
    fun watchRoaming(context: Context, onChange: (Boolean) -> Unit) {
        if (watching) return
        watching = true
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val r = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
                    if (r != _roaming.value) { _roaming.value = r; onChange(r) }
                }
                override fun onLost(network: Network) {
                    if (_roaming.value) { _roaming.value = false; onChange(false) }
                }
            })
        }
    }

    /** Switched in the settings: store the rule and move every waiting background job onto it. */
    fun apply(context: Context, mobile: Boolean) {
        mobileData = mobile
        val app = context.applicationContext
        val c = (app as MyMusicApp).container
        HubSyncWorker.schedule(app)
        if (c.hub != null) HubSyncWorker.kick(app)
        DiscoveryWorker.schedule(app)
        val wm = WorkManager.getInstance(app)
        fun waiting(name: String) = runCatching { wm.getWorkInfosForUniqueWork(name).get() }.getOrNull()
            .orEmpty().any { it.state == WorkInfo.State.ENQUEUED }
        // Jobs that were waiting for Wi-Fi start right away when mobile data is now allowed.
        if (waiting(HubUploadWorker.NAME)) HubUploadWorker.start(app)
        if (waiting("cover-prefetch")) CoverPrefetchWorker.start(app, replace = true)
        AlbumCheckWorker.requeue(app)
    }
}
