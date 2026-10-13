package app.mymusic.lyrics

import android.content.Context
import app.mymusic.AppContainer
import app.mymusic.core.lyrics.LrcParser
import app.mymusic.core.lyrics.LyricLine
import app.mymusic.core.lyrics.Lyrics
import app.mymusic.core.lyrics.LyricsSelector
import app.mymusic.core.lyrics.LyricsSourceKind
import app.mymusic.core.lyrics.StructuredLyricsMapper
import app.mymusic.subsonic.SubsonicException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Lyrics in the order of the spec: OpenSubsonic structured lyrics (synced when available) → classic
 * getLyrics → nothing. Results — including "none found" — are cached on the device, so lyrics also
 * work offline and the server isn't asked again for every play.
 */
class LyricsRepository(context: Context, private val container: AppContainer) {
    private val dir = File(context.filesDir, "lyrics").apply { mkdirs() }

    sealed interface Result {
        data class Found(val lyrics: Lyrics) : Result
        data object Instrumental : Result
        data object None : Result
        data class Failed(val message: String) : Result
    }

    private val lrcLib by lazy { LrcLib(app.mymusic.subsonic.SubsonicClient.defaultHttp) }

    suspend fun load(trackId: String, artist: String?, title: String?, album: String? = null, durationSec: Int? = null): Result = withContext(Dispatchers.IO) {
        val file = File(dir, trackId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".json")
        readCache(file)?.let { return@withContext it }
        val config = container.config() ?: return@withContext Result.Failed("Kein Server eingerichtet")
        val client = container.client(config)
        val preferred = listOf(Locale.getDefault().language, "de", "en")
        try {
            // 1. OpenSubsonic structured lyrics
            val candidates = runCatching {
                val list = client.call("getLyricsBySongId", listOf("id" to trackId)).optJSONObject("lyricsList")?.optJSONArray("structuredLyrics")
                if (list == null) emptyList() else (0 until list.length()).map { i ->
                    val o = list.getJSONObject(i)
                    val lines = o.optJSONArray("line") ?: JSONArray()
                    StructuredLyricsMapper.map(
                        StructuredLyricsMapper.Structured(
                            lang = o.optString("lang").ifEmpty { null },
                            synced = o.optBoolean("synced", false),
                            offset = if (o.has("offset")) o.optLong("offset") else null,
                            lines = (0 until lines.length()).map { j ->
                                val l = lines.getJSONObject(j)
                                StructuredLyricsMapper.Line(if (l.has("start")) l.optLong("start") else null, l.optString("value"))
                            },
                            displayTitle = o.optString("displayTitle").ifEmpty { null },
                            displayArtist = o.optString("displayArtist").ifEmpty { null },
                        )
                    )
                }
            }.getOrDefault(emptyList())
            var chosen = LyricsSelector.select(candidates, preferred)
            var instrumental = false
            // 2. Classic getLyrics (plain text, sometimes LRC)
            if (chosen == null && !artist.isNullOrBlank() && !title.isNullOrBlank()) {
                val text = runCatching {
                    client.call("getLyrics", listOf("artist" to artist, "title" to title)).optJSONObject("lyrics")?.optString("value").orEmpty()
                }.getOrDefault("")
                if (text.isNotBlank()) chosen = LrcParser.parse(text, LyricsSourceKind.SERVER_LEGACY).takeIf { !it.isEmpty }
            }
            // 3. Online (LRCLIB), if allowed: used when the server has nothing, or only unsynchronized text.
            if ((chosen == null || !chosen.synced) && container.prefs.onlineLyrics && !artist.isNullOrBlank() && !title.isNullOrBlank()) {
                val hit = runCatching { lrcLib.find(artist, title, album, durationSec) }.getOrNull()
                when {
                    hit?.lyrics != null && (chosen == null || hit.lyrics.synced) -> chosen = hit.lyrics
                    hit?.instrumental == true && chosen == null -> instrumental = true
                }
            }
            val result = when {
                chosen != null -> Result.Found(chosen)
                instrumental -> Result.Instrumental
                else -> Result.None
            }
            writeCache(file, result)
            result
        } catch (e: SubsonicException) {
            Result.Failed(e.message ?: "Songtexte konnten nicht geladen werden")
        }
    }

    private fun readCache(file: File): Result? {
        if (!file.exists()) return null
        return runCatching {
            val o = JSONObject(file.readText())
            if (o.optInt("v") < CACHE_VERSION) return null // older cache (e.g. before online lyrics existed)
            if (o.optBoolean("instrumental")) return Result.Instrumental
            if (!o.optBoolean("found")) {
                // "None found" is re-checked after a week (lyrics may have been added on the server).
                if (System.currentTimeMillis() - file.lastModified() > 7 * 86_400_000L) return null
                return Result.None
            }
            val lines = o.getJSONArray("lines")
            Result.Found(
                Lyrics(
                    synced = o.getBoolean("synced"),
                    lines = (0 until lines.length()).map { i ->
                        val l = lines.getJSONObject(i)
                        LyricLine(if (l.has("t")) l.getLong("t") else null, l.getString("x"))
                    },
                    language = o.optString("lang").ifEmpty { null },
                    offsetMs = o.optLong("offset"),
                    source = LyricsSourceKind.valueOf(o.getString("source")),
                )
            )
        }.getOrNull()
    }

    private fun writeCache(file: File, r: Result) {
        val o = JSONObject().put("v", CACHE_VERSION)
        when (r) {
            Result.Instrumental -> o.put("found", false).put("instrumental", true)
            is Result.Found -> {
                o.put("found", true).put("synced", r.lyrics.synced).put("offset", r.lyrics.offsetMs)
                    .put("source", r.lyrics.source.name).put("lang", r.lyrics.language ?: "")
                o.put("lines", JSONArray(r.lyrics.lines.map { l -> JSONObject().put("x", l.text).also { j -> l.startMs?.let { j.put("t", it) } } }))
            }
            Result.None -> o.put("found", false)
            is Result.Failed -> return
        }
        runCatching { file.writeText(o.toString()) }
    }

    companion object { const val CACHE_VERSION = 2 }
}
