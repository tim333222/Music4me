package app.mymusic.core.text

import java.text.Normalizer
import java.util.Locale

/**
 * Normalization used for *matching only*. Display strings are never replaced by these keys;
 * callers keep the original text alongside.
 */
object TextNormalizer {
    private val combiningMarks = Regex("\\p{Mn}+")
    private val whitespace = Regex("\\s+")
    private val nonLetterOrDigit = Regex("[^\\p{L}\\p{N}]")

    private val foldMap = mapOf(
        'ø' to "o", 'đ' to "d", 'ł' to "l", 'ß' to "ss", 'æ' to "ae", 'œ' to "oe", 'þ' to "th", 'ı' to "i",
    )

    /** Trim, collapse whitespace and unify typographic punctuation. Preserves case and accents. */
    fun clean(input: String): String {
        val t = Normalizer.normalize(input, Normalizer.Form.NFC)
            .replace('\u2019', '\'').replace('\u2018', '\'').replace('\u02BC', '\'')
            .replace('\u201C', '"').replace('\u201D', '"')
            .replace('\u2010', '-').replace('\u2011', '-').replace('\u2013', '-').replace('\u2014', '-')
            .replace('\uFF06', '&').replace('\u00A0', ' ').replace('\u3000', ' ')
        return whitespace.replace(t, " ").trim()
    }

    /**
     * Key used to decide whether two names are "the same text": case, accents, spacing, punctuation,
     * full-width forms and `&`/`and` differences are ignored. Works for any script because only
     * combining marks and non-letter/digit characters are removed.
     */
    fun matchKey(input: String): String {
        val cleaned = clean(input)
        var t = Normalizer.normalize(cleaned, Normalizer.Form.NFKD)
        t = combiningMarks.replace(t, "")
        t = t.lowercase(Locale.ROOT)
        val sb = StringBuilder(t.length)
        for (c in t) sb.append(foldMap[c] ?: c)
        t = sb.toString()
            .replace("&", " and ")
            .replace("+", " and ")
        t = nonLetterOrDigit.replace(t, "")
        // Names made only of punctuation (e.g. "!!!") must still get a usable, distinct key.
        return t.ifEmpty { cleaned.lowercase(Locale.ROOT) }
    }

    /** Looser key for *suggestions only* (never automatic merges): also ignores a leading "the". */
    fun looseKey(input: String): String {
        val words = clean(input).split(' ')
        val trimmed = if (words.size > 1 && words.first().equals("the", ignoreCase = true)) {
            words.drop(1).joinToString(" ")
        } else input
        return matchKey(trimmed)
    }

    /** Levenshtein distance with an early exit once [limit] is exceeded. */
    fun editDistance(a: String, b: String, limit: Int = Int.MAX_VALUE): Int {
        if (a == b) return 0
        if (kotlin.math.abs(a.length - b.length) > limit) return limit + 1
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (cur[j] < rowMin) rowMin = cur[j]
            }
            if (rowMin > limit) return limit + 1
            val tmp = prev; prev = cur; cur = tmp
        }
        return prev[b.length]
    }

    /** Maximum edit distance considered a plausible typo for a key of this length. */
    fun typoTolerance(length: Int): Int = when {
        length < 5 -> 0
        length < 9 -> 1
        else -> 2
    }
}

/** Splits bracketed groups "(...)" and "[...]" out of a string. Unbalanced brackets are left in place. */
object Brackets {
    private val group = Regex("[(\\[]([^()\\[\\]]*)[)\\]]")

    data class Result(val remainder: String, val groups: List<String>)

    fun extract(input: String): Result {
        val groups = group.findAll(input).map { TextNormalizer.clean(it.groupValues[1]) }.filter { it.isNotEmpty() }.toList()
        val remainder = TextNormalizer.clean(group.replace(input, " "))
        return Result(remainder, groups)
    }
}
