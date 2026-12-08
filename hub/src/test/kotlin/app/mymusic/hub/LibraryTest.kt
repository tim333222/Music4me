package app.mymusic.hub

import app.mymusic.core.sync.SyncHub
import app.mymusic.core.sync.SyncRequest
import org.json.JSONObject
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryTest {
    @Test
    fun filesBecomeTracksInTheSyncFeed() {
        val dir = Files.createTempDirectory("lib").toFile()
        val music = MusicFiles(File(dir, "music"))
        val song = File(music.root, "ABBA/Gold/01 Waterloo.mp3").apply { parentFile.mkdirs(); writeBytes(ByteArray(2048) { 1 }) }
        File(song.parentFile, "cover.jpg").writeBytes(byteArrayOf(-1, -40, -1, 0))
        File(song.parentFile, "01 Waterloo.lrc").writeText("[00:01.00]Waterloo")
        val store = SqliteSyncStore(File(dir, "hub.db"))
        val lib = Library(store, music)

        assertEquals(1, lib.scan(), "the new file is indexed")
        assertEquals(0, lib.scan(), "unchanged files are not read again")
        val id = Library.idOf("ABBA/Gold/01 Waterloo.mp3")
        val t = assertNotNull(lib.track(id))
        assertEquals("Waterloo", t.getString("title")); assertEquals("ABBA", t.getString("artist"))
        assertEquals("Gold", t.getString("album")); assertEquals(1, t.getInt("track"))
        assertTrue(t.getBoolean("cover"), "folder cover found")
        assertEquals("image/jpeg", lib.cover(id)?.second)
        assertEquals("[00:01.00]Waterloo", lib.lyrics(id))

        val pulled = SyncHub(store).handle(SyncRequest("titan", 0, emptyList())).changes.filter { it.collection == "track" }
        assertEquals(id, pulled.single().id, "devices get the library through the normal sync")
        assertEquals("Waterloo", JSONObject(pulled.single().data!!).getString("title"))

        song.delete()
        assertEquals(1, lib.scan())
        assertNull(lib.track(id), "a deleted file leaves the library")
        assertNull(store.get("track", id)?.data, "…and devices learn it through a deletion in the feed")
        store.close()
    }

    @Test
    fun discFoldersBelongToTheirAlbum() {
        assertEquals("Klassik/Bach - Goldberg", Library.albumFolder("Klassik/Bach - Goldberg/CD 1/01 Aria.flac"))
        assertEquals("Klassik/Bach - Goldberg", Library.albumFolder("Klassik/Bach - Goldberg/Disc2/01 Var.flac"))
        assertEquals("ABBA/Gold", Library.albumFolder("ABBA/Gold/01 Waterloo.mp3"))
        assertEquals("CD 1", Library.albumFolder("CD 1/01 x.mp3"), "a top-level CD folder stays as it is")
        assertEquals("", Library.albumFolder("loose.mp3"))
    }
}
