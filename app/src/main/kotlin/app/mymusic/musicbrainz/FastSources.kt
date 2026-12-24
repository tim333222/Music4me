package app.mymusic.musicbrainz

import app.mymusic.core.meta.ReleaseCandidate
import app.mymusic.core.meta.ReleaseDetails
import app.mymusic.core.meta.ReleaseTrack
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Fast catalogues next to MusicBrainz: Deezer (no key, ~10 requests per second) and Apple's iTunes
 * catalogue. Both know complete track lists with lengths, positions and discs, the release date, genres,
 * big covers and (Deezer) the barcode — through which MusicBrainz finds its exact release in one request.
 * IDs: "dz:<id>" and "it:<id>".
 */
class FastSources(private val http: OkHttpClient) {
    class Unavailable(msg: String) : java.io.IOException(msg)

    // ------------------------------------------------------------------ Deezer

    suspend fun deezerSearch(artist: String?, rawAlbum: String): List<ReleaseCandidate> {
        val album = app.mymusic.core.meta.ReleaseMatcher.cleanTitle(rawAlbum) // "… [Remastered] CD1" finds nothing at Deezer
        val queries = listOfNotNull(
            artist?.takeIf { it.isNotBlank() && !it.startsWith("Verschiedene") }?.let { "artist:\"${q(it)}\" album:\"${q(album)}\"" },
            listOfNotNull(artist?.takeIf { !it.startsWith("Verschiedene") }, album).joinToString(" "),
        ).distinct()
        for (query in queries) {
            val o = deezer("https://api.deezer.com/search/album".toHttpUrl().newBuilder().addQueryParameter("q", query).addQueryParameter("limit", "6").build().toString())
            val arr = o?.optJSONArray("data") ?: continue
            val list = (0 until arr.length()).map { arr.getJSONObject(it) }.map { a ->
                ReleaseCandidate("dz:" + a.optLong("id"), a.optString("title"), a.optJSONObject("artist")?.optString("name").orEmpty(),
                    score = 92, trackCount = a.optInt("nb_tracks").takeIf { it > 0 })
            }
            if (list.isNotEmpty()) return list
        }
        return emptyList()
    }

    suspend fun deezerAlbum(id: String): ReleaseDetails? {
        val num = id.removePrefix("dz:")
        val a = deezer("https://api.deezer.com/album/$num") ?: return null
        val t = deezer("https://api.deezer.com/album/$num/tracks?limit=500") ?: return null
        val arr = t.optJSONArray("data") ?: return null
        val artist = a.optJSONObject("artist")?.optString("name").orEmpty()
        val tracks = (0 until arr.length()).map { arr.getJSONObject(it) }.mapIndexed { i, x ->
            ReleaseTrack("dz:" + x.optLong("id"), x.optString("title_short").ifBlank { x.optString("title") },
                x.optJSONObject("artist")?.optString("name").orEmpty().ifBlank { artist },
                x.optInt("duration").takeIf { it > 0 }, x.optInt("track_position", i + 1), x.optInt("disk_number", 1).coerceAtLeast(1))
        }
        val genres = a.optJSONObject("genres")?.optJSONArray("data")?.let { g -> (0 until g.length()).map { g.getJSONObject(it).optString("name") } }.orEmpty()
        return ReleaseDetails("dz:$num", a.optString("title"), artist, a.optString("release_date").take(4).toIntOrNull(), null, tracks,
            genres.filter { it.isNotBlank() }, barcode = a.optString("upc").ifBlank { null }, coverUrl = a.optString("cover_xl").ifBlank { null })
    }

    private var deezerWindow = ArrayDeque<Long>()

    /** Deezer allows 50 requests in 5 seconds: we stay below that, and wait once when it says "quota". */
    private suspend fun deezer(url: String): JSONObject? {
        synchronized(deezerWindow) {
            val now = System.currentTimeMillis()
            while (deezerWindow.isNotEmpty() && now - deezerWindow.first() > 5000) deezerWindow.removeFirst()
        }
        val wait = synchronized(deezerWindow) { if (deezerWindow.size >= 40) 5000 - (System.currentTimeMillis() - deezerWindow.first()) else 0L }
        if (wait > 0) delay(wait)
        synchronized(deezerWindow) { deezerWindow.addLast(System.currentTimeMillis()) }
        repeat(2) { attempt ->
            val o = getJson(url) ?: return null
            val err = o.optJSONObject("error")
            if (err == null) return o
            if (err.optInt("code") == 4 && attempt == 0) { delay(5000); return@repeat } // quota: once more after a pause
            return null
        }
        return null
    }

    /** Songs with poor tags ("she's so high tal bachmann"): Deezer's song search, as candidates like MusicBrainz' recordings. */
    suspend fun deezerTracks(title: String, artist: String?): List<app.mymusic.core.meta.RecordingCandidate> {
        val query = if (artist.isNullOrBlank()) title else "artist:\"${q(artist)}\" track:\"${q(title)}\""
        val o = deezer("https://api.deezer.com/search/track".toHttpUrl().newBuilder().addQueryParameter("q", query).addQueryParameter("limit", "8").build().toString()) ?: return emptyList()
        val arr = o.optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { x ->
            app.mymusic.core.meta.RecordingCandidate("dz:" + x.optLong("id"), x.optString("title_short").ifBlank { x.optString("title") },
                x.optJSONObject("artist")?.optString("name").orEmpty(), x.optInt("duration").takeIf { it > 0 },
                x.optJSONObject("album")?.optString("title")?.ifBlank { null }, null, null, score = 95)
        }
    }

    // ------------------------------------------------------------------ discovering (Deezer)

    data class DzArtist(val id: Long, val name: String, val picture: String?, val fans: Int)
    data class DzAlbum(val id: Long, val title: String, val artist: String, val cover: String?, val date: String?, val type: String)
    data class DzTrack(val title: String, val artist: String, val preview: String?, val durationSec: Int?, val position: Int)

    suspend fun deezerArtist(name: String): DzArtist? {
        val o = deezer("https://api.deezer.com/search/artist".toHttpUrl().newBuilder().addQueryParameter("q", name).addQueryParameter("limit", "5").build().toString()) ?: return null
        val arr = o.optJSONArray("data") ?: return null
        val key = app.mymusic.core.text.TextNormalizer.matchKey(name)
        return (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { app.mymusic.core.text.TextNormalizer.matchKey(it.optString("name")) == key }?.let(::artistOf)
    }

    private fun artistOf(a: JSONObject) = DzArtist(a.optLong("id"), a.optString("name"), a.optString("picture_xl").ifBlank { null }, a.optInt("nb_fan"))

    /** Albums, EPs and singles of an artist, newest first. */
    suspend fun deezerArtistAlbums(id: Long): List<DzAlbum> {
        val o = deezer("https://api.deezer.com/artist/$id/albums?limit=100") ?: return emptyList()
        val arr = o.optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { a ->
            DzAlbum(a.optLong("id"), a.optString("title"), "", a.optString("cover_xl").ifBlank { null }, a.optString("release_date").ifBlank { null }, a.optString("record_type"))
        }.sortedByDescending { it.date }
    }

    suspend fun deezerRelated(id: Long): List<DzArtist> {
        val arr = deezer("https://api.deezer.com/artist/$id/related?limit=20")?.optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).map { artistOf(arr.getJSONObject(it)) }
    }

    /** Songs with a 30-second preview: an album's tracks, or an artist's top songs. */
    suspend fun deezerAlbumTracks(albumId: Long): List<DzTrack> = tracksOf(deezer("https://api.deezer.com/album/$albumId/tracks?limit=100"))
    suspend fun deezerTopTracks(artistId: Long): List<DzTrack> = tracksOf(deezer("https://api.deezer.com/artist/$artistId/top?limit=5"))

    private fun tracksOf(o: JSONObject?): List<DzTrack> {
        val arr = o?.optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.mapIndexed { i, x ->
            DzTrack(x.optString("title_short").ifBlank { x.optString("title") }, x.optJSONObject("artist")?.optString("name").orEmpty(),
                x.optString("preview").ifBlank { null }, x.optInt("duration").takeIf { it > 0 }, x.optInt("track_position", i + 1))
        }
    }

    // ------------------------------------------------------------------ Apple (iTunes catalogue)

    private var lastItunes = 0L

    suspend fun itunesSearch(artist: String?, album: String): List<ReleaseCandidate> {
        val term = listOfNotNull(artist?.takeIf { !it.startsWith("Verschiedene") }, album).joinToString(" ")
        val o = itunes("https://itunes.apple.com/search".toHttpUrl().newBuilder().addQueryParameter("term", term).addQueryParameter("entity", "album")
            .addQueryParameter("limit", "6").addQueryParameter("country", "CH").build().toString()) ?: return emptyList()
        val arr = o.optJSONArray("results") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { a ->
            ReleaseCandidate("it:" + a.optLong("collectionId"), a.optString("collectionName"), a.optString("artistName"), score = 88,
                trackCount = a.optInt("trackCount").takeIf { it > 0 }, year = a.optString("releaseDate").take(4).toIntOrNull())
        }
    }

    suspend fun itunesAlbum(id: String): ReleaseDetails? {
        val num = id.removePrefix("it:")
        val o = itunes("https://itunes.apple.com/lookup?id=$num&entity=song&country=CH&limit=300") ?: return null
        val arr = o.optJSONArray("results") ?: return null
        val all = (0 until arr.length()).map { arr.getJSONObject(it) }
        val c = all.firstOrNull { it.optString("wrapperType") == "collection" } ?: return null
        val tracks = all.filter { it.optString("wrapperType") == "track" }.map { x ->
            ReleaseTrack("it:" + x.optLong("trackId"), x.optString("trackName"), x.optString("artistName"),
                (x.optLong("trackTimeMillis") / 1000).toInt().takeIf { it > 0 }, x.optInt("trackNumber"), x.optInt("discNumber", 1).coerceAtLeast(1))
        }.sortedWith(compareBy({ it.disc }, { it.position }))
        return ReleaseDetails("it:$num", c.optString("collectionName"), c.optString("artistName"), c.optString("releaseDate").take(4).toIntOrNull(), null, tracks,
            listOfNotNull(c.optString("primaryGenreName").ifBlank { null }),
            coverUrl = c.optString("artworkUrl100").ifBlank { null }?.replace("100x100bb", "1200x1200bb"))
    }

    /** Apple allows about 20 requests a minute: used only when Deezer didn't find the album. */
    private suspend fun itunes(url: String): JSONObject? {
        val wait = synchronized(this) { val w = 3200 - (System.currentTimeMillis() - lastItunes); lastItunes = System.currentTimeMillis() + w.coerceAtLeast(0); w }
        if (wait > 0) delay(wait)
        return getJson(url)
    }

    private fun getJson(url: String): JSONObject? = try {
        http.newCall(Request.Builder().url(url).header("User-Agent", "MyMusic/1.0 ( https://github.com/tim333222/Music4me )").build()).execute().use { r ->
            if (!r.isSuccessful) null else JSONObject(r.body.string())
        }
    } catch (e: java.io.IOException) { null } catch (e: org.json.JSONException) { null }

    private fun q(s: String) = s.replace("\"", " ")
}
