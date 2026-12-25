package app.mymusic.playback

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.mymusic.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The endless DJ: when a DJ mix is nearly over, ten more songs of the same kind are added to the queue —
 * new ones each time, never repeats from this session. Lives next to the player, so it works with the
 * screen off and in the car. Stops as soon as you play something else.
 */
class EndlessDj(private val container: AppContainer, private val scope: CoroutineScope) {
    @Volatile private var busy = false
    @Volatile private var enabled = true
    private var round = 0

    init { scope.launch { container.settings.prefs.collect { enabled = it.endlessDj } } }

    val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) { player?.let(::check) }
    }

    var player: ExoPlayer? = null
        set(value) { field?.removeListener(listener); field = value; value?.addListener(listener) }

    private fun check(p: ExoPlayer) {
        if (busy || !enabled) return
        val mix = container.lastMix.value ?: return
        val spec = container.lastMixSpec.value ?: return
        val current = p.currentMediaItem?.mediaId ?: return
        if (current !in mix.second) return // you're playing something else now
        if (p.mediaItemCount - p.currentMediaItemIndex - 1 > 2) return
        val queued = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }.toSet()
        busy = true
        scope.launch {
            try {
                val brain = container.brain.get(container.lastMixWorld)
                round++
                val next = withContext(Dispatchers.Default) {
                    brain.engine.generate(spec.copy(excludeTrackIds = spec.excludeTrackIds + queued + mix.second, pinnedTrackIds = emptyList(),
                        seedTrackIds = spec.seedTrackIds, randomSeed = spec.randomSeed + 101 * round, maxTracks = 12, targetDurationSec = null))
                }
                val tracks = container.brain.tracksInOrder(next.trackIds).filter { it.id !in queued }.take(10)
                if (tracks.isEmpty()) return@launch
                withContext(Dispatchers.Main) {
                    val pl = player ?: return@withContext
                    if (pl.currentMediaItem?.mediaId !in mix.second) return@withContext
                    pl.addMediaItems(tracks.map(MediaItems::fromTrack))
                }
                container.lastMix.value = mix.first to (mix.second + tracks.map { it.id })
            } catch (e: Exception) {
                // no continuation this time; the queue simply ends
            } finally { busy = false }
        }
    }
}
