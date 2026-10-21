@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.mymusic.playback

import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Sleep timer living next to the player (not in the UI), so it works with the app closed.
 * The last 10 seconds fade out gently instead of cutting off.
 */
class SleepTimer(private val scope: CoroutineScope) {
    val endsAtMs = MutableStateFlow<Long?>(null)
    val endOfTrack = MutableStateFlow(false)
    @Volatile var player: ExoPlayer? = null
    private var job: Job? = null

    fun startMinutes(minutes: Int) {
        cancel()
        val end = System.currentTimeMillis() + minutes * 60_000L
        endsAtMs.value = end
        job = scope.launch(Dispatchers.Main) {
            delay((end - System.currentTimeMillis() - FADE_MS).coerceAtLeast(0))
            val p = player
            if (p != null) {
                val steps = 20
                for (i in steps downTo 1) { p.volume = i / steps.toFloat(); delay(FADE_MS / steps) }
                p.pause()
                p.volume = 1f
            }
            endsAtMs.value = null
        }
    }

    /** Pause when the current title has finished. */
    fun startEndOfTrack() {
        cancel()
        endOfTrack.value = true
        scope.launch(Dispatchers.Main) { player?.pauseAtEndOfMediaItems = true }
    }

    fun cancel() {
        job?.cancel()
        job = null
        endsAtMs.value = null
        endOfTrack.value = false
        scope.launch(Dispatchers.Main) { player?.let { it.volume = 1f; it.pauseAtEndOfMediaItems = false } }
    }

    /** Called by the service when playback stopped at the end of an item. */
    fun onPausedAtEndOfItem() {
        if (!endOfTrack.value) return
        endOfTrack.value = false
        player?.pauseAtEndOfMediaItems = false
    }

    companion object { private const val FADE_MS = 10_000L }
}
