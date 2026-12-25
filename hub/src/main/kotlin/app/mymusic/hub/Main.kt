package app.mymusic.hub

import app.mymusic.core.sync.SyncHub
import app.mymusic.core.sync.SyncRecord
import app.mymusic.core.sync.SyncRequest
import app.mymusic.core.sync.SyncResponse
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors

const val VERSION = "4"
private const val MAX_BODY = 32 * 1024 * 1024

/** JSON of the sync protocol (shared format for the Android app and the future Mac app). */
object Protocol {
    fun request(body: String): SyncRequest {
        val o = JSONObject(body)
        val arr = o.optJSONArray("changes") ?: JSONArray()
        return SyncRequest(
            deviceId = o.getString("deviceId").take(64),
            since = o.optLong("since", 0),
            changes = (0 until arr.length()).map { i ->
                val c = arr.getJSONObject(i)
                SyncRecord(c.getString("c"), c.getString("id"), if (c.isNull("d")) null else c.optString("d"), c.getLong("t"), "")
            },
        )
    }

    fun response(r: SyncResponse): String = JSONObject()
        .put("seq", r.seq).put("applied", r.applied).put("more", r.more)
        .put("changes", JSONArray().apply {
            r.changes.forEach { c -> put(JSONObject().put("c", c.collection).put("id", c.id).put("d", c.data ?: JSONObject.NULL).put("t", c.updatedAt).put("dev", c.deviceId).put("seq", c.seq)) }
        }).toString()
}

/** The pairing key: from MYMUSIC_TOKEN, or generated once and kept in /data/token (shown in the container log). */
fun pairingKey(dataDir: File): String {
    System.getenv("MYMUSIC_TOKEN")?.trim()?.takeIf { it.length >= 16 }?.let { return it }
    val f = File(dataDir, "token")
    if (f.exists()) f.readText().trim().takeIf { it.length >= 16 }?.let { return it }
    val bytes = ByteArray(18).also { SecureRandom().nextBytes(it) }
    val key = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    f.writeText(key)
    return key
}

private fun HttpExchange.send(code: Int, json: String) {
    val bytes = json.toByteArray()
    responseHeaders.add("Content-Type", "application/json; charset=utf-8")
    sendResponseHeaders(code, bytes.size.toLong())
    responseBody.use { it.write(bytes) }
}

private fun HttpExchange.error(code: Int, message: String) = send(code, JSONObject().put("error", message).toString())

/** The pairing key from the "Authorization: Bearer" header or a "key" parameter (players and image loaders use the latter). */
fun keyOf(ex: HttpExchange): String = ex.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ")?.trim()
    ?: MusicFiles.query(ex)["key"].orEmpty()

fun startServer(port: Int, key: String, hub: SyncHub, seq: () -> Long, files: MusicFiles? = null, status: () -> String = { "" },
                library: Library? = null, onFilesChanged: () -> Unit = {}, covers: CoverCache? = null, organizer: Organizer? = null): HttpServer {
    val authorized = { ex: HttpExchange -> MessageDigest.isEqual(keyOf(ex).toByteArray(), key.toByteArray()) }
    val server = HttpServer.create(InetSocketAddress(port), 0)
    // Status page for the browser (read-only, no key, no data): "is it running, does it see my music?"
    server.createContext("/") { ex ->
        if (ex.requestURI.path != "/") return@createContext ex.error(404, "Nicht gefunden")
        val html = """<!doctype html><html lang="de"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>MyMusic Hub</title><style>body{font-family:system-ui,sans-serif;max-width:560px;margin:40px auto;padding:0 16px;color:#222}
            h1{font-size:22px}td{padding:6px 12px 6px 0}.ok{color:#1a7f37;font-weight:600}</style></head><body>
            <h1>MyMusic Hub</h1><p class="ok">Läuft ✓</p><table>${status()}</table>
            <p style="color:#666;font-size:13px">Den Kopplungsschlüssel findest du im Protokoll (Log) des Containers.</p></body></html>""".trimIndent()
        val b = html.toByteArray()
        ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8"); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
    }
    server.createContext("/api/v1/health") { ex ->
        ex.send(200, JSONObject().put("ok", true).put("app", "MyMusic Hub").put("version", VERSION).put("seq", seq()).toString())
    }
    server.createContext("/api/v1/sync") { ex ->
        try {
            if (ex.requestMethod != "POST") return@createContext ex.error(405, "POST only")
            // constant-time comparison: the key can't be guessed character by character
            if (!authorized(ex)) return@createContext ex.error(401, "Falscher Kopplungsschlüssel")
            val body = ex.requestBody.use { it.readNBytes(MAX_BODY + 1) }
            if (body.size > MAX_BODY) return@createContext ex.error(413, "Zu groß")
            ex.send(200, Protocol.response(hub.handle(Protocol.request(String(body)))))
        } catch (e: Exception) {
            ex.error(400, e.message ?: "Ungültige Anfrage")
        }
    }
    files?.let { f ->
        MusicFiles.register(server, f, authorized, onFilesChanged)
    }
    library?.let { lib ->
        val ok = authorized
        fun HttpExchange.bytes(code: Int, b: ByteArray, type: String) { responseHeaders.add("Content-Type", type); responseHeaders.add("Cache-Control", "max-age=86400"); sendResponseHeaders(code, b.size.toLong()); responseBody.use { it.write(b) } }
        server.createContext("/api/v1/cover") { ex ->
            if (!ok(ex)) return@createContext ex.error(401, "Falscher Kopplungsschlüssel")
            val q = MusicFiles.query(ex)
            val id = q["id"] ?: return@createContext ex.error(404, "Kein Cover")
            val c = (covers?.get(id, q["size"]?.toIntOrNull()) ?: lib.cover(id)) ?: return@createContext ex.error(404, "Kein Cover")
            ex.bytes(200, c.first, c.second)
        }
        server.createContext("/api/v1/stream") { ex ->
            if (!ok(ex)) return@createContext ex.error(401, "Falscher Kopplungsschlüssel")
            val f = MusicFiles.query(ex)["id"]?.let(lib::track)?.optString("path")?.let { files?.resolve(it) }?.takeIf { it.isFile }
                ?: return@createContext ex.error(404, "Nicht gefunden")
            MusicFiles.serve(ex, f)
        }
        // Tidying the music folder: write tags, move files (see Organizer). POST {"ops":[…]} → {"results":[…]}
        organizer?.let { tidy ->
            server.createContext("/api/v1/organize") { ex ->
                try {
                    if (ex.requestMethod != "POST") return@createContext ex.error(405, "POST only")
                    if (!ok(ex)) return@createContext ex.error(401, "Falscher Kopplungsschlüssel")
                    val body = ex.requestBody.use { it.readNBytes(MAX_BODY + 1) }
                    if (body.size > MAX_BODY) return@createContext ex.error(413, "Zu groß")
                    val results = tidy.run(org.json.JSONObject(String(body)).getJSONArray("ops"))
                    onFilesChanged()
                    ex.send(200, org.json.JSONObject().put("results", results).toString())
                } catch (e: Exception) { ex.error(400, e.message ?: "Ungültige Anfrage") }
            }
        }
        server.createContext("/api/v1/lyrics") { ex ->
            if (!ok(ex)) return@createContext ex.error(401, "Falscher Kopplungsschlüssel")
            val l = MusicFiles.query(ex)["id"]?.let(lib::lyrics) ?: return@createContext ex.error(404, "Kein Songtext")
            ex.bytes(200, l.toByteArray(), "text/plain; charset=utf-8")
        }
    }
    server.executor = Executors.newFixedThreadPool(8)
    server.start()
    return server
}

fun main() {
    System.setProperty("java.awt.headless", "true") // covers are scaled without a screen
    val dataDir = File(System.getenv("MYMUSIC_DATA") ?: "/data").apply { mkdirs() }
    val port = System.getenv("MYMUSIC_PORT")?.toIntOrNull() ?: 8723
    val key = pairingKey(dataDir)
    val store = SqliteSyncStore(File(dataDir, "hub.db"))
    val music = MusicFiles(File(System.getenv("MYMUSIC_MUSIC") ?: "/music"))
    val trash = File(dataDir, "papierkorb")
    music.purge(trash)
    // A song deleted on a device ("file" record removed) is moved to the recycle bin on the NAS.
    val hub = SyncHub(store, onApplied = { r -> if (r.collection == "file" && r.data == null && music.recycle(r.id, trash)) println("Gelöscht (Papierkorb): ${r.id}") })
    // File count is cached for a minute: large music folders take a moment to walk through.
    var cached = 0 to 0L
    fun fileCount(): Int { if (System.currentTimeMillis() - cached.second > 60_000) cached = music.list().size to System.currentTimeMillis(); return cached.first }
    val organizer = Organizer(music, trash, File(dataDir, "aliases.json"))
    val library = Library(store, music, organizer::idFor)
    // Keep the library current: at start, every 10 minutes, and soon after uploads or deletions.
    val scanner = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
    scanner.scheduleWithFixedDelay({ runCatching { val n = library.scan(); if (n > 0) println("Bibliothek: $n Änderungen, ${library.count()} Titel") } }, 0, 10, java.util.concurrent.TimeUnit.MINUTES)
    val rescanSoon = { scanner.schedule({ runCatching { library.scan() } }, 20, java.util.concurrent.TimeUnit.SECONDS); Unit }
    val covers = CoverCache(File(dataDir, "covers"), library)
    startServer(port, key, hub, { store.maxSeq() }, music, library = library, onFilesChanged = rescanSoon, covers = covers, organizer = organizer, status = {
        val esc = { s: String -> s.replace("&", "&amp;").replace("<", "&lt;") }
        "<tr><td>Version</td><td>$VERSION</td></tr>" +
            "<tr><td>Musikordner</td><td>${esc(music.root.path)}</td></tr>" +
            "<tr><td>Musikdateien</td><td>${fileCount()}</td></tr>" +
            "<tr><td>Titel in der Bibliothek</td><td>${library.count()}</td></tr>" +
            "<tr><td>Synchronisierte Änderungen</td><td>${store.maxSeq()}</td></tr>" +
            "<tr><td>Geräte</td><td>${store.deviceCount()}</td></tr>" +
            "<tr><td>Papierkorb</td><td>${trash.listFiles()?.size ?: 0} Dateien (werden nach 30 Tagen gelöscht)</td></tr>"
    })
    println("MyMusic Hub $VERSION läuft auf Port $port · Musikordner: ${music.root} (${music.list().size} Dateien)")
    println("Kopplungsschlüssel für die Apps: $key")
}
