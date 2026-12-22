package app.mymusic.sources

import android.content.Context
import android.net.Uri
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import app.mymusic.AppContainer
import app.mymusic.core.sources.AudioSniff
import app.mymusic.core.sources.SafePath
import app.mymusic.data.settings.ServerSettings
import app.mymusic.data.sync.SyncWorker
import app.mymusic.subsonic.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Copies a track from an external source into your own music folder on the NAS (WebDAV), so Navidrome adds it
 * to your library on all devices. Only when the source offers the download AND the licence allows a private copy.
 * Safety: size limit, audio-only, sanitized paths, temporary file always removed.
 */
class NasImport(private val context: Context, private val container: AppContainer) {

    private fun client(d: ServerSettings.WebDav): OkHttpClient {
        val server = container.config()
        val sameHost = server != null && runCatching { Uri.parse(server.baseUrl).host == Uri.parse(d.url).host }.getOrDefault(false)
        // Same NAS as your music server → reuse its trust settings (e.g. your own certificate).
        val base = if (sameHost) container.http(server) else SubsonicClient.defaultHttp
        return base.newBuilder().readTimeout(120, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS).followRedirects(false).build()
    }

    private fun Request.Builder.auth(d: ServerSettings.WebDav) = header("Authorization", Credentials.basic(d.user, d.password))

    private fun join(base: String, segments: List<String>) = base.trimEnd('/') + "/" + segments.joinToString("/") { Uri.encode(it) }

    /** Checks address and login (PROPFIND on the folder). */
    suspend fun test(d: ServerSettings.WebDav): String = withContext(Dispatchers.IO) {
        val url = requireSafeUrl(d.url)
        client(d).newCall(Request.Builder().url(url).auth(d).method("PROPFIND", null).header("Depth", "0").build()).execute().use { r ->
            when (r.code) {
                207, 200 -> "Musik-Ordner erreichbar ✓"
                401, 403 -> "Benutzername oder Passwort falsch (oder keine Schreibrechte)"
                404 -> "Ordner nicht gefunden – stimmt der Pfad?"
                405 -> "Unter dieser Adresse läuft kein WebDAV"
                else -> "Antwort: HTTP ${r.code}"
            }
        }
    }

    suspend fun import(track: ExternalTrack, progress: (String) -> Unit = {}): String = withContext(Dispatchers.IO) {
        val t = container.sources.resolve(track)
        val download = t.downloadUrl ?: throw IOException("Diese Quelle bietet den Titel nicht zum Download an")
        if (!t.license.allowsPersonalCopy) throw IOException("Die Lizenz erlaubt keine Kopie in deine Bibliothek")
        if (container.hub != null) return@withContext importToHub(t, download, progress) // NAS only: through the MyMusic Hub
        val dav = container.settings.webDav.first() ?: throw IOException("Bitte zuerst den Musik-Ordner auf dem NAS (WebDAV) einrichten")
        requireSafeUrl(dav.url)
        requireSafeUrl(download)

        val tmp = File.createTempFile("import", ".bin", context.cacheDir)
        try {
            // 1. Download with limits
            progress("Wird geladen …")
            var mime: String
            SubsonicClient.defaultHttp.newCall(Request.Builder().url(download).header("User-Agent", "MyMusic/1.0.0").build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("Download fehlgeschlagen (HTTP ${r.code})")
                mime = r.header("Content-Type").orEmpty().lowercase()
                val len = r.body.contentLength()
                if (len > MAX_BYTES) throw IOException("Datei zu groß (über 300 MB)")
                // Declared type must be audio — or a generic binary type with an audio file extension.
                val urlExt = download.substringBefore('?').substringAfterLast('.', "").lowercase()
                val generic = mime.isEmpty() || mime.startsWith("application/octet-stream") || mime.startsWith("binary/")
                if (!mime.startsWith("audio/") && !(generic && urlExt in AudioSniff.audioExtensions))
                    throw IOException("Das ist keine Audio-Datei ($mime)")
                r.body.byteStream().use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024); var total = 0L
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            total += n
                            if (total > MAX_BYTES) throw IOException("Datei zu groß (über 300 MB)")
                            out.write(buf, 0, n)
                        }
                    }
                }
            }
            // Content check: the first bytes must really be audio, whatever the server claimed.
            val header = ByteArray(16).also { h -> tmp.inputStream().use { it.read(h) } }
            if (!AudioSniff.isAudio(header)) throw IOException("Der Inhalt ist keine Audio-Datei – nicht übernommen")
            // 2. Upload into MyMusic-Import/Artist/Album/Title.ext
            val ext = if (mime.startsWith("audio/")) SafePath.extension(mime) else SafePath.extension(download.substringBefore('?'))
            val path = SafePath.importPath(t.artist, t.album, t.title, ext)
            val http = client(dav)
            progress("Wird auf dein NAS kopiert …")
            for (i in 1 until path.size) {
                http.newCall(Request.Builder().url(join(dav.url, path.take(i))).auth(dav).method("MKCOL", null).build()).execute().use { r ->
                    if (r.code !in setOf(201, 405, 301, 200)) throw IOException("Ordner konnte nicht angelegt werden (HTTP ${r.code})")
                }
            }
            http.newCall(Request.Builder().url(join(dav.url, path)).auth(dav).put(tmp.asRequestBody((mime.ifBlank { "audio/mpeg" }).toMediaType())).build()).execute().use { r ->
                if (r.code !in 200..299) throw IOException("Hochladen fehlgeschlagen (HTTP ${r.code})")
            }
            // 3. Licence note next to the file (Creative Commons BY needs attribution)
            val note = buildString {
                appendLine("Titel: ${t.title}"); appendLine("Künstler: ${t.artist ?: "-"}"); t.album?.let { appendLine("Album: $it") }
                appendLine("Quelle: ${t.sourceName}${t.pageUrl?.let { " – $it" } ?: ""}")
                appendLine("Lizenz: ${t.license.label}${t.license.url?.let { " – $it" } ?: ""}")
                appendLine("Übernommen mit MyMusic am ${DateFormat.getDateInstance().format(Date())}")
            }
            val notePath = path.dropLast(1) + (path.last().substringBeforeLast('.') + ".lizenz.txt")
            runCatching {
                http.newCall(Request.Builder().url(join(dav.url, notePath)).auth(dav).put(note.toRequestBody("text/plain; charset=utf-8".toMediaType())).build()).execute().close()
            }
            // 4. Ask Navidrome to scan, then sync now and once more a bit later
            container.config()?.let { c -> runCatching { container.client(c).call("startScan") } }
            SyncWorker.start(context)
            WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<SyncWorker>().setInitialDelay(3, TimeUnit.MINUTES).build())
            "„${t.title}“ liegt jetzt in ${path.dropLast(1).joinToString("/")} ✓ – erscheint nach dem Scan in deiner Bibliothek"
        } finally {
            tmp.delete()
        }
    }

    enum class CoverResult { SAVED, REPLACED, ALREADY_THERE, FOLDER_NOT_FOUND, NO_PATH, FAILED }

    /**
     * Saves a cover as "cover.jpg" in the album's folder on the NAS (Navidrome picks it up by itself).
     * Music files are never touched. An existing cover is kept, or — with [replace] — kept as "cover.vorher.jpg".
     */
    suspend fun saveCover(albumId: String, coverUrl: String, replace: Boolean): CoverResult = withContext(Dispatchers.IO) {
        if (container.hub != null) return@withContext saveCoverOnHub(albumId, coverUrl, replace) // NAS only: through the MyMusic Hub
        val dav = container.settings.webDav.first() ?: throw IOException("Zuerst den NAS-Ordner (WebDAV) einrichten")
        requireSafeUrl(dav.url)
        val http = client(dav)
        val path = container.db.library().anyPathForAlbum(albumId) ?: return@withContext CoverResult.NO_PATH
        val segments = path.replace('\\', '/').split('/').filter { it.isNotBlank() }.dropLast(1)
        // Navidrome's path may start with the music folder itself — find the part that exists under the WebDAV address.
        val folder = (0..minOf(4, segments.size - 1)).asSequence().map { segments.drop(it) }.firstOrNull { seg ->
            seg.isNotEmpty() && http.newCall(Request.Builder().url(join(dav.url, seg) + "/").auth(dav).method("PROPFIND", null).header("Depth", "0").build())
                .execute().use { it.code == 207 || it.code == 200 }
        } ?: return@withContext CoverResult.FOLDER_NOT_FOUND
        val listing = http.newCall(Request.Builder().url(join(dav.url, folder) + "/").auth(dav).method("PROPFIND", null).header("Depth", "1").build())
            .execute().use { if (it.code == 207) it.body.string() else "" }
        val names = Regex("<(?:[A-Za-z]+:)?href>([^<]+)</").findAll(listing).map { Uri.decode(it.groupValues[1].trimEnd('/').substringAfterLast('/')).lowercase() }.toSet()
        val existing = names.firstOrNull { n -> listOf("cover.", "folder.", "front.").any { n.startsWith(it) } && !n.contains("vorher") }
        if (existing != null && !replace) return@withContext CoverResult.ALREADY_THERE
        // High resolution from the Cover Art Archive (fallback: what we have).
        val bytes = listOf(coverUrl.replace("front-500", "front-1200"), coverUrl).firstNotNullOfOrNull { u ->
            runCatching {
                SubsonicClient.defaultHttp.newCall(Request.Builder().url(u).header("User-Agent", "MyMusic/1.0.0 ( https://github.com/tim333222/Music4me )").build()).execute().use { r ->
                    val ct = r.header("Content-Type").orEmpty()
                    if (!r.isSuccessful || !ct.startsWith("image/")) null
                    else r.body.source().let { src -> if (src.request(15L * 1024 * 1024)) null else src.readByteArray() }
                }
            }.getOrNull()
        } ?: return@withContext CoverResult.FAILED
        if (existing != null) {
            val ext = existing.substringAfterLast('.', "jpg")
            http.newCall(Request.Builder().url(join(dav.url, folder + existing)).auth(dav).method("MOVE", null)
                .header("Destination", join(dav.url, folder + "${existing.substringBeforeLast('.')}.vorher.$ext")).header("Overwrite", "T").build()).execute().close()
        }
        val ok = http.newCall(Request.Builder().url(join(dav.url, folder + "cover.jpg")).auth(dav)
            .put(bytes.toRequestBody("image/jpeg".toMediaType())).build()).execute().use { it.isSuccessful }
        if (!ok) CoverResult.FAILED else if (existing != null) CoverResult.REPLACED else CoverResult.SAVED
    }

    /** Asks Navidrome to scan the music folder again (needs an admin account; silently skipped otherwise). */
    suspend fun rescan() = withContext(Dispatchers.IO) { container.config()?.let { c -> runCatching { container.client(c).call("startScan") } } }

    /** Cover as "cover.jpg" in the album's folder on the hub (an existing cover is only replaced on request). */
    private suspend fun saveCoverOnHub(albumId: String, coverUrl: String, replace: Boolean): CoverResult {
        requireSafeUrl(coverUrl)
        val path = container.db.library().anyPathForAlbum(albumId) ?: return CoverResult.NO_PATH
        val folder = path.substringBeforeLast('/', "").ifEmpty { return CoverResult.FOLDER_NOT_FOUND }
        val existing = listOf("cover.jpg", "cover.png", "folder.jpg", "front.jpg").map { "$folder/$it" }
        val hasCover = container.hubSync.existing(existing).isNotEmpty()
        if (hasCover && !replace) return CoverResult.ALREADY_THERE
        val tmp = File.createTempFile("cover", ".jpg", context.cacheDir)
        try {
            SubsonicClient.defaultHttp.newCall(Request.Builder().url(coverUrl).build()).execute().use { r ->
                if (!r.isSuccessful || r.header("Content-Type")?.startsWith("image/") != true) return CoverResult.FAILED
                tmp.outputStream().use { out -> out.write(r.body.bytes()) }
            }
            if (!container.hubSync.uploadFile("$folder/cover.jpg", tmp, overwrite = true)) return CoverResult.FAILED
            container.covers.invalidate(container.db.library().albumTracksOnce(albumId).mapNotNull { it.coverArt })
            app.mymusic.sync.HubSyncWorker.kickLater(context) // the hub reads the new cover; every device gets it
            return if (hasCover) CoverResult.REPLACED else CoverResult.SAVED
        } finally { tmp.delete() }
    }

    /** Downloads the (licence-checked) file and puts it on the hub under "Importiert/Artist/Album/Title.ext". */
    private suspend fun importToHub(t: app.mymusic.sources.ExternalTrack, download: String, progress: (String) -> Unit): String {
        requireSafeUrl(download)
        val tmp = File.createTempFile("import", ".bin", context.cacheDir)
        try {
            progress("Wird geladen …")
            val ext = SubsonicClient.defaultHttp.newCall(Request.Builder().url(download).build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("Download fehlgeschlagen (HTTP ${r.code})")
                val src = r.body.source()
                if (src.request(MAX_BYTES + 1)) throw IOException("Datei zu groß")
                tmp.outputStream().use { out -> out.write(src.readByteArray()) }
                SafePath.extension(r.header("Content-Type") ?: download)
            }
            val path = "Importiert/" + SafePath.importPath(t.artist, t.album, t.title, ext).drop(1).joinToString("/")
            // In your library at once; the NAS gets it when it's reachable (at home).
            when (container.inbox.add(tmp, path, Triple(t.title, t.artist, t.album))) {
                MusicInbox.Added.BAD -> throw IOException("Der Inhalt ist keine Audio-Datei – nicht übernommen")
                MusicInbox.Added.KNOWN -> return "Schon in deiner Bibliothek ✓"
                MusicInbox.Added.NEW -> {}
            }
            container.inbox.afterAdding()
            return "In deiner Bibliothek ✓ – kommt aufs NAS, sobald es erreichbar ist"
        } finally { tmp.delete() }
    }

    companion object { private const val MAX_BYTES = 300L * 1024 * 1024 }
}
