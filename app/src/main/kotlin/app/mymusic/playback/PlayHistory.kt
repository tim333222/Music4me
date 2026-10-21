package app.mymusic.playback

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import app.mymusic.AppContainer
import app.mymusic.data.db.ListeningEventEntity
import kotlinx.coroutines.launch

/**
 * Records what was really listened to: time actually playing (pauses excluded), whether the user
 * skipped, and the track length. Feeds the local recommendation engine; full listens are also
 * scrobbled to the server so its play counts stay correct.
 */
class PlayHistory(private val container: AppContainer, private val player: Player) : Player.Listener {
    private var trackId: String? = null
    private var startedAtWall = 0L
    private var playedMs = 0L
    private var playingSince: Long? = null
    private var durationMs = 0L

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (isPlaying) {
            if (playingSince == null) playingSince = now
        } else {
            playingSince?.let { playedMs += now - it }
            playingSince = null
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_READY && player.duration > 0) durationMs = player.duration
        if (playbackState == Player.STATE_ENDED) finish(skipped = false)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        finish(skipped = reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        if (mediaItem != null) begin(mediaItem)
    }

    private fun begin(item: MediaItem) {
        trackId = item.mediaId
        startedAtWall = System.currentTimeMillis()
        playedMs = 0
        playingSince = if (player.isPlaying) SystemClock.elapsedRealtime() else null
        durationMs = item.mediaMetadata.extras?.getLong(MediaItems.EXTRA_DURATION_MS) ?: 0L
    }

    fun finish(skipped: Boolean) {
        val id = trackId ?: return
        playingSince?.let { playedMs += SystemClock.elapsedRealtime() - it }
        playingSince = null
        trackId = null
        if (id.startsWith("ep:") || id.startsWith("ext:")) return // podcasts / external streams don't shape your music taste
        val listened = playedMs
        if (listened < 2_000) return // a few seconds is browsing, not listening
        val event = ListeningEventEntity(
            trackId = id, startedAtMs = startedAtWall, listenedMs = listened,
            durationMs = durationMs, skippedByUser = skipped,
        )
        val started = startedAtWall
        val fullListen = durationMs > 0 && (listened >= durationMs / 2 || listened >= 4 * 60_000)
        container.appScope.launch {
            container.db.user().insertListeningEvent(event)
            container.brain.tasteChanged()
            // Home sync: the Mac (and every other device) learns what you listened to.
            container.hubSync.record("listening", "$id@$started", app.mymusic.sync.HubSync.listeningJson(id, started, listened, durationMs, skipped))
            // Queued: also counts listens made offline (e.g. in the car) once the server is back.
            if (fullListen && container.prefs.scrobble && container.hub == null) container.outbox.scrobble(id, started)
        }
    }
}
