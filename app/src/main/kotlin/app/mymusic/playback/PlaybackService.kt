package app.mymusic.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.mymusic.MainActivity
import app.mymusic.MyMusicApp
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * The one place where music plays. Runs as a foreground media service, so playback continues with the
 * screen off or the app closed; lock screen, notification, headset/Bluetooth and (later) Android Auto
 * all control this same session.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private var history: PlayHistory? = null
    private var autoLibrary: AutoLibrary? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var queueStore: QueueStore? = null
    private var saveJob: Job? = null
    private var exo: ExoPlayer? = null
    private val searchResults = java.util.concurrent.ConcurrentHashMap<String, List<MediaItem>>()

    override fun onCreate() {
        super.onCreate()
        val container = (application as MyMusicApp).container
        autoLibrary = AutoLibrary(container)

        // Offline copy first, server otherwise (see Downloads).
        val dataSources = container.downloads.playbackDataSource

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSources))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones are unplugged
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        history = PlayHistory(container, player).also(player::addListener)
        container.sleep.player = player
        container.endlessDj.player = player
        app.mymusic.playback.PlaybackExtras(applicationContext, container, scope).attach(player)

        // Queue survives restarts: restore once, then save on every change (debounced) and while playing.
        val store = QueueStore(java.io.File(filesDir, "queue.json")).also { queueStore = it }
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onEvents(p: androidx.media3.common.Player, events: androidx.media3.common.Player.Events) {
                if (events.containsAny(
                        androidx.media3.common.Player.EVENT_TIMELINE_CHANGED, androidx.media3.common.Player.EVENT_MEDIA_ITEM_TRANSITION,
                        androidx.media3.common.Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, androidx.media3.common.Player.EVENT_REPEAT_MODE_CHANGED,
                        androidx.media3.common.Player.EVENT_IS_PLAYING_CHANGED,
                    )
                ) scheduleSave(player)
            }
            // Podcast progress: remember where you stopped; finished episodes count as heard.
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (!isPlaying) saveEpisode(player) }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == androidx.media3.common.Player.STATE_ENDED) saveEpisode(player, ended = true)
            }
            override fun onPositionDiscontinuity(
                old: androidx.media3.common.Player.PositionInfo, new: androidx.media3.common.Player.PositionInfo, reason: Int,
            ) {
                val oldId = old.mediaItem?.mediaId ?: return
                if (!oldId.startsWith("ep:") || oldId == new.mediaItem?.mediaId) return
                val duration = old.mediaItem?.mediaMetadata?.extras?.getLong(MediaItems.EXTRA_DURATION_MS) ?: 0L
                val ended = reason == androidx.media3.common.Player.DISCONTINUITY_REASON_AUTO_TRANSITION
                scope.launch { runCatching { container.podcasts.saveProgress(oldId, old.positionMs, duration, ended) } }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) container.sleep.onPausedAtEndOfItem()
            }
        })
        main.launch {
            val saved = withContext(Dispatchers.IO) { store.read() } ?: return@launch
            val items = container.podcasts.mediaItemsFor(saved.ids) // music and podcast episodes, in order
            if (player.mediaItemCount > 0 || items.isEmpty()) return@launch // something new is already playing
            val currentId = saved.ids.getOrNull(saved.index)
            val index = items.indexOfFirst { it.mediaId == currentId }.coerceAtLeast(0)
            player.setMediaItems(items, index, if (items.getOrNull(index)?.mediaId == currentId) saved.positionMs else 0L)
            player.shuffleModeEnabled = saved.shuffle
            player.repeatMode = saved.repeatMode
            player.prepare() // ready to continue, but doesn't start playing by itself
        }
        main.launch {
            while (true) { delay(15_000); if (player.isPlaying) { saveNow(player); saveEpisode(player) } }
        }

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // The heart in the notification, on the lock screen and the watch follows the song that's playing.
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { refreshHeart(mediaItem?.mediaId) }
        })
        player.setShuffleOrder(QueueShuffleOrder(IntArray(0)))
        exo = player
        // Play from the notification, lock screen or headphones always works — also after an error or at the end.
        val sessionPlayer = object : androidx.media3.common.ForwardingPlayer(player) {
            override fun play() {
                // A watch, headphones or the car say "play" but nothing is loaded (e.g. after Android closed the app):
                // continue the last queue exactly where it stopped.
                if (mediaItemCount == 0) { main.launch { if (restoreQueue(player)) player.play() }; return }
                when (playbackState) {
                    androidx.media3.common.Player.STATE_IDLE -> prepare()
                    androidx.media3.common.Player.STATE_ENDED -> seekToDefaultPosition()
                }
                super.play()
            }
        }
        // NAS briefly unreachable, Wi-Fi switch …: try again by itself (up to 3 times per song).
        player.addListener(object : androidx.media3.common.Player.Listener {
            private var retries = 0
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { retries = 0 }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val network = error.errorCode in androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED..androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                if (network && retries < 3) { retries++; main.launch { delay(2000L * retries); player.prepare() } }
            }
        })
        session = MediaLibrarySession.Builder(this, sessionPlayer, LibraryCallback())
            .setSessionActivity(openApp)
            .setMediaButtonPreferences(listOf(heartButton(false)))
            .setBitmapLoader(CoverBitmapLoader(container, applicationContext))
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    private val favCommand = androidx.media3.session.SessionCommand("mymusic.fav", android.os.Bundle.EMPTY)

    private fun heartButton(on: Boolean) = androidx.media3.session.CommandButton.Builder(
        if (on) androidx.media3.session.CommandButton.ICON_HEART_FILLED else androidx.media3.session.CommandButton.ICON_HEART_UNFILLED)
        .setDisplayName(if (on) "Aus Lieblingssongs entfernen" else "Zu Lieblingssongs").setSessionCommand(favCommand).build()

    private fun refreshHeart(id: String?) {
        val container = (application as MyMusicApp).container
        scope.launch {
            val on = id != null && !id.startsWith("ep:") && !id.startsWith("ext:") && runCatching { container.db.library().tracksByIds(listOf(id)).firstOrNull()?.starred }.getOrNull() == true
            withContext(Dispatchers.Main) { session?.setMediaButtonPreferences(listOf(heartButton(on))) }
        }
    }

    /** ♥ from the notification, lock screen or watch: like in the app (saved at once, synced later). */
    private fun toggleHeart() {
        val container = (application as MyMusicApp).container
        val id = session?.player?.currentMediaItem?.mediaId?.takeIf { !it.startsWith("ep:") && !it.startsWith("ext:") } ?: return
        scope.launch {
            val now = container.db.library().tracksByIds(listOf(id)).firstOrNull()?.starred == true
            container.db.library().setStarred(id, !now)
            if (container.hub != null) container.hubSync.record("star", id, if (!now) "1" else null) else container.outbox.star(id, !now)
            container.brain.catalogChanged()
            withContext(Dispatchers.Main) { session?.setMediaButtonPreferences(listOf(heartButton(!now))) }
        }
    }

    /** Swiping the app away keeps music playing; if nothing is playing, the service ends. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    private fun saveEpisode(player: ExoPlayer, ended: Boolean = false) {
        val id = player.currentMediaItem?.mediaId ?: return
        if (!id.startsWith("ep:")) return
        val position = player.currentPosition
        val duration = player.duration.takeIf { it > 0 } ?: 0L
        val podcasts = (application as MyMusicApp).container.podcasts
        scope.launch { runCatching { podcasts.saveProgress(id, position, duration, ended) } }
    }

    private fun scheduleSave(player: ExoPlayer) {
        saveJob?.cancel()
        saveJob = main.launch { delay(1500); saveNow(player) }
    }

    /** Reads the player on the main thread, writes the file in the background. */
    private fun saveNow(player: ExoPlayer) {
        val store = queueStore ?: return
        if (player.mediaItemCount == 0) return
        val snapshot = QueueStore.Saved(
            ids = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId },
            index = player.currentMediaItemIndex,
            positionMs = player.currentPosition.coerceAtLeast(0),
            shuffle = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
        )
        scope.launch(Dispatchers.IO) { runCatching { store.write(snapshot) } }
    }

    override fun onDestroy() {
        exo?.let { p ->
            saveJob?.cancel()
            val store = queueStore
            if (store != null && p.mediaItemCount > 0) runCatching {
                store.write(QueueStore.Saved(List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId }, p.currentMediaItemIndex,
                    p.currentPosition.coerceAtLeast(0), p.shuffleModeEnabled, p.repeatMode))
            }
        }
        (application as MyMusicApp).container.sleep.player = null
        (application as MyMusicApp).container.endlessDj.player = null
        main.cancel()
        history?.finish(skipped = false)
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    /** Loads the last queue (songs and episodes, position, shuffle, repeat). False if there is nothing to continue. */
    private suspend fun restoreQueue(player: ExoPlayer): Boolean {
        val saved = withContext(Dispatchers.IO) { queueStore?.read() } ?: return false
        val items = (application as MyMusicApp).container.podcasts.mediaItemsFor(saved.ids)
        if (items.isEmpty() || player.mediaItemCount > 0) return player.mediaItemCount > 0
        val currentId = saved.ids.getOrNull(saved.index)
        val index = items.indexOfFirst { it.mediaId == currentId }.coerceAtLeast(0)
        player.setMediaItems(items, index, if (items.getOrNull(index)?.mediaId == currentId) saved.positionMs else 0L)
        player.shuffleModeEnabled = saved.shuffle
        player.repeatMode = saved.repeatMode
        player.prepare()
        return true
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().add(favCommand).build())
                .build()

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: androidx.media3.session.SessionCommand,
                                     args: android.os.Bundle): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
            if (customCommand.customAction == favCommand.customAction) { toggleHeart(); return com.google.common.util.concurrent.Futures.immediateFuture(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS)) }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        /**
         * Buttons from outside — smartwatch (Mi Fitness, Wear OS), Bluetooth headphones, car, keyboard: handled here
         * directly, so play, pause, next and previous always reach the player, whatever sends them.
         * The headset button keeps Media3's own handling (double press = next).
         */
        override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent): Boolean {
            val event: android.view.KeyEvent = androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java)
                ?: return false
            val handled = event.keyCode in setOf(android.view.KeyEvent.KEYCODE_MEDIA_PLAY, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE,
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                android.view.KeyEvent.KEYCODE_MEDIA_STOP)
            if (!handled) return false
            if (event.action != android.view.KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true // one press = one action
            val p = session.player
            when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> p.play()
                android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_STOP -> p.pause()
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (p.playWhenReady && p.playbackState != androidx.media3.common.Player.STATE_ENDED) p.pause() else p.play()
                android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> p.seekToNext()
                android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> p.seekToPrevious()
            }
            return true
        }

        private val auto get() = autoLibrary!!

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(LibraryResult.ofItem(auto.root(), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val items = runCatching { auto.children(parentId, page, pageSize) }.getOrDefault(emptyList())
            LibraryResult.ofItemList(items, params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            runCatching { auto.item(mediaId) }.getOrNull()?.let { LibraryResult.ofItem(it, null) }
                ?: LibraryResult.ofError<MediaItem>(SessionError.ERROR_BAD_VALUE)
        }

        /**
         * "Play" from a Bluetooth device, the car or the system media controls while the app isn't running:
         * continue the last queue exactly where it stopped.
         */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val container = (application as MyMusicApp).container
            val saved = QueueStore(java.io.File(filesDir, "queue.json")).read() ?: throw UnsupportedOperationException("Nichts zum Fortsetzen")
            val items = container.podcasts.mediaItemsFor(saved.ids)
            if (items.isEmpty()) throw UnsupportedOperationException("Nichts zum Fortsetzen")
            val currentId = saved.ids.getOrNull(saved.index)
            val index = items.indexOfFirst { it.mediaId == currentId }.coerceAtLeast(0)
            MediaSession.MediaItemsWithStartPosition(items, index, if (items.getOrNull(index)?.mediaId == currentId) saved.positionMs else 0L)
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = scope.future {
            val results = runCatching { auto.search(query) }.getOrDefault(emptyList())
            searchResults[query] = results
            session.notifySearchResultChanged(browser, query, results.size, params)
            LibraryResult.ofVoid(params)
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val all = searchResults[query] ?: runCatching { auto.search(query) }.getOrDefault(emptyList())
            val size = pageSize.coerceIn(1, 500)
            LibraryResult.ofItemList(all.drop(page.coerceAtLeast(0) * size).take(size), params)
        }

        /** Collections, tapped tracks and voice requests are expanded into real, playable tracks here. */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val single = mediaItems.singleOrNull()
            val voiceQuery = single?.requestMetadata?.searchQuery
            when {
                single != null && single.mediaId.isEmpty() && voiceQuery != null -> {
                    val items = runCatching { auto.voice(voiceQuery) }.getOrDefault(emptyList())
                    MediaSession.MediaItemsWithStartPosition(items, 0, 0L)
                }
                single != null && single.mediaId.startsWith("ep:") -> {
                    // A podcast episode: continue where you stopped (unless a position was given explicitly).
                    val ep = runCatching { (application as MyMusicApp).container.podcasts.episodeWithPosition(single.mediaId) }.getOrNull()
                    val position = if (startPositionMs > 0) startPositionMs else ep?.second ?: 0L
                    MediaSession.MediaItemsWithStartPosition(listOf(ep?.first ?: MediaItems.withPlaybackUri(single)), 0, position)
                }
                single != null -> {
                    val expanded = runCatching { auto.expand(single.mediaId) }.getOrNull()
                    if (expanded != null) MediaSession.MediaItemsWithStartPosition(expanded.first, expanded.second, 0L)
                    else MediaSession.MediaItemsWithStartPosition(listOf(MediaItems.withPlaybackUri(single)), startIndex, startPositionMs)
                }
                else -> MediaSession.MediaItemsWithStartPosition(mediaItems.map(MediaItems::withPlaybackUri), startIndex, startPositionMs)
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            mediaItems.flatMap { item ->
                runCatching { auto.expand(item.mediaId) }.getOrNull()?.let { (list, index) ->
                    if (item.mediaId.startsWith("t:")) listOf(list[index]) else list
                } ?: listOf(MediaItems.withPlaybackUri(item))
            }.toMutableList()
        }
    }

    companion object {
        const val ROOT_ID = "root"
    }
}
