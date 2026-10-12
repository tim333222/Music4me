package app.mymusic.core.artist

import app.mymusic.core.text.Brackets
import app.mymusic.core.text.TextNormalizer

/** What the parser may know about names. Everything here is optional evidence. */
interface NameKnowledge {
    /** The name is attested on its own (server artist entry, standalone credit, alias, external data). */
    fun isAttested(name: String): Boolean

    /** The user said this credit must never be split. */
    fun isProtected(credit: String): Boolean

    /** The user said this credit is exactly these parts. */
    fun forcedSplit(credit: String): List<String>?

    object None : NameKnowledge {
        override fun isAttested(name: String) = false
        override fun isProtected(credit: String) = false
        override fun forcedSplit(credit: String): List<String>? = null
    }
}

data class ParserConfig(
    val autoAcceptThreshold: Double = 0.75,
    val suggestThreshold: Double = 0.5,
    /** Base confidence for each ambiguous separator when no other evidence is available. */
    val separatorConfidence: Map<Separator, Double> = mapOf(
        Separator.SEMICOLON to 0.9,
        Separator.VERSUS to 0.85,
        Separator.AMPERSAND to 0.75,
        Separator.WITH to 0.75,
        Separator.SLASH_SPACED to 0.75,
        Separator.COMMA to 0.7,
        Separator.X to 0.7,
        Separator.PLUS to 0.6,
        Separator.AND to 0.5,
        Separator.SLASH_TIGHT to 0.45,
    ),
)

enum class Separator(val regex: Regex) {
    SEMICOLON(Regex("\\s*;\\s*")),
    VERSUS(Regex("\\s+(?:vs\\.?|versus)\\s+", RegexOption.IGNORE_CASE)),
    AMPERSAND(Regex("\\s+&\\s+")),
    WITH(Regex("\\s+with\\s+", RegexOption.IGNORE_CASE)),
    SLASH_SPACED(Regex("\\s+/\\s+")),
    COMMA(Regex("\\s*,\\s+")),
    X(Regex("\\s+[x×X]\\s+")),
    PLUS(Regex("\\s+\\+\\s+")),
    AND(Regex("\\s+and\\s+", RegexOption.IGNORE_CASE)),
    SLASH_TIGHT(Regex("(?<=\\S)/(?=\\S)")),
}

/**
 * Splits artist credits such as "A feat. B", "A & B", "A (feat. B)", "A, B (Remix)" into roles,
 * while refusing to break names like "Earth, Wind & Fire" without evidence.
 *
 * Principles:
 *  - Featuring markers are strong evidence; list separators are weak evidence.
 *  - A split is accepted only when its confidence reaches [ParserConfig.autoAcceptThreshold].
 *  - A credit that is itself an attested artist is only split if its parts are attested too.
 *  - When unsure, the whole credit is kept and the split is returned as a *suggestion*.
 */
class CreditParser(
    private val knowledge: NameKnowledge = NameKnowledge.None,
    private val config: ParserConfig = ParserConfig(),
) {
    private val featMarker = Regex("\\s+(?:feat\\.?|ft\\.?|featuring|fea\\.)\\s+", RegexOption.IGNORE_CASE)
    private val featPrefix = Regex("^(?:feat\\.?|ft\\.?|featuring|with)\\s+", RegexOption.IGNORE_CASE)
    private val remixGroup = Regex("^(.+?)\\s+(?:remix|re-?mix|mix|rework|bootleg|flip|vip|dub|edit|version)$", RegexOption.IGNORE_CASE)
    private val bareRemix = Regex("^(?:remix|remixed|re-?mix)$", RegexOption.IGNORE_CASE)
    private val genericMixWords = setOf(
        "radio", "extended", "original", "club", "album", "single", "clean", "explicit", "short", "long",
        "instrumental", "acoustic", "live", "dub", "edit", "vocal", "12", "7", "12inch", "7inch",
    )
    private val bandSuffixStarters = setOf(
        "the", "his", "her", "their", "sons", "daughters", "friends", "orchestra", "band", "brothers",
        "sisters", "co", "company", "crew", "gang", "family", "machine",
    )

    fun parse(credit: String, defaultRole: CreditRole = CreditRole.PRIMARY): ParsedCredit {
        val original = TextNormalizer.clean(credit)
        if (original.isEmpty()) return ParsedCredit(credit, emptyList(), emptyList(), emptyList())

        knowledge.forcedSplit(original)?.let { parts ->
            return ParsedCredit(original, parts.map { CreditPart(it, defaultRole, 1.0, EvidenceSource.USER_OVERRIDE) }, emptyList(), emptyList())
        }
        if (knowledge.isProtected(original)) {
            return ParsedCredit(original, listOf(CreditPart(original, defaultRole, 1.0, EvidenceSource.USER_OVERRIDE)), emptyList(), emptyList())
        }
        // An attested name that is not a combination of attested names stays whole (e.g. "Earth, Wind & Fire").
        if (knowledge.isAttested(original) && !looksLikeAttestedCombination(original)) {
            return ParsedCredit(original, listOf(CreditPart(original, defaultRole, 0.95, EvidenceSource.KNOWN_IDENTITY)), emptyList(), emptyList())
        }

        val accepted = mutableListOf<CreditPart>()
        val suggested = mutableListOf<CreditPart>()
        val notes = mutableListOf<String>()

        // 1. Bracketed credits: (feat. X), [X Remix], (Remix)
        val brackets = Brackets.extract(original)
        var main = brackets.remainder
        var trailingRemixMarker = false
        for (g in brackets.groups) {
            when {
                featPrefix.containsMatchIn(g) -> addList(featPrefix.replace(g, ""), CreditRole.FEATURED, 0.95, accepted, suggested)
                bareRemix.matches(g) -> { trailingRemixMarker = true; notes += g }
                remixGroup.matches(g) && isNamedRemixer(remixGroup.find(g)!!.groupValues[1]) -> {
                    addList(remixGroup.find(g)!!.groupValues[1], CreditRole.REMIXER, 0.85, accepted, suggested)
                    notes += g
                }
                else -> notes += g
            }
        }

        // 2. Unbracketed featuring marker: "A feat. B"
        val featSplit = featMarker.split(main, limit = 2)
        if (featSplit.size == 2) {
            main = featSplit[0].trim()
            addList(featSplit[1].trim(), CreditRole.FEATURED, 0.95, accepted, suggested)
        }

        // 3. "A, Remixer (Remix)": the last list item is the remixer, not a main artist.
        if (trailingRemixMarker) {
            val idx = lastSeparatorIndex(main)
            if (idx != null) {
                val (head, tail) = idx
                accepted += CreditPart(tail, CreditRole.REMIXER, config.autoAcceptThreshold, EvidenceSource.CREDIT_PARSE, "remix marker")
                main = head
            }
        }

        // 4. Main artists.
        addList(main, defaultRole, 1.0, accepted, suggested)

        return ParsedCredit(original, dedupe(accepted), dedupe(suggested), notes)
    }

    private fun isNamedRemixer(prefix: String): Boolean {
        val words = prefix.lowercase().split(' ', '-').filter { it.isNotBlank() }
        if (words.isEmpty()) return false
        // "Radio Edit", "Extended Mix", "2011 Remaster" ... are version notes, not people.
        return !words.all { it in genericMixWords || it.all(Char::isDigit) }
    }

    private fun lastSeparatorIndex(text: String): Pair<String, String>? {
        val candidates = listOf(Separator.COMMA, Separator.AMPERSAND, Separator.SEMICOLON, Separator.X)
        var best: MatchResult? = null
        for (s in candidates) {
            val m = s.regex.findAll(text).lastOrNull() ?: continue
            if (best == null || m.range.first > best.range.first) best = m
        }
        val m = best ?: return null
        val head = text.substring(0, m.range.first).trim()
        val tail = text.substring(m.range.last + 1).trim()
        return if (head.isEmpty() || tail.isEmpty()) null else head to tail
    }

    /** Splits a list section and routes parts to accepted/suggested according to confidence. */
    private fun addList(
        text: String,
        role: CreditRole,
        markerConfidence: Double,
        accepted: MutableList<CreditPart>,
        suggested: MutableList<CreditPart>,
    ) {
        val t = text.trim().trim(',', ';').trim()
        if (t.isEmpty()) return
        val split = splitAmbiguous(t)
        val whole = CreditPart(t, role, minOf(markerConfidence, if (knowledge.isAttested(t)) 0.95 else 0.9), sourceFor(t))
        if (split == null) {
            accepted += whole
            return
        }
        val (parts, conf) = split
        val c = minOf(conf, markerConfidence)
        when {
            c >= config.autoAcceptThreshold -> parts.forEach {
                accepted += CreditPart(it, role, c, sourceFor(it))
            }
            c >= config.suggestThreshold -> {
                accepted += whole
                parts.forEach { suggested += CreditPart(it, role, c, EvidenceSource.CREDIT_PARSE, "possible split of \"$t\"") }
            }
            else -> accepted += whole
        }
    }

    private fun sourceFor(name: String) =
        if (knowledge.isAttested(name)) EvidenceSource.KNOWN_IDENTITY else EvidenceSource.CREDIT_PARSE

    private fun looksLikeAttestedCombination(text: String): Boolean {
        val split = splitRaw(text) ?: return false
        return split.first.count { knowledge.isAttested(it) } > 0
    }

    /** Raw split on all separators present, with band-name suffix re-joining. */
    private fun splitRaw(text: String): Pair<List<String>, Set<Separator>>? {
        var parts = listOf(text)
        val used = mutableSetOf<Separator>()
        for (sep in Separator.entries) {
            val next = mutableListOf<String>()
            for (p in parts) {
                if (knowledge.isAttested(p) && parts.size > 1) { next += p; continue }
                val pieces = sep.regex.split(p).map { it.trim() }.filter { it.isNotEmpty() }
                if (pieces.size > 1) used += sep
                next += pieces
            }
            parts = next
        }
        if (parts.size < 2) return null
        // Re-join "Mumford & Sons", "Bob Marley & The Wailers", "Florence + the Machine" unless the suffix is itself attested.
        val joined = mutableListOf<String>()
        for (p in parts) {
            val first = p.substringBefore(' ').lowercase()
            if (joined.isNotEmpty() && first in bandSuffixStarters && !knowledge.isAttested(p)) {
                val sepText = findSeparatorBetween(text, joined.last(), p)
                joined[joined.lastIndex] = joined.last() + sepText + p
            } else joined += p
        }
        if (joined.size < 2) return null
        return joined to used
    }

    private fun findSeparatorBetween(text: String, left: String, right: String): String {
        val start = text.indexOf(left)
        if (start >= 0) {
            val afterLeft = start + left.length
            val r = text.indexOf(right, afterLeft)
            if (r > afterLeft) return text.substring(afterLeft, r)
        }
        return " & "
    }

    /** Returns parts and confidence, or null when the text does not look like a list at all. */
    private fun splitAmbiguous(text: String): Pair<List<String>, Double>? {
        if (knowledge.isProtected(text)) return null
        knowledge.forcedSplit(text)?.let { return it to 1.0 }
        val (parts, used) = splitRaw(text) ?: return null
        val attestedCount = parts.count { knowledge.isAttested(it) }
        val wholeAttested = knowledge.isAttested(text)
        val confidence = when {
            attestedCount == parts.size -> 0.95
            wholeAttested && attestedCount == 0 -> return null // a real artist name with no evidence for its parts
            attestedCount > 0 -> 0.8
            else -> {
                var c = used.minOf { config.separatorConfidence[it] ?: 0.5 }
                // "Earth, Wind & Fire"-style: 3+ single-word parts is much more likely a band name.
                if (parts.size >= 3 && parts.all { !it.contains(' ') }) c -= 0.3
                c
            }
        }
        return parts to confidence
    }

    private fun dedupe(list: List<CreditPart>): List<CreditPart> =
        list.groupBy { TextNormalizer.matchKey(it.name) to it.role }.values.map { g -> g.maxBy { it.confidence } }
}
