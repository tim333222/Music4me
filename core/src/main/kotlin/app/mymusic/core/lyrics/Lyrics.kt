package app.mymusic.core.lyrics

enum class LyricsSourceKind(val priority: Int) {
    SERVER_STRUCTURED(0),   // OpenSubsonic getLyricsBySongId
    EMBEDDED_OR_SIDECAR(1), // tags / .lrc reachable through a supported source
    USER_PROVIDER(2),       // a provider the user configured and is authorised to use
    SERVER_LEGACY(3),       // classic Subsonic getLyrics (plain text)
}

data class LyricLine(
    /** Start time in ms; null for unsynchronized lyrics. */
    val startMs: Long?,
    val text: String,
    /** Optional word timings from enhanced LRC (`<mm:ss.xx>word`). */
    val words: List<Pair<Long, String>> = emptyList(),
)

data class Lyrics(
    val synced: Boolean,
    val lines: List<LyricLine>,
    val language: String? = null,
    /** Offset from the file/server in ms. Positive = lyrics appear earlier (LRC convention). */
    val offsetMs: Long = 0,
    val source: LyricsSourceKind,
    val displayTitle: String? = null,
    val displayArtist: String? = null,
    /** Lines the parser could not place on the timeline (reported, not silently invented). */
    val skippedLines: Int = 0,
) {
    val isEmpty: Boolean get() = lines.none { it.text.isNotBlank() }
}

/** OpenSubsonic structuredLyrics → app model. */
object StructuredLyricsMapper {
    data class Line(val start: Long?, val value: String)
    data class Structured(
        val lang: String?, val synced: Boolean, val offset: Long?, val lines: List<Line>,
        val displayTitle: String? = null, val displayArtist: String? = null,
    )

    fun map(s: Structured): Lyrics {
        val synced = s.synced && s.lines.any { it.start != null }
        val lines = if (synced) s.lines.filter { it.start != null }.sortedBy { it.start }.map { LyricLine(it.start, it.value) }
        else s.lines.map { LyricLine(null, it.value) }
        return Lyrics(
            synced, lines, s.lang, s.offset ?: 0, LyricsSourceKind.SERVER_STRUCTURED, s.displayTitle, s.displayArtist,
            skippedLines = if (synced) s.lines.count { it.start == null } else 0,
        )
    }
}

/** Chooses the best variant: source priority, then synced over plain, then preferred language. */
object LyricsSelector {
    fun select(candidates: List<Lyrics>, preferredLanguages: List<String> = emptyList()): Lyrics? =
        candidates.filterNot { it.isEmpty }.minWithOrNull(
            compareBy<Lyrics> { it.source.priority }
                .thenBy { if (it.synced) 0 else 1 }
                .thenBy { l ->
                    preferredLanguages.indexOfFirst { p -> l.language?.startsWith(p, true) == true }
                        .let { if (it < 0) Int.MAX_VALUE else it }
                }
        )

    /** Other variants from the same source (e.g. translations) for a language switcher. */
    fun variants(candidates: List<Lyrics>, chosen: Lyrics): List<Lyrics> =
        candidates.filter { it !== chosen && !it.isEmpty && it.source == chosen.source && it.language != chosen.language }
}

/** Maps a playback position to the active line. Pure, O(log n), safe to call every frame. */
class LyricsTimeline(private val lyrics: Lyrics) {
    private val starts = lyrics.lines.map { it.startMs ?: 0L }.toLongArray()

    /**
     * Index of the line to highlight, or -1 before the first line / for unsynced lyrics.
     * [userOffsetMs] is the manual offset from the lyrics screen (positive = show lyrics earlier).
     * Because this is a pure function of position, seeking/pausing/resuming can never desync it.
     */
    fun activeIndex(positionMs: Long, userOffsetMs: Long = 0): Int {
        if (!lyrics.synced || starts.isEmpty()) return -1
        val p = positionMs + lyrics.offsetMs + userOffsetMs
        var lo = 0
        var hi = starts.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= p) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    /** Time until the next line, so the UI can schedule one update instead of polling. */
    fun msUntilNextLine(positionMs: Long, userOffsetMs: Long = 0): Long? {
        val next = activeIndex(positionMs, userOffsetMs) + 1
        if (!lyrics.synced || next >= starts.size) return null
        return (starts[next] - (positionMs + lyrics.offsetMs + userOffsetMs)).coerceAtLeast(0)
    }
}
