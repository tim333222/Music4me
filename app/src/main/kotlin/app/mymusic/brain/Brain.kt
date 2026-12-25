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
import app.mymusic.world.WorldKind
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
    // One brain per world: the classical DJ never sees pop, the rest never sees a symphony.
    private val libraries = java.util.concurrent.ConcurrentHashMap<WorldKind, Library>()
    private val snapshots = java.util.concurrent.ConcurrentHashMap<WorldKind, Snapshot>()
    private val tasteBuiltAt = java.util.concurrent.ConcurrentHashMap<WorldKind, Long>()

    fun catalogChanged() { libraries.clear(); snapshots.clear() }

    /** Database rows for track IDs, in the given order (chunked for SQLite's parameter limit). */
    suspend fun tracksInOrder(ids: List<String>): List<app.mymusic.data.db.TrackEntity> {
        if (ids.isEmpty()) return emptyList()
        val byId = HashMap<String, app.mymusic.data.db.TrackEntity>()
        ids.distinct().chunked(500).forEach { chunk -> container.db.library().tracksByIds(chunk).forEach { byId[it.id] = it } }
        return ids.mapNotNull { byId[it] }
    }
    fun tasteChanged() { snapshots.clear() }

    /** The brain of the world you're in (or [world]). */
    suspend fun get(world: WorldKind = container.world.current.value): Snapshot = mutex.withLock {
        val now = System.currentTimeMillis()
        // Also refresh the taste every 30 minutes so time-based ideas ("not heard for 60 days") stay right.
        snapshots[world]?.takeIf { now - (tasteBuiltAt[world] ?: 0L) < 30 * 60_000 }?.let { return it }
        withContext(Dispatchers.Default) {
            val lib = libraries[world] ?: buildLibrary(world).also { libraries[world] = it }
            val events = if (!container.prefs.useHistory) emptyList() else container.db.user().allListeningEvents().map {
                ListeningEvent(it.trackId, it.startedAtMs, it.listenedMs, it.durationMs, it.skippedByUser)
            }
            val feedback = runCatching { container.db.feedback().all().map { Feedback(it.trackId, it.value, it.context, it.atMs) } }.getOrDefault(emptyList())
            val taste = TasteProfile(lib.catalog, events, now, feedback = feedback, zone = java.time.ZoneId.systemDefault())
            val engine = PlaylistEngine(lib.catalog, taste) { id -> lib.artists[id]?.displayName ?: id }
            Snapshot(lib, taste, engine, SmartMixes(taste, lib.catalog)).also { snapshots[world] = it; tasteBuiltAt[world] = now }
        }
    }

    private suspend fun buildLibrary(world: WorldKind): Library {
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

        container.world.awaitReady()
        val tracks = db.library().presentTracks().filter { container.world.inWorld(it, world) }
        // Artist knowledge (country of origin from MusicBrainz) helps estimate the language of songs, offline.
        val knowledge = runCatching { container.db.artistInfo().knowledge() }.getOrDefault(emptyList())
        val countries = knowledge.mapNotNull { k -> k.country?.let { k.nameKey to it } }.toMap()
        val tags = knowledge.mapNotNull { k -> k.tags?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }?.let { k.nameKey to it } }.toMap()
        val catalog = Catalog.from(tracks.map { SubsonicMapping.toRaw(it, null) }, resolution, artistCountries = countries, artistTags = tags)
        val albums = db.library().presentAlbums().filter { container.world.isClassical(it.id) == (world == WorldKind.CLASSICAL) }.associate { it.id to it.name }
        val playlists = db.library().allPlaylists().associate { it.id to it.name }
        // Only artists that something points at take part in parsing and search.
        val rowsById = artistRows.associateBy { it.id }
        val inWorld = tracks.map { it.id }.toHashSet()
        val worldArtists = links.filter { it.trackId in inWorld }.map { it.artistId }.toHashSet()
        val visible = canonical.values.filter { a -> a.id in worldArtists && rowsById[a.id]?.let { it.primaryCount + it.featuredCount + it.remixCount + it.albumCount > 0 } == true }
        return Library(
            catalog = catalog,
            resolution = resolution,
            parser = LocalIntentParser(catalog, visible),
            search = SearchIndex(catalog, resolution, albums, playlists),
            artists = rowsById,
        )
    }
}
