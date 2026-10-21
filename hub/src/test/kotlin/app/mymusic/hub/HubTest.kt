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
        val server = startServer(0, key, SyncHub(store)) { store.maxSeq() }
        val port = server.address.port
        try {
            assertEquals(401, post(port, "wrong-key-wrong-key", """{"deviceId":"x","since":0,"changes":[]}""").first, "no data without the key")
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
}
