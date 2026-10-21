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

const val VERSION = "1"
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

fun startServer(port: Int, key: String, hub: SyncHub, seq: () -> Long, files: MusicFiles? = null): HttpServer {
    val server = HttpServer.create(InetSocketAddress(port), 0)
    server.createContext("/api/v1/health") { ex ->
        ex.send(200, JSONObject().put("ok", true).put("app", "MyMusic Hub").put("version", VERSION).put("seq", seq()).toString())
    }
    server.createContext("/api/v1/sync") { ex ->
        try {
            if (ex.requestMethod != "POST") return@createContext ex.error(405, "POST only")
            val auth = ex.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
            // constant-time comparison: the key can't be guessed character by character
            if (!MessageDigest.isEqual(auth.toByteArray(), key.toByteArray())) return@createContext ex.error(401, "Falscher Kopplungsschlüssel")
            val body = ex.requestBody.use { it.readNBytes(MAX_BODY + 1) }
            if (body.size > MAX_BODY) return@createContext ex.error(413, "Zu groß")
            ex.send(200, Protocol.response(hub.handle(Protocol.request(String(body)))))
        } catch (e: Exception) {
            ex.error(400, e.message ?: "Ungültige Anfrage")
        }
    }
    files?.let { f ->
        MusicFiles.register(server, f) { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ")?.trim().orEmpty()
            MessageDigest.isEqual(auth.toByteArray(), key.toByteArray())
        }
    }
    server.executor = Executors.newFixedThreadPool(8)
    server.start()
    return server
}

fun main() {
    val dataDir = File(System.getenv("MYMUSIC_DATA") ?: "/data").apply { mkdirs() }
    val port = System.getenv("MYMUSIC_PORT")?.toIntOrNull() ?: 8723
    val key = pairingKey(dataDir)
    val store = SqliteSyncStore(File(dataDir, "hub.db"))
    val music = MusicFiles(File(System.getenv("MYMUSIC_MUSIC") ?: "/music"))
    val trash = File(dataDir, "papierkorb")
    music.purge(trash)
    // A song deleted on a device ("file" record removed) is moved to the recycle bin on the NAS.
    val hub = SyncHub(store, onApplied = { r -> if (r.collection == "file" && r.data == null && music.recycle(r.id, trash)) println("Gelöscht (Papierkorb): ${r.id}") })
    startServer(port, key, hub, { store.maxSeq() }, music)
    println("MyMusic Hub $VERSION läuft auf Port $port · Musikordner: ${music.root} (${music.list().size} Dateien)")
    println("Kopplungsschlüssel für die Apps: $key")
}
