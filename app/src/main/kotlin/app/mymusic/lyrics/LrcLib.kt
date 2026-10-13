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
class LrcLib(base: OkHttpClient, private val baseUrl: () -> String) {
    private val http = base.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    private val root get() = baseUrl().trim().trimEnd('/').ifEmpty { BASE }

    /** A readable reason for a failed request, used in the diagnostics. */
    class LrcLibException(message: String) : IOException(message)

    /**
     * LRCLIB fronts its API with a firewall and is sometimes overloaded: temporary answers (429/502/503/504)
     * are retried twice with a short pause before giving up.
     */
    private fun <T> call(url: String, handle: (okhttp3.Response) -> T): T {
        var lastCode = 0
        for (attempt in 0..2) {
            try {
                http.newCall(request(url)).execute().use { r ->
                    if (r.code !in RETRY_CODES) return handle(r)
                    lastCode = r.code
                }
            } catch (e: java.net.UnknownHostException) {
                throw LrcLibException("${host()} nicht erreichbar (Name nicht auflösbar) – evtl. blockiert ein Filter im Netz")
            } catch (e: javax.net.ssl.SSLException) {
                throw LrcLibException("Sichere Verbindung zu ${host()} gestört – evtl. blockiert ein Filter im Netz")
            } catch (e: java.net.SocketTimeoutException) {
                if (attempt == 2) throw LrcLibException("${host()} antwortet nicht (Zeitüberschreitung)")
            }
            Thread.sleep(if (attempt == 0) 800L else 2500L)
        }
        throw LrcLibException(when (lastCode) {
            429 -> "${host()} bremst gerade zu viele Anfragen (HTTP 429) – gleich nochmal versuchen"
            else -> "${host()} ist gerade überlastet oder gestört (HTTP $lastCode) – später nochmal versuchen"
        })
    }

    private fun host() = runCatching { root.toHttpUrl().host }.getOrDefault("LRCLIB")

    /** For the settings screen: is the lyrics server reachable and answering? */
    fun ping(): String = call("$root/api/search?q=test") { r ->
        if (r.isSuccessful) "${host()} erreichbar ✓" else "${host()} antwortet mit HTTP ${r.code}"
    }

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
        val url = root.toHttpUrl().newBuilder().addPathSegments("api/get")
            .addQueryParameter("artist_name", artist).addQueryParameter("track_name", title)
            .apply { if (!album.isNullOrBlank()) addQueryParameter("album_name", album) }
            .addQueryParameter("duration", durationSec.toString()).build()
        return call(url.toString()) { r ->
            when {
                r.code == 404 -> null
                !r.isSuccessful -> throw LrcLibException("${host()} antwortet mit HTTP ${r.code}")
                else -> parse(JSONObject(r.body.string()))
            }
        }
    }

    private fun search(params: List<Pair<String, String>>): List<LyricsCandidate> {
        val b = root.toHttpUrl().newBuilder().addPathSegments("api/search")
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return call(b.build().toString()) { r ->
            if (!r.isSuccessful) throw LrcLibException("${host()}-Suche antwortet mit HTTP ${r.code}")
            val arr = JSONArray(r.body.string())
            (0 until arr.length()).mapNotNull { runCatching { parse(arr.getJSONObject(it)) }.getOrNull() }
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
        // LRCLIB asks clients to identify themselves as "Name vX (homepage)"; its firewall drops unattributed requests.
        .header("User-Agent", USER_AGENT)
        .header("Accept", "application/json")
        .build()

    companion object {
        const val BASE = "https://lrclib.net"
        const val USER_AGENT = "MyMusic v1.0.0 (https://github.com/tim333222/Music4me)"
        private val RETRY_CODES = setOf(429, 502, 503, 504)
    }
}
