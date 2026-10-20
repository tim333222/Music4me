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
        val base = if (sameHost && server != null) container.http(server) else SubsonicClient.defaultHttp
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

    companion object { private const val MAX_BYTES = 300L * 1024 * 1024 }
}
