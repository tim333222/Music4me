package app.mymusic.playback

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Remembers the play queue across app restarts: track IDs, current title, position, shuffle and repeat. */
class QueueStore(private val file: File) {
    data class Saved(val ids: List<String>, val index: Int, val positionMs: Long, val shuffle: Boolean, val repeatMode: Int)

    fun write(s: Saved) {
        val o = JSONObject().put("ids", JSONArray(s.ids)).put("index", s.index).put("position", s.positionMs)
            .put("shuffle", s.shuffle).put("repeat", s.repeatMode)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file) // atomic replace: a crash mid-write never leaves a broken queue
    }

    fun read(): Saved? = runCatching {
        val o = JSONObject(file.readText())
        val arr = o.getJSONArray("ids")
        Saved(List(arr.length()) { arr.getString(it) }, o.optInt("index"), o.optLong("position"), o.optBoolean("shuffle"), o.optInt("repeat"))
    }.getOrNull()?.takeIf { it.ids.isNotEmpty() }
}
