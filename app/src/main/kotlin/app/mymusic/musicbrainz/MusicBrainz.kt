package app.mymusic.musicbrainz

import app.mymusic.core.text.TextNormalizer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * MusicBrainz (open music encyclopedia) and the Cover Art Archive. Free and meant for exactly this; MusicBrainz
 * asks for at most one request per second and a User-Agent that identifies the app — both are respected.
 * Only album title and artist are sent.
 */
class MusicBrainz(base: OkHttpClient) {
    private val http = base.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    data class Release(val id: String, val title: String, val artist: String, val year: Int?, val trackCount: Int?, val score: Int,
                       /** MusicBrainz artist IDs and names of the credit. */
                       val artists: List<Pair<String, String>> = emptyList())

    /** What MusicBrainz knows about an artist (country of origin is used to estimate the language of songs). */
    data class ArtistInfo(val mbid: String, val name: String, val country: String?, val type: String?, val beginYear: Int?, val tags: List<String>)

    /** MusicBrainz is busy (HTTP 503): wait a moment and try the same request again. */
    class Busy : IOException("MusicBrainz ist gerade ausgelastet")
    /** MusicBrainz refused this one request (e.g. odd characters in a title) — skip it, don't stop everything. */
    class Rejected(code: Int) : IOException("MusicBrainz lehnt diese Anfrage ab (HTTP $code)")
    data class Match(val release: Release, val confidence: Double)

    /** Best release for an album, or null when nothing fits well enough (never guessed). */
    /** Releases for one search query, as plain candidates for the (tested) core matcher. */
    fun searchReleases(query: String): List<app.mymusic.core.meta.ReleaseCandidate> {
        val url = "https://musicbrainz.org/ws/2/release/".toHttpUrl().newBuilder()
            .addQueryParameter("query", query).addQueryParameter("fmt", "json").addQueryParameter("limit", "10").build()
        val arr = get(url.toString())?.optJSONArray("releases") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { r ->
            val credits = r.optJSONArray("artist-credit")
            val credit = credits?.let { a -> (0 until a.length()).joinToString("") { i -> a.getJSONObject(i).let { c -> c.optString("name") + c.optString("joinphrase") } } } ?: ""
            val names = credits?.let { a -> (0 until a.length()).mapNotNull { i -> a.getJSONObject(i).optJSONObject("artist")?.optString("name") } } ?: emptyList()
            val ids = credits?.let { a -> (0 until a.length()).mapNotNull { i -> a.getJSONObject(i).optJSONObject("artist")?.let { ar -> ar.optString("id").takeIf { it.isNotEmpty() }?.let { it to ar.optString("name") } } } } ?: emptyList()
            lastArtistIds[r.optString("id")] = ids
            app.mymusic.core.meta.ReleaseCandidate(r.optString("id"), r.optString("title"), credit, names, r.optInt("score"),
                r.optInt("track-count", -1).takeIf { it > 0 }, r.optString("date").take(4).toIntOrNull(),
                r.optJSONObject("release-group")?.optString("id")?.takeIf { it.isNotEmpty() })
        }
    }

    /**
     * One release with its complete track list (titles, lengths, positions, track artists), the album's original
     * year and its genres — what the track-list check compares your songs with.
     */
    fun releaseDetails(id: String): app.mymusic.core.meta.ReleaseDetails? {
        val o = get("https://musicbrainz.org/ws/2/release/$id?inc=recordings+artist-credits+release-groups+genres&fmt=json", allow404 = true) ?: return null
        val credit = creditOf(o.optJSONArray("artist-credit"))
        val rg = o.optJSONObject("release-group")
        val year = rg?.optString("first-release-date")?.take(4)?.toIntOrNull() ?: o.optString("date").take(4).toIntOrNull()
        fun genres(x: JSONObject?) = x?.optJSONArray("genres")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.sortedByDescending { it.optInt("count") }.map { it.optString("name") } } ?: emptyList()
        val tracks = ArrayList<app.mymusic.core.meta.ReleaseTrack>()
        val media = o.optJSONArray("media")
        if (media != null) for (m in 0 until media.length()) {
            val medium = media.getJSONObject(m)
            val disc = medium.optInt("position", m + 1)
            val arr = medium.optJSONArray("tracks") ?: continue
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                val rec = t.optJSONObject("recording")
                val len = t.optLong("length", 0).takeIf { it > 0 } ?: rec?.optLong("length", 0)?.takeIf { it > 0 }
                tracks += app.mymusic.core.meta.ReleaseTrack(rec?.optString("id") ?: t.optString("id"), t.optString("title").ifBlank { rec?.optString("title") ?: "" },
                    creditOf(t.optJSONArray("artist-credit")).ifBlank { credit }, len?.let { (it / 1000).toInt() }, t.optInt("position", i + 1), disc)
            }
        }
        return app.mymusic.core.meta.ReleaseDetails(o.optString("id"), o.optString("title"), credit, year,
            rg?.optString("id")?.ifEmpty { null }, tracks, (genres(o) + genres(rg)).distinct().take(5))
    }

    private fun creditOf(a: org.json.JSONArray?): String =
        a?.let { (0 until it.length()).joinToString("") { i -> it.getJSONObject(i).let { c -> c.optString("name") + c.optString("joinphrase") } } }?.trim() ?: ""

    /** MusicBrainz artist IDs of the releases seen in the last searches (to learn about those artists). */
    val lastArtistIds = HashMap<String, List<Pair<String, String>>>()

    fun findRelease(album: String, artist: String?, songCount: Int?): Match? {
        val clean = { s: String -> s.replace("\"", " ").trim() }
        val q = buildString {
            append("release:\"${clean(album)}\"")
            if (!artist.isNullOrBlank()) append(" AND artist:\"${clean(artist)}\"")
        }
        val url = "https://musicbrainz.org/ws/2/release/".toHttpUrl().newBuilder()
            .addQueryParameter("query", q).addQueryParameter("fmt", "json").addQueryParameter("limit", "8").build()
        val json = get(url.toString()) ?: return null
        val releases = json.optJSONArray("releases") ?: return null
        val wantTitle = TextNormalizer.matchKey(album)
        val wantArtist = artist?.let { TextNormalizer.matchKey(it) }
        return (0 until releases.length()).map { releases.getJSONObject(it) }.mapNotNull { r ->
            val title = r.optString("title")
            val credit = r.optJSONArray("artist-credit")?.let { a -> (0 until a.length()).joinToString("") { i -> a.getJSONObject(i).let { c -> c.optString("name") + c.optString("joinphrase") } } } ?: ""
            val t = TextNormalizer.matchKey(title)
            val titleOk = t == wantTitle || (wantTitle.length >= 4 && (t.contains(wantTitle) || wantTitle.contains(t)))
            val a = TextNormalizer.matchKey(credit)
            val artistOk = wantArtist == null || a == wantArtist || (wantArtist.length >= 3 && (a.contains(wantArtist) || wantArtist.contains(a)))
            val score = r.optInt("score")
            if (!titleOk || !artistOk || score < 80) return@mapNotNull null
            val tc = r.optInt("track-count", -1).takeIf { it > 0 }
            val countFit = if (tc != null && songCount != null && songCount > 0) 1.0 - abs(tc - songCount).toDouble() / maxOf(tc, songCount) else 0.5
            val ids = r.optJSONArray("artist-credit")?.let { a -> (0 until a.length()).mapNotNull { i ->
                a.getJSONObject(i).optJSONObject("artist")?.let { ar -> ar.optString("id").takeIf { it.isNotEmpty() }?.let { it to ar.optString("name") } } } } ?: emptyList()
            val release = Release(r.optString("id"), title, credit, r.optString("date").take(4).toIntOrNull(), tc, score, ids)
            Match(release, score / 100.0 + (if (t == wantTitle) 0.5 else 0.2) + countFit * 0.6)
        }.maxByOrNull { it.confidence }
    }

    /** Front cover URL from the Cover Art Archive, or null if there is none. */
    fun frontCover(releaseId: String): String? {
        val json = get("https://coverartarchive.org/release/$releaseId", allow404 = true) ?: return null
        val images = json.optJSONArray("images") ?: return null
        val hasFront = (0 until images.length()).any { images.getJSONObject(it).optBoolean("front") }
        return if (hasFront) "https://coverartarchive.org/release/$releaseId/front-500" else null
    }

    /** Front cover of the release group (any edition of the album) — many more albums have one there. */
    fun groupCover(groupId: String): String? {
        val json = get("https://coverartarchive.org/release-group/$groupId", allow404 = true) ?: return null
        val images = json.optJSONArray("images") ?: return null
        val hasFront = (0 until images.length()).any { images.getJSONObject(it).optBoolean("front") }
        return if (hasFront) "https://coverartarchive.org/release-group/$groupId/front-500" else null
    }

    /** Release group of a release (one MusicBrainz request). */
    fun releaseGroupOf(releaseId: String): String? =
        get("https://musicbrainz.org/ws/2/release/$releaseId?fmt=json&inc=release-groups", allow404 = true)
            ?.optJSONObject("release-group")?.optString("id")?.takeIf { it.isNotEmpty() }

    /** Recordings (songs) for a query, with the album they first appeared on (prefers official albums). */
    fun searchRecordings(query: String): List<app.mymusic.core.meta.RecordingCandidate> {
        val url = "https://musicbrainz.org/ws/2/recording/".toHttpUrl().newBuilder()
            .addQueryParameter("query", query).addQueryParameter("fmt", "json").addQueryParameter("limit", "10").build()
        val arr = get(url.toString())?.optJSONArray("recordings") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { r ->
            val credits = r.optJSONArray("artist-credit")
            val credit = credits?.let { a -> (0 until a.length()).joinToString("") { i -> a.getJSONObject(i).let { c -> c.optString("name") + c.optString("joinphrase") } } } ?: ""
            val releases = r.optJSONArray("releases")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()
            val rel = releases.sortedWith(compareBy<org.json.JSONObject>(
                { if (it.optJSONObject("release-group")?.optString("primary-type") == "Album") 0 else 1 },
                { if (it.optString("status") == "Official") 0 else 1 },
                { it.optString("date").ifEmpty { "9999" } },
            )).firstOrNull()
            val tags = r.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).optString("name") } } ?: emptyList()
            app.mymusic.core.meta.RecordingCandidate(r.optString("id"), r.optString("title"), credit,
                r.optLong("length", 0).takeIf { it > 0 }?.let { (it / 1000).toInt() },
                rel?.optString("title")?.ifEmpty { null }, rel?.optString("date")?.take(4)?.toIntOrNull(),
                rel?.optJSONObject("release-group")?.optString("id")?.ifEmpty { null }, tags, r.optInt("score"))
        }
    }

    /** Artist details by MusicBrainz ID. */
    fun artist(mbid: String): ArtistInfo? = get("https://musicbrainz.org/ws/2/artist/$mbid?fmt=json&inc=tags", allow404 = true)?.let(::parseArtist)

    /** Finds an artist by name — only a confident, exact-name match is accepted. */
    fun findArtist(name: String): ArtistInfo? {
        val url = "https://musicbrainz.org/ws/2/artist/".toHttpUrl().newBuilder()
            .addQueryParameter("query", "artist:\"${name.replace("\"", " ").trim()}\"").addQueryParameter("fmt", "json").addQueryParameter("limit", "5").build()
        val arr = get(url.toString())?.optJSONArray("artists") ?: return null
        val want = TextNormalizer.matchKey(name)
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optInt("score") >= 90 }
            .firstOrNull { o ->
                TextNormalizer.matchKey(o.optString("name")) == want ||
                    (o.optJSONArray("aliases")?.let { a -> (0 until a.length()).any { i -> TextNormalizer.matchKey(a.getJSONObject(i).optString("name")) == want } } ?: false)
            }?.let(::parseArtist)
    }

    private fun parseArtist(o: JSONObject): ArtistInfo {
        val country = o.optString("country").takeIf { it.length == 2 }
            ?: o.optJSONObject("area")?.optJSONArray("iso-3166-1-codes")?.optString(0)?.takeIf { it.length == 2 }
        val tags = o.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.sortedByDescending { it.optInt("count") }.map { it.optString("name") } } ?: emptyList()
        return ArtistInfo(o.optString("id"), o.optString("name"), country, o.optString("type").ifBlank { null },
            o.optJSONObject("life-span")?.optString("begin")?.take(4)?.toIntOrNull(), tags.take(8))
    }

    private fun get(url: String, allow404: Boolean = false): JSONObject? {
        val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept", "application/json").build()
        http.newCall(req).execute().use { r ->
            if (r.code == 404 && allow404) return null
            // 429/5xx (also 502/504 from their gateway): MusicBrainz is overloaded — retried later, never a reason to stop.
            if (r.code == 429 || r.code >= 500) throw Busy()
            if (r.code in 400..499) throw Rejected(r.code)
            if (!r.isSuccessful) throw IOException("MusicBrainz antwortet mit HTTP ${r.code}")
            return JSONObject(r.body.string())
        }
    }

    companion object {
        const val USER_AGENT = "MyMusic/1.0.0 ( https://github.com/tim333222/Music4me )"
        /** Where a release can be looked at: MusicBrainz, or Deezer/Apple Music for releases found there ("dz:…", "it:…"). */
        fun releaseUrl(id: String) = when {
            id.startsWith("dz:") -> "https://www.deezer.com/album/" + id.removePrefix("dz:")
            id.startsWith("it:") -> "https://music.apple.com/album/" + id.removePrefix("it:")
            else -> "https://musicbrainz.org/release/$id"
        }
        fun isMusicBrainz(id: String?) = id != null && !id.startsWith("dz:") && !id.startsWith("it:") && id != "manual"
    }
}
