package app.mymusic.lyrics

import android.content.Context
import app.mymusic.AppContainer
import app.mymusic.core.lyrics.LrcParser
import app.mymusic.core.lyrics.LyricLine
import app.mymusic.core.lyrics.Lyrics
import app.mymusic.core.lyrics.LyricsCandidate
import app.mymusic.core.lyrics.LyricsMatcher
import app.mymusic.core.lyrics.LyricsSelector
import app.mymusic.core.lyrics.LyricsSourceKind
import app.mymusic.core.lyrics.StructuredLyricsMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Lyrics: your server first (OpenSubsonic structured, then classic), then LRCLIB online.
 * Only real answers are cached — a found text, "instrumental", or a "not found" from sources that all
 * answered (3 days). Errors are never cached, so one bad connection can't hide lyrics for days.
 * A manually picked text is stored for that track and wins from then on.
 */
class LyricsRepository(context: Context, private val container: AppContainer) {
    private val dir = File(context.filesDir, "lyrics").apply { mkdirs() }
    private val lrcLib by lazy { LrcLib(app.mymusic.subsonic.SubsonicClient.defaultHttp) { container.prefs.lyricsServer } }

    /** Settings: check the configured lyrics server. */
    suspend fun ping(): String = withContext(Dispatchers.IO) { try { lrcLib.ping() } catch (e: Exception) { e.message ?: e.javaClass.simpleName } }

    sealed interface Result {
        val trace: List<String>
        data class Found(val lyrics: Lyrics, override val trace: List<String> = emptyList()) : Result
        data class Instrumental(override val trace: List<String> = emptyList()) : Result
        data class None(override val trace: List<String>) : Result
        data class Failed(val message: String, override val trace: List<String>) : Result
    }

    private fun file(trackId: String) = File(dir, trackId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".json")

    suspend fun load(trackId: String, artist: String?, title: String?, album: String?, durationSec: Int?, force: Boolean = false): Result = withContext(Dispatchers.IO) {
        val file = file(trackId)
        if (!force) readCache(file)?.let { return@withContext it }
        val trace = mutableListOf<String>()
        var hadError = false
        var chosen: Lyrics? = null

        // 0. Your NAS: an .lrc file next to the song, or lyrics stored in the file
        container.hub?.let { h ->
            val path = container.db.library().tracksByIds(listOf(trackId)).firstOrNull()?.path
            if (path != null) runCatching {
                val url = "${h.url}/api/v1/lyrics?id=${container.hubIdOf(trackId)}&key=${android.net.Uri.encode(h.key)}"
                app.mymusic.subsonic.SubsonicClient.defaultHttp.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                    if (r.isSuccessful) r.body.string().takeIf { it.isNotBlank() }?.let { chosen = LrcParser.parse(it, LyricsSourceKind.SERVER_LEGACY).takeIf { l -> !l.isEmpty } }
                }
                trace += "NAS: " + if (chosen != null) (if (chosen!!.synced) "synchron" else "Text") else "keiner"
            }
        }

        // 1+2. Your server
        val config = if (container.hub != null) null else container.config()
        if (config != null) {
            val client = container.client(config)
            try {
                val list = client.call("getLyricsBySongId", listOf("id" to trackId)).optJSONObject("lyricsList")?.optJSONArray("structuredLyrics") ?: JSONArray()
                val candidates = (0 until list.length()).map { i -> structured(list.getJSONObject(i)) }
                chosen = LyricsSelector.select(candidates, listOf(Locale.getDefault().language, "de", "en"))
                trace += "Server (OpenSubsonic): " + if (chosen != null) (if (chosen.synced) "synchron" else "Text") else "keiner"
            } catch (e: Exception) { trace += "Server (OpenSubsonic): nicht unterstützt" }
            if (chosen == null && !artist.isNullOrBlank() && !title.isNullOrBlank()) {
                try {
                    val text = client.call("getLyrics", listOf("artist" to artist, "title" to title)).optJSONObject("lyrics")?.optString("value").orEmpty()
                    chosen = LrcParser.parse(text, LyricsSourceKind.SERVER_LEGACY).takeIf { text.isNotBlank() && !it.isEmpty }
                    trace += "Server (klassisch): " + if (chosen != null) "Text" else "keiner"
                } catch (e: Exception) { trace += "Server (klassisch): nicht erreichbar"; hadError = true }
            }
        }

        // 3. LRCLIB, when the server has nothing synchronized
        var instrumental = false
        if (chosen?.synced != true) {
            if (!container.prefs.onlineLyrics) trace += "Online-Songtexte sind in den Einstellungen ausgeschaltet"
            else if (artist.isNullOrBlank() || title.isNullOrBlank()) trace += "Für die Online-Suche fehlen Künstler oder Titel"
            else try {
                val q = LyricsMatcher.Query(artist, title, album, durationSec)
                // Stop searching once there is a confident match (same song, right artist, fitting length).
                val candidates = lrcLib.candidates(q, trace) { list -> (LyricsMatcher.best(q, list)?.score ?: 0.0) >= STRONG_MATCH }
                val best = LyricsMatcher.best(q, candidates)
                trace += "LRCLIB passend: " + (best?.let { "${it.candidate.artist} – ${it.candidate.title}" } ?: "keiner von ${candidates.size}")
                if (best != null) {
                    val l = LyricsMatcher.toLyrics(best.candidate, q)
                    when {
                        l != null && (chosen == null || l.synced) -> chosen = l
                        best.candidate.instrumental && chosen == null -> instrumental = true
                    }
                }
            } catch (e: Exception) {
                hadError = true
                trace += (e.message ?: e.javaClass.simpleName)
            }
        }

        val result = when {
            chosen != null -> Result.Found(chosen, trace)
            instrumental -> Result.Instrumental(trace)
            hadError -> Result.Failed("Songtext konnte gerade nicht geladen werden – der Songtext-Dienst ist nicht erreichbar.", trace)
            else -> Result.None(trace)
        }
        if (result !is Result.Failed) writeCache(file, result)
        result
    }

    /** Manual search in LRCLIB (for the "Songtext suchen" dialog). */
    suspend fun search(query: String): List<LyricsCandidate> = withContext(Dispatchers.IO) { lrcLib.search(query).filter { it.hasText || it.instrumental } }

    /** Stores the user's choice for this track; it wins over automatic matching from now on. */
    suspend fun choose(trackId: String, c: LyricsCandidate, durationSec: Int?): Result = withContext(Dispatchers.IO) {
        val l = LyricsMatcher.toLyrics(c, LyricsMatcher.Query(c.artist, c.title, c.album, durationSec))
        val r = if (l != null) Result.Found(l, listOf("Von dir ausgewählt: ${c.artist} – ${c.title}")) else Result.Instrumental(listOf("Von dir ausgewählt"))
        writeCache(file(trackId), r, manual = true)
        r
    }

    private fun structured(o: JSONObject): Lyrics {
        val lines = o.optJSONArray("line") ?: JSONArray()
        return StructuredLyricsMapper.map(
            StructuredLyricsMapper.Structured(
                lang = o.optString("lang").ifEmpty { null }, synced = o.optBoolean("synced", false),
                offset = if (o.has("offset")) o.optLong("offset") else null,
                lines = (0 until lines.length()).map { j ->
                    val l = lines.getJSONObject(j)
                    StructuredLyricsMapper.Line(if (l.has("start")) l.optLong("start") else null, l.optString("value"))
                },
            )
        )
    }

    /** Lyrics found on the internet, as an .lrc text for the NAS (null if none, or they came from the NAS anyway). */
    fun cachedAsLrc(trackId: String): String? = runCatching {
        val o = JSONObject(file(trackId).readText())
        if (!o.optBoolean("found") || o.optString("source") == "SERVER_LEGACY") return null
        val lines = o.optJSONArray("lines") ?: return null
        (0 until lines.length()).joinToString("\n") { i ->
            val l = lines.getJSONObject(i)
            if (l.has("t")) { val t = l.getLong("t"); "[%02d:%02d.%02d]".format(t / 60000, (t / 1000) % 60, (t % 1000) / 10) + l.optString("x") } else l.optString("x")
        }.takeIf { it.isNotBlank() }
    }.getOrNull()

    /** Track IDs that have lyrics stored on this phone. */
    fun cachedIds(): List<String> = dir.listFiles()?.map { it.name.removeSuffix(".json") }.orEmpty()

    private fun readCache(file: File): Result? {
        if (!file.exists()) return null
        return runCatching {
            val o = JSONObject(file.readText())
            if (o.optInt("v") < CACHE_VERSION) return null
            val manual = o.optBoolean("manual")
            if (o.optBoolean("instrumental")) return Result.Instrumental(listOf(if (manual) "Von dir ausgewählt" else "Zwischengespeichert"))
            if (!o.optBoolean("found")) {
                if (System.currentTimeMillis() - file.lastModified() > 3 * 86_400_000L) return null
                return Result.None(listOf("Zuletzt geprüft: nichts gefunden (wird nach 3 Tagen erneut versucht)"))
            }
            val lines = o.getJSONArray("lines")
            Result.Found(
                Lyrics(
                    synced = o.getBoolean("synced"),
                    lines = (0 until lines.length()).map { i -> val l = lines.getJSONObject(i); LyricLine(if (l.has("t")) l.getLong("t") else null, l.getString("x")) },
                    language = o.optString("lang").ifEmpty { null },
                    offsetMs = o.optLong("offset"),
                    source = LyricsSourceKind.valueOf(o.getString("source")),
                ),
                listOf(if (manual) "Von dir ausgewählt" else "Zwischengespeichert"),
            )
        }.getOrNull()
    }

    private fun writeCache(file: File, r: Result, manual: Boolean = false) {
        val o = JSONObject().put("v", CACHE_VERSION).put("manual", manual)
        when (r) {
            is Result.Found -> {
                o.put("found", true).put("synced", r.lyrics.synced).put("offset", r.lyrics.offsetMs).put("source", r.lyrics.source.name).put("lang", r.lyrics.language ?: "")
                o.put("lines", JSONArray(r.lyrics.lines.map { l -> JSONObject().put("x", l.text).also { j -> l.startMs?.let { j.put("t", it) } } }))
            }
            is Result.Instrumental -> o.put("found", false).put("instrumental", true)
            is Result.None -> o.put("found", false)
            is Result.Failed -> return
        }
        runCatching { file.writeText(o.toString()) }
    }

    companion object {
        const val CACHE_VERSION = 4 // v4: smarter title variants — re-check earlier "not found" results
        private const val STRONG_MATCH = 4.2
    }
}
