package app.mymusic.lyrics

import app.mymusic.core.catalog.TitleParser
import app.mymusic.core.lyrics.LrcParser
import app.mymusic.core.lyrics.Lyrics
import app.mymusic.core.lyrics.LyricsSourceKind
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * LRCLIB (https://lrclib.net) – a free, open lyrics database with an official public API intended for
 * music players. Only artist, title, album and duration are sent; no account, no key, no personal data.
 */
class LrcLib(private val http: OkHttpClient) {
    data class Hit(val lyrics: Lyrics?, val instrumental: Boolean)

    fun find(artist: String, title: String, album: String?, durationSec: Int?): Hit? {
        val cleanTitle = TitleParser.parse(title).baseTitle
        val mainArtist = artist.split(Regex("\\s+(?:feat\\.?|ft\\.?|featuring)\\s+|\\s*[(\\[]feat", RegexOption.IGNORE_CASE)).first().trim()
        // 1. Exact lookup (fast, precise when tags are good)
        if (durationSec != null && durationSec > 0) {
            for ((a, t) in listOf(artist to title, mainArtist to cleanTitle).distinct()) {
                get(a, t, album, durationSec)?.let { return it }
            }
        }
        // 2. Search, then pick the closest duration (prefer synced)
        val results = search(mainArtist, cleanTitle) ?: return null
        val best = (0 until results.length()).map { results.getJSONObject(it) }
            .filter { durationSec == null || durationSec <= 0 || abs(it.optDouble("duration", 0.0) - durationSec) <= 4 }
            .sortedWith(compareBy<JSONObject> { if (it.optString("syncedLyrics").isNotBlank()) 0 else 1 }
                .thenBy { if (durationSec == null) 0.0 else abs(it.optDouble("duration", 0.0) - durationSec) })
            .firstOrNull() ?: return null
        return toHit(best)
    }

    private fun get(artist: String, title: String, album: String?, durationSec: Int): Hit? {
        val url = BASE.toHttpUrl().newBuilder().addPathSegments("api/get")
            .addQueryParameter("artist_name", artist).addQueryParameter("track_name", title)
            .apply { if (!album.isNullOrBlank()) addQueryParameter("album_name", album) }
            .addQueryParameter("duration", durationSec.toString()).build()
        http.newCall(request(url.toString())).execute().use { r ->
            if (r.code == 404) return null
            if (!r.isSuccessful) throw java.io.IOException("LRCLIB HTTP ${r.code}")
            return toHit(JSONObject(r.body.string()))
        }
    }

    private fun search(artist: String, title: String): JSONArray? {
        val url = BASE.toHttpUrl().newBuilder().addPathSegments("api/search")
            .addQueryParameter("track_name", title).addQueryParameter("artist_name", artist).build()
        http.newCall(request(url.toString())).execute().use { r ->
            if (!r.isSuccessful) return null
            return JSONArray(r.body.string())
        }
    }

    private fun toHit(o: JSONObject): Hit {
        if (o.optBoolean("instrumental")) return Hit(null, instrumental = true)
        val synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
        val plain = o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
        val text = synced ?: plain ?: return Hit(null, instrumental = false)
        return Hit(LrcParser.parse(text, LyricsSourceKind.USER_PROVIDER).takeIf { !it.isEmpty }, instrumental = false)
    }

    private fun request(url: String) = Request.Builder().url(url)
        .header("User-Agent", "MyMusic/1.0 (Android; personal Subsonic player)") // LRCLIB asks clients to identify themselves
        .build()

    companion object { const val BASE = "https://lrclib.net" }
}
