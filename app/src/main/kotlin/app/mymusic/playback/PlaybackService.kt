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

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(openApp)
            .setBitmapLoader(CoverBitmapLoader(container, applicationContext))
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    /** Swiping the app away keeps music playing; if nothing is playing, the service ends. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        history?.finish(skipped = false)
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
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
                    val items = runCatching { auto.voice(voiceQuery.toString()) }.getOrDefault(emptyList())
                    MediaSession.MediaItemsWithStartPosition(items, 0, 0L)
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
