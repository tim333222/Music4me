package app.mymusic.sources

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.mymusic.AppContainer
import app.mymusic.core.podcast.PodcastText
import app.mymusic.core.sources.LicenseInfo
import app.mymusic.core.sources.LicensePolicy
import app.mymusic.core.sources.SourceSafety
import app.mymusic.core.text.TextNormalizer
import app.mymusic.data.settings.ServerConfig
import app.mymusic.playback.MediaItems
import app.mymusic.subsonic.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.TimeUnit

/** A configured source. Secrets are kept sealed in storage and only decrypted in memory. */
data class SourceConfig(
    val id: String = UUID.randomUUID().toString().take(8),
    val type: String,
    val name: String,
    val enabled: Boolean = true,
    val url: String = "",
    val user: String = "",
    val secret: String = "",
    val collection: String = "",
)

/** A track found in an external source. */
data class ExternalTrack(
    val sourceId: String,
    val sourceName: String,
    val id: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationSec: Int?,
    val artworkUrl: String?,
    val streamUrl: String?,
    /** Only set when the source offers the file for download. */
    val downloadUrl: String?,
    val license: LicenseInfo,
    val pageUrl: String?,
    /** Internet Archive items are resolved to a concrete file only when played or imported. */
    val needsResolve: Boolean = false,
    /** A live radio stream: no length, never importable. */
    val isLive: Boolean = false,
) {
    /** Can be copied into your own library: the source offers the file AND the licence allows a private copy. */
    val importable: Boolean get() = downloadUrl != null && license.allowsPersonalCopy
}

/** The contract every source type implements. Source types are compiled into the app — no code is ever loaded from the internet. */
interface MusicSource {
    val config: SourceConfig
    suspend fun search(query: String, limit: Int = 20): List<ExternalTrack>
    suspend fun resolve(t: ExternalTrack): ExternalTrack = t
    /** A short check for the settings screen ("Speichern & testen"). */
    suspend fun test(): String = "erreichbar ✓ (${search("love", 5).size} Treffer für „love“)"
}

/** The available source TYPES. Each can be added any number of times with its own address and settings. */
object SourceTypes {
    data class Info(val type: String, val label: String, val description: String, val fields: List<String>, val canImport: Boolean)

    val all = listOf(
        Info("subsonic", "Subsonic / OpenSubsonic-Server",
            "Jeder kompatible Server (Navidrome, Airsonic, Gonic, Ampache …) unter beliebiger Adresse – z. B. der eines Freundes. Nur Streaming.",
            listOf("url", "user", "secret"), canImport = false),
        Info("jamendo", "Jamendo",
            "Über 600 000 Titel unter Creative-Commons-Lizenz mit offizieller Schnittstelle. Braucht eine kostenlose Client-ID von devportal.jamendo.com.",
            listOf("secret"), canImport = true),
        Info("archive", "Internet Archive",
            "Freie und gemeinfreie Musik und Live-Mitschnitte. Optional auf eine Sammlung beschränkbar (z. B. „etree“ für Konzerte, „netlabels“).",
            listOf("collection"), canImport = true),
        Info("radio", "Radiosender (beliebige Adresse)",
            "Jeder Internetradio-Stream: direkte Stream-Adresse oder .m3u/.pls/.m3u8-Datei. Erscheint in der Suche unter seinem Namen. Nur Hören, kein Speichern.",
            listOf("url"), canImport = false),
        Info("radiobrowser", "Radio-Verzeichnis",
            "Über 50 000 Sender aus dem freien, gemeinschaftlich gepflegten Verzeichnis radio-browser.info – durchsuchbar nach Name und Stil. Gesendet wird nur dein Suchbegriff. Nur Hören.",
            emptyList(), canImport = false),
    )

    fun info(type: String) = all.firstOrNull { it.type == type }
}

/** HTTPS only — plain HTTP just inside your home network (private addresses), never across the internet. */
internal fun requireSafeUrl(url: String): String {
    val u = runCatching { url.trim().toHttpUrl() }.getOrNull() ?: throw IOException("Ungültige Adresse")
    if (u.scheme == "https") return u.toString()
    val host = u.host
    val private = host == "localhost" || host.endsWith(".local") || host.endsWith(".lan") ||
        runCatching { InetAddress.getByName(host).let { it.isSiteLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress } }.getOrDefault(false)
    if (!private) throw IOException("Nur HTTPS erlaubt – unverschlüsseltes HTTP ist nur im Heimnetz zugelassen")
    return u.toString()
}

private val http: OkHttpClient = SubsonicClient.defaultHttp.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
private const val UA = "MyMusic/1.0.0 (Android; https://github.com/tim333222/Music4me)"

/** Reads a small text response (playlists, directory answers) with a hard size limit. */
private fun getText(url: String, maxBytes: Long): Pair<String, String> {
    http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
        val source = r.body.source()
        if (source.request(maxBytes + 1)) throw IOException("Antwort zu groß") // more than the limit is available
        return r.header("Content-Type").orEmpty() to source.readUtf8()
    }
}

/** Stream addresses: http is accepted here (many radio streams are plain http) — audio only, never with a login. */
private fun requireStreamUrl(url: String): String =
    SourceSafety.normalizeUrl(url, allowHttp = true) ?: throw IOException("Ungültige Stream-Adresse (nur http/https)")

private fun getJson(url: String): JSONObject {
    http.newCall(Request.Builder().url(url).header("User-Agent", UA).header("Accept", "application/json").build()).execute().use { r ->
        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
        val ct = r.header("Content-Type").orEmpty()
        if (!ct.contains("json") && !ct.contains("javascript") && !ct.contains("text/plain")) throw IOException("Unerwartete Antwort ($ct)")
        val body = r.body.string()
        if (body.length > 5_000_000) throw IOException("Antwort zu groß")
        return JSONObject(body)
    }
}

/** Jamendo (official API v3, Creative Commons music). */
class JamendoSource(override val config: SourceConfig) : MusicSource {
    override suspend fun search(query: String, limit: Int): List<ExternalTrack> {
        if (config.secret.isBlank()) throw IOException("Jamendo braucht eine Client-ID")
        val url = "https://api.jamendo.com/v3.0/tracks/".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", config.secret.trim()).addQueryParameter("format", "json")
            .addQueryParameter("limit", limit.toString()).addQueryParameter("search", query)
            .addQueryParameter("audioformat", "mp32").addQueryParameter("imagesize", "300").build()
        val json = getJson(url.toString())
        json.optJSONObject("headers")?.let { h -> if (h.optString("status") != "success") throw IOException(h.optString("error_message").ifBlank { "Jamendo-Fehler" }) }
        val results = json.optJSONArray("results") ?: JSONArray()
        return (0 until results.length()).map { results.getJSONObject(it) }.map { o ->
            val license = LicensePolicy.classify(o.optString("license_ccurl"))
            ExternalTrack(
                config.id, config.name, o.optString("id"), o.optString("name"), o.optString("artist_name").ifBlank { null },
                o.optString("album_name").ifBlank { null }, o.optInt("duration").takeIf { it > 0 },
                o.optString("image").ifBlank { o.optString("album_image") }.ifBlank { null },
                o.optString("audio").ifBlank { null },
                o.optString("audiodownload").takeIf { o.optBoolean("audiodownload_allowed") && it.startsWith("https") },
                license, o.optString("shareurl").ifBlank { null },
            )
        }
    }
}

/** Internet Archive (open APIs): only items with a Creative Commons or public-domain licence are offered. */
class ArchiveSource(override val config: SourceConfig) : MusicSource {
    override suspend fun search(query: String, limit: Int): List<ExternalTrack> {
        val q = query.replace(Regex("[^\\p{L}\\p{N} ]"), " ").trim().ifEmpty { return emptyList() }
        val lucene = buildString {
            append("(title:($q) OR creator:($q)) AND mediatype:(audio)")
            config.collection.trim().takeIf { it.matches(Regex("[A-Za-z0-9_.-]+")) }?.let { append(" AND collection:($it)") }
        }
        val url = "https://archive.org/advancedsearch.php".toHttpUrl().newBuilder()
            .addQueryParameter("q", lucene).addQueryParameter("rows", (limit * 2).toString()).addQueryParameter("output", "json")
            .apply { listOf("identifier", "title", "creator", "licenseurl").forEach { addQueryParameter("fl[]", it) } }.build()
        val docs = getJson(url.toString()).optJSONObject("response")?.optJSONArray("docs") ?: JSONArray()
        return (0 until docs.length()).map { docs.getJSONObject(it) }.mapNotNull { d ->
            val license = LicensePolicy.classify(d.optString("licenseurl"))
            if (!license.allowsPersonalCopy) return@mapNotNull null // rights unclear → not offered at all
            val id = d.optString("identifier").takeIf { it.matches(Regex("[A-Za-z0-9_.-]+")) } ?: return@mapNotNull null
            val creator = d.opt("creator").let { if (it is JSONArray) it.optString(0) else it?.toString() }
            ExternalTrack(config.id, config.name, id, d.optString("title").ifBlank { id }, creator?.ifBlank { null }, null, null,
                "https://archive.org/services/img/$id", null, null, license, "https://archive.org/details/$id", needsResolve = true)
        }.take(limit)
    }

    /** Picks the first audio file of the item (prefers MP3). */
    override suspend fun resolve(t: ExternalTrack): ExternalTrack {
        if (!t.needsResolve) return t
        val files = getJson("https://archive.org/metadata/${t.id}").optJSONArray("files") ?: throw IOException("Keine Dateien")
        val all = (0 until files.length()).map { files.getJSONObject(it) }
        val f = all.firstOrNull { it.optString("format") == "VBR MP3" } ?: all.firstOrNull { it.optString("name").endsWith(".mp3", true) }
            ?: all.firstOrNull { it.optString("name").substringAfterLast('.').lowercase() in setOf("ogg", "flac", "m4a") }
            ?: throw IOException("Kein abspielbares Audio in diesem Eintrag")
        val name = f.optString("name")
        val url = "https://archive.org/download/${t.id}/" + name.split('/').joinToString("/") { Uri.encode(it) }
        return t.copy(
            title = f.optString("title").ifBlank { t.title }, album = f.optString("album").ifBlank { t.album ?: t.title },
            durationSec = PodcastText.parseDuration(f.optString("length")), streamUrl = url, downloadUrl = url, needsResolve = false,
        )
    }
}

/** Any Subsonic/OpenSubsonic server (stream only — copying someone else's library is not offered). */
class SubsonicSource(override val config: SourceConfig, private val container: AppContainer) : MusicSource {
    private val server = ServerConfig(requireSafeUrl(config.url).trimEnd('/'), config.user, config.secret, !config.url.startsWith("https"), null, false)

    override suspend fun search(query: String, limit: Int): List<ExternalTrack> {
        val r = container.client(server).call("search3", listOf("query" to query, "songCount" to limit.toString(), "albumCount" to "0", "artistCount" to "0"))
        val songs = r.optJSONObject("searchResult3")?.optJSONArray("song") ?: JSONArray()
        val req = container.requests(server)
        return (0 until songs.length()).map { songs.getJSONObject(it) }.map { s ->
            ExternalTrack(
                config.id, config.name, s.optString("id"), s.optString("title"), s.optString("artist").ifBlank { null },
                s.optString("album").ifBlank { null }, s.optInt("duration").takeIf { it > 0 },
                s.optString("coverArt").ifBlank { null }?.let { req.url("getCoverArt", listOf("id" to it, "size" to "300")) },
                req.url("stream", listOf("id" to s.optString("id"))), null, LicensePolicy.classify(null), null,
            )
        }
    }
}

/** One radio station at any address the user added. Playlist files (.m3u/.pls) are resolved to the stream. */
class RadioSource(override val config: SourceConfig) : MusicSource {
    private val address = requireStreamUrl(config.url)
    private val isPlaylist get() = address.substringBefore('?').lowercase().let { it.endsWith(".m3u") || it.endsWith(".pls") }

    override suspend fun search(query: String, limit: Int): List<ExternalTrack> {
        val name = TextNormalizer.matchKey(config.name)
        val words = TextNormalizer.clean(query).lowercase().split(' ').filter { it.length >= 3 }.map(TextNormalizer::matchKey)
        val hit = query.isBlank() || words.any { name.contains(it) } || TextNormalizer.matchKey(query).contains("radio")
        return if (hit) listOf(station()) else emptyList()
    }

    private fun station() = ExternalTrack(config.id, config.name, "station", config.name, "Radio", config.name, null, null,
        if (isPlaylist) null else address, null, LicensePolicy.classify(null), null, needsResolve = isPlaylist, isLive = true)

    override suspend fun resolve(t: ExternalTrack): ExternalTrack {
        if (!t.needsResolve) return t
        val (_, text) = getText(address, 64_000)
        val stream = SourceSafety.parsePlaylist(text).firstOrNull() ?: throw IOException("In der Playlist-Datei ist keine Stream-Adresse")
        return t.copy(streamUrl = stream, needsResolve = false)
    }

    /** Checks that the address really answers with audio (reads only the response headers). */
    override suspend fun test(): String {
        val stream = resolve(station()).streamUrl ?: throw IOException("Keine Stream-Adresse")
        http.newCall(Request.Builder().url(stream).header("User-Agent", UA).header("Icy-MetaData", "1").build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Sender antwortet mit HTTP ${r.code}")
            val ct = r.header("Content-Type").orEmpty().lowercase()
            val ok = ct.startsWith("audio/") || ct.contains("mpegurl") || ct.contains("ogg") || ct.contains("aac") || ct == "application/octet-stream"
            if (!ok) throw IOException("Unter dieser Adresse kommt kein Audio-Stream ($ct)")
            return "Sender erreichbar ✓ (${ct.substringBefore(';')}${r.header("icy-br")?.let { ", $it kbit/s" } ?: ""})"
        }
    }
}

/** radio-browser.info: free, community-maintained directory of internet radio stations (open API). */
class RadioBrowserSource(override val config: SourceConfig) : MusicSource {
    override suspend fun search(query: String, limit: Int): List<ExternalTrack> {
        val q = query.trim().ifEmpty { return emptyList() }
        fun find(param: String): JSONArray {
            val url = "https://all.api.radio-browser.info/json/stations/search".toHttpUrl().newBuilder()
                .addQueryParameter(param, q).addQueryParameter("limit", limit.toString()).addQueryParameter("hidebroken", "true")
                .addQueryParameter("order", "clickcount").addQueryParameter("reverse", "true").build()
            return JSONArray(getText(url.toString(), 2_000_000).second)
        }
        val byName = find("name")
        val list = if (byName.length() >= 5) byName else JSONArray().also { merged ->
            val seen = HashSet<String>()
            listOf(byName, find("tag")).forEach { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { if (seen.add(it.optString("stationuuid"))) merged.put(it) } }
        }
        return (0 until list.length()).map { list.getJSONObject(it) }.mapNotNull { o ->
            val stream = SourceSafety.normalizeUrl(o.optString("url_resolved"), allowHttp = true) ?: return@mapNotNull null
            val logo = SourceSafety.normalizeUrl(o.optString("favicon"))
            val about = listOfNotNull(o.optString("country").ifBlank { null }, o.optString("tags").split(',').take(2).joinToString(", ").ifBlank { null },
                o.optInt("bitrate").takeIf { it > 0 }?.let { "$it kbit/s" }).joinToString(" · ")
            ExternalTrack(config.id, config.name, o.optString("stationuuid"), o.optString("name").trim().ifBlank { "Radio" }, about.ifBlank { "Radio" },
                "Radio", null, logo, stream, null, LicensePolicy.classify(null), SourceSafety.normalizeUrl(o.optString("homepage")), isLive = true)
        }.take(limit)
    }

    override suspend fun test(): String = "Verzeichnis erreichbar ✓ (${search("jazz", 5).size} Sender für „jazz“)"
}

/** All configured sources; searches them in parallel, each with its own time limit. */
class SourceRegistry(private val container: AppContainer) {
    private val settings get() = container.settings

    val configs: Flow<List<SourceConfig>> = settings.sourcesJson.map(::decode)

    private fun decode(json: String): List<SourceConfig> = runCatching {
        val arr = JSONArray(json)
        (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
            SourceConfig(o.getString("id"), o.getString("type"), o.optString("name"), o.optBoolean("enabled", true), o.optString("url"),
                o.optString("user"), o.optString("secret").takeIf { it.isNotEmpty() }?.let { settings.unseal(it) }.orEmpty(), o.optString("collection"))
        }.filter { SourceTypes.info(it.type) != null }
    }.getOrDefault(emptyList())

    suspend fun save(list: List<SourceConfig>) {
        val arr = JSONArray()
        list.forEach { c ->
            arr.put(JSONObject().put("id", c.id).put("type", c.type).put("name", c.name).put("enabled", c.enabled).put("url", c.url)
                .put("user", c.user).put("secret", if (c.secret.isEmpty()) "" else settings.seal(c.secret)).put("collection", c.collection))
        }
        settings.saveSourcesJson(arr.toString())
    }

    fun create(c: SourceConfig): MusicSource = when (c.type) {
        "jamendo" -> JamendoSource(c)
        "archive" -> ArchiveSource(c)
        "subsonic" -> SubsonicSource(c, container)
        "radio" -> RadioSource(c)
        "radiobrowser" -> RadioBrowserSource(c)
        else -> throw IOException("Unbekannter Quellentyp")
    }

    data class SourceResult(val config: SourceConfig, val tracks: List<ExternalTrack>, val error: String?)

    suspend fun searchAll(query: String): List<SourceResult> = coroutineScope {
        configs.first().filter { it.enabled }.map { c ->
            async(Dispatchers.IO) {
                try { SourceResult(c, withTimeout(12_000) { withContext(Dispatchers.IO) { create(c).search(query) } }, null) }
                catch (e: Exception) { SourceResult(c, emptyList(), e.message ?: e.javaClass.simpleName) }
            }
        }.awaitAll()
    }

    suspend fun resolve(t: ExternalTrack): ExternalTrack = withContext(Dispatchers.IO) {
        val c = configs.first().firstOrNull { it.id == t.sourceId } ?: return@withContext t
        create(c).resolve(t)
    }

    /** Media item for streaming; not counted in your music history (it isn't in your library). */
    fun mediaItem(t: ExternalTrack): MediaItem {
        val uri = Uri.parse(t.streamUrl ?: throw IOException("Nicht abspielbar"))
        val meta = MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album ?: t.sourceName)
            .setArtworkUri(t.artworkUrl?.let { app.mymusic.AppContainer.urlContentUri(it) }).setIsPlayable(true).setIsBrowsable(false)
            .setMediaType(if (t.isLive) MediaMetadata.MEDIA_TYPE_RADIO_STATION else MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(Bundle().apply { putLong(MediaItems.EXTRA_DURATION_MS, (t.durationSec ?: 0) * 1000L) }).build()
        return MediaItem.Builder().setMediaId("ext:${t.sourceId}:${t.id}").setUri(uri).setMediaMetadata(meta)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build()).build()
    }
}
