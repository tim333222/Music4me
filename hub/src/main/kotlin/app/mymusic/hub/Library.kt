package app.mymusic.hub

import app.mymusic.core.sync.SyncRecord
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.logging.Level
import java.util.logging.Logger

/**
 * The hub's music library: every audio file in /music with its tags, published as "track" records in the
 * sync feed (devices fetch only what changed). Missing tags are taken from the path "Artist/Album/NN Title.ext".
 */
class Library(private val store: SqliteSyncStore, private val files: MusicFiles, private val ids: (String) -> String = ::idOf) {
    init { Logger.getLogger("org.jaudiotagger").level = Level.OFF } // the tag library is very chatty

    @Volatile private var byId: Map<String, JSONObject> = emptyMap()

    fun track(id: String): JSONObject? = byId[id]
    fun count() = byId.size

    /** Brings the index up to date: new and changed files are read, vanished ones become deletions. */
    @Synchronized
    fun scan(): Int {
        val known = store.inCollection("track").associate { r -> (r.data?.let { JSONObject(it) }?.optString("path") ?: "") to r }
        val seen = HashSet<String>()
        val written = HashSet<String>()
        var changes = 0
        val coverInDir = HashMap<String, Boolean>() // folder → has a cover image (checked once per folder)
        val now = System.currentTimeMillis()
        store.transaction {
            for ((path, size, mtime) in files.list()) {
                if (!isAudio(path)) continue
                seen += path
                val old = known[path]?.data?.let { JSONObject(it) }
                // Unchanged file, read by the current reader version (a newer reader re-reads everything once: e.g. composer, album folder).
                val unchanged = old != null && old.optLong("size") == size && old.optLong("mtime") == mtime && old.optInt("rv") >= READER_VERSION
                val dir = path.substringBeforeLast('/', "")
                val coverAdded = unchanged && !old!!.optBoolean("cover") &&
                    coverInDir.getOrPut(dir) { files.resolve(path)?.let { folderCover(it) } != null }
                if (unchanged && !coverAdded) continue
                val t = read(path, size, mtime)
                written += t.getString("id")
                store.put(SyncRecord("track", t.getString("id"), t.toString(), now, "hub")); changes++
            }
            // A moved song keeps its ID: its old path is gone, but the record was just rewritten under the new one.
            for ((path, r) in known) if (path !in seen && r.data != null && r.id !in written) { store.put(r.copy(data = null, updatedAt = now, deviceId = "hub")); changes++ }
        }
        byId = store.inCollection("track").mapNotNull { r -> r.data?.let { r.id to JSONObject(it) } }.toMap()
        return changes
    }

    private fun read(path: String, size: Long, mtime: Long): JSONObject {
        val f = files.resolve(path)!!
        val parts = path.split('/')
        val fromName = Regex("^\\s*(\\d{1,3})\\s*[-.]?\\s*(.+)$").find(f.nameWithoutExtension)
        val o = JSONObject().put("id", ids(path)).put("path", path).put("size", size).put("mtime", mtime).put("rv", READER_VERSION)
            .put("albumKey", albumFolder(path))
            .put("title", fromName?.groupValues?.get(2) ?: f.nameWithoutExtension)
            .put("artist", parts.getOrNull(parts.size - 3) ?: "").put("album", parts.getOrNull(parts.size - 2) ?: "")
            .put("track", fromName?.groupValues?.get(1)?.toIntOrNull() ?: 0).put("suffix", f.extension.lowercase())
        runCatching {
            val audio = AudioFileIO.read(f)
            o.put("duration", audio.audioHeader.trackLength).put("bitrate", audio.audioHeader.bitRateAsNumber)
            audio.tag?.let { tag ->
                fun field(k: FieldKey) = runCatching { tag.getFirst(k) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                field(FieldKey.TITLE)?.let { o.put("title", it) }
                field(FieldKey.ARTIST)?.let { o.put("artist", it) }
                field(FieldKey.ALBUM)?.let { o.put("album", it) }
                field(FieldKey.ALBUM_ARTIST)?.let { o.put("albumArtist", it) }
                field(FieldKey.TRACK)?.substringBefore('/')?.toIntOrNull()?.let { o.put("track", it) }
                field(FieldKey.DISC_NO)?.substringBefore('/')?.toIntOrNull()?.let { o.put("disc", it) }
                field(FieldKey.YEAR)?.take(4)?.toIntOrNull()?.let { o.put("year", it) }
                field(FieldKey.GENRE)?.let { o.put("genre", it) }
                field(FieldKey.COMPOSER)?.let { o.put("composer", it) }
                runCatching { FieldKey.valueOf("WORK") }.getOrNull()?.let(::field)?.let { o.put("work", it) } // only where the tag library knows it
                field(FieldKey.DISC_TOTAL)?.toIntOrNull()?.let { o.put("discTotal", it) }
                o.put("cover", runCatching { tag.firstArtwork != null }.getOrDefault(false))
                // ReplayGain (loudness): stored differently per format, so looked for by name in every field.
                runCatching {
                    val it = tag.fields
                    while (it.hasNext()) {
                        val f = it.next().toString()
                        if (f.contains("replaygain_track_gain", ignoreCase = true)) {
                            Regex("(-?\\d+(?:[.,]\\d+)?)\\s*dB", RegexOption.IGNORE_CASE).find(f)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()?.let { g -> o.put("rg", g) }
                            break
                        }
                    }
                }
            }
        }
        if (!o.optBoolean("cover")) o.put("cover", folderCover(f) != null)
        return o
    }

    /** Cover: from the file itself, otherwise cover/folder/front.jpg|png in the album folder. */
    fun cover(id: String): Pair<ByteArray, String>? {
        val f = byId[id]?.optString("path")?.let { files.resolve(it) } ?: return null
        runCatching { AudioFileIO.read(f).tag?.firstArtwork }.getOrNull()?.let { a -> return a.binaryData to (a.mimeType ?: "image/jpeg") }
        return folderCover(f)?.let { it.readBytes() to (if (it.extension.lowercase() == "png") "image/png" else "image/jpeg") }
    }

    /** When the cover of a song last changed (its file or the folder cover), or null if the song is unknown. */
    fun coverTime(id: String): Long? {
        val f = byId[id]?.optString("path")?.let { files.resolve(it) } ?: return null
        return maxOf(f.lastModified(), folderCover(f)?.lastModified() ?: 0L)
    }

    /** Lyrics: an .lrc file next to the song, otherwise lyrics stored in the file. */
    fun lyrics(id: String): String? {
        val f = byId[id]?.optString("path")?.let { files.resolve(it) } ?: return null
        File(f.parentFile, f.nameWithoutExtension + ".lrc").takeIf { it.isFile }?.let { return it.readText() }
        return runCatching { AudioFileIO.read(f).tag?.getFirst(FieldKey.LYRICS) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun folderCover(f: File): File? = f.parentFile.listFiles()?.firstOrNull { c ->
        c.isFile && c.nameWithoutExtension.lowercase() in setOf("cover", "folder", "front", "album") && c.extension.lowercase() in setOf("jpg", "jpeg", "png")
    }

    companion object {
        /** Bump when the reader learns something new: every file is read once more. */
        const val READER_VERSION = 3

        /**
         * The album folder of a file: its folder, with "CD 1", "Disc 2", "Disk 3" sub-folders counted as the album
         * above them — so a classical box set is one album, whatever artist each track names.
         */
        fun albumFolder(path: String): String {
            val dir = path.substringBeforeLast('/', "")
            val last = dir.substringAfterLast('/')
            return if (Regex("(?i)^(cd|disc|disk|dvd|teil|part|vol\\.?|volume)\\s*[-_.]?\\s*\\d{1,2}\\b.*").matches(last) && dir.contains('/'))
                dir.substringBeforeLast('/') else dir
        }

        private val AUDIO = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "aiff", "alac", "wma")
        fun isAudio(path: String) = path.substringAfterLast('.', "").lowercase() in AUDIO
        /** Stable song ID from its path (the same on every device and after every restart). */
        fun idOf(path: String) = MessageDigest.getInstance("SHA-1").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
    }
}
