package app.mymusic.data.db

import org.json.JSONArray
import org.json.JSONObject

/** The composer credit of a song (classical), from its contributors. */
val TrackEntity.composer: String? get() = composerOf(contributorsJson)

fun composerOf(contributorsJson: String?): String? = contributorsJson?.let { runCatching { JSONArray(it) }.getOrNull() }?.let { a ->
    (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("role") == "composer" }?.optJSONObject("artist")?.optString("name")?.ifBlank { null }
}

/** Contributors JSON with this composer (the form the hub and the library use). */
fun composerJson(name: String): String = JSONArray().put(JSONObject().put("role", "composer").put("artist", JSONObject().put("name", name))).toString()
