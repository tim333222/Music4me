package app.mymusic.ui.player

import app.mymusic.util.safeFlow
import android.app.Application
import android.content.ComponentName
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.mymusic.data.db.TrackEntity
import app.mymusic.playback.MediaItems
import app.mymusic.playback.PlaybackService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch

data class NowPlaying(
    val hasMedia: Boolean = false,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val queueIndex: Int = 0,
    val queueSize: Int = 0,
    val error: String? = null,
    val coverArt: String? = null,
    val mediaId: String? = null,
    val upNext: List<QueueItem> = emptyList(),
    val speed: Float = 1f,
)

data class QueueItem(val index: Int, val title: String, val artist: String?, val coverArt: String?)

sealed interface LyricsUi {
    data object Hidden : LyricsUi
    data object Loading : LyricsUi
    data class None(val trace: List<String>) : LyricsUi
    data class Instrumental(val trace: List<String>) : LyricsUi
    data class Failed(val message: String, val trace: List<String>) : LyricsUi
    data class Ready(val lyrics: app.mymusic.core.lyrics.Lyrics, val trace: List<String>) : LyricsUi
}

data class LyricsSearchUi(
    val open: Boolean = false,
    val query: String = "",
    val busy: Boolean = false,
    val results: List<app.mymusic.core.lyrics.LyricsCandidate> = emptyList(),
    val error: String? = null,
)

/** UI side of playback: a MediaController talking to [PlaybackService]. The UI never owns the player. */
class PlayerViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as app.mymusic.MyMusicApp).container
    private val _state = MutableStateFlow(NowPlaying())

    // ---- lyrics
    val lyrics = MutableStateFlow<LyricsUi>(LyricsUi.Hidden)
    /** Manual timing correction (positive = lyrics earlier), kept per track for this session. */
    val lyricsOffsetMs = MutableStateFlow(0L)
    private val offsets = HashMap<String, Long>()
    private var lyricsVisible = false
    private var lyricsTrack: String? = null

    // ---- favourite state of the current track (live from the database)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val currentStarred: kotlinx.coroutines.flow.StateFlow<Boolean> = _state
        .map { it.mediaId }.distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(false) else container.db.library().starred(id).map { it == true } }
        .safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val message = MutableStateFlow<String?>(null)
    /** After liking the current song: offer to build a playlist from it (trackId, title). */
    val suggestPlaylist = MutableStateFlow<Pair<String, String>?>(null)

    // ---- sleep timer (lives in the playback service)
    val sleepEndsAt = container.sleep.endsAtMs
    val sleepEndOfTrack = container.sleep.endOfTrack
    val sleepMode = container.sleep.mode
    val sleepArmed = container.sleep.armedMinutes
    fun sleepIn(minutes: Int) {
        container.sleep.startMinutes(minutes)
        message.value = "☾ Musik hält in " + (if (minutes < 60) "$minutes Minuten" else if (minutes % 60 == 0) "${minutes / 60} Std." else "${minutes / 60},5 Std.") + " an"
    }
    fun extendSleep(minutes: Int) { container.sleep.extend(minutes); message.value = "☾ $minutes Minuten länger" }
    fun sleepAtEndOfTrack() { container.sleep.startEndOfTrack(); message.value = "☾ Hält am Ende dieses Titels an" }
    fun sleepAtEndOfAlbum() { container.sleep.startEndOfAlbum(); message.value = "☾ Hält am Ende des Albums an" }
    fun cancelSleep() { container.sleep.cancel(); message.value = "Schlaftimer aus" }

    /** The song belongs to the DJ mix shown last (then "passt / passt nicht" makes sense). */
    val inDjMix = MutableStateFlow(false)

    private var playerVisible = false
    /** While the big player is open, the lyrics of this and the next song are fetched ahead: the lyrics button opens at once. */
    fun setPlayerVisible(visible: Boolean) { playerVisible = visible; if (visible) preloadLyrics() }

    private val preloaded = HashSet<String>()
    private fun preloadLyrics() {
        val c = controller ?: return
        val items = listOfNotNull(c.currentMediaItem, c.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { c.getMediaItemAt(it) })
        for (item in items) {
            val id = item.mediaId
            if (id.startsWith("ep:") || id.startsWith("ext:") || !preloaded.add(id)) continue
            val m = item.mediaMetadata
            val dur = currentDurationSec(item)
            viewModelScope.launch { runCatching { container.lyrics.load(id, m.artist?.toString(), m.title?.toString(), m.albumTitle?.toString(), dur) } }
        }
    }
    val state: StateFlow<NowPlaying> = _state.asStateFlow()
    /** 30-second previews (Entdecken): played like any song, so lock screen, watch and car work too. */
    fun playPreviews(tracks: List<app.mymusic.discover.PreviewTrack>, index: Int) {
        val c = controller ?: return
        val items = tracks.filter { it.url != null }.mapIndexed { i, t ->
            androidx.media3.common.MediaItem.Builder().setMediaId("ext:preview:$i:${t.url.hashCode()}").setUri(t.url)
                .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle("Hörprobe")
                    .setArtworkUri(t.cover?.let { app.mymusic.AppContainer.coverContentUri("url") .buildUpon().appendQueryParameter("u", it).build() }).build()).build()
        }
        if (items.isEmpty()) { message.value = "Für diese Songs gibt es keine Hörprobe"; return }
        val start = tracks.take(index + 1).count { it.url != null } - 1
        c.setMediaItems(items, start.coerceAtLeast(0), 0); c.prepare(); c.play()
    }

    /** Screenshot tests: shows a given state without a player behind it. */
    @androidx.annotation.VisibleForTesting internal fun preview(s: NowPlaying) { _state.value = s }
    private var controller: MediaController? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            refresh()
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) refreshQueue()
        }
        override fun onPlayerError(error: PlaybackException) {
            _state.value = _state.value.copy(error = describe(error))
        }
    }

    init {
        if (connectToPlayer) viewModelScope.launch {
            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            val c = MediaController.Builder(app, token).buildAsync().await()
            controller = c
            pendingSearch?.let { q -> pendingSearch = null; playFromSearch(q) }
            c.addListener(listener)
            refresh()
            refreshQueue()
            while (true) { // progress updates only while playing; faster while lyrics are on screen
                if (c.isPlaying) refresh()
                delay(if (lyricsVisible) 150 else 500)
            }
        }
    }

    private fun refresh() {
        val c = controller ?: return
        val m = c.mediaMetadata
        _state.value = _state.value.copy(
            hasMedia = c.mediaItemCount > 0,
            title = m.title?.toString(),
            artist = m.artist?.toString(),
            album = m.albumTitle?.toString(),
            isPlaying = c.isPlaying,
            buffering = c.playbackState == Player.STATE_BUFFERING,
            positionMs = c.currentPosition.coerceAtLeast(0),
            durationMs = c.duration.takeIf { it > 0 } ?: 0,
            shuffle = c.shuffleModeEnabled,
            repeatMode = c.repeatMode,
            queueIndex = c.currentMediaItemIndex,
            queueSize = c.mediaItemCount,
            error = if (c.playerError == null) null else _state.value.error,
            coverArt = c.currentMediaItem?.mediaId?.let { coverFromDb[it] } ?: coverId(m.artworkUri),
            speed = c.playbackParameters.speed,
            mediaId = c.currentMediaItem?.mediaId,
        )
        c.currentMediaItem?.mediaId?.let { id -> if (!coverFromDb.containsKey(id)) lookupCover(id) }
        c.currentMediaItem?.mediaId?.let { id -> if (id != ratedTrack) { onTrackChanged(id); if (playerVisible) preloadLyrics() } }
        if (lyricsVisible && c.currentMediaItem?.mediaId != lyricsTrack) loadLyrics()
    }

    fun setLyricsVisible(visible: Boolean) {
        lyricsVisible = visible
        if (visible) loadLyrics() else { lyrics.value = LyricsUi.Hidden; lyricsTrack = null }
    }

    private fun currentDurationSec(item: androidx.media3.common.MediaItem): Int? =
        (item.mediaMetadata.extras?.getLong(MediaItems.EXTRA_DURATION_MS) ?: 0L).takeIf { it > 0 }?.let { (it / 1000).toInt() }
            ?: controller?.duration?.takeIf { it > 0 }?.let { (it / 1000).toInt() }

    private fun loadLyrics(force: Boolean = false) {
        val c = controller ?: return
        val item = c.currentMediaItem ?: return
        val id = item.mediaId
        lyricsTrack = id
        lyricsOffsetMs.value = offsets[id] ?: 0L
        lyrics.value = LyricsUi.Loading
        viewModelScope.launch {
            val m = item.mediaMetadata
            val r = container.lyrics.load(id, m.artist?.toString(), m.title?.toString(), m.albumTitle?.toString(), currentDurationSec(item), force)
            if (lyricsTrack != id) return@launch // the track changed meanwhile
            lyrics.value = r.toUi()
        }
    }

    private fun app.mymusic.lyrics.LyricsRepository.Result.toUi(): LyricsUi = when (this) {
        is app.mymusic.lyrics.LyricsRepository.Result.Found -> LyricsUi.Ready(lyrics, trace)
        is app.mymusic.lyrics.LyricsRepository.Result.None -> LyricsUi.None(trace)
        is app.mymusic.lyrics.LyricsRepository.Result.Instrumental -> LyricsUi.Instrumental(trace)
        is app.mymusic.lyrics.LyricsRepository.Result.Failed -> LyricsUi.Failed(message, trace)
    }

    fun retryLyrics() = loadLyrics(force = true)

    // ---- manual lyrics search
    val lyricsSearch = MutableStateFlow(LyricsSearchUi())

    fun openLyricsSearch() {
        val m = controller?.mediaMetadata
        val q = listOfNotNull(m?.artist?.toString()?.let { app.mymusic.core.lyrics.LyricsMatcher.mainArtist(it) },
            m?.title?.toString()?.let { app.mymusic.core.lyrics.LyricsMatcher.cleanTitle(it) }).joinToString(" ")
        lyricsSearch.value = LyricsSearchUi(open = true, query = q)
        searchLyrics(q)
    }

    fun closeLyricsSearch() { lyricsSearch.value = LyricsSearchUi() }

    fun searchLyrics(query: String) {
        lyricsSearch.value = lyricsSearch.value.copy(query = query, busy = true, error = null)
        if (query.isBlank()) { lyricsSearch.value = lyricsSearch.value.copy(busy = false, results = emptyList()); return }
        viewModelScope.launch {
            lyricsSearch.value = try {
                lyricsSearch.value.copy(busy = false, results = container.lyrics.search(query))
            } catch (e: Exception) {
                lyricsSearch.value.copy(busy = false, error = e.message ?: "Suche fehlgeschlagen (${e.javaClass.simpleName})")
            }
        }
    }

    fun chooseLyrics(c: app.mymusic.core.lyrics.LyricsCandidate) {
        val item = controller?.currentMediaItem ?: return
        viewModelScope.launch {
            val r = container.lyrics.choose(item.mediaId, c, currentDurationSec(item))
            if (lyricsTrack == item.mediaId) lyrics.value = r.toUi()
            closeLyricsSearch()
        }
    }

    fun shiftLyrics(deltaMs: Long) {
        val id = lyricsTrack ?: return
        val v = (lyricsOffsetMs.value + deltaMs).coerceIn(-10_000, 10_000)
        offsets[id] = v
        lyricsOffsetMs.value = v
    }

    // ---- favourites (mirrored to the server with star/unstar)
    fun toggleFavorite(trackId: String? = _state.value.mediaId, current: Boolean = currentStarred.value) {
        val id = trackId ?: return
        viewModelScope.launch {
            try {
                // Works offline: saved on the device at once, sent to the server when it's reachable.
                container.db.library().setStarred(id, !current)
                if (container.hub != null) container.hubSync.record("star", id, if (!current) "1" else null)
                else container.outbox.star(id, !current)
                container.brain.catalogChanged() // favourites feed the recommendations
                if (!current && id == controller?.currentMediaItem?.mediaId) {
                    suggestPlaylist.value = id to (controller?.mediaMetadata?.title?.toString() ?: "")
                } else message.value = if (current) "Aus Favoriten entfernt" else "Zu Favoriten hinzugefügt ♥"
            } catch (e: Exception) {
                message.value = "Favorit konnte nicht gespeichert werden: ${e.message}"
            }
        }
    }

    // ---- queue editing
    fun playNext(tracks: List<TrackEntity>) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        if (c.mediaItemCount == 0) { play(tracks); return }
        c.addMediaItems(c.currentMediaItemIndex + 1, tracks.map(MediaItems::fromTrack))
        message.value = if (tracks.size == 1) "„${tracks[0].title}“ kommt als Nächstes" else "${tracks.size} Titel kommen als Nächstes"
    }

    fun enqueue(tracks: List<TrackEntity>) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        if (c.mediaItemCount == 0) { play(tracks); return }
        // Like Spotify: after the current song and after what you queued before — not at the end of a long list.
        var at = c.currentMediaItemIndex + 1
        while (at < c.mediaItemCount && c.getMediaItemAt(at).mediaId in queued) at++
        c.addMediaItems(at, tracks.map(MediaItems::fromTrack))
        queued += tracks.map { it.id }
        message.value = if (tracks.size == 1) "„${tracks[0].title}“ zur Warteschlange hinzugefügt" else "${tracks.size} Titel zur Warteschlange hinzugefügt"
    }

    fun removeFromQueue(index: Int) { controller?.let { if (index in 0 until it.mediaItemCount && index != it.currentMediaItemIndex) it.removeMediaItem(index) } }

    /** Moves a queued title right behind the current one. */
    fun moveUpNext(index: Int) {
        val c = controller ?: return
        val current = c.currentMediaItemIndex
        if (index == current || index !in 0 until c.mediaItemCount) return
        val target = if (index > current) current + 1 else current
        c.moveMediaItem(index, target)
    }

    /** Covers come straight from the library database — independent of what the session passes along. */
    // Only touched on the main thread (refresh, queue, lookups resume on Main), so plain collections are right here —
    // and unlike ConcurrentHashMap they never throw for a missing (null) key, e.g. when nothing is playing yet.
    private val coverFromDb = HashMap<String, String>()
    private val coverLookups = HashSet<String>()

    // ---- learning from you: "passt" / "passt nicht"
    /** Your rating of the current song in its mix theme: 1, -1 or 0. */
    val rating = MutableStateFlow(0)
    /** Set to the theme name when the app asks "Passt der Song zu …?" (now and then, in DJ mixes). */
    val ratingQuestion = MutableStateFlow<String?>(null)
    private var ratedTrack: String? = null

    private fun themeOf(id: String): String? = container.lastMix.value?.takeIf { id in it.second }?.first

    /** Songs you queued that haven't played yet (they stay together, in order). */
    private val queued = HashSet<String>()

    private fun onTrackChanged(id: String) {
        queued.remove(id)
        ratedTrack = id
        inDjMix.value = themeOf(id) != null
        ratingQuestion.value = null
        rating.value = 0
        if (id.startsWith("ep:") || id.startsWith("ext:")) return
        val theme = themeOf(id)
        viewModelScope.launch {
            rating.value = container.db.feedback().latest(id, theme) ?: 0
            // Now and then (about every fifth song of a DJ mix), and only if not rated yet.
            if (theme != null && rating.value == 0 && kotlin.random.Random.nextInt(5) == 0) ratingQuestion.value = container.lastMixTitle.value ?: theme
        }
    }

    /** Learns from you: +1 "passt", -1 "passt nicht" (that one also skips to the next song). */
    fun rate(value: Int) {
        val c = controller ?: return
        val id = c.currentMediaItem?.mediaId ?: return
        if (id.startsWith("ep:") || id.startsWith("ext:")) return
        // Ratings teach the DJ what fits a mix — they only exist inside DJ mixes.
        val theme = themeOf(id) ?: return
        val themeName = container.lastMixTitle.value ?: theme
        viewModelScope.launch {
            val at = System.currentTimeMillis()
            container.db.feedback().insert(app.mymusic.data.db.TrackFeedbackEntity(trackId = id, value = value, context = theme, atMs = at))
            container.hubSync.record("feedback", "$id@$at", app.mymusic.sync.HubSync.feedbackJson(id, value, theme, at))
            container.brain.tasteChanged()
            rating.value = value
            ratingQuestion.value = null
            message.value = if (value > 0) "Gemerkt 😊 – passt zu „$themeName“" else "Gemerkt – kommt bei „$themeName“ nicht mehr"
            if (value < 0) c.seekToNext()
        }
    }

    private var pendingSearch: String? = null

    /** Voice search ("Spiele …"): handled by the playback service like a request from the car. */
    fun playFromSearch(query: String) {
        val c = controller ?: run { pendingSearch = query; return }
        val item = androidx.media3.common.MediaItem.Builder()
            .setRequestMetadata(androidx.media3.common.MediaItem.RequestMetadata.Builder().setSearchQuery(query.ifBlank { "Überrasch mich" }).build())
            .build()
        c.setMediaItem(item); c.prepare(); c.play()
    }

    private fun lookupCover(id: String) {
        if (id.startsWith("ep:")) return // episodes bring their artwork along
        if (!coverLookups.add(id)) return
        viewModelScope.launch {
            container.db.library().coverArtFor(id)?.let { cover ->
                coverFromDb[id] = cover
                if (_state.value.mediaId == id) _state.value = _state.value.copy(coverArt = cover)
                if (_state.value.upNext.any { it.coverArt == null }) refreshQueue()
            }
        }
    }

    private fun coverId(uri: android.net.Uri?): String? = when {
        uri == null -> null
        uri.scheme == "https" || uri.scheme == "http" -> uri.toString() // podcast artwork
        uri.authority == app.mymusic.AppContainer.COVER_AUTHORITY && uri.lastPathSegment == "url" -> uri.getQueryParameter("u")
        uri.lastPathSegment?.startsWith("t-") == true -> null // song without artwork: the app looks it up itself
        uri.scheme == app.mymusic.AppContainer.SCHEME || uri.authority == app.mymusic.AppContainer.COVER_AUTHORITY -> uri.lastPathSegment
        else -> null
    }

    /** The next titles in actual playback order (respects shuffle). A window, so huge queues stay cheap. */
    private fun refreshQueue() {
        val c = controller ?: return
        val tl = c.currentTimeline
        val out = ArrayList<QueueItem>()
        if (!tl.isEmpty) {
            var i = tl.getNextWindowIndex(c.currentMediaItemIndex, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
            while (i != C.INDEX_UNSET && out.size < 40) {
                val m = c.getMediaItemAt(i).mediaMetadata
                val qid = c.getMediaItemAt(i).mediaId
                out += QueueItem(i, m.title?.toString() ?: "", m.artist?.toString(), coverFromDb[qid] ?: coverId(m.artworkUri))
                if (!coverFromDb.containsKey(qid)) lookupCover(qid)
                i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
            }
        }
        _state.value = _state.value.copy(upNext = out)
    }

    fun jumpTo(index: Int) { controller?.let { it.seekTo(index, 0L); if (!it.isPlaying) it.play() } }

    private fun describe(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "Server nicht erreichbar – Titel kann nicht geladen werden."
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "Der Server liefert diesen Titel nicht (HTTP-Fehler)."
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "Titel nicht gefunden."
        else -> "Wiedergabefehler: ${e.errorCodeName}"
    }

    fun play(tracks: List<TrackEntity>, startIndex: Int = 0, shuffle: Boolean = false) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        c.shuffleModeEnabled = shuffle
        c.setMediaItems(tracks.map(MediaItems::fromTrack), if (shuffle) (tracks.indices).random() else startIndex, 0L)
        c.prepare()
        c.play()
    }

    fun togglePlay() { controller?.let { if (it.isPlaying) it.pause() else { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } } }
    fun next() { controller?.seekToNextMediaItem() }
    fun previous() { controller?.seekToPrevious() }
    fun seekTo(ms: Long) { controller?.seekTo(ms); refresh() }

    // ---- podcasts
    /** Jump within an episode (−15 s / +30 s). */
    fun skipBy(deltaMs: Long) {
        val c = controller ?: return
        val dur = c.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        c.seekTo((c.currentPosition + deltaMs).coerceIn(0, dur)); refresh()
    }

    /** 0.8× … 2× for spoken content; music always plays at 1×. */
    fun cycleSpeed() {
        val c = controller ?: return
        val steps = listOf(1f, 1.2f, 1.5f, 1.75f, 2f, 0.8f)
        val next = steps[(steps.indexOfFirst { kotlin.math.abs(it - c.playbackParameters.speed) < 0.01f } + 1) % steps.size]
        c.setPlaybackSpeed(next); refresh()
    }

    /** Plays any prepared media items (used for podcast episodes), starting at a position. */
    fun playItems(items: List<androidx.media3.common.MediaItem>, index: Int, startPositionMs: Long) {
        val c = controller ?: return
        if (items.isEmpty()) return
        c.setMediaItems(items, index.coerceIn(0, items.lastIndex), startPositionMs)
        c.prepare(); c.play()
    }
    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
    fun cycleRepeat() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    override fun onCleared() {
        controller?.removeListener(listener)
        controller?.release()
        controller = null
    }

    companion object {
        /** Screenshot tests show the player without a playback service. */
        @androidx.annotation.VisibleForTesting internal var connectToPlayer = true
    }
}
