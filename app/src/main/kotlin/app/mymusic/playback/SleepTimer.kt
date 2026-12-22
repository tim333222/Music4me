@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.mymusic.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Sleep timer living next to the player (not in the UI), so it works with the app and the screen off.
 * Ends after some minutes, at the end of the song, or at the end of the album. The music never cuts off:
 * the last [FADE_MS] fade out gently, like falling asleep to a record.
 */
class SleepTimer(private val scope: CoroutineScope) {
    enum class Mode { OFF, MINUTES, TRACK, ALBUM }

    val mode = MutableStateFlow(Mode.OFF)
    /** When the timer ends (only for [Mode.MINUTES]). */
    val endsAtMs = MutableStateFlow<Long?>(null)
    /** Old name, kept for the existing screens: "ends with this song or album". */
    val endOfTrack = MutableStateFlow(false)
    /** A timer that starts with the next playback (e.g. after asking the DJ for music to fall asleep to). */
    val armedMinutes = MutableStateFlow<Int?>(null)

    private var job: Job? = null
    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { if (mode.value == Mode.ALBUM) armAlbumEnd() }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) armedMinutes.value?.let { m -> armedMinutes.value = null; startMinutes(m) }
        }
    }

    @Volatile var player: ExoPlayer? = null
        set(value) {
            field?.removeListener(listener)
            field = value
            value?.addListener(listener)
        }

    fun startMinutes(minutes: Int) {
        cancel()
        mode.value = Mode.MINUTES
        schedule(System.currentTimeMillis() + minutes * 60_000L)
    }

    /** "+5 Min": longer, without starting over (also brings back a fading song). */
    fun extend(minutes: Int) {
        val end = endsAtMs.value ?: return startMinutes(minutes)
        job?.cancel()
        scope.launch(Dispatchers.Main) { player?.volume = 1f }
        schedule(maxOf(end, System.currentTimeMillis()) + minutes * 60_000L)
    }

    private fun schedule(end: Long) {
        endsAtMs.value = end
        job = scope.launch(Dispatchers.Main) {
            delay((end - System.currentTimeMillis() - FADE_MS).coerceAtLeast(0))
            val p = player
            if (p != null && p.isPlaying) {
                // An ease-out curve: the volume sinks slowly at first, then softly to silence.
                val steps = 60
                for (i in steps downTo 1) { val x = i / steps.toFloat(); p.volume = x * x; delay(FADE_MS / steps) }
                p.pause()
                p.volume = 1f
            }
            endsAtMs.value = null
            mode.value = Mode.OFF
        }
    }

    /** Pause when the current song has finished. */
    fun startEndOfTrack() {
        cancel()
        mode.value = Mode.TRACK; endOfTrack.value = true
        scope.launch(Dispatchers.Main) { player?.pauseAtEndOfMediaItems = true }
    }

    /** Pause when the album that's playing now has finished (the next song belongs to another album, or nothing follows). */
    fun startEndOfAlbum() {
        cancel()
        mode.value = Mode.ALBUM; endOfTrack.value = true
        armAlbumEnd()
    }

    private fun armAlbumEnd() = scope.launch(Dispatchers.Main) {
        val p = player ?: return@launch
        val next = p.nextMediaItemIndex
        val album = p.currentMediaItem?.mediaMetadata?.albumTitle?.toString()
        val nextAlbum = if (next == androidx.media3.common.C.INDEX_UNSET) null else p.getMediaItemAt(next).mediaMetadata.albumTitle?.toString()
        p.pauseAtEndOfMediaItems = album == null || nextAlbum != album
    }

    /** Starts [minutes] with the next playback (shown in the player as armed). */
    fun armOnPlay(minutes: Int) {
        if (mode.value != Mode.OFF) return
        if (player?.isPlaying == true) startMinutes(minutes) else armedMinutes.value = minutes
    }

    fun cancel() {
        job?.cancel()
        job = null
        endsAtMs.value = null
        endOfTrack.value = false
        armedMinutes.value = null
        mode.value = Mode.OFF
        scope.launch(Dispatchers.Main) { player?.let { it.volume = 1f; it.pauseAtEndOfMediaItems = false } }
    }

    /** Called by the service when playback stopped at the end of an item. */
    fun onPausedAtEndOfItem() {
        if (mode.value != Mode.TRACK && mode.value != Mode.ALBUM) return
        mode.value = Mode.OFF
        endOfTrack.value = false
        player?.pauseAtEndOfMediaItems = false
    }

    companion object { const val FADE_MS = 30_000L }
}
