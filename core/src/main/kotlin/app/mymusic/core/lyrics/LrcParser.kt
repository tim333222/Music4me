package app.mymusic.core.lyrics

/**
 * Tolerant LRC parser. Handles [mm:ss], [mm:ss.x], [mm:ss.xx], [mm:ss.xxx], [mm:ss:xx], [h:mm:ss.xx],
 * several timestamps per line, [offset:±ms], ID tags, enhanced word tags <mm:ss.xx>, blank lines
 * (kept as instrumental gaps), BOM, CRLF and garbage lines. A file with no usable timestamps is
 * returned as plain lyrics rather than pretending to be synchronized.
 */
object LrcParser {
    private val timeTag = Regex("\\[(\\d{1,3}):(\\d{1,2})(?::(\\d{1,2}))?(?:[.:](\\d{1,3}))?]")
    private val idTag = Regex("^\\[([a-zA-Z#]+):(.*)]$")
    private val wordTag = Regex("<(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?>")

    fun parse(text: String, source: LyricsSourceKind, language: String? = null): Lyrics {
        val raw = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var offset = 0L
        var title: String? = null
        var artist: String? = null
        val timed = ArrayList<Pair<Long, LyricLine>>()
        val plain = ArrayList<String>()
        var skipped = 0

        for (lineRaw in raw) {
            val trimmed = lineRaw.trim()
            if (!trimmed.startsWith("[") || timeTag.find(trimmed)?.range?.first != 0) {
                val id = idTag.matchEntire(trimmed)
                if (id != null && timeTag.find(trimmed)?.range?.first != 0) {
                    val v = id.groupValues[2].trim()
                    when (id.groupValues[1].lowercase()) {
                        "offset" -> offset = v.removePrefix("+").toLongOrNull() ?: offset
                        "ti" -> title = v.ifEmpty { null }
                        "ar" -> artist = v.ifEmpty { null }
                    }
                    continue
                }
                plain += trimmed
                if (trimmed.isNotEmpty()) skipped++
                continue
            }
            // All leading timestamps: "[00:12.00][01:30.50]Chorus"
            var rest = trimmed
            val stamps = ArrayList<Long>()
            while (true) {
                val m = timeTag.find(rest) ?: break
                if (m.range.first != 0) break
                parseTime(m)?.let { stamps += it }
                rest = rest.substring(m.range.last + 1)
            }
            if (stamps.isEmpty()) { skipped++; continue }
            val words = wordTag.findAll(rest).toList()
            val wordTimings = ArrayList<Pair<Long, String>>()
            for ((i, w) in words.withIndex()) {
                val t = toMs(w.groupValues[1], w.groupValues[2], w.groupValues[3]) ?: continue
                val end = if (i + 1 < words.size) words[i + 1].range.first else rest.length
                wordTimings += t to rest.substring(w.range.last + 1, end)
            }
            val clean = wordTag.replace(rest, "").trim()
            for (s in stamps) timed += s to LyricLine(s, clean, wordTimings)
        }

        if (timed.isEmpty()) {
            val lines = plain.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }.map { LyricLine(null, it) }
            return Lyrics(false, lines, language, 0, source, title, artist, 0)
        }
        val sorted = timed.sortedBy { it.first }.map { it.second } // stable: equal stamps keep file order
        return Lyrics(true, sorted, language, offset, source, title, artist, skipped)
    }

    private fun parseTime(m: MatchResult): Long? {
        val g = m.groupValues
        if (g[3].isEmpty()) return toMs(g[1], g[2], g[4])
        val a = g[1].toLong()
        val b = g[2].toLong()
        val c = g[3].toLong()
        return if (g[4].isNotEmpty()) {
            if (b >= 60 || c >= 60) null else (a * 3600 + b * 60 + c) * 1000 + frac(g[4]) // [h:mm:ss.xx]
        } else {
            if (b >= 60) null else (a * 60 + b) * 1000 + c * 10 // [mm:ss:xx], xx = hundredths
        }
    }

    private fun toMs(min: String, sec: String, fraction: String): Long? {
        val m = min.toLongOrNull() ?: return null
        val s = sec.toLongOrNull() ?: return null
        if (s >= 60) return null
        return (m * 60 + s) * 1000 + frac(fraction)
    }

    private fun frac(f: String): Long = when (f.length) {
        0 -> 0
        1 -> f.toLong() * 100
        2 -> f.toLong() * 10
        else -> f.take(3).toLong()
    }
}
