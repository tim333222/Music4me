package app.mymusic.core.catalog

import app.mymusic.core.text.Brackets
import app.mymusic.core.text.TextNormalizer

enum class VersionTag { LIVE, REMIX, REMASTER, ACOUSTIC, DEMO, INSTRUMENTAL, RADIO_EDIT, EXTENDED, ACAPELLA, RERECORDED, COVER, EDIT }

data class TitleInfo(
    val original: String,
    /** Title without credits and version annotations; used for grouping versions, never for merging. */
    val baseTitle: String,
    val featured: List<String>,
    val remixers: List<String>,
    val versionTags: Set<VersionTag>,
    /** Raw version annotations, e.g. "2011 Remaster", "Live at Wembley". Distinguish editions. */
    val versionNotes: List<String>,
) {
    val baseKey: String get() = TextNormalizer.matchKey(baseTitle)

    /** Distinguishes editions of the same song: tags *and* notes (so a 2011 and a 2019 remaster differ). */
    val editionSignature: String
        get() = (versionTags.map { it.name }.sorted() + versionNotes.map { TextNormalizer.matchKey(it) }.sorted()).joinToString("|")
}

object TitleParser {
    private val featPrefix = Regex("^(?:feat\\.?|ft\\.?|featuring|with)\\s+", RegexOption.IGNORE_CASE)
    private val featInline = Regex("\\s+(?:feat\\.?|ft\\.?|featuring)\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val remixer = Regex("^(.+?)\\s+(?:remix|re-?mix|mix|rework|bootleg|flip|vip|edit)$", RegexOption.IGNORE_CASE)
    private val listSplit = Regex("\\s*,\\s+|\\s+&\\s+|\\s+and\\s+", RegexOption.IGNORE_CASE)
    private val genericMix = setOf("radio", "extended", "original", "club", "album", "single", "clean", "explicit", "short", "long", "instrumental", "acoustic", "live", "vocal", "dub", "12", "7")

    private val tagWords: List<Pair<Regex, VersionTag>> = listOf(
        Regex("\\blive\\b", RegexOption.IGNORE_CASE) to VersionTag.LIVE,
        Regex("\\bremaster(?:ed)?\\b", RegexOption.IGNORE_CASE) to VersionTag.REMASTER,
        Regex("\\bacoustic\\b|\\bunplugged\\b", RegexOption.IGNORE_CASE) to VersionTag.ACOUSTIC,
        Regex("\\bdemo\\b", RegexOption.IGNORE_CASE) to VersionTag.DEMO,
        Regex("\\binstrumental\\b", RegexOption.IGNORE_CASE) to VersionTag.INSTRUMENTAL,
        Regex("\\bradio (?:edit|version|mix)\\b", RegexOption.IGNORE_CASE) to VersionTag.RADIO_EDIT,
        Regex("\\bextended\\b", RegexOption.IGNORE_CASE) to VersionTag.EXTENDED,
        Regex("\\ba ?cappella\\b|\\bacapella\\b", RegexOption.IGNORE_CASE) to VersionTag.ACAPELLA,
        Regex("\\bre-?recorded\\b|\\btaylor'?s version\\b", RegexOption.IGNORE_CASE) to VersionTag.RERECORDED,
        Regex("\\bcover\\b", RegexOption.IGNORE_CASE) to VersionTag.COVER,
        Regex("\\bremix(?:ed)?\\b|\\bre-?mix\\b|\\brework\\b|\\bbootleg\\b|\\bvip\\b", RegexOption.IGNORE_CASE) to VersionTag.REMIX,
        Regex("\\bedit\\b", RegexOption.IGNORE_CASE) to VersionTag.EDIT,
    )

    private val yearPattern = Regex("\\b(?:19|20)\\d{2}\\b")

    private fun looksLikeVersion(s: String) = tagWords.any { it.first.containsMatchIn(s) } || yearPattern.containsMatchIn(s) && s.contains("master", true)

    fun parse(title: String): TitleInfo {
        val original = TextNormalizer.clean(title)
        val featured = mutableListOf<String>()
        val remixers = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val tags = mutableSetOf<VersionTag>()

        val b = Brackets.extract(original)
        var base = b.remainder
        val annotations = b.groups.toMutableList()

        // "Song - 2011 Remaster", "Song - Live at Wembley", "Song - Avicii Remix": only the LAST " - " part is a
        // version note ("03 - Song - 2011 Remaster" must keep "03 - Song").
        val dash = base.lastIndexOf(" - ")
        if (dash > 0) {
            val suffix = base.substring(dash + 3).trim()
            if (looksLikeVersion(suffix) || remixer.matches(suffix)) {
                annotations += suffix
                base = base.substring(0, dash).trim()
            }
        }
        featInline.find(base)?.let { m ->
            featured += m.groupValues[1].split(listSplit).map { it.trim() }.filter { it.isNotEmpty() }
            base = base.substring(0, m.range.first).trim()
        }

        for (a in annotations) {
            when {
                featPrefix.containsMatchIn(a) -> featured += featPrefix.replace(a, "").split(listSplit).map { it.trim() }.filter { it.isNotEmpty() }
                else -> {
                    remixer.find(a)?.let { m ->
                        val who = m.groupValues[1]
                        val words = who.lowercase().split(' ').filter { it.isNotBlank() }
                        if (words.isNotEmpty() && !words.all { it in genericMix || it.all(Char::isDigit) }) {
                            remixers += who.split(listSplit).map { it.trim() }.filter { it.isNotEmpty() }
                        }
                    }
                    tagWords.filter { it.first.containsMatchIn(a) }.forEach { tags += it.second }
                    notes += a
                }
            }
        }
        if (remixers.isNotEmpty()) tags += VersionTag.REMIX
        if (tags.contains(VersionTag.RADIO_EDIT)) tags -= VersionTag.EDIT
        return TitleInfo(original, base.ifEmpty { original }, featured.distinct(), remixers.distinct(), tags, notes)
    }
}
