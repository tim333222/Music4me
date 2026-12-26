package app.mymusic.ui.smart

import app.mymusic.util.safeFlow
import app.mymusic.core.recommend.PlaylistEngine
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mymusic.MyMusicApp
import app.mymusic.brain.Brain
import app.mymusic.core.recommend.GeneratedPlaylist
import app.mymusic.core.recommend.IntentContext
import app.mymusic.core.recommend.IntentKind
import app.mymusic.core.recommend.PlaylistSpec
import app.mymusic.core.recommend.SmartMixes
import app.mymusic.core.recommend.SpecAdjustments
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.ArtistEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.data.sync.SyncWorker
import app.mymusic.subsonic.SubsonicException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import app.mymusic.world.WorldKind
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

data class MixUi(
    val playlist: GeneratedPlaylist,
    val tracks: List<TrackEntity>,
    /** How the request was understood (DJ requests only). */
    val understood: List<String> = emptyList(),
)

data class ArtistPick(val artist: ArtistEntity, val reason: String)

data class SearchUi(
    val query: String = "",
    val artists: List<ArtistEntity> = emptyList(),
    val albums: List<AlbumEntity> = emptyList(),
    val tracks: List<TrackEntity> = emptyList(),
    val trackWhy: Map<String, String> = emptyMap(),
    val playlists: List<Pair<String, String>> = emptyList(),
    val didYouMean: String? = null,
    /** Hits in the classical world (shown separately). */
    val classical: List<TrackEntity> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
)

/** A failure in the intelligence becomes a readable message — never a crash. */
internal fun describeFailure(e: Throwable): String = when (e) {
    is OutOfMemoryError -> "Zu wenig Arbeitsspeicher für die ganze Bibliothek. Bitte schick mir diese Meldung."
    else -> "Da ist etwas schiefgelaufen (${e.javaClass.simpleName}${e.message?.let { ": " + it.take(160) } ?: ""})."
}

/** Everything "smart": home recommendations, the DJ, mixes, search and related artists. All on-device. */
@OptIn(FlowPreview::class)
class SmartViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as MyMusicApp).container
    private val brain get() = container.brain

    val recent: StateFlow<List<TrackEntity>> = container.db.user().recentlyPlayed(40)
        .combine(container.world.classicalAlbums) { list, classical -> list.filter { it.albumId !in classical }.take(20) }.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val newAlbums: StateFlow<List<AlbumEntity>> = container.db.albums().newestAlbums(40)
        .combine(container.world.classicalAlbums) { list, classical -> list.filter { it.id !in classical }.take(16) }.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val topArtists = MutableStateFlow<List<ArtistEntity>>(emptyList())
    val discoveries = MutableStateFlow<List<ArtistPick>>(emptyList())
    val busy = MutableStateFlow(false)
    val djMessage = MutableStateFlow<String?>(null)
    val mix = MutableStateFlow<MixUi?>(null)
    val saveMessage = MutableStateFlow<String?>(null)

    val searchQuery = MutableStateFlow("")

    /** Your most-listened genres, shown as tiles on the search page (like Spotify's "Top Genres"). */
    val topGenres = MutableStateFlow<List<String>>(emptyList())

    fun loadTopGenres() = viewModelScope.launch {
        runCatching {
            val b = brain.get()
            topGenres.value = withContext(Dispatchers.Default) {
                b.catalog.tracks.flatMap { it.genres }.groupingBy { it }.eachCount().entries
                    .sortedByDescending { it.value }.take(8).map { it.key }
            }
        }
    }

    /** Remembers a search (newest first, max. 8). */
    fun rememberSearch(q: String) = viewModelScope.launch {
        val clean = q.trim().takeIf { it.length >= 2 } ?: return@launch
        container.settings.updatePrefs { p ->
            val list = listOf(clean) + p.recentSearches.lines().filter { it.isNotBlank() && !it.equals(clean, ignoreCase = true) }
            p.copy(recentSearches = list.take(8).joinToString("\n"))
        }
    }

    fun dismissTips() = viewModelScope.launch { container.settings.updatePrefs { it.copy(tipsSeen = true) } }

    fun clearSearches() = viewModelScope.launch { container.settings.updatePrefs { it.copy(recentSearches = "") } }
    val search = MutableStateFlow(SearchUi())

    init {
        refreshHome()
        viewModelScope.launch {
            searchQuery.debounce(180).distinctUntilChanged().collect { q -> runSearch(q) }
        }
    }

    fun refreshHome() = viewModelScope.launch {
        try {
            val b = brain.get()
            val artists = b.library.artists
            topArtists.value = b.taste.topArtists(8).mapNotNull { artists[it] }
            discoveries.value = withContext(Dispatchers.Default) {
                b.engine.artistDiscoveries(10).mapNotNull { d -> artists[d.artistId]?.let { ArtistPick(it, d.reasons.firstOrNull() ?: "") } }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
            djMessage.value = describeFailure(e)
        }
    }

    // ---------------------------------------------------------------- mixes

    enum class Preset { FOR_NOW, DAILY1, DAILY2, DAILY3, REDISCOVER, GEMS, DEEP_CUTS, SURPRISE, FLOW }

    init {
        // Remember the theme of the mix being shown, so ratings in the player are learned for it.
        viewModelScope.launch {
            mix.collect { m ->
                if (m != null) {
                    container.lastMix.value = PlaylistEngine.contextKey(m.playlist.spec) to m.playlist.trackIds.toSet()
                    container.lastMixSpec.value = m.playlist.spec
                    container.lastMixWorld = container.world.current.value
                    container.lastMixTitle.value = (m.playlist.spec.context ?: m.playlist.spec.title).replace(Regex("^\\d+\\s*Min\\.?\\s*·\\s*"), "")
                }
            }
        }
    }

    fun openPreset(p: Preset, then: () -> Unit) = generate(then) { m ->
        when (p) {
            Preset.FOR_NOW -> m.forNow()
            Preset.DAILY1 -> m.dailyMix(0)
            Preset.DAILY2 -> m.dailyMix(1)
            Preset.DAILY3 -> m.dailyMix(2)
            Preset.REDISCOVER -> m.rediscover()
            Preset.GEMS -> m.forgottenGems()
            Preset.DEEP_CUTS -> m.deepCuts()
            Preset.SURPRISE -> m.surpriseMe()
            Preset.FLOW -> m.flowMix(60)
        }
    }

    fun artistRadio(artistId: String, then: () -> Unit) = generate(then) { it.artistRadio(artistId) }
    fun trackRadio(trackId: String, then: () -> Unit) = generate(then) { it.trackRadio(trackId) }
    fun collaborations(artistId: String, then: () -> Unit) = generate(then) { it.collaborations(artistId) }

    /** One tap: a playlist built around this song, saved straight to the server. */
    fun savePlaylistFromTrack(trackId: String, title: String, onResult: (String) -> Unit) = viewModelScope.launch {
        try {
            val b = brain.get()
            val name = "Wie „${title.take(60)}“"
            val result = withContext(Dispatchers.Default) { b.engine.generate(b.mixes.trackRadio(trackId).copy(title = name, maxTracks = 30)) }
            if (result.trackIds.isEmpty()) { onResult("Für diesen Titel habe ich nichts Passendes gefunden."); return@launch }
            container.outbox.savePlaylist(name, result.trackIds)
            onResult("Playlist „$name“ mit ${result.trackIds.size} Titeln gespeichert ✓")
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
            onResult("Speichern fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** The album in its own order, then about an hour of music that fits it. */
    fun albumJourney(albumId: String, then: () -> Unit) = viewModelScope.launch {
        busy.value = true
        try {
            val b = brain.get()
            val result = withContext(Dispatchers.Default) { b.engine.albumJourney(albumId, continueMinutes = 60) }
            mix.value = MixUi(result, mixTracks(result.trackIds))
            then()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
            djMessage.value = describeFailure(e)
        } finally { busy.value = false }
    }

    /** "Neu würfeln", "Mehr Vielfalt", ... applied to the current mix. */
    fun adjust(change: (PlaylistSpec) -> PlaylistSpec) {
        val current = mix.value ?: return
        generate({}, current.understood) { change(current.playlist.spec) }
    }
    fun regenerate() = adjust(SpecAdjustments::regenerate)
    fun moreVariety() = adjust(SpecAdjustments::moreVariety)
    fun moreFamiliar() = adjust(SpecAdjustments::moreFamiliar)
    fun moreDiscovery() = adjust(SpecAdjustments::moreDiscovery)
    fun calmer() = adjust(SpecAdjustments::calmer)
    fun livelier() = adjust(SpecAdjustments::livelier)
    fun freshSongs() { val shown = mix.value?.playlist?.trackIds ?: return; adjust { SpecAdjustments.freshSongs(it, shown) } }

    /** The words of the last DJ request, so "ohne Rap" or "eher 90er" can be added to it. */
    var lastPrompt: String? = null
        private set

    val endlessDj: StateFlow<Boolean> = container.settings.prefs.map { it.endlessDj }.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    fun setEndlessDj(on: Boolean) = viewModelScope.launch { container.settings.updatePrefs { it.copy(endlessDj = on) } }

    private fun generate(then: () -> Unit, understood: List<String> = emptyList(), specOf: (SmartMixes) -> PlaylistSpec) = viewModelScope.launch {
        busy.value = true
        saveMessage.value = null
        try {
            val b = brain.get()
            val result = withContext(Dispatchers.Default) { b.engine.generate(specOf(b.mixes)) }
            mix.value = MixUi(result, mixTracks(result.trackIds), understood)
            then()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
            djMessage.value = describeFailure(e)
        } finally { busy.value = false }
    }

    // ---------------------------------------------------------------- DJ

    /** "Sag dem DJ, was anders sein soll": the wish is added to the last request and the mix is made again. */
    fun refine(wish: String, currentTrackId: String?, openMix: () -> Unit) {
        val base = lastPrompt ?: mix.value?.playlist?.spec?.title ?: return
        ask("$base, $wish", currentTrackId, openMix, {}, {})
    }

    fun ask(text: String, currentTrackId: String?, openMix: () -> Unit, openSearch: () -> Unit, openDiscover: () -> Unit) = viewModelScope.launch {
        lastPrompt = text
        if (text.isBlank()) return@launch
        busy.value = true
        djMessage.value = null
        try {
            val b = brain.get()
            val context = IntentContext(System.currentTimeMillis(), currentTrackId)
            val provider = container.aiProvider()
            if (provider != null && provider.isLocal) {
                // On the phone the model needs a moment: show the built-in DJ's mix at once, let the AI refine it.
                val quick = withContext(Dispatchers.Default) { b.library.parser.parse(text, context) }
                val qs = quick.spec // local copy: smart casts don't work across modules
                if (quick.kind == IntentKind.PLAYLIST && qs != null) {
                    val result = withContext(Dispatchers.Default) { b.engine.generate(qs) }
                    mix.value = MixUi(result, mixTracks(result.trackIds), quick.interpretation + "KI verfeinert den Mix im Hintergrund …" + sleepNote(text))
                    if (wantsSaving(text) && result.trackIds.isNotEmpty()) saveMix(qs.title.ifBlank { "Mein Mix" })
                    openMix()
                    busy.value = false
                    refineInBackground(text, context, provider, qs.title)
                    return@launch
                }
            }
            val r = if (provider != null) {
                // Language model interprets, the local DJ is the fallback; everything is checked against the library.
                withContext(Dispatchers.IO) {
                    app.mymusic.core.recommend.AssistedIntentInterpreter(b.library.parser, b.catalog, b.library.resolution.artists.values, provider, b.taste) {
                        app.mymusic.core.recommend.AiConsent(true, provider.displayName)
                    }.interpret(text, context)
                }
            } else withContext(Dispatchers.Default) { b.library.parser.parse(text, context) }
            when (r.kind) {
                IntentKind.PLAYLIST -> {
                    val result = withContext(Dispatchers.Default) { b.engine.generate(r.spec!!) }
                    mix.value = MixUi(result, mixTracks(result.trackIds), r.interpretation + sleepNote(text))
                    // "Erstell mir eine Playlist …", "… und speicher sie": saved right away (also offline).
                    if (wantsSaving(text) && result.trackIds.isNotEmpty()) saveMix(r.spec?.title?.ifBlank { null } ?: "Mein Mix")
                    openMix()
                }
                IntentKind.CLARIFY -> djMessage.value = r.clarification
                IntentKind.ARTIST_RECOMMENDATIONS -> { refreshHome().join(); openDiscover() }
                IntentKind.SEARCH -> { searchQuery.value = r.searchQuery ?: text; openSearch() }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
            djMessage.value = describeFailure(e)
        } finally { busy.value = false }
    }

    private val sleepWords = Regex("(?i)(ein)?schlaf|sleep|gute nacht|ins bett|zum pennen")

    /** "Musik zum Einschlafen": a gentle 45-minute sleep timer starts with the music (changeable in the player). */
    private fun sleepNote(text: String): String {
        if (!sleepWords.containsMatchIn(text) || container.sleep.mode.value != app.mymusic.playback.SleepTimer.Mode.OFF) return ""
        container.sleep.armOnPlay(45)
        return "\n☾ Schlaftimer: Die Musik blendet nach 45 Minuten sanft aus (im Player änderbar)."
    }

    /** The AI's version of the same request; replaces the quick mix if the user is still looking at it. */
    private fun refineInBackground(text: String, context: IntentContext, provider: app.mymusic.core.recommend.AiProvider, quickTitle: String) =
        viewModelScope.launch {
            try {
                val b = brain.get()
                // Never wait forever: after 90 s the quick mix simply stays.
                val r = kotlinx.coroutines.withTimeoutOrNull(90_000) {
                    withContext(Dispatchers.Default) {
                        app.mymusic.core.recommend.AssistedIntentInterpreter(b.library.parser, b.catalog, b.library.resolution.artists.values, provider, b.taste) {
                            app.mymusic.core.recommend.AiConsent(true, provider.displayName)
                        }.interpret(text, context)
                    }
                }
                if (r == null) {
                    if (mix.value?.playlist?.spec?.title == quickTitle) mix.value = mix.value?.let { it.copy(understood = it.understood.filterNot { n -> n.startsWith("KI verfeinert") }) }
                    return@launch
                }
                val still = mix.value?.playlist?.spec?.title == quickTitle
                val rs = r.spec
                if (!still || r.kind != IntentKind.PLAYLIST || rs == null || r.interpretation.any { it.startsWith("KI nicht erreichbar") }) {
                    if (still) mix.value = mix.value?.let { it.copy(understood = it.understood.filterNot { n -> n.startsWith("KI verfeinert") }) }
                    return@launch
                }
                val result = withContext(Dispatchers.Default) { b.engine.generate(rs) }
                if (result.trackIds.isNotEmpty() && mix.value?.playlist?.spec?.title == quickTitle) {
                    mix.value = MixUi(result, mixTracks(result.trackIds), r.interpretation + "Von der KI verfeinert ✓")
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { /* the quick mix stays */ }
        }

    /** Starts the on-device model while you type, so the answer comes sooner. */
    fun prewarmAi() = viewModelScope.launch(Dispatchers.Default) {
        if (container.prefs.aiLocal) runCatching { container.onDeviceLlm()?.prewarm() }
    }

    private val saveWords = Regex(
        "(?i)\\b(speicher\\w*|sicher(e|n)? sie|als playlist|playlist (erstellen|anlegen|speichern|machen)|" +
            "(erstell|erstelle|leg|lege|mach|mache)\\w* (mir |uns )?(eine |ne |e )?(neue )?playlist|save( it)?|create (a )?playlist)\\b"
    )
    private fun wantsSaving(text: String) = saveWords.containsMatchIn(text)

    // ---------------------------------------------------------------- saving

    fun saveMix(name: String) = viewModelScope.launch {
        val m = mix.value ?: return@launch
        saveMessage.value = try {
            container.outbox.savePlaylist(name, m.playlist.trackIds)
            "Als Playlist „$name“ gespeichert ✓ – wird mit deinem Server abgeglichen (auch wenn er gerade offline ist)"
        } catch (e: Exception) {
            "Speichern fehlgeschlagen: ${e.message}"
        }
    }

    // ---------------------------------------------------------------- search & related

    private suspend fun runSearch(q: String) {
        if (q.isBlank()) { search.value = SearchUi(); return }
        search.value = search.value.copy(query = q, busy = true, error = null)
        try { searchNow(q) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
            search.value = SearchUi(query = q, error = describeFailure(e))
        }
    }

    private suspend fun searchNow(q: String) {
        val b = brain.get(WorldKind.MUSIC)
        val r = withContext(Dispatchers.Default) { b.library.search.search(q, limitPerGroup = 12) }
        val tracks = tracksInOrder(r.tracks.take(60).map { it.id })
        val albums = container.db.albums().albumsByIds(r.albums.map { it.id }).associateBy { it.id }
        search.value = SearchUi(
            query = q,
            artists = r.artists.mapNotNull { b.library.artists[it.id] },
            albums = r.albums.mapNotNull { albums[it.id] },
            tracks = tracks,
            trackWhy = r.tracks.associate { it.id to whyGerman(it.why) },
            playlists = r.playlists.map { it.id to it.title },
            didYouMean = r.didYouMean,
            busy = false,
        )
        // The other world: a hint that it's in your classical collection (shown at the end, one tap away).
        val classical = runCatching {
            val c = brain.get(WorldKind.CLASSICAL)
            val cr = withContext(Dispatchers.Default) { c.library.search.search(q, limitPerGroup = 6) }
            tracksInOrder(cr.tracks.take(6).map { it.id })
        }.getOrDefault(emptyList())
        if (search.value.query == q) search.value = search.value.copy(classical = classical)
    }

    private fun whyGerman(why: String): String = when {
        why.startsWith("features ") -> "mit " + why.removePrefix("features ")
        why.startsWith("remixed by ") -> "Remix von " + why.removePrefix("remixed by ")
        why.startsWith("by ") -> "von " + why.removePrefix("by ")
        else -> ""
    }

    suspend fun related(artistId: String): List<ArtistPick> = try {
        val b = brain.get()
        withContext(Dispatchers.Default) {
            b.engine.relatedArtists(artistId, 12).mapNotNull { r -> b.library.artists[r.artistId]?.let { ArtistPick(it, r.reasons.joinToString(" · ")) } }
        }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { emptyList() }

    suspend fun hasCollaborations(artistId: String): Boolean = try {
        brain.get().catalog.byArtist[artistId].orEmpty().any { (it.artistIds + it.remixerArtistIds).size > 1 }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { false }

    /**
     * The songs of a mix. In the classical world a movement never plays alone: the DJ picks the work,
     * and the whole work plays, movement by movement.
     */
    private suspend fun mixTracks(ids: List<String>): List<TrackEntity> {
        val picked = tracksInOrder(ids)
        if (container.world.current.value != WorldKind.CLASSICAL) return picked
        val out = LinkedHashMap<String, TrackEntity>()
        val albumCache = HashMap<String, List<TrackEntity>>()
        for (t in picked) {
            if (t.id in out) continue
            val work = app.mymusic.core.classical.Classical.parseTitle(t.title)
            val aid = t.albumId
            val siblings = if (work.movement == null || aid == null) listOf(t) else
                albumCache.getOrPut(aid) { container.db.library().albumTracksOnce(aid).filter { !it.missing } }
                    .filter { app.mymusic.core.classical.Classical.parseTitle(it.title).let { p -> p.movement != null && p.work == work.work } }
                    .sortedWith(compareBy({ it.discNumber ?: 1 }, { it.trackNumber ?: 0 })).ifEmpty { listOf(t) }
            siblings.forEach { out.putIfAbsent(it.id, it) }
        }
        return out.values.toList()
    }

    private suspend fun tracksInOrder(ids: List<String>): List<TrackEntity> {
        if (ids.isEmpty()) return emptyList()
        val byId = HashMap<String, TrackEntity>()
        ids.distinct().chunked(500).forEach { chunk -> container.db.library().tracksByIds(chunk).forEach { byId[it.id] = it } }
        return ids.mapNotNull { byId[it] }
    }
}
