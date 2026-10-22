@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.mymusic.podcast

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.mymusic.AppContainer
import app.mymusic.MyMusicApp
import app.mymusic.core.podcast.Opml
import app.mymusic.core.podcast.RssParser
import app.mymusic.data.db.EpisodeEntity
import app.mymusic.data.db.EpisodeRow
import app.mymusic.data.db.PodcastEntity
import app.mymusic.download.MusicDownloadService
import app.mymusic.playback.MediaItems
import app.mymusic.subsonic.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Podcasts: subscribe (Apple's public podcast directory or any RSS feed), refresh, remember where you stopped,
 * download for offline. Feeds are loaded directly from the podcasters; only search terms go to the directory.
 */
class PodcastRepository(private val context: Context, private val container: AppContainer) {
    private val dao get() = container.db.podcasts()
    private val http = SubsonicClient.defaultHttp.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    data class SearchResult(val title: String, val author: String?, val feedUrl: String, val imageUrl: String?, val genre: String?, val episodes: Int?)

    suspend fun search(term: String): List<SearchResult> = withContext(Dispatchers.IO) {
        if (term.isBlank()) return@withContext emptyList()
        val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("media", "podcast").addQueryParameter("entity", "podcast")
            .addQueryParameter("term", term.trim()).addQueryParameter("limit", "30").build()
        http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Podcast-Verzeichnis antwortet mit HTTP ${r.code}")
            val arr = JSONObject(r.body.string()).optJSONArray("results") ?: return@withContext emptyList()
            (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { o ->
                val feed = o.optString("feedUrl").takeIf { it.startsWith("http") } ?: return@mapNotNull null
                SearchResult(o.optString("collectionName"), o.optString("artistName").ifBlank { null }, feed,
                    o.optString("artworkUrl600").ifBlank { o.optString("artworkUrl100") }.ifBlank { null },
                    o.optString("primaryGenreName").ifBlank { null }, o.optInt("trackCount").takeIf { it > 0 })
            }
        }
    }

    /** Subscribes to a feed (URL from search or typed in) and loads its episodes. Returns the podcast ID. */
    suspend fun subscribe(feedUrl: String): String = withContext(Dispatchers.IO) {
        val url = feedUrl.trim().let { if (it.startsWith("http")) it else "https://$it" }
        val id = podcastId(url)
        dao.podcastOnce(id)?.let { return@withContext id }
        val (feed, etag, modified) = fetch(url, null, null) ?: throw IOException("Feed ist leer")
        dao.upsertPodcast(PodcastEntity(id, url, feed.title, feed.author, feed.description, feed.imageUrl, System.currentTimeMillis(),
            System.currentTimeMillis(), etag, modified))
        store(id, feed.episodes)
        PodcastRefreshWorker.schedule(context)
        container.hubSync.record("podcast", id, org.json.JSONObject().put("feed", url).toString())
        id
    }

    suspend fun unsubscribe(podcastId: String) = withContext(Dispatchers.IO) {
        // Only report a real change — otherwise two devices could keep sending each other the same cancellation.
        if (dao.podcastOnce(podcastId) != null) container.hubSync.record("podcast", podcastId, null)
        dao.episodesOnce(podcastId, 100_000).forEach { removeDownload(it.episode.id) }
        dao.deleteEpisodes(podcastId)
        dao.deletePodcast(podcastId)
    }

    /** Refreshes all subscriptions; returns the number of new episodes. */
    suspend fun refreshAll(): Int = withContext(Dispatchers.IO) {
        var added = 0
        for (p in dao.allPodcasts()) {
            added += runCatching { refresh(p) }.getOrDefault(0)
            if (p.autoDownload) dao.latestUnplayed(p.id, 2).forEach { download(it.id, it.audioUrl) }
        }
        added
    }

    private suspend fun refresh(p: PodcastEntity): Int {
        val result = fetch(p.feedUrl, p.etag, p.lastModified)
        if (result == null) { dao.upsertPodcast(p.copy(lastRefreshMs = System.currentTimeMillis())); return 0 } // 304: unchanged
        val (feed, etag, modified) = result
        dao.upsertPodcast(p.copy(title = feed.title, author = feed.author, description = feed.description, imageUrl = feed.imageUrl ?: p.imageUrl,
            lastRefreshMs = System.currentTimeMillis(), etag = etag, lastModified = modified))
        val before = dao.episodesOnce(p.id, 100_000).size
        store(p.id, feed.episodes)
        return (dao.episodesOnce(p.id, 100_000).size - before).coerceAtLeast(0)
    }

    private suspend fun store(podcastId: String, episodes: List<app.mymusic.core.podcast.FeedEpisode>) {
        val now = System.currentTimeMillis()
        dao.insertEpisodes(episodes.map { e ->
            EpisodeEntity(episodeId(podcastId, e.guid), podcastId, e.guid, e.title, e.description.take(4000), e.audioUrl, e.mimeType,
                e.publishedAtMs, e.durationSec, e.imageUrl, addedAtMs = now)
        })
    }

    /** Conditional GET: null when the feed has not changed since the last visit. */
    private fun fetch(url: String, etag: String?, modified: String?): Triple<app.mymusic.core.podcast.Feed, String?, String?>? {
        val req = Request.Builder().url(url).header("User-Agent", UA)
            .apply { etag?.let { header("If-None-Match", it) }; modified?.let { header("If-Modified-Since", it) } }.build()
        http.newCall(req).execute().use { r ->
            if (r.code == 304) return null
            if (!r.isSuccessful) throw IOException("Feed antwortet mit HTTP ${r.code}")
            val feed = try { RssParser.parse(r.body.byteStream()) } catch (e: Exception) { throw IOException("Das ist kein gültiger Podcast-Feed") }
            return Triple(feed, r.header("ETag"), r.header("Last-Modified"))
        }
    }

    // ---------------------------------------------------------------- playback

    fun mediaItem(row: EpisodeRow): MediaItem {
        val e = row.episode
        val art = (e.imageUrl ?: row.podcastImage)?.let { AppContainer.urlContentUri(it) } // also shown in Android Auto
        val meta = MediaMetadata.Builder()
            .setTitle(e.title).setArtist(row.podcastTitle).setAlbumTitle(row.podcastTitle)
            .setArtworkUri(art).setIsPlayable(true).setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
            .setExtras(Bundle().apply { putLong(MediaItems.EXTRA_DURATION_MS, (e.durationSec ?: 0) * 1000L) })
            .build()
        val uri = Uri.parse(e.audioUrl)
        return MediaItem.Builder().setMediaId(PREFIX + e.id).setUri(uri).setMediaMetadata(meta)
            // The URL survives the trip from the UI to the playback service (plain URIs are stripped on the way).
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .build()
    }

    /** Media items for a mix of track and episode IDs, in order (used to restore the queue). */
    suspend fun mediaItemsFor(ids: List<String>): List<MediaItem> {
        val episodeIds = ids.filter { it.startsWith(PREFIX) }.map { it.removePrefix(PREFIX) }
        val episodes = if (episodeIds.isEmpty()) emptyMap() else dao.episodeRows(episodeIds).associateBy { PREFIX + it.episode.id }
        val tracks = container.brain.tracksInOrder(ids.filterNot { it.startsWith(PREFIX) }).associateBy { it.id }
        return ids.mapNotNull { id -> episodes[id]?.let(::mediaItem) ?: tracks[id]?.let(MediaItems::fromTrack) }
    }

    /** The episode and where to continue (0 if it was finished). */
    suspend fun episodeWithPosition(mediaId: String): Pair<MediaItem, Long>? {
        val row = dao.episodeRows(listOf(mediaId.removePrefix(PREFIX))).firstOrNull() ?: return null
        return mediaItem(row) to (if (row.episode.played) 0L else row.episode.positionMs)
    }

    /** Called by the player: remembers the position; near the end the episode counts as heard. */
    suspend fun saveProgress(mediaId: String, positionMs: Long, durationMs: Long, ended: Boolean = false) {
        if (!mediaId.startsWith(PREFIX)) return
        val id = mediaId.removePrefix(PREFIX)
        if (ended || (durationMs > 0 && positionMs >= durationMs - 45_000)) dao.setPlayed(id, true)
        else if (positionMs > 5_000) dao.setProgress(id, positionMs)
    }

    suspend fun setPlayed(episodeId: String, played: Boolean) = dao.setPlayed(episodeId, played)
    suspend fun setAutoDownload(podcastId: String, on: Boolean) {
        dao.setAutoDownload(podcastId, on)
        if (on) dao.latestUnplayed(podcastId, 2).forEach { download(it.id, it.audioUrl) }
    }

    // ---------------------------------------------------------------- downloads

    suspend fun download(episodeId: String, audioUrl: String) = withContext(Dispatchers.Main) {
        container.downloads.manager() // make sure the manager is up
        DownloadService.sendAddDownload(context, MusicDownloadService::class.java,
            DownloadRequest.Builder(PREFIX + episodeId, Uri.parse(audioUrl)).build(), false)
    }

    suspend fun removeDownload(episodeId: String) = withContext(Dispatchers.Main) {
        DownloadService.sendRemoveDownload(context, MusicDownloadService::class.java, PREFIX + episodeId, false)
    }

    // ---------------------------------------------------------------- OPML

    suspend fun importOpml(text: String): Pair<Int, Int> {
        val entries = Opml.parse(text)
        var ok = 0
        for (e in entries) if (runCatching { subscribe(e.feedUrl) }.isSuccess) ok++
        return ok to entries.size
    }

    suspend fun exportOpml(): String = Opml.write(dao.allPodcasts().map { Opml.Entry(it.title, it.feedUrl) })

    companion object {
        const val PREFIX = "ep:"
        private const val UA = "MyMusic/1.0.0 (Android podcast player; https://github.com/tim333222/Music4me)"
        private fun hash(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
        fun podcastId(feedUrl: String) = hash(feedUrl.trim())
        fun episodeId(podcastId: String, guid: String) = hash("$podcastId|$guid")
    }
}

/** Checks for new episodes every 6 hours (and downloads them where auto-download is on). */
class PodcastRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val podcasts = (applicationContext as MyMusicApp).container.podcasts
        return try { podcasts.refreshAll(); Result.success() } catch (e: Exception) { Result.retry() }
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<PodcastRefreshWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("podcast-refresh", ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<PodcastRefreshWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork("podcast-refresh-now", ExistingWorkPolicy.REPLACE, req)
        }
    }
}
