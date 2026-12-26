package app.mymusic.world

import app.mymusic.AppContainer
import app.mymusic.core.classical.Classical
import app.mymusic.data.db.AlbumWorldEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.data.db.composer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The two worlds of your collection: classical music, and everything else. They never mix. */
enum class WorldKind { MUSIC, CLASSICAL }

/**
 * Sorts every album into its world — automatically from its songs (composer, catalogue numbers, movements,
 * genre, ensembles), or the way you decided ("Zu Klassik" / "Zur übrigen Musik", synced to every device).
 * Start, library, search, DJ and shuffle show only the world you're in.
 */
class World(private val container: AppContainer, scope: CoroutineScope) {
    private val _classical = MutableStateFlow<Set<String>>(emptySet())
    /** IDs of the albums in the classical world. */
    val classicalAlbums: StateFlow<Set<String>> = _classical.asStateFlow()

    private val _overrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    /** Albums you sorted yourself (true = classical). */
    val overrides: StateFlow<Map<String, Boolean>> = _overrides.asStateFlow()

    private val _onlyClassicalArtists = MutableStateFlow<Set<String>>(emptySet())
    /** Artists you only have classical music of (composers, orchestras): they live in the classical world only. */
    val onlyClassicalArtists: StateFlow<Set<String>> = _onlyClassicalArtists.asStateFlow()

    /** The world you are in right now (the "Klassik" tab or the rest of the app). */
    val current = MutableStateFlow(WorldKind.MUSIC)

    @Volatile private var ready = false
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Boolean>>()

    init {
        scope.launch {
            @OptIn(FlowPreview::class)
            combine(container.db.albums().albumsByName(), container.db.world().all()) { a, w -> a.size to w }
                .debounce(3_000)
                .collectLatest { (_, w) -> recompute(w) }
        }
    }

    fun isClassical(albumId: String?): Boolean = albumId != null && albumId in _classical.value
    fun isClassical(t: TrackEntity): Boolean = isClassical(t.albumId)
    fun inWorld(t: TrackEntity, w: WorldKind): Boolean = isClassical(t) == (w == WorldKind.CLASSICAL)
    fun <T> only(list: List<T>, w: WorldKind, albumOf: (T) -> String?): List<T> = list.filter { isClassical(albumOf(it)) == (w == WorldKind.CLASSICAL) }

    /** Sorts every album again now (after the library scan). */
    suspend fun refresh() = recompute(container.db.world().allOnce())

    /** Waits until the albums are sorted once (for the DJ's first catalogue after app start). */
    suspend fun awaitReady() { if (!ready) recompute(container.db.world().allOnce()) }

    private suspend fun recompute(overrides: List<AlbumWorldEntity>) = withContext(Dispatchers.Default) {
        val tracks = container.db.library().presentTracks()
        val ov = overrides.associate { it.albumId to it.classical }
        val set = tracks.filter { it.albumId != null }.groupBy { it.albumId!! }.filter { (id, ts) ->
            ov[id] ?: run {
                // Only albums whose songs changed are judged again.
                val fp = ts.fold(17) { h, t -> 31 * h + (t.id + t.title + t.artistCredit + t.albumArtistCredit + t.contributorsJson + t.genresJson).hashCode() }
                cache[id]?.takeIf { it.first == fp }?.second ?: Classical.isClassicalAlbum(ts.map { t ->
                    Classical.Song(t.title, t.albumTitle, t.artistCredit, t.albumArtistCredit, t.composer, genres(t.genresJson))
                }).also { cache[id] = fp to it }
            }
        }.keys
        _overrides.value = ov
        val albumOf = tracks.associate { it.id to it.albumId }
        val classicArtists = HashSet<String>(); val otherArtists = HashSet<String>()
        runCatching { container.db.derived().allTrackArtists() }.getOrDefault(emptyList()).forEach { l ->
            val a = albumOf[l.trackId] ?: return@forEach
            if (a in set) classicArtists += l.artistId else otherArtists += l.artistId
        }
        _onlyClassicalArtists.value = classicArtists - otherArtists
        val changed = set != _classical.value
        _classical.value = set
        ready = true
        if (changed) container.brain.catalogChanged()
    }

    private fun genres(json: String?): List<String> = json?.let { runCatching { JSONArray(it) }.getOrNull() }
        ?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

    /** "Zu Klassik" / "Zur übrigen Musik" — or back to automatic ([classical] = null). Synced to the hub. */
    suspend fun sort(albumId: String, classical: Boolean?) {
        val dao = container.db.world()
        if (classical == null) dao.delete(albumId) else dao.upsert(AlbumWorldEntity(albumId, classical, System.currentTimeMillis()))
        container.hubSync.record("world", albumId, classical?.let { JSONObject().put("classical", it).toString() })
        recompute(dao.allOnce())
    }

    /** From another device. */
    suspend fun applyRemote(albumId: String, data: String?) {
        val dao = container.db.world()
        val c = data?.let { runCatching { JSONObject(it).getBoolean("classical") }.getOrNull() }
        if (c == null) dao.delete(albumId) else dao.upsert(AlbumWorldEntity(albumId, c, System.currentTimeMillis()))
    }

    /** Album IDs change when an album's folder or title changes: your choice moves along. */
    suspend fun moveAlbum(from: String, to: String) {
        val dao = container.db.world()
        dao.allOnce().firstOrNull { it.albumId == from }?.let { dao.delete(from); dao.upsert(it.copy(albumId = to)) }
    }
}
