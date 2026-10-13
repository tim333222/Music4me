package app.mymusic.lyrics

import app.mymusic.core.lyrics.LyricsCandidate
import app.mymusic.core.lyrics.LyricsMatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * LRCLIB (https://lrclib.net): a free, open lyrics database with an official public API for music players.
 * Only artist, title, album and duration are sent; no account, key or personal data.
 * Network errors are thrown (never mistaken for "no lyrics"), so they are not cached.
 */
class LrcLib(base: OkHttpClient) {
    private val http = base.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    /** Collects candidates three ways (exact, structured search, free-text search) and returns them all. */
    fun candidates(q: LyricsMatcher.Query, trace: MutableList<String>): List<LyricsCandidate> {
        val out = LinkedHashMap<Long, LyricsCandidate>()
        val artist = LyricsMatcher.mainArtist(q.artist)
        val title = LyricsMatcher.cleanTitle(q.title)
        val duration = q.durationSec // local copy: smart casts don't work across modules
        if (duration != null && duration > 0) {
            val exact = get(artist, title, q.album, duration) ?: if (q.album != null) get(artist, title, null, duration) else null
            exact?.let { out[it.id] = it }
            trace += "LRCLIB exakt: " + if (exact != null) "Treffer" else "kein Treffer"
        }
        val structured = search(listOf("track_name" to title, "artist_name" to artist))
        structured.forEach { out.putIfAbsent(it.id, it) }
        val free = search(listOf("q" to "$artist $title"))
        free.forEach { out.putIfAbsent(it.id, it) }
        trace += "LRCLIB Suche: ${structured.size + free.size} Ergebnisse"
        return out.values.toList()
    }

    /** Free-text search for the manual picker. */
    fun search(query: String): List<LyricsCandidate> = search(listOf("q" to query))

    private fun get(artist: String, title: String, album: String?, durationSec: Int): LyricsCandidate? {
        val url = BASE.toHttpUrl().newBuilder().addPathSegments("api/get")
            .addQueryParameter("artist_name", artist).addQueryParameter("track_name", title)
            .apply { if (!album.isNullOrBlank()) addQueryParameter("album_name", album) }
            .addQueryParameter("duration", durationSec.toString()).build()
        http.newCall(request(url.toString())).execute().use { r ->
            if (r.code == 404) return null
            if (!r.isSuccessful) throw IOException("LRCLIB antwortet mit HTTP ${r.code}")
            return parse(JSONObject(r.body.string()))
        }
    }

    private fun search(params: List<Pair<String, String>>): List<LyricsCandidate> {
        val b = BASE.toHttpUrl().newBuilder().addPathSegments("api/search")
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        http.newCall(request(b.build().toString())).execute().use { r ->
            if (!r.isSuccessful) throw IOException("LRCLIB-Suche antwortet mit HTTP ${r.code}")
            val arr = JSONArray(r.body.string())
            return (0 until arr.length()).mapNotNull { runCatching { parse(arr.getJSONObject(it)) }.getOrNull() }
        }
    }

    private fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() && it != "null" }

    private fun parse(o: JSONObject) = LyricsCandidate(
        id = o.optLong("id"),
        artist = o.optString("artistName"),
        title = o.optString("trackName"),
        album = o.text("albumName"),
        durationSec = o.optDouble("duration").takeIf { !it.isNaN() },
        synced = o.text("syncedLyrics"),
        plain = o.text("plainLyrics"),
        instrumental = o.optBoolean("instrumental"),
    )

    private fun request(url: String) = Request.Builder().url(url)
        .header("User-Agent", "MyMusic/1.0 (Android; personal Subsonic player)") // LRCLIB asks clients to identify themselves
        .build()

    companion object { const val BASE = "https://lrclib.net" }
}
