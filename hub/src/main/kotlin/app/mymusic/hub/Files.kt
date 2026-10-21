package app.mymusic.hub

import com.sun.net.httpserver.HttpExchange
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The music files on the NAS (/music). Devices ask what's missing, upload only that, and later stream or
 * download from here. Paths are always relative to /music and checked so nothing can ever land elsewhere.
 */
class MusicFiles(root: File) {
    val root: File = root.canonicalFile.apply { mkdirs() }

    /** A safe file inside /music for a relative path, or null (no "..", no absolute paths, allowed types only). */
    fun resolve(relative: String): File? {
        val parts = relative.replace('\\', '/').split('/')
        if (parts.isEmpty() || parts.any { it.isBlank() || it == "." || it == ".." || it.any { c -> c.isISOControl() } }) return null
        if (parts.last().substringAfterLast('.', "").lowercase() !in ALLOWED) return null
        val f = File(root, parts.joinToString(File.separator)).canonicalFile
        return f.takeIf { it.path.startsWith(root.path + File.separator) }
    }

    /** Which of these files are not here yet (or have a different size)? */
    fun missing(files: List<Pair<String, Long>>): List<String> = files.filter { (p, size) ->
        val f = resolve(p) ?: return@filter false
        !f.isFile || (size > 0 && f.length() != size)
    }.map { it.first }

    /** Stores an upload: first to a temporary file, then moved into place in one step (never half a file). */
    fun store(relative: String, input: java.io.InputStream, maxBytes: Long, overwrite: Boolean): String {
        val target = resolve(relative) ?: throw IllegalArgumentException("Ungültiger Pfad oder Dateityp")
        if (target.isFile && !overwrite) { input.close(); return "exists" }
        target.parentFile.mkdirs()
        val tmp = File(target.parentFile, ".${target.name}.upload")
        var written = 0L
        tmp.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            input.use { inp -> while (true) { val n = inp.read(buf); if (n < 0) break; written += n; if (written > maxBytes) { out.close(); tmp.delete(); throw IllegalArgumentException("Datei zu groß") }; out.write(buf, 0, n) } }
        }
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        return "stored"
    }

    /** A song deleted on a device: moved to /data/papierkorb (kept 30 days), never destroyed right away. */
    fun recycle(relative: String, trash: File): Boolean {
        val f = resolve(relative)?.takeIf { it.isFile } ?: return false
        val target = File(trash, System.currentTimeMillis().toString() + "_" + relative.replace('/', '_').take(180))
        trash.mkdirs()
        return runCatching { Files.move(f.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING); true }.getOrDefault(false)
    }

    /** Empties recycle-bin entries older than 30 days. */
    fun purge(trash: File, maxAgeMs: Long = 30L * 86_400_000) {
        trash.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > maxAgeMs }?.forEach { it.delete() }
    }

    /** All files (path, size, last change), sorted — for devices to compare with what they have. */
    fun list(): List<Triple<String, Long, Long>> = root.walkTopDown()
        .filter { it.isFile && !it.name.startsWith(".") && it.extension.lowercase() in ALLOWED }
        .map { Triple(it.relativeTo(root).invariantSeparatorsPath, it.length(), it.lastModified()) }
        .sortedBy { it.first }.toList()

    companion object {
        val ALLOWED = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "aiff", "alac", "wma", "jpg", "jpeg", "png", "webp", "lrc")
        private const val MAX_UPLOAD = 2L * 1024 * 1024 * 1024 // 2 GB per file

        fun contentType(f: File) = when (f.extension.lowercase()) {
            "mp3" -> "audio/mpeg"; "flac" -> "audio/flac"; "m4a", "aac", "alac" -> "audio/mp4"; "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"; "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "lrc" -> "text/plain; charset=utf-8"
            else -> "application/octet-stream"
        }

        fun query(ex: HttpExchange): Map<String, String> = (ex.requestURI.rawQuery ?: "").split('&').filter { '=' in it }
            .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

        /** Registers the file endpoints (all need the pairing key, checked by [authorized]). */
        fun register(server: com.sun.net.httpserver.HttpServer, files: MusicFiles, authorized: (HttpExchange) -> Boolean, onChanged: () -> Unit = {}) {
            fun HttpExchange.json(code: Int, o: Any) {
                val b = o.toString().toByteArray()
                responseHeaders.add("Content-Type", "application/json; charset=utf-8"); sendResponseHeaders(code, b.size.toLong()); responseBody.use { it.write(b) }
            }
            server.createContext("/api/v1/files/check") { ex ->
                if (!authorized(ex)) return@createContext ex.json(401, JSONObject().put("error", "Falscher Kopplungsschlüssel"))
                try {
                    val arr = JSONObject(ex.requestBody.use { String(it.readNBytes(32 * 1024 * 1024)) }).getJSONArray("files")
                    val asked = (0 until arr.length()).map { arr.getJSONObject(it).let { o -> o.getString("path") to o.optLong("size", 0) } }
                    ex.json(200, JSONObject().put("missing", JSONArray(files.missing(asked))))
                } catch (e: Exception) { ex.json(400, JSONObject().put("error", e.message ?: "Ungültig")) }
            }
            server.createContext("/api/v1/files/list") { ex ->
                if (!authorized(ex)) return@createContext ex.json(401, JSONObject().put("error", "Falscher Kopplungsschlüssel"))
                ex.json(200, JSONObject().put("files", JSONArray().apply { files.list().forEach { (p, s, m) -> put(JSONObject().put("path", p).put("size", s).put("modified", m)) } }))
            }
            server.createContext("/api/v1/files/content") { ex ->
                if (!authorized(ex)) return@createContext ex.json(401, JSONObject().put("error", "Falscher Kopplungsschlüssel"))
                val q = query(ex)
                val path = q["path"] ?: return@createContext ex.json(400, JSONObject().put("error", "path fehlt"))
                try {
                    when (ex.requestMethod) {
                        "PUT" -> { val r = files.store(path, ex.requestBody, MAX_UPLOAD, q["overwrite"] == "true"); if (r == "stored") onChanged(); ex.json(200, JSONObject().put("result", r)) }
                        "GET", "HEAD" -> {
                            val f = files.resolve(path)?.takeIf { it.isFile } ?: return@createContext ex.json(404, JSONObject().put("error", "Nicht gefunden"))
                            serve(ex, f)
                        }
                        else -> ex.json(405, JSONObject().put("error", "GET, HEAD oder PUT"))
                    }
                } catch (e: IllegalArgumentException) { ex.json(400, JSONObject().put("error", e.message)) }
            }
        }

        /** Streams a file, with HTTP ranges so players can seek. */
        fun serve(ex: HttpExchange, f: File) {
            val len = f.length()
            ex.responseHeaders.add("Content-Type", contentType(f))
            ex.responseHeaders.add("Accept-Ranges", "bytes")
            val range = ex.requestHeaders.getFirst("Range")?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }
            var start = 0L; var end = len - 1; var code = 200
            if (range != null) {
                val (a, b) = range.destructured
                if (a.isNotEmpty()) { start = a.toLong(); if (b.isNotEmpty()) end = minOf(b.toLong(), len - 1) }
                else if (b.isNotEmpty()) start = maxOf(0, len - b.toLong())
                if (start > end || start >= len) { ex.responseHeaders.add("Content-Range", "bytes */$len"); ex.sendResponseHeaders(416, -1); ex.close(); return }
                code = 206; ex.responseHeaders.add("Content-Range", "bytes $start-$end/$len")
            }
            val count = end - start + 1
            if (ex.requestMethod == "HEAD") { ex.responseHeaders.add("Content-Length", count.toString()); ex.sendResponseHeaders(code, -1); ex.close(); return }
            ex.sendResponseHeaders(code, count)
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(start)
                ex.responseBody.use { out ->
                    val buf = ByteArray(64 * 1024); var left = count
                    while (left > 0) { val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) break; out.write(buf, 0, n); left -= n }
                }
            }
        }
    }
}
