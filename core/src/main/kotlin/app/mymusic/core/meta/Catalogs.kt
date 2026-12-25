package app.mymusic.core.meta

import app.mymusic.core.json.Json
import app.mymusic.core.json.arr
import app.mymusic.core.json.int
import app.mymusic.core.json.long
import app.mymusic.core.json.obj
import app.mymusic.core.json.str
import java.io.IOException
import java.net.URLEncoder

/** One HTTP answer. Network failures are thrown as IOException by the [HttpGet] implementation. */
data class HttpReply(val code: Int, val body: String)

/** The one thing the catalogues need from the platform: an HTTP GET (OkHttp on Android, java.net.http on the hub). */
fun interface HttpGet {
    fun get(url: String, headers: Map<String, String>): HttpReply
}

/** A song found by searching a catalogue, with the album it is on (the vote for that album). */
data class SongHit(val title: String, val artist: String, val lengthSec: Int?, val albumId: String, val albumTitle: String, val id: String = "", val year: Int? = null)

/** A catalogue is unreachable for a while (down, overloaded): the album is checked again later, not "not found". */
class CatalogDown(msg: String) : IOException(msg)

/**
 * An online music catalogue that knows albums with complete track lists. IDs carry their catalogue:
 * "dz:…" Deezer, "it:…" Apple, plain MusicBrainz IDs (UUIDs).
 */
interface MusicCatalog {
    val key: String
    /** Fast catalogues are asked first; slow ones (MusicBrainz, one request per second) only when needed. */
    val fast: Boolean
    fun owns(id: String): Boolean
    fun searchAlbums(artist: String?, title: String): List<ReleaseCandidate>
    fun album(id: String): ReleaseDetails?
    /** Classical albums: with composer and performers per track where the catalogue knows them (MusicBrainz work relations). */
    fun album(id: String, classical: Boolean): ReleaseDetails? = album(id)
    fun searchSongs(title: String, artist: String?): List<SongHit> = emptyList()
    fun byBarcode(upc: String): List<ReleaseDetails> = emptyList()
    fun byBarcode(upc: String, classical: Boolean): List<ReleaseDetails> = byBarcode(upc)
}

/** At most one request every [gapMs] for one service, shared by all threads. */
class Pace(private val gapMs: Long, private val clock: () -> Long = System::currentTimeMillis, private val sleep: (Long) -> Unit = { Thread.sleep(it) }) {
    private var next = 0L
    fun acquire() {
        val wait = synchronized(this) {
            val now = clock()
            val at = maxOf(now, next)
            next = at + gapMs
            at - now
        }
        if (wait > 0) sleep(wait)
    }
}

private const val USER_AGENT = "MyMusic/1.0 ( https://github.com/tim333222/Music4me )"
private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
private fun q(s: String) = s.replace("\"", " ").trim()
private fun usableArtist(a: String?) = a?.takeIf { !ReleaseMatcher.isPlaceholderArtist(it) && !it.startsWith("Verschiedene") }?.let(ReleaseMatcher::withoutGuests)

// ---------------------------------------------------------------------------------------------- Deezer

/** Deezer: no key, about 50 requests per 5 seconds, complete track lists with barcode and big covers. */
class DeezerCatalog(private val http: HttpGet, private val pace: Pace = Pace(130), private val sleep: (Long) -> Unit = { Thread.sleep(it) }) : MusicCatalog {
    override val key = "dz"
    override val fast = true
    override fun owns(id: String) = id.startsWith("dz:")

    private fun call(url: String): Map<String, Any?>? {
        repeat(3) { attempt ->
            pace.acquire()
            val r = try { http.get(url, mapOf("User-Agent" to USER_AGENT)) } catch (e: IOException) {
                if (attempt == 2) throw CatalogDown("Deezer nicht erreichbar"); sleep(2000L * (attempt + 1)); return@repeat
            }
            if (r.code == 429 || r.code >= 500) { if (attempt == 2) throw CatalogDown("Deezer ausgelastet"); sleep(3000L * (attempt + 1)); return@repeat }
            if (r.code != 200) return null
            val o = Json.obj(r.body) ?: return null
            val err = o.obj("error") ?: return o
            if (err.int("code") == 4) { sleep(5000); return@repeat } // quota: pause and try again
            return null // 800 "no data" and friends
        }
        return null
    }

    override fun searchAlbums(artist: String?, title: String): List<ReleaseCandidate> {
        val t = ReleaseMatcher.cleanTitle(title)
        val a = usableArtist(artist)
        val queries = listOfNotNull(
            a?.let { "artist:\"${q(it)}\" album:\"${q(t)}\"" },
            listOfNotNull(a, t).joinToString(" "),
            if (t != title) listOfNotNull(a, title).joinToString(" ") else null,
        ).distinct()
        for (query in queries) {
            val list = call("https://api.deezer.com/search/album?limit=10&q=" + enc(query))?.arr("data").orEmpty().map { x ->
                ReleaseCandidate("dz:" + x.long("id"), x.str("title"), x.obj("artist")?.str("name").orEmpty(), score = 92,
                    trackCount = x.int("nb_tracks").takeIf { it > 0 })
            }
            if (list.isNotEmpty()) return list
        }
        return emptyList()
    }

    override fun album(id: String): ReleaseDetails? {
        val num = id.removePrefix("dz:")
        val a = call("https://api.deezer.com/album/$num") ?: return null
        val list = call("https://api.deezer.com/album/$num/tracks?limit=500")?.arr("data")?.takeIf { it.isNotEmpty() }
            ?: a.obj("tracks")?.arr("data").orEmpty()
        val artist = a.obj("artist")?.str("name").orEmpty()
        val tracks = list.mapIndexed { i, x ->
            ReleaseTrack("dz:" + x.long("id"), x.str("title_short").ifBlank { x.str("title") },
                x.obj("artist")?.str("name").orEmpty().ifBlank { artist }, x.int("duration").takeIf { it > 0 },
                x.int("track_position").takeIf { it > 0 } ?: (i + 1), x.int("disk_number").coerceAtLeast(1))
        }
        if (tracks.isEmpty()) return null
        val genres = a.obj("genres")?.arr("data").orEmpty().map { it.str("name") }.filter { it.isNotBlank() }
        return ReleaseDetails("dz:$num", a.str("title"), artist, a.str("release_date").take(4).toIntOrNull(), null, tracks, genres,
            barcode = a.str("upc").ifBlank { null }, coverUrl = a.str("cover_xl").ifBlank { null })
    }

    override fun searchSongs(title: String, artist: String?): List<SongHit> {
        val t = TitleClean.strip(title)
        val a = usableArtist(artist)
        val queries = listOfNotNull(a?.let { "artist:\"${q(it)}\" track:\"${q(t)}\"" }, listOfNotNull(t, a).joinToString(" ")).distinct()
        for (query in queries) {
            val hits = call("https://api.deezer.com/search/track?limit=15&q=" + enc(query))?.arr("data").orEmpty().mapNotNull { x ->
                val al = x.obj("album") ?: return@mapNotNull null
                SongHit(x.str("title_short").ifBlank { x.str("title") }, x.obj("artist")?.str("name").orEmpty(), x.int("duration").takeIf { it > 0 },
                    "dz:" + al.long("id"), al.str("title"), "dz:" + x.long("id"))
            }
            if (hits.isNotEmpty()) return hits
        }
        return emptyList()
    }
}

// ---------------------------------------------------------------------------------------------- Apple

/** Apple's iTunes catalogue: no key, about 20 requests a minute — asked when Deezer doesn't know an album. */
class ItunesCatalog(private val http: HttpGet, private val pace: Pace = Pace(3200), private val country: String = "CH") : MusicCatalog {
    override val key = "it"
    override val fast = true
    override fun owns(id: String) = id.startsWith("it:")

    private fun call(url: String): Map<String, Any?>? {
        pace.acquire()
        val r = try { http.get(url, mapOf("User-Agent" to USER_AGENT)) } catch (e: IOException) { throw CatalogDown("Apple nicht erreichbar") }
        if (r.code == 403 || r.code == 429 || r.code >= 500) throw CatalogDown("Apple ausgelastet")
        return if (r.code == 200) Json.obj(r.body) else null
    }

    override fun searchAlbums(artist: String?, title: String): List<ReleaseCandidate> {
        val term = listOfNotNull(usableArtist(artist), ReleaseMatcher.cleanTitle(title)).joinToString(" ")
        return call("https://itunes.apple.com/search?entity=album&limit=10&country=$country&term=" + enc(term))?.arr("results").orEmpty().map { x ->
            ReleaseCandidate("it:" + x.long("collectionId"), x.str("collectionName"), x.str("artistName"), score = 88,
                trackCount = x.int("trackCount").takeIf { it > 0 }, year = x.str("releaseDate").take(4).toIntOrNull())
        }
    }

    override fun album(id: String): ReleaseDetails? {
        val num = id.removePrefix("it:")
        val all = call("https://itunes.apple.com/lookup?entity=song&limit=300&country=$country&id=$num")?.arr("results").orEmpty()
        val c = all.firstOrNull { it.str("wrapperType") == "collection" } ?: return null
        val tracks = all.filter { it.str("wrapperType") == "track" }.map { x ->
            ReleaseTrack("it:" + x.long("trackId"), x.str("trackName"), x.str("artistName"), (x.long("trackTimeMillis") / 1000).toInt().takeIf { it > 0 },
                x.int("trackNumber").coerceAtLeast(1), x.int("discNumber").coerceAtLeast(1))
        }.sortedWith(compareBy({ it.disc }, { it.position }))
        if (tracks.isEmpty()) return null
        return ReleaseDetails("it:$num", c.str("collectionName"), c.str("artistName"), c.str("releaseDate").take(4).toIntOrNull(), null, tracks,
            listOfNotNull(c.str("primaryGenreName").ifBlank { null }),
            coverUrl = c.str("artworkUrl100").ifBlank { null }?.replace("100x100bb", "1200x1200bb"))
    }

    override fun searchSongs(title: String, artist: String?): List<SongHit> {
        val term = listOfNotNull(TitleClean.strip(title), usableArtist(artist)).joinToString(" ")
        return call("https://itunes.apple.com/search?entity=song&limit=15&country=$country&term=" + enc(term))?.arr("results").orEmpty().map { x ->
            SongHit(x.str("trackName"), x.str("artistName"), (x.long("trackTimeMillis") / 1000).toInt().takeIf { it > 0 }, "it:" + x.long("collectionId"), x.str("collectionName"),
                "it:" + x.long("trackId"), x.str("releaseDate").take(4).toIntOrNull())
        }
    }
}

// ---------------------------------------------------------------------------------------------- MusicBrainz

/**
 * MusicBrainz: the open encyclopedia, one request per second. Busy answers (429/5xx/timeouts) are retried
 * three times; after that MusicBrainz is left alone for ten minutes ([CatalogDown]) and the others carry on.
 */
class MusicBrainzCatalog(
    private val http: HttpGet,
    private val pace: Pace = Pace(1100),
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    /** Artist IDs and names seen in searches (the app learns where these artists come from). */
    private val onArtists: (List<Pair<String, String>>) -> Unit = {},
) : MusicCatalog {
    override val key = "mb"
    override val fast = false
    override fun owns(id: String) = !id.startsWith("dz:") && !id.startsWith("it:") && id != "manual"

    @Volatile private var downUntil = 0L
    class Rejected(code: Int) : IOException("MusicBrainz lehnt die Anfrage ab (HTTP $code)")

    private fun call(url: String, allow404: Boolean = true): Map<String, Any?>? {
        var attempt = 0
        while (true) {
            if (clock() < downUntil) throw CatalogDown("MusicBrainz antwortet gerade nicht")
            pace.acquire()
            val r = try { http.get(url, mapOf("User-Agent" to USER_AGENT, "Accept" to "application/json")) } catch (e: IOException) { null }
            when {
                r == null || r.code == 429 || r.code >= 500 -> {
                    if (++attempt >= 3) { downUntil = clock() + 10 * 60_000L; throw CatalogDown("MusicBrainz antwortet gerade nicht") }
                    sleep(4_000L * attempt)
                }
                r.code == 404 && allow404 -> return null
                r.code in 400..499 -> throw Rejected(r.code)
                else -> return Json.obj(r.body)
            }
        }
    }

    private fun credit(a: List<Map<String, Any?>>) = a.joinToString("") { it.str("name") + it.str("joinphrase") }.trim()

    fun search(query: String): List<ReleaseCandidate> {
        val o = try { call("https://musicbrainz.org/ws/2/release/?fmt=json&limit=10&query=" + enc(query)) } catch (e: Rejected) { null } ?: return emptyList()
        return o.arr("releases").map { r ->
            val credits = r.arr("artist-credit")
            onArtists(credits.mapNotNull { c -> c.obj("artist")?.let { ar -> ar.str("id").takeIf { it.isNotEmpty() }?.let { it to ar.str("name") } } })
            ReleaseCandidate(r.str("id"), r.str("title"), credit(credits), credits.mapNotNull { it.obj("artist")?.str("name") }, r.int("score"),
                r.int("track-count").takeIf { it > 0 }, r.str("date").take(4).toIntOrNull(), r.obj("release-group")?.str("id")?.ifEmpty { null })
        }
    }

    override fun searchAlbums(artist: String?, title: String): List<ReleaseCandidate> {
        val found = LinkedHashMap<String, ReleaseCandidate>()
        for (query in ReleaseMatcher.queries(title, artist).take(3)) {
            search(query).forEach { found.putIfAbsent(it.id, it) }
            val sure = found.values.any { ReleaseMatcher.score(title, artist, null, null, it)?.level == ReleaseMatcher.Level.SURE }
            if (sure && found.size >= 3) break
        }
        return found.values.toList()
    }

    override fun album(id: String): ReleaseDetails? = album(id, classical = false)

    override fun album(id: String, classical: Boolean): ReleaseDetails? {
        val inc = "recordings+artist-credits+release-groups+genres" + if (classical) "+recording-level-rels+work-rels+work-level-rels+artist-rels" else ""
        val o = try { call("https://musicbrainz.org/ws/2/release/$id?inc=$inc&fmt=json") } catch (e: Rejected) { null } ?: return null
        val main = credit(o.arr("artist-credit"))
        val rg = o.obj("release-group")
        val year = rg?.str("first-release-date")?.take(4)?.toIntOrNull() ?: o.str("date").take(4).toIntOrNull()
        fun genres(x: Map<String, Any?>?) = x?.arr("genres").orEmpty().sortedByDescending { it.int("count") }.map { it.str("name") }
        val tracks = ArrayList<ReleaseTrack>()
        o.arr("media").forEachIndexed { m, medium ->
            val disc = medium.int("position").takeIf { it > 0 } ?: (m + 1)
            medium.arr("tracks").forEachIndexed { i, t ->
                val rec = t.obj("recording")
                val len = t.long("length").takeIf { it > 0 } ?: rec?.long("length")?.takeIf { it > 0 }
                val rels = rec?.arr("relations").orEmpty()
                tracks += ReleaseTrack(rec?.str("id")?.ifEmpty { null } ?: t.str("id"), t.str("title").ifBlank { rec?.str("title").orEmpty() },
                    credit(t.arr("artist-credit")).ifBlank { main }, len?.let { (it / 1000).toInt() }, t.int("position").takeIf { it > 0 } ?: (i + 1), disc,
                    composer = composerOf(rels), performers = performersOf(rels))
            }
        }
        if (tracks.isEmpty()) return null
        return ReleaseDetails(o.str("id"), o.str("title"), main, year, rg?.str("id")?.ifEmpty { null }, tracks, (genres(o) + genres(rg)).distinct().take(5),
            barcode = o.str("barcode").ifBlank { null })
    }

    override fun byBarcode(upc: String): List<ReleaseDetails> = byBarcode(upc, false)
    override fun byBarcode(upc: String, classical: Boolean): List<ReleaseDetails> =
        search("barcode:${upc.filter { it.isDigit() }}").take(2).mapNotNull { album(it.id, classical) }

    /** The composer of the work this recording performs (work → composer relation). */
    private fun composerOf(rels: List<Map<String, Any?>>): String? = rels.filter { it.str("type") == "performance" }
        .firstNotNullOfOrNull { r -> r.obj("work")?.arr("relations").orEmpty().firstOrNull { it.str("type") == "composer" }?.obj("artist")?.str("name")?.ifBlank { null } }

    /** Orchestra and choir first, then conductor, then soloists — how a classical album names its performers. */
    private fun performersOf(rels: List<Map<String, Any?>>): String? {
        fun names(vararg types: String) = rels.filter { it.str("type") in types }.mapNotNull { it.obj("artist")?.str("name")?.ifBlank { null } }
        val ensembles = names("performing orchestra")
        val all = (ensembles + names("conductor") + names("performer", "instrument", "vocal")).distinct()
        return all.takeIf { it.isNotEmpty() }?.take(5)?.joinToString(", ")
    }

    /** Front cover from the Cover Art Archive (this edition, else any edition of the album), or null. */
    fun frontCover(releaseId: String, groupId: String?): String? {
        fun has(url: String) = runCatching { http.get(url, mapOf("User-Agent" to USER_AGENT)) }.getOrNull()
            ?.takeIf { it.code == 200 }?.let { Json.obj(it.body) }?.arr("images")?.any { it["front"] == true } == true
        if (has("https://coverartarchive.org/release/$releaseId")) return "https://coverartarchive.org/release/$releaseId/front-500"
        if (groupId != null && has("https://coverartarchive.org/release-group/$groupId")) return "https://coverartarchive.org/release-group/$groupId/front-500"
        return null
    }
}
