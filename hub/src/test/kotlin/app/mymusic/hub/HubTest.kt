package app.mymusic.hub

import app.mymusic.core.sync.SyncHub
import org.json.JSONObject
import org.junit.jupiter.api.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HubTest {
    private fun post(port: Int, key: String, body: String): Pair<Int, String> {
        val c = URI("http://127.0.0.1:$port/api/v1/sync").toURL().openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Authorization", "Bearer $key")
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream).bufferedReader().readText()
        return code to text
    }

    @Test
    fun phoneToMacThroughTheHubAndSurvivesRestart() {
        val dir = Files.createTempDirectory("hub").toFile()
        val key = pairingKey(dir)
        assertTrue(key.length >= 16 && File(dir, "token").exists())
        val store = SqliteSyncStore(File(dir, "hub.db"))
        val server = startServer(0, key, SyncHub(store), { store.maxSeq() }, MusicFiles(File(dir, "music")))
        val port = server.address.port
        try {
            assertEquals(401, post(port, "wrong-key-wrong-key", """{"deviceId":"x","since":0,"changes":[]}""").first, "no data without the key")
            val page = URI("http://127.0.0.1:$port/").toURL().readText()
            assertTrue(page.contains("Läuft") && !page.contains(key), "status page works and never shows the key")
            val (code, _) = post(port, key, """{"deviceId":"titan","since":0,"changes":[{"c":"playlist","id":"p1","d":"{\"name\":\"Gym\"}","t":100}]}""")
            assertEquals(200, code)
            val mac = JSONObject(post(port, key, """{"deviceId":"mac","since":0,"changes":[]}""").second)
            val c = mac.getJSONArray("changes").getJSONObject(0)
            assertEquals("p1", c.getString("id")); assertEquals("titan", c.getString("dev"))
        } finally { server.stop(0); store.close() }
        // restart: the data is still there
        val again = SqliteSyncStore(File(dir, "hub.db"))
        assertEquals(1, again.since(0, 10).size)
        assertEquals(1L, again.maxSeq())
        again.close()
        assertEquals(key, pairingKey(dir), "same key after a restart")
    }

    private fun call(port: Int, key: String, method: String, path: String, body: ByteArray? = null, range: String? = null): Triple<Int, ByteArray, String?> {
        val c = URI("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer $key")
        range?.let { c.setRequestProperty("Range", it) }
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body) } }
        val code = c.responseCode
        val bytes = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        return Triple(code, bytes, c.getHeaderField("Content-Range"))
    }

    @Test
    fun musicFilesUploadOnlyWhatIsMissingAndStreamWithSeeking() {
        val dir = Files.createTempDirectory("hubfiles").toFile()
        val key = pairingKey(dir)
        val store = SqliteSyncStore(File(dir, "hub.db"))
        val server = startServer(0, key, SyncHub(store), { store.maxSeq() }, MusicFiles(File(dir, "music")))
        val port = server.address.port
        try {
            val song = ByteArray(10_000) { (it % 251).toByte() }
            val path = "Tal%20Bachman/Tal%20Bachman/She's%20So%20High.mp3"
            val check = """{"files":[{"path":"Tal Bachman/Tal Bachman/She's So High.mp3","size":10000}]}""".toByteArray()
            assertEquals(1, JSONObject(String(call(port, key, "POST", "/api/v1/files/check", check).second)).getJSONArray("missing").length(), "missing at first")
            assertEquals(200, call(port, key, "PUT", "/api/v1/files/content?path=$path", song).first)
            assertEquals(0, JSONObject(String(call(port, key, "POST", "/api/v1/files/check", check).second)).getJSONArray("missing").length(), "nothing to upload twice")
            val full = call(port, key, "GET", "/api/v1/files/content?path=$path")
            assertTrue(full.second.contentEquals(song))
            val part = call(port, key, "GET", "/api/v1/files/content?path=$path", range = "bytes=100-199")
            assertEquals(206, part.first); assertEquals("bytes 100-199/10000", part.third)
            assertTrue(part.second.contentEquals(song.copyOfRange(100, 200)), "seeking works")
            // safety: no escaping the music folder, no foreign file types, no data without the key
            assertEquals(400, call(port, key, "PUT", "/api/v1/files/content?path=../evil.mp3", song).first)
            assertEquals(400, call(port, key, "PUT", "/api/v1/files/content?path=a/b/run.sh", song).first)
            assertEquals(401, call(port, "nope-nope-nope-nope", "GET", "/api/v1/files/content?path=$path").first)
            assertTrue(!File(dir, "evil.mp3").exists())
        } finally { server.stop(0); store.close() }
    }
}
