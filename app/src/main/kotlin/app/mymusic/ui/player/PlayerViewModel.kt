package app.mymusic.ui.player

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
)

data class QueueItem(val index: Int, val title: String, val artist: String?, val coverArt: String?)

sealed interface LyricsUi {
    data object Hidden : LyricsUi
    data object Loading : LyricsUi
    data object None : LyricsUi
    data object Instrumental : LyricsUi
    data class Failed(val message: String) : LyricsUi
    data class Ready(val lyrics: app.mymusic.core.lyrics.Lyrics) : LyricsUi
}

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
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val message = MutableStateFlow<String?>(null)
    val state: StateFlow<NowPlaying> = _state.asStateFlow()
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
        viewModelScope.launch {
            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            val c = MediaController.Builder(app, token).buildAsync().await()
            controller = c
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
            coverArt = coverId(m.artworkUri),
            mediaId = c.currentMediaItem?.mediaId,
        )
        if (lyricsVisible && c.currentMediaItem?.mediaId != lyricsTrack) loadLyrics()
    }

    fun setLyricsVisible(visible: Boolean) {
        lyricsVisible = visible
        if (visible) loadLyrics() else { lyrics.value = LyricsUi.Hidden; lyricsTrack = null }
    }

    private fun loadLyrics() {
        val c = controller ?: return
        val item = c.currentMediaItem ?: return
        val id = item.mediaId
        lyricsTrack = id
        lyricsOffsetMs.value = offsets[id] ?: 0L
        lyrics.value = LyricsUi.Loading
        viewModelScope.launch {
            val m = item.mediaMetadata
            val durationSec = (m.extras?.getLong(MediaItems.EXTRA_DURATION_MS) ?: 0L).takeIf { it > 0 }?.let { (it / 1000).toInt() }
                ?: (controller?.duration?.takeIf { it > 0 }?.let { (it / 1000).toInt() })
            val r = container.lyrics.load(id, m.artist?.toString(), m.title?.toString(), m.albumTitle?.toString(), durationSec)
            if (lyricsTrack != id) return@launch // the track changed meanwhile
            lyrics.value = when (r) {
                is app.mymusic.lyrics.LyricsRepository.Result.Found -> LyricsUi.Ready(r.lyrics)
                app.mymusic.lyrics.LyricsRepository.Result.None -> LyricsUi.None
                app.mymusic.lyrics.LyricsRepository.Result.Instrumental -> LyricsUi.Instrumental
                is app.mymusic.lyrics.LyricsRepository.Result.Failed -> LyricsUi.Failed(r.message)
            }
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
            val config = container.settings.current() ?: return@launch
            try {
                container.client(config).call(if (current) "unstar" else "star", listOf("id" to id))
                container.db.library().setStarred(id, !current)
                container.brain.catalogChanged() // favourites feed the recommendations
                message.value = if (current) "Aus Favoriten entfernt" else "Zu Favoriten hinzugefügt ♥"
            } catch (e: app.mymusic.subsonic.SubsonicException) {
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
        c.addMediaItems(tracks.map(MediaItems::fromTrack))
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

    private fun coverId(uri: android.net.Uri?): String? =
        uri?.takeIf { it.scheme == app.mymusic.AppContainer.SCHEME || it.authority == app.mymusic.AppContainer.COVER_AUTHORITY }?.lastPathSegment

    /** The next titles in actual playback order (respects shuffle). A window, so huge queues stay cheap. */
    private fun refreshQueue() {
        val c = controller ?: return
        val tl = c.currentTimeline
        val out = ArrayList<QueueItem>()
        if (!tl.isEmpty) {
            var i = tl.getNextWindowIndex(c.currentMediaItemIndex, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
            while (i != C.INDEX_UNSET && out.size < 40) {
                val m = c.getMediaItemAt(i).mediaMetadata
                out += QueueItem(i, m.title?.toString() ?: "", m.artist?.toString(), coverId(m.artworkUri))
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
}
