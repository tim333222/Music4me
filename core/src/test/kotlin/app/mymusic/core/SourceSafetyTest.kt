package app.mymusic.core

import app.mymusic.core.sources.SourceSafety
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SourceSafetyTest {
    @Test
    fun onlyCleanWebAddresses() {
        assertEquals("https://example.com/api", SourceSafety.normalizeUrl("example.com/api/"))
        assertEquals("https://radio.example:8000/live", SourceSafety.normalizeUrl(" https://radio.example:8000/live "))
        assertNull(SourceSafety.normalizeUrl("http://plain.example"), "http only when allowed")
        assertEquals("http://nas.local:4533", SourceSafety.normalizeUrl("http://nas.local:4533", allowHttp = true))
        for (bad in listOf("file:///sdcard/x.mp3", "content://com.android.contacts/data", "javascript:alert(1)", "intent://x#Intent;end",
            "https://user:secret@example.com", "https://exa mple.com", "https://example.com/\u0000", "", "https://" + "a".repeat(3000))) {
            assertNull(SourceSafety.normalizeUrl(bad, allowHttp = true), "must reject: ${bad.take(40)}")
        }
    }

    @Test
    fun radioPlaylists() {
        val m3u = "#EXTM3U\n#EXTINF:-1,Radio\nhttp://stream.example:8000/live\nfile:///etc/hosts\n"
        assertEquals(listOf("http://stream.example:8000/live"), SourceSafety.parsePlaylist(m3u))
        val pls = "[playlist]\nNumberOfEntries=2\nFile1=https://a.example/1\nTitle1=A\nFile2=https://b.example/2\n"
        assertEquals(listOf("https://a.example/1", "https://b.example/2"), SourceSafety.parsePlaylist(pls))
    }
}
