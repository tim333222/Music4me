package app.mymusic.hub

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Makes the music folder itself clean — not only the app:
 *  - writes checked corrections into the files' tags (a copy of the untouched file goes to the recycle bin first),
 *  - moves files into a tidy folder structure, while every song keeps its ID (likes, playlists and history stay),
 *  - takes the lyrics (.lrc) and cover next to a song along when it moves.
 */
class Organizer(private val files: MusicFiles, private val trash: File, private val aliasFile: File) {
    /** New path → the ID the song had before it moved. */
    private val aliases: MutableMap<String, String> = load()

    @Synchronized fun idFor(path: String): String = aliases[path] ?: Library.idOf(path)

    private fun load(): MutableMap<String, String> = runCatching {
        val o = JSONObject(aliasFile.readText()); o.keySet().associateWith { o.getString(it) }.toMutableMap()
    }.getOrDefault(HashMap())

    private fun save() {
        val tmp = File(aliasFile.parentFile, aliasFile.name + ".tmp")
        tmp.writeText(JSONObject(aliases as Map<*, *>).toString())
        Files.move(tmp.toPath(), aliasFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Runs a list of operations; each one answers "ok" or why not. */
    @Synchronized
    fun run(ops: JSONArray): JSONArray {
        val out = JSONArray()
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss").format(Date())
        for (i in 0 until ops.length()) {
            val op = ops.getJSONObject(i)
            val r = JSONObject().put("i", i)
            try {
                when (op.optString("op")) {
                    "tags" -> writeTags(op, stamp)
                    "move" -> move(op.getString("from"), op.getString("to"))
                    else -> throw IllegalArgumentException("Unbekannte Aktion")
                }
                r.put("ok", true)
            } catch (e: Exception) {
                r.put("ok", false).put("error", e.message ?: e.javaClass.simpleName)
            }
            out.put(r)
        }
        if (dirty) { save(); dirty = false }
        return out
    }

    private var dirty = false

    private fun writeTags(op: JSONObject, stamp: String) {
        val path = op.getString("path")
        val f = files.resolve(path)?.takeIf { it.isFile } ?: throw IllegalArgumentException("Datei nicht gefunden")
        // The untouched file first goes to the recycle bin (kept 30 days) — nothing is lost.
        val backup = File(trash, "vorher_${stamp}_" + path.replace('/', '_').take(180))
        trash.mkdirs()
        if (!backup.exists()) Files.copy(f.toPath(), backup.toPath())
        val audio = AudioFileIO.read(f)
        val tag = audio.tagOrCreateAndSetDefault
        fun set(key: FieldKey, json: String) {
            if (!op.has(json) || op.isNull(json)) return
            val v = op.get(json).toString().trim()
            if (v.isEmpty() || v == "0") return
            tag.setField(key, v)
        }
        set(FieldKey.TITLE, "title"); set(FieldKey.ARTIST, "artist"); set(FieldKey.ALBUM, "album")
        set(FieldKey.ALBUM_ARTIST, "albumArtist"); set(FieldKey.TRACK, "track"); set(FieldKey.DISC_NO, "disc")
        set(FieldKey.YEAR, "year"); set(FieldKey.GENRE, "genre")
        // Classical (hub 4): composer, plus work and movement — what Apple Music and good players show for classical.
        runCatching { set(FieldKey.COMPOSER, "composer") }
        runCatching { set(FieldKey.WORK, "work") }
        runCatching { set(FieldKey.MOVEMENT, "movement") }
        runCatching { set(FieldKey.MOVEMENT_NO, "movementNo") }
        if (op.optString("mbid").isNotBlank()) runCatching { tag.setField(FieldKey.MUSICBRAINZ_TRACK_ID, op.getString("mbid")) }
        audio.commit()
    }

    private fun move(from: String, to: String) {
        if (from == to) return
        val src = files.resolve(from)?.takeIf { it.isFile } ?: throw IllegalArgumentException("Datei nicht gefunden")
        val dst = files.resolve(to) ?: throw IllegalArgumentException("Ungültiges Ziel")
        if (dst.exists()) throw IllegalArgumentException("Ziel gibt es schon")
        dst.parentFile.mkdirs()
        val id = aliases.remove(from) ?: Library.idOf(from)
        Files.move(src.toPath(), dst.toPath())
        aliases[to] = id; dirty = true
        // Lyrics with the same name go along.
        File(src.parentFile, src.nameWithoutExtension + ".lrc").takeIf { it.isFile }?.let { lrc ->
            runCatching { Files.move(lrc.toPath(), File(dst.parentFile, dst.nameWithoutExtension + ".lrc").toPath()) }
        }
        // The folder cover goes along when the old folder has no songs left; empty folders disappear.
        val oldDir = src.parentFile
        val songsLeft = oldDir.listFiles()?.any { it.isFile && Library.isAudio(it.name) } ?: false
        if (!songsLeft) {
            oldDir.listFiles()?.filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }?.forEach { img ->
                val target = File(dst.parentFile, img.name)
                if (!target.exists()) runCatching { Files.move(img.toPath(), target.toPath()) }
            }
            var d: File? = oldDir
            while (d != null && d != files.root && d.listFiles()?.isEmpty() == true) { d.delete(); d = d.parentFile }
        }
    }
}
