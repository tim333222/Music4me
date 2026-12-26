package app.mymusic

import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.first
import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import android.content.Context
import android.net.Uri
import app.mymusic.core.subsonic.Credentials
import app.mymusic.core.subsonic.ServerEndpoint
import app.mymusic.core.subsonic.SubsonicRequestBuilder
import app.mymusic.data.db.MusicDatabase
import app.mymusic.data.settings.ServerConfig
import app.mymusic.data.settings.ServerSettings
import app.mymusic.subsonic.SubsonicClient
import app.mymusic.subsonic.TlsTrust
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient

class MyMusicApp : Application(), SingletonImageLoader.Factory {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        app.mymusic.diagnostics.CrashReporter.install(this)
    }

    /** Covers load through the same client as the player (incl. an approved self-signed certificate). */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = {
                    container.config()?.let { container.http(it) } ?: SubsonicClient.defaultHttp
                }))
            }
            .build()
}

/** Simple manual dependency container: one database, one settings store, clients built from settings. */
/** Version of the album rules (3: parts of one album in different folders are joined; 4: album artist like Apple Music). */
const val ALBUM_LOGIC = 5

class AppContainer(private val context: Context) {
    private val upgradeLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Once per album-logic version, on the phone (no NAS needed): albums are rebuilt with the current rules
     * (parts of one album in different folders are joined) and the whole collection is checked again.
     */
    suspend fun upgradeLibraryOnce() = upgradeLock.withLock {
        val p = context.getSharedPreferences("albums", Context.MODE_PRIVATE)
        if (p.getInt("logic", 0) < ALBUM_LOGIC) {
            runCatching {
                app.mymusic.sync.HubLibrary(this).rebuildAlbums()
                app.mymusic.data.sync.LibrarySync(db, null).resolveArtists()
                world.refresh()
                brain.catalogChanged()
            }
            p.edit().putInt("logic", ALBUM_LOGIC).apply()
        }
        // New matching rules: the whole collection, song by song, once more — in the foreground with a notification
        // (it starts by going through the whole library on the phone).
        val matcher = app.mymusic.musicbrainz.AlbumCheckWorker.MATCHER_VERSION
        if (settings.currentPrefs().mbMatcherVersion < matcher && p.getInt("startedFor", 0) < matcher) {
            runCatching { app.mymusic.musicbrainz.AlbumCheckWorker.startNow(context) }
            p.edit().putInt("startedFor", matcher).apply()
        }
    }

    val db: MusicDatabase = MusicDatabase.create(context)
    val settings = ServerSettings(context)
    /** Background work of the app; a failing job is logged, never fatal. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default +
        kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.e("MyMusic", "Hintergrundaufgabe fehlgeschlagen", e) })
    val downloads: app.mymusic.download.Downloads by lazy { app.mymusic.download.Downloads(context, this) }
    val offline: app.mymusic.download.OfflineManager by lazy { app.mymusic.download.OfflineManager(context, this) }
    val brain: app.mymusic.brain.Brain by lazy { app.mymusic.brain.Brain(this) }
    /** Classical and the rest: two worlds that never mix. */
    val world: app.mymusic.world.World by lazy { app.mymusic.world.World(this, appScope) }
    /** The world the last DJ mix was made in (the endless DJ keeps adding from there). */
    @Volatile var lastMixWorld = app.mymusic.world.WorldKind.MUSIC
    val lyrics: app.mymusic.lyrics.LyricsRepository by lazy { app.mymusic.lyrics.LyricsRepository(context, this) }
    val backup: app.mymusic.backup.BackupManager by lazy { app.mymusic.backup.BackupManager(context, this) }
    val sleep = app.mymusic.playback.SleepTimer(appScope)
    /** Keeps DJ mixes going with fitting songs when they run out. */
    val endlessDj by lazy { app.mymusic.playback.EndlessDj(this, appScope) }
    /** Songs added on the go: in the library at once, sent to the NAS when it's reachable. */
    val inbox: app.mymusic.sources.MusicInbox by lazy { app.mymusic.sources.MusicInbox(context, this) }
    /** Loudness per song (ReplayGain from the files, via the hub). */
    val replayGains by lazy { app.mymusic.playback.ReplayGains(context) }
    /** "Entdecken": what's new from your artists, what you're missing, wishlist. */
    val discovery: app.mymusic.discover.Discovery by lazy { app.mymusic.discover.Discovery(context, this) }
    /** Every cover, stored once on the phone (works offline, same picture in every size). */
    val covers: app.mymusic.playback.CoverStore by lazy { app.mymusic.playback.CoverStore(context, this) }

    /** The DJ mix shown last: its theme and songs (so "passt / passt nicht" is learned for the right theme). */
    val lastMix = kotlinx.coroutines.flow.MutableStateFlow<Pair<String?, Set<String>>?>(null)
    /** Readable name of that theme ("Fokus"), for the question in the player. */
    val lastMixTitle = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** The recipe of that mix — the endless DJ continues it when the queue runs out. */
    val lastMixSpec = kotlinx.coroutines.flow.MutableStateFlow<app.mymusic.core.recommend.PlaylistSpec?>(null)

    /** Albums whose server "cover" is just Navidrome's placeholder (found by the collection check). */
    val missingCovers = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())
    private val missingFile = java.io.File(context.filesDir, "missing_covers.txt")
    fun saveMissingCovers(ids: Set<String>) { missingCovers.value = ids; runCatching { missingFile.writeText(ids.joinToString("\n")) } }
    val outbox: app.mymusic.data.outbox.Outbox by lazy { app.mymusic.data.outbox.Outbox(context, this) }
    val podcasts: app.mymusic.podcast.PodcastRepository by lazy { app.mymusic.podcast.PodcastRepository(context, this) }
    val sources: app.mymusic.sources.SourceRegistry by lazy { app.mymusic.sources.SourceRegistry(this) }
    val nasImport: app.mymusic.sources.NasImport by lazy { app.mymusic.sources.NasImport(context, this) }

    @Volatile private var cachedConfig: ServerConfig? = null
    @Volatile var prefs: app.mymusic.data.settings.AppPrefs = app.mymusic.data.settings.AppPrefs()
        private set
    @Volatile private var aiKey: String? = null

    val localModel = app.mymusic.ai.LocalModel(context)
    val updater: app.mymusic.update.Updater by lazy { app.mymusic.update.Updater(context) }
    val hubSync: app.mymusic.sync.HubSync by lazy { app.mymusic.sync.HubSync(context, this) }
    private var onDevice: app.mymusic.ai.OnDeviceLlm? = null

    /** The model on the phone, if downloaded (started lazily, released when idle). */
    @Synchronized
    fun onDeviceLlm(): app.mymusic.ai.OnDeviceLlm? {
        if (!localModel.isReady) return null
        return onDevice ?: app.mymusic.ai.OnDeviceLlm(localModel.file, appScope,
            context.getSharedPreferences("local_model", android.content.Context.MODE_PRIVATE)).also { onDevice = it }
    }

    /** The language model for the DJ: on the phone first (if installed and enabled), otherwise a configured server. */
    fun aiProvider(): app.mymusic.core.recommend.AiProvider? {
        val p = prefs
        if (p.aiLocal) onDeviceLlm()?.let { return it }
        if (!p.aiEnabled || p.aiModel.isBlank() || p.aiBaseUrl.isBlank()) return null
        if (p.aiKind == "anthropic" && aiKey.isNullOrBlank()) return null
        return app.mymusic.ai.LlmProvider(p.aiKind, p.aiBaseUrl, p.aiModel, aiKey, SubsonicClient.defaultHttp)
    }
    @Volatile private var cachedHttp: Pair<String?, OkHttpClient>? = null

    init {
        appScope.launch { settings.config.collect { cachedConfig = it } }
        appScope.launch { settings.prefs.collect { prefs = it } }
        appScope.launch { settings.hub.collect { hub = it?.takeIf { h -> h.key.isNotBlank() } } }
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { refreshTrackPaths() } }
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { missingCovers.value = missingFile.takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }?.toSet() ?: emptySet() }
        }
        appScope.launch { settings.aiKey.collect { aiKey = it } }
        // Oversized rows from an earlier version (could crash every list): removed once at start.
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { db.checks().dropHugeProposals(); db.sync().dropHuge() } }
        appScope.launch { settings.wifiOnlyDownloads.collect { app.mymusic.sync.NetPolicy.init(!it) } }
    }

    /** Current server config; usable from player loader threads (blocks only on the very first call). */
    fun config(): ServerConfig? = cachedConfig ?: runBlocking { settings.current() }.also { cachedConfig = it }

    fun http(c: ServerConfig): OkHttpClient {
        cachedHttp?.let { (pin, client) -> if (pin == c.trustedFingerprint) return client }
        val client = c.trustedFingerprint?.let { TlsTrust.clientTrusting(it, SubsonicClient.defaultHttp) } ?: SubsonicClient.defaultHttp
        cachedHttp = c.trustedFingerprint to client
        return client
    }

    fun requests(c: ServerConfig) = SubsonicRequestBuilder(
        ServerEndpoint(c.baseUrl, c.insecureHttp), Credentials.Password(c.username, c.password), legacyPasswordAuth = c.legacyPasswordAuth,
    )

    fun client(c: ServerConfig) = SubsonicClient(requests(c), http(c))

    /**
     * Internal URIs (mymusic://track/ID, mymusic://cover/ID) are turned into signed server URLs only here,
     * at load time, so the auth token never leaves the app (e.g. to lock screen, Bluetooth or car controllers).
     */
    /** The hub, once set up: the app's only music server. */
    @Volatile var hub: app.mymusic.data.settings.ServerSettings.Hub? =
        runCatching { kotlinx.coroutines.runBlocking(Dispatchers.IO) { settings.hub.first() } }.getOrNull()?.takeIf { it.key.isNotBlank() }
        private set
    /** Song ID → file path on the hub (for streaming). */
    private val trackPaths = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Hub song ID → this phone's song ID (old songs kept their earlier IDs). */
    private val appIdByHubId = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun refreshTrackPaths() {
        val m = db.library().trackPaths().associate { it.id to it.path }
        trackPaths.clear(); trackPaths.putAll(m)
        appIdByHubId.clear(); m.forEach { (id, path) -> appIdByHubId[app.mymusic.sync.HubLibrary.idOf(path)] = id }
    }

    /** The ID every device uses for a song (the hub's), and back. */
    /** Hub IDs are 20 hex characters and stay the same when the hub moves a file — they are never derived from the path again. */
    private val hubIdShape = Regex("^[0-9a-f]{20}$")
    fun hubIdOf(appId: String): String = if (hubIdShape.matches(appId)) appId else trackPaths[appId]?.let { app.mymusic.sync.HubLibrary.idOf(it) } ?: appId
    fun appIdOf(hubId: String): String = appIdByHubId[hubId]?.takeIf { !hubIdShape.matches(it) || it == hubId } ?: hubId

    /** Albums too: every device names an album by artist + title (the hub's rule), this phone may use older IDs. */
    private val hubAlbumByApp = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val appAlbumByHub = java.util.concurrent.ConcurrentHashMap<String, String>()
    suspend fun refreshAlbumIds() {
        hubAlbumByApp.clear(); appAlbumByHub.clear()
        db.library().presentAlbums().forEach { a ->
            val k = app.mymusic.sync.HubLibrary.albumId(a.artistCredit, a.name)
            hubAlbumByApp[a.id] = k; appAlbumByHub[k] = a.id
        }
    }
    fun hubAlbumIdOf(appId: String) = hubAlbumByApp[appId] ?: appId
    fun appAlbumIdOf(hubId: String) = appAlbumByHub[hubId] ?: hubId

    fun resolve(uri: Uri): String? {
        if (uri.scheme != SCHEME) return uri.toString()
        // A song added on the go and not on the NAS yet: played from the phone itself.
        if (uri.host == "track") uri.lastPathSegment?.let { inbox.fileFor(it) }?.let { return Uri.fromFile(it).toString() }
        hub?.let { h ->
            val id = uri.lastPathSegment ?: return null
            val k = Uri.encode(h.key)
            return when (uri.host) {
                "track" -> (trackPaths[id] ?: kotlinx.coroutines.runBlocking { db.library().tracksByIds(listOf(id)).firstOrNull()?.path }?.also { trackPaths[id] = it })
                    ?.let { "${h.url}/api/v1/files/content?path=${Uri.encode(it)}&key=$k" }
                "cover" -> "${h.url}/api/v1/cover?id=${Uri.encode(id)}&key=$k"
                else -> null
            }
        }
        val c = config() ?: return null
        val id = uri.lastPathSegment ?: return null
        return when (uri.host) {
            "track" -> {
                // Downloads (?dl=1) use the download quality; streaming depends on Wi-Fi vs. mobile data.
                val quality = if (uri.getQueryParameter("dl") == "1") prefs.downloadQuality
                else if (isMetered()) prefs.streamQualityMobile else prefs.streamQualityWifi
                val q = if (quality == "original") emptyList() else listOf("format" to "mp3", "maxBitRate" to quality)
                requests(c).url("stream", listOf("id" to id) + q)
            }
            "cover" -> requests(c).url("getCoverArt", listOf("id" to id, "size" to (uri.getQueryParameter("size") ?: "600")))
            else -> null
        }
    }

    private fun isMetered(): Boolean =
        runCatching { context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered }.getOrNull() ?: false

    companion object {
        const val SCHEME = "mymusic"
        /** Download source URI; the cache key stays [trackUri] so playback finds the offline copy. */
        fun downloadUri(id: String): Uri = Uri.parse("$SCHEME://track/${Uri.encode(id)}?dl=1")
        fun trackUri(id: String): Uri = Uri.parse("$SCHEME://track/${Uri.encode(id)}")
        fun coverUri(id: String, size: Int = 600): Uri = Uri.parse("$SCHEME://cover/${Uri.encode(id)}?size=$size")
        const val COVER_AUTHORITY = "app.mymusic.covers"
        /** Cover URI other apps (Android Auto, system UI) can open via [app.mymusic.playback.CoverProvider]. */
        fun coverContentUri(id: String, size: Int = 600): Uri = Uri.parse("content://$COVER_AUTHORITY/${Uri.encode(id)}?size=$size")

        /** An internet image (podcast, radio, external source) served by the app itself — Android Auto only shows such images. */
        fun urlContentUri(url: String): Uri = Uri.parse("content://$COVER_AUTHORITY/url?u=${Uri.encode(url)}")
    }
}
