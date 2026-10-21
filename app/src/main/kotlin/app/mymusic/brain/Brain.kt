package app.mymusic.brain

import app.mymusic.AppContainer
import app.mymusic.core.artist.AssociationStatus
import app.mymusic.core.artist.CanonicalArtist
import app.mymusic.core.artist.CreditRole
import app.mymusic.core.artist.EvidenceSource
import app.mymusic.core.artist.Resolution
import app.mymusic.core.artist.TrackArtistLink
import app.mymusic.core.recommend.Catalog
import app.mymusic.core.recommend.ListeningEvent
import app.mymusic.core.recommend.LocalIntentParser
import app.mymusic.core.recommend.PlaylistEngine
import app.mymusic.core.recommend.SmartMixes
import app.mymusic.core.recommend.Feedback
import app.mymusic.core.recommend.TasteProfile
import app.mymusic.core.search.SearchIndex
import app.mymusic.core.text.TextNormalizer
import app.mymusic.data.db.ArtistEntity
import app.mymusic.data.sync.SubsonicMapping
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The app's music intelligence: the tested core models (catalogue, taste, playlist engine, intent
 * parser, search) built from the local database. Entirely on-device; nothing is sent anywhere.
 * The expensive catalogue part is rebuilt only after a sync, the cheap taste part after new listens.
 */
class Brain(private val container: AppContainer) {
    class Library(
        val catalog: Catalog,
        val resolution: Resolution,
        val parser: LocalIntentParser,
        val search: SearchIndex,
        val artists: Map<String, ArtistEntity>,
    )

    class Snapshot(
        val library: Library,
        val taste: TasteProfile,
        val engine: PlaylistEngine,
        val mixes: SmartMixes,
    ) {
        val catalog get() = library.catalog
        fun artistName(id: String) = library.artists[id]?.displayName ?: id
    }

    private val mutex = Mutex()
    @Volatile private var library: Library? = null
    @Volatile private var snapshot: Snapshot? = null
    @Volatile private var tasteBuiltAtMs = 0L

    fun catalogChanged() { library = null; snapshot = null }

    /** Database rows for track IDs, in the given order (chunked for SQLite's parameter limit). */
    suspend fun tracksInOrder(ids: List<String>): List<app.mymusic.data.db.TrackEntity> {
        if (ids.isEmpty()) return emptyList()
        val byId = HashMap<String, app.mymusic.data.db.TrackEntity>()
        ids.distinct().chunked(500).forEach { chunk -> container.db.library().tracksByIds(chunk).forEach { byId[it.id] = it } }
        return ids.mapNotNull { byId[it] }
    }
    fun tasteChanged() { snapshot = null }

    suspend fun get(): Snapshot = mutex.withLock {
        val now = System.currentTimeMillis()
        // Also refresh the taste every 30 minutes so time-based ideas ("not heard for 60 days") stay right.
        snapshot?.takeIf { now - tasteBuiltAtMs < 30 * 60_000 }?.let { return it }
        withContext(Dispatchers.Default) {
            val lib = library ?: buildLibrary().also { library = it }
            val events = if (!container.prefs.useHistory) emptyList() else container.db.user().allListeningEvents().map {
                ListeningEvent(it.trackId, it.startedAtMs, it.listenedMs, it.durationMs, it.skippedByUser)
            }
            val feedback = runCatching { container.db.feedback().all().map { Feedback(it.trackId, it.value, it.context, it.atMs) } }.getOrDefault(emptyList())
            val taste = TasteProfile(lib.catalog, events, now, feedback = feedback, zone = java.time.ZoneId.systemDefault())
            val engine = PlaylistEngine(lib.catalog, taste) { id -> lib.artists[id]?.displayName ?: id }
            Snapshot(lib, taste, engine, SmartMixes(taste, lib.catalog)).also { snapshot = it; tasteBuiltAtMs = now }
        }
    }

    private suspend fun buildLibrary(): Library {
        val db = container.db
        val artistRows = db.derived().allArtists()
        val names = db.derived().allNames().groupBy { it.artistId }
        val canonical = artistRows.associate { a ->
            a.id to CanonicalArtist(
                id = a.id, displayName = a.displayName, matchKey = TextNormalizer.matchKey(a.displayName),
                names = (names[a.id].orEmpty().map { it.name } + a.displayName).toSet(), serverArtistIds = emptySet(), musicBrainzId = a.musicBrainzId,
            )
        }
        val links = db.derived().allTrackArtists().mapNotNull { l ->
            runCatching {
                TrackArtistLink(l.trackId, l.artistId, CreditRole.valueOf(l.role), l.originalCredit, l.parsedName,
                    EvidenceSource.valueOf(l.source), l.confidence, AssociationStatus.valueOf(l.status))
            }.getOrNull()
        }
        val keyToId = HashMap<String, String>()
        canonical.values.forEach { a -> a.names.forEach { n -> keyToId.putIfAbsent(TextNormalizer.matchKey(n), a.id) } }
        val resolution = Resolution(canonical, links, emptyList(), emptySet(), emptyMap(), emptyList(), keyToId)

        val tracks = db.library().presentTracks()
        // Artist knowledge (country of origin from MusicBrainz) helps estimate the language of songs, offline.
        val knowledge = runCatching { container.db.artistInfo().knowledge() }.getOrDefault(emptyList())
        val countries = knowledge.mapNotNull { k -> k.country?.let { k.nameKey to it } }.toMap()
        val tags = knowledge.mapNotNull { k -> k.tags?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }?.let { k.nameKey to it } }.toMap()
        val catalog = Catalog.from(tracks.map { SubsonicMapping.toRaw(it, null) }, resolution, artistCountries = countries, artistTags = tags)
        val albums = db.library().presentAlbums().associate { it.id to it.name }
        val playlists = db.library().allPlaylists().associate { it.id to it.name }
        // Only artists that something points at take part in parsing and search.
        val rowsById = artistRows.associateBy { it.id }
        val visible = canonical.values.filter { a -> rowsById[a.id]?.let { it.primaryCount + it.featuredCount + it.remixCount + it.albumCount > 0 } == true }
        return Library(
            catalog = catalog,
            resolution = resolution,
            parser = LocalIntentParser(catalog, visible),
            search = SearchIndex(catalog, resolution, albums, playlists),
            artists = rowsById,
        )
    }
}
