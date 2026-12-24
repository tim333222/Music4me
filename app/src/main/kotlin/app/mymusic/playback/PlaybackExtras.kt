@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.mymusic.playback

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import android.widget.RemoteViews
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.mymusic.AppContainer
import app.mymusic.MainActivity
import app.mymusic.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import kotlin.math.pow

/**
 * Sound and surroundings of the player:
 *  - even loudness: songs with ReplayGain information in the file are brought to the same level (only quieter, never distorted);
 *  - soft transitions in DJ mixes: the end of a song fades out, the next one fades in — like a DJ, while albums stay untouched;
 *  - keeps the home-screen widget current.
 */
class PlaybackExtras(private val context: Context, private val container: AppContainer, private val scope: CoroutineScope) {
    private val gains get() = container.replayGains
    @Volatile private var even = true
    @Volatile private var soft = true
    private var job: Job? = null
    private var player: ExoPlayer? = null

    init { scope.launch { container.settings.prefs.collect { even = it.evenLoudness; soft = it.djTransitions } } }

    fun attach(p: ExoPlayer) {
        player = p
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) { apply(p); Widget.update(context, p) }
            override fun onIsPlayingChanged(isPlaying: Boolean) { Widget.update(context, p); if (isPlaying) loop(p) else job?.cancel() }
        })
    }

    private fun base(p: ExoPlayer): Float {
        if (!even) return 1f
        val id = p.currentMediaItem?.mediaId ?: return 1f
        val gainDb = gains.get(id) ?: return 1f
        // Pull loud masters down to a common level; quiet ones stay as they are (no boosting, no clipping).
        return 10.0.pow((gainDb.coerceAtMost(0.0)) / 20.0).toFloat().coerceIn(0.25f, 1f)
    }

    private fun apply(p: ExoPlayer) { if (container.sleep.endsAtMs.value == null || (container.sleep.endsAtMs.value!! - System.currentTimeMillis()) > SleepTimer.FADE_MS) p.volume = base(p) }

    /** Watches the position while playing: fades at the edges of songs in DJ mixes. */
    private fun loop(p: ExoPlayer) {
        job?.cancel()
        job = scope.launch(Dispatchers.Main) {
            while (isActive) {
                delay(150)
                val sleepEnd = container.sleep.endsAtMs.value
                if (sleepEnd != null && sleepEnd - System.currentTimeMillis() <= SleepTimer.FADE_MS) continue // the sleep timer is fading
                val id = p.currentMediaItem?.mediaId ?: continue
                val inMix = soft && container.lastMix.value?.second?.contains(id) == true
                val b = base(p)
                if (!inMix) { if (p.volume != b) p.volume = b; continue }
                val pos = p.currentPosition; val dur = p.duration
                val fadeIn = (pos / 1500f).coerceIn(0f, 1f)
                val fadeOut = if (dur > 20_000 && p.hasNextMediaItem()) ((dur - pos) / 4000f).coerceIn(0f, 1f) else 1f
                p.volume = b * minOf(fadeIn, fadeOut).let { it * it * (3 - 2 * it) } .coerceAtLeast(0.05f)
            }
        }
    }
}

/** Loudness information from the files (sent by the hub), stored on the phone: song ID → gain in dB. */
class ReplayGains(context: Context) {
    private val file = File(context.filesDir, "replaygain.json")
    @Volatile private var map: Map<String, Double> = runCatching { JSONObject(file.readText()).let { o -> o.keys().asSequence().associateWith { k -> o.getDouble(k) } } }.getOrDefault(emptyMap())
    fun get(id: String) = map[id]
    @Synchronized fun putAll(values: Map<String, Double>) {
        if (values.isEmpty()) return
        map = map + values
        runCatching { file.writeText(JSONObject(map as Map<*, *>).toString()) }
    }
}

/** The home-screen widget: cover, title, previous · play/pause · next, and a DJ button. */
class Widget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { manager.updateAppWidget(it, views(context, null, null, false, null)) }
    }

    companion object {
        private fun mediaButton(context: Context, key: Int): PendingIntent {
            val i = Intent(Intent.ACTION_MEDIA_BUTTON).setClass(context, PlaybackService::class.java)
                .putExtra(Intent.EXTRA_KEY_EVENT, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, key))
            return PendingIntent.getForegroundService(context, key, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        private fun openApp(context: Context, route: String?, code: Int) = PendingIntent.getActivity(context, code,
            Intent(context, MainActivity::class.java).apply { route?.let { putExtra("open", it) }; flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        fun views(context: Context, title: String?, artist: String?, playing: Boolean, cover: android.graphics.Bitmap?): RemoteViews =
            RemoteViews(context.packageName, R.layout.widget_player).apply {
                setTextViewText(R.id.widget_title, title ?: "MyMusic")
                setTextViewText(R.id.widget_artist, artist ?: "Tippe auf DJ für einen Mix")
                if (cover != null) setImageViewBitmap(R.id.widget_cover, cover) else setImageViewResource(R.id.widget_cover, R.mipmap.ic_launcher)
                setImageViewResource(R.id.widget_play, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
                setOnClickPendingIntent(R.id.widget_prev, mediaButton(context, android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS))
                setOnClickPendingIntent(R.id.widget_play, mediaButton(context, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
                setOnClickPendingIntent(R.id.widget_next, mediaButton(context, android.view.KeyEvent.KEYCODE_MEDIA_NEXT))
                setOnClickPendingIntent(R.id.widget_dj, openApp(context, null, 11))
                setOnClickPendingIntent(R.id.widget_cover, openApp(context, "player", 12))
            }

        fun update(context: Context, p: ExoPlayer) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, Widget::class.java))
            if (ids.isEmpty()) return
            val m = p.mediaMetadata
            val title = m.title?.toString(); val artist = m.artist?.toString(); val playing = p.isPlaying
            val id = p.currentMediaItem?.mediaId
            val c = (context.applicationContext as app.mymusic.MyMusicApp).container
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                val coverId = id?.let { runCatching { c.db.library().coverArtFor(it) }.getOrNull() }
                val bmp = coverId?.let { c.covers.present(it) }?.let { CoverStore.decodeForSystem(it, 240) }
                withContext(Dispatchers.Main) { ids.forEach { manager.updateAppWidget(it, views(context, title, artist, playing, bmp)) } }
            }
        }
    }
}
