package app.mymusic.hub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OrganizerTest {
    @Test fun movedSongsKeepTheirIdAndAreNotDeleted() {
        val dir = Files.createTempDirectory("org").toFile()
        val music = MusicFiles(File(dir, "music"))
        File(music.root, "Unsortiert/CD1").mkdirs()
        File(music.root, "Unsortiert/CD1/01 Hells Bells.mp3").writeBytes(ByteArray(2048) { 1 })
        File(music.root, "Unsortiert/CD1/01 Hells Bells.lrc").writeText("[00:01.00]Ding")
        File(music.root, "Unsortiert/CD1/cover.jpg").writeBytes(ByteArray(10))
        val store = SqliteSyncStore(File(dir, "hub.db"))
        val org = Organizer(music, File(dir, "trash"), File(dir, "aliases.json"))
        val lib = Library(store, music, org::idFor)
        lib.scan()
        val id = Library.idOf("Unsortiert/CD1/01 Hells Bells.mp3")
        assertNotNull(lib.track(id))

        val r = org.run(JSONArray().put(JSONObject().put("op", "move").put("from", "Unsortiert/CD1/01 Hells Bells.mp3").put("to", "AC_DC/1980 - Back in Black/01 Hells Bells.mp3")))
        assertTrue(r.getJSONObject(0).getBoolean("ok"), r.toString())
        lib.scan()
        assertEquals("AC_DC/1980 - Back in Black/01 Hells Bells.mp3", lib.track(id)?.optString("path"))
        assertTrue(File(music.root, "AC_DC/1980 - Back in Black/01 Hells Bells.lrc").isFile)
        assertTrue(File(music.root, "AC_DC/1980 - Back in Black/cover.jpg").isFile)
        assertFalse(File(music.root, "Unsortiert").exists()) // empty folders are gone
        // The ID survives a restart of the hub too.
        val again = Organizer(music, File(dir, "trash"), File(dir, "aliases.json"))
        assertEquals(id, again.idFor("AC_DC/1980 - Back in Black/01 Hells Bells.mp3"))
    }

    @Test fun pathsOutsideTheMusicFolderAreRefused() {
        val dir = Files.createTempDirectory("org2").toFile()
        val music = MusicFiles(File(dir, "music"))
        File(music.root, "a.mp3").writeBytes(ByteArray(10))
        val org = Organizer(music, File(dir, "trash"), File(dir, "aliases.json"))
        val r = org.run(JSONArray().put(JSONObject().put("op", "move").put("from", "a.mp3").put("to", "../evil.mp3")))
        assertFalse(r.getJSONObject(0).getBoolean("ok"))
        assertTrue(File(music.root, "a.mp3").isFile)
    }
}
