package app.mymusic.core

import app.mymusic.core.sync.InMemorySyncStore
import app.mymusic.core.sync.SyncHub
import app.mymusic.core.sync.SyncRecord
import app.mymusic.core.sync.SyncRequest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncTest {
    private fun rec(c: String, id: String, d: String?, t: Long) = SyncRecord(c, id, d, t, "")

    @Test
    fun changesTravelFromPhoneToMac() {
        val hub = SyncHub(InMemorySyncStore())
        hub.handle(SyncRequest("titan", 0, listOf(rec("playlist", "p1", """{"name":"Gym"}""", 100))))
        val mac = hub.handle(SyncRequest("mac", 0, emptyList()))
        assertEquals(listOf("p1"), mac.changes.map { it.id })
        assertEquals("titan", mac.changes.single().deviceId)
        val again = hub.handle(SyncRequest("mac", mac.seq, emptyList()))
        assertTrue(again.changes.isEmpty(), "nothing new the second time")
    }

    @Test
    fun newestChangeWinsEverywhere() {
        val hub = SyncHub(InMemorySyncStore())
        hub.handle(SyncRequest("titan", 0, listOf(rec("playlist", "p1", """{"name":"Neu"}""", 200))))
        val r = hub.handle(SyncRequest("mac", 0, listOf(rec("playlist", "p1", """{"name":"Alt"}""", 100))))
        assertEquals(0, r.applied, "an older change does not overwrite a newer one")
        assertEquals("""{"name":"Neu"}""", r.changes.single { it.id == "p1" }.data)
        // same time: the device ID decides — the same way on every device
        hub.handle(SyncRequest("aaa", 0, listOf(rec("x", "1", "A", 500))))
        hub.handle(SyncRequest("zzz", 0, listOf(rec("x", "1", "Z", 500))))
        hub.handle(SyncRequest("aaa", 0, listOf(rec("x", "1", "A2", 500))))
        assertEquals("Z", hub.handle(SyncRequest("q", 0, emptyList())).changes.single { it.id == "1" }.data)
    }

    @Test
    fun deletionsAndAppendOnlyData() {
        val hub = SyncHub(InMemorySyncStore())
        hub.handle(SyncRequest("titan", 0, listOf(rec("playlist", "p1", "{}", 100))))
        hub.handle(SyncRequest("titan", 0, listOf(rec("playlist", "p1", null, 300))))
        assertNull(hub.handle(SyncRequest("mac", 0, emptyList())).changes.single().data, "the deletion reaches the Mac")
        hub.handle(SyncRequest("mac", 0, listOf(rec("playlist", "p1", "{}", 200))))
        assertNull(hub.handle(SyncRequest("x", 0, emptyList())).changes.single().data, "an older edit doesn't bring it back")
        hub.handle(SyncRequest("titan", 0, listOf(rec("feedback", "f1", "+1", 100))))
        hub.handle(SyncRequest("mac", 0, listOf(rec("feedback", "f1", "-1", 999))))
        assertEquals("+1", hub.handle(SyncRequest("x", 0, emptyList())).changes.single { it.id == "f1" }.data, "events are never overwritten")
    }

    @Test
    fun largeLibrariesArriveInPages() {
        val hub = SyncHub(InMemorySyncStore(), pageSize = 100)
        hub.handle(SyncRequest("titan", 0, (1..250).map { rec("meta", "t$it", "{}", it.toLong()) }))
        var since = 0L; var got = 0; var pages = 0
        do { val r = hub.handle(SyncRequest("mac", since, emptyList())); got += r.changes.size; since = r.seq; pages++ } while (r.more)
        assertEquals(250, got); assertEquals(3, pages)
        assertEquals(0, hub.handle(SyncRequest("bad", 0, listOf(rec("", "x", "{}", 1), rec("c", "", "{}", 1)))).applied, "invalid records are ignored")
    }

    @Test
    fun deletingASongOnThePhoneReachesTheHub() {
        val deleted = mutableListOf<String>()
        val hub = SyncHub(InMemorySyncStore(), onApplied = { r -> if (r.collection == "file" && r.data == null) deleted += r.id })
        hub.handle(SyncRequest("titan", 0, listOf(rec("file", "ABBA/Gold/Waterloo.mp3", null, 100))))
        assertEquals(listOf("ABBA/Gold/Waterloo.mp3"), deleted)
        hub.handle(SyncRequest("mac", 0, listOf(rec("file", "ABBA/Gold/Waterloo.mp3", null, 50))))
        assertEquals(1, deleted.size, "an older, repeated deletion isn't applied twice")
    }
}
