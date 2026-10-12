package app.mymusic.core.recommend

import app.mymusic.core.artist.CanonicalArtist
import app.mymusic.core.text.TextNormalizer
import java.time.Instant
import java.time.ZoneOffset

data class IntentContext(
    val nowMs: Long,
    val currentTrackId: String? = null,
)

enum class IntentKind { PLAYLIST, ARTIST_RECOMMENDATIONS, CLARIFY, SEARCH }

data class IntentResult(
    val kind: IntentKind,
    val spec: PlaylistSpec?,
    /** How the request was understood, shown to the user so they can adjust it. */
    val interpretation: List<String>,
    val clarification: String? = null,
    val searchQuery: String? = null,
)

/**
 * Translates free text into a [PlaylistSpec] using only the local catalogue: artist names and
 * aliases, genres present in the library, numbers, dates and a small vocabulary of moods and
 * activities. Nothing is hard-coded per request; every phrase maps to a reusable constraint.
 */
class LocalIntentParser(
    private val catalog: Catalog,
    artists: Collection<CanonicalArtist>,
) {
    private val artistByKey: Map<String, CanonicalArtist> = HashMap<String, CanonicalArtist>().also { m ->
        artists.forEach { a -> a.names.forEach { n -> m.putIfAbsent(TextNormalizer.matchKey(n), a) }; m.putIfAbsent(a.matchKey, a) }
    }
    private val genreKeys: Set<String> = catalog.genreKeys + GenreVocabulary.families.keys + GenreVocabulary.synonyms.keys

    private val stop = setOf(
        "play", "playing", "make", "me", "a", "an", "the", "some", "more", "songs", "song", "tracks", "track", "music", "mix", "playlist",
        "give", "find", "all", "with", "and", "or", "by", "from", "for", "of", "to", "like", "this", "that", "similar", "but", "around",
        "minute", "minutes", "hour", "hours", "i", "my", "used", "listen", "recently", "yesterday", "today", "avoid", "without", "no", "not",
        "featuring", "feat", "radio", "artists", "artist", "album", "favorites", "favourites", "forgotten", "gems", "new", "old", "good",
        "something", "upbeat", "driving", "drive", "workout", "night", "late", "chill", "nostalgic", "deep", "cuts", "surprise", "in", "on",
        "what", "is", "it", "be", "can", "you", "please", "just", "only", "less", "much", "very", "really", "one", "two", "three", "half",
    )
    private val negators = setOf("no", "without", "except", "avoid", "not", "excluding", "minus")

    private data class Token(val raw: String, val lower: String, val start: Int)

    fun parse(text: String, ctx: IntentContext): IntentResult {
        val lower = text.lowercase().replace('’', '\'')
        val notes = mutableListOf<String>()
        val tokens = Regex("[^\\s,;!?]+").findAll(text).map { Token(it.value.trim('.', '"', '\''), it.value.lowercase().trim('.', '"', '\''), it.range.first) }.toList()

        // ---- Entities ---------------------------------------------------------------------------
        val (artistHits, excludedArtists, genreFromNgrams) = scanEntities(tokens)
        val corrected = if (artistHits.isEmpty()) fuzzyArtist(lower) else null
        val artists = (artistHits + listOfNotNull(corrected)).distinctBy { it.id }
        corrected?.let { notes += "Assumed you meant ${it.displayName}" }
        val current = ctx.currentTrackId?.let { catalog.byId[it] }
        val refersToThis = Regex("\\bthis (song|track|one)\\b|\\blike this\\b|\\bthis\\b\\s*$").containsMatchIn(lower)
        val refersToThisArtist = "this artist" in lower
        val refersToThisAlbum = "this album" in lower

        // ---- Quantities -------------------------------------------------------------------------
        val duration = parseDuration(lower)
        val years = parseYears(lower, ctx.nowMs)
        val ratios = parseRatios(lower)
        val genres: Map<String, Double> = if (ratios.isNotEmpty()) ratios else genreFromNgrams.associateWith { 1.0 }
        val excludeWindow = parseRecencyExclusion(lower)

        // ---- Mood / shape vocabulary --------------------------------------------------------------
        var energyPref = EnergyPreference.NONE
        var curve = EnergyCurve.NONE
        var familiarity = 0.5
        var variety = 0.5
        var preferNeglected = false
        val moodWords = mutableListOf<String>()
        fun has(vararg w: String) = w.any { Regex("\\b${Regex.escape(it)}").containsMatchIn(lower) }
        if (has("workout", "gym", "running", "exercise", "hype", "party")) { energyPref = EnergyPreference.HIGH; familiarity = 0.6; moodWords += "high energy" }
        if (has("upbeat", "energetic", "euphoric", "uplifting", "pump")) { energyPref = EnergyPreference.HIGH; moodWords += "upbeat" }
        if (has("chill", "relax", "calm", "mellow", "sleep", "late-night", "late night", "focus")) { energyPref = EnergyPreference.LOW; moodWords += "calm" }
        if (has("late-night", "late night")) curve = EnergyCurve.STEADY
        if (has("driving", "drive", "road trip")) { familiarity = maxOf(familiarity, 0.65); moodWords += "driving" }
        if (has("gradually", "build up", "builds up", "ramp")) curve = if (has("calm", "wind down", "slower", "softer")) EnergyCurve.DESCENDING else EnergyCurve.ASCENDING
        if (has("wind down", "winding down", "cool down")) curve = EnergyCurve.DESCENDING
        if (has("without abrupt", "no abrupt", "smooth", "no sudden", "seamless")) curve = EnergyCurve.STEADY
        if (has("nostalgic", "nostalgia", "throwback")) { preferNeglected = true; familiarity = 0.8; moodWords += "nostalgic" }
        val wantsFamiliar = has("familiar", "favorites", "favourites", "know well")
        val wantsDiscovery = has("discover", "barely played", "rarely played", "new to me", "haven't heard much", "unheard")
        when {
            wantsFamiliar && wantsDiscovery -> { familiarity = 0.5; variety = 0.65; notes += "Mixing familiar tracks with rarely played ones" }
            wantsDiscovery -> familiarity = 0.2
            wantsFamiliar && !has("forgotten") -> familiarity = 0.8
        }
        if (has("variety", "varied", "diverse")) variety = 0.85
        if (energyPref != EnergyPreference.NONE || curve == EnergyCurve.ASCENDING || curve == EnergyCurve.DESCENDING)
            notes += "Energy is judged from BPM or measured energy when your library has it; otherwise from listening history and genre"

        // ---- Mode ---------------------------------------------------------------------------------
        var mode = MixMode.GENERAL
        var seedTracks = emptyList<String>()
        var seedArtists = emptyList<String>()
        var artistFilter = artists.map { it.id }.toSet()
        var excludeSeedArtists = has("different artist", "other artists", "by others")
        var baseTitle: String? = null
        val thisArtistIds = current?.primaryArtistIds.orEmpty()

        if (has("artists") && has("might like", "recommend", "discover", "should listen", "should try")) {
            return IntentResult(IntentKind.ARTIST_RECOMMENDATIONS, null, listOf("Artists in your library similar to the ones you play most"))
        }
        when {
            has("remix") && (refersToThis || current != null && artists.isEmpty()) -> {
                if (current == null) return clarify("Which song? Start playing it or name it.")
                mode = MixMode.REMIXES; baseTitle = current.baseTitleKey; artistFilter = current.primaryArtistIds
            }
            has("featuring", "feat", "collaborat", "collabs", "features") -> {
                val target = artists.map { it.id }.ifEmpty { if (refersToThisArtist || refersToThis) thisArtistIds.toList() else emptyList() }
                if (target.isEmpty()) return clarify("Whose collaborations should I find?")
                mode = MixMode.COLLABORATIONS; seedArtists = target; artistFilter = emptySet()
            }
            has("rediscover", "used to listen", "used to play", "haven't heard", "havent heard", "haven't played", "not heard", "forgotten favorite", "forgotten favourite") -> {
                mode = MixMode.REDISCOVER; preferNeglected = true; familiarity = 0.8
            }
            has("forgotten gem", "hidden gem", "gems", "forgotten") -> { mode = MixMode.FORGOTTEN_GEMS; familiarity = 0.2 }
            has("deep cut", "less obvious", "lesser known", "lesser-known", "b-side") -> { mode = MixMode.DEEP_CUTS; familiarity = 0.2 }
            has("surprise") -> { mode = MixMode.SURPRISE; variety = 0.95; familiarity = 0.4 }
            refersToThisAlbum && has("like", "similar") -> {
                val album = current?.albumId?.let { catalog.byAlbum[it] } ?: return clarify("Which album? Start playing a track from it.")
                mode = MixMode.TRACK_RADIO; seedTracks = album.map { it.id }
                notes += "Based on the album of the current track"
            }
            has("like", "similar", "more of") && artists.isNotEmpty() && !has("playlist with", "mix with") -> {
                mode = MixMode.ARTIST_RADIO; seedArtists = artists.map { it.id }; artistFilter = emptySet()
            }
            (refersToThis || has("more like", "similar")) && artists.isEmpty() -> {
                if (current == null) return clarify("Which song should I base this on? Start playing it or name it.")
                mode = MixMode.TRACK_RADIO; seedTracks = listOf(current.id)
            }
            has("radio") && artists.isNotEmpty() -> { mode = MixMode.ARTIST_RADIO; seedArtists = artists.map { it.id }; artistFilter = emptySet() }
            curve != EnergyCurve.NONE && artists.isEmpty() && genres.isEmpty() -> mode = MixMode.FLOW
        }
        if (mode == MixMode.ARTIST_RADIO || mode == MixMode.TRACK_RADIO) artistFilter = emptySet()

        val understoodSomething = artists.isNotEmpty() || genres.isNotEmpty() || years != null || duration != null ||
            mode != MixMode.GENERAL || moodWords.isNotEmpty() || excludeWindow != null || curve != EnergyCurve.NONE || wantsFamiliar || wantsDiscovery
        if (!understoodSomething) {
            return IntentResult(IntentKind.SEARCH, null, listOf("No playlist criteria recognised; searching your library instead"), searchQuery = text.trim())
        }

        // ---- Interpretation summary --------------------------------------------------------------
        if (artistFilter.isNotEmpty()) notes.add(0, "Artists: ${artists.filter { it.id in artistFilter }.joinToString { it.displayName }}")
        if (seedArtists.isNotEmpty()) notes.add(0, "Based on: ${seedArtists.joinToString { id -> artists.firstOrNull { it.id == id }?.displayName ?: "the current artist" }}")
        if (excludedArtists.isNotEmpty()) notes += "Excluding: ${excludedArtists.joinToString { it.displayName }}"
        if (genres.isNotEmpty()) notes += "Genres: " + genres.entries.joinToString { (g, w) -> if (ratios.isNotEmpty()) "$g ${w.toInt()}%" else g }
        years?.let { notes += "Years: ${it.first}–${it.last}" }
        duration?.let { notes += "Length: about ${it / 60} min" }
        excludeWindow?.let { notes += "Leaving out what you played in the last ${it / 3_600_000} h" }

        val title = buildTitle(mode, artists, genres.keys, years, duration, moodWords, current)
        val spec = PlaylistSpec(
            title = title, mode = mode, seedTrackIds = seedTracks, seedArtistIds = seedArtists, artistIds = artistFilter,
            genreWeights = genres, genreQuotas = ratios.isNotEmpty(), yearRange = years, targetDurationSec = duration,
            maxTracks = if (mode == MixMode.COLLABORATIONS || mode == MixMode.REMIXES) 200 else 40,
            excludeArtistIds = excludedArtists.map { it.id }.toSet(), excludePlayedWithinMs = excludeWindow,
            familiarity = familiarity, variety = variety, energyCurve = curve, energyPreference = energyPref,
            excludeSeedArtists = excludeSeedArtists, preferNeglected = preferNeglected, baseTitleKey = baseTitle,
            requireVersionTags = if (mode == MixMode.REMIXES) setOf(app.mymusic.core.catalog.VersionTag.REMIX) else emptySet(),
            excludeTrackIds = if (mode == MixMode.REMIXES && current != null) setOf(current.id) else emptySet(),
            randomSeed = ctx.nowMs / 60_000,
        )
        return IntentResult(IntentKind.PLAYLIST, spec, notes)
    }

    private fun clarify(q: String) = IntentResult(IntentKind.CLARIFY, null, emptyList(), clarification = q)

    private fun scanEntities(tokens: List<Token>): Triple<List<CanonicalArtist>, List<CanonicalArtist>, List<String>> {
        val found = mutableListOf<CanonicalArtist>()
        val excluded = mutableListOf<CanonicalArtist>()
        val genres = mutableListOf<String>()
        var i = 0
        while (i < tokens.size) {
            var matched = 0
            for (n in minOf(6, tokens.size - i) downTo 1) {
                val slice = tokens.subList(i, i + n)
                if (slice.all { it.lower in stop || it.lower == "&" }) continue
                val key = TextNormalizer.matchKey(slice.joinToString(" ") { it.raw })
                val genreKey = GenreVocabulary.synonyms[key] ?: key
                val precededByBy = i > 0 && tokens[i - 1].lower == "by"
                if (key in genreKeys && !precededByBy && n <= 3) {
                    genres += genreKey; matched = n; break
                }
                val a = artistByKey[key]
                if (a != null && !(n == 1 && slice[0].lower in stop)) {
                    val negated = (maxOf(0, i - 2) until i).any { tokens[it].lower in negators }
                    if (negated) excluded += a else found += a
                    matched = n; break
                }
            }
            i += maxOf(1, matched)
        }
        return Triple(found.distinctBy { it.id }, excluded.distinctBy { it.id }, genres.distinct())
    }

    /** "Play Avicci" → Avicii. Only used when no exact artist was found, and always reported. */
    private fun fuzzyArtist(lower: String): CanonicalArtist? {
        val m = Regex("\\b(?:play|by|radio for|songs by|music by)\\s+(.+?)(?:\\s+(?:radio|songs|music|mix)\\b|$)").find(lower) ?: return null
        val phrase = m.groupValues[1].trim()
        val words = phrase.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty() || words.all { it in stop }) return null
        val key = TextNormalizer.matchKey(phrase)
        if (key in genreKeys) return null
        val tol = TextNormalizer.typoTolerance(key.length)
        if (tol == 0) return null
        return artistByKey.entries.asSequence()
            .filter { kotlin.math.abs(it.key.length - key.length) <= tol }
            .map { it.value to TextNormalizer.editDistance(it.key, key, tol) }
            .filter { it.second <= tol }
            .minByOrNull { it.second }?.first
    }

    private val numberWords = mapOf("a" to 1.0, "an" to 1.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0, "half an" to 0.5, "half a" to 0.5, "an hour and a half" to 1.5)

    internal fun parseDuration(lower: String): Int? {
        Regex("(\\d+(?:\\.\\d+)?)\\s*-?\\s*(minutes?|mins?|hours?|hrs?|h)\\b").find(lower)?.let { m ->
            val v = m.groupValues[1].toDouble()
            return (if (m.groupValues[2].startsWith("h")) v * 3600 else v * 60).toInt()
        }
        if ("hour and a half" in lower) return 5400
        Regex("\\b(half an|half a|an|a|one|two|three|four)\\s+hours?\\b").find(lower)?.let { m ->
            return ((numberWords[m.groupValues[1]] ?: 1.0) * 3600).toInt()
        }
        return null
    }

    internal fun parseYears(lower: String, nowMs: Long): IntRange? {
        val thisYear = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).year
        Regex("\\b((?:19|20)\\d{2})\\s*(?:-|–|to|until|through|and)\\s*((?:19|20)?\\d{2})\\b").find(lower)?.let { m ->
            val a = m.groupValues[1].toInt()
            var b = m.groupValues[2].toInt()
            if (b < 100) b += (a / 100) * 100
            return minOf(a, b)..maxOf(a, b)
        }
        Regex("\\b(?:the\\s+)?((?:19|20)?\\d0)'?s\\b").find(lower)?.let { m ->
            var d = m.groupValues[1].toInt()
            if (d < 100) d += if (d >= 30) 1900 else 2000
            return d..d + 9
        }
        Regex("\\b(?:since|after|from)\\s+((?:19|20)\\d{2})\\b").find(lower)?.let { return it.groupValues[1].toInt()..thisYear }
        Regex("\\b(?:before|until)\\s+((?:19|20)\\d{2})\\b").find(lower)?.let { return 1900..it.groupValues[1].toInt() }
        Regex("\\b(?:around|circa|about|in)\\s+((?:19|20)\\d{2})\\b").find(lower)?.let { val y = it.groupValues[1].toInt(); return if ("around" in it.value || "circa" in it.value || "about" in it.value) y - 2..y + 2 else y..y }
        return null
    }

    internal fun parseRatios(lower: String): Map<String, Double> {
        val out = LinkedHashMap<String, Double>()
        Regex("(\\d{1,3})\\s*%\\s*(?:of\\s+)?([a-z][a-z&\\- ]*?)(?=\\s*(?:music|songs|tracks)?\\s*(?:,|\\band\\b|\\bwith\\b|\\.|$|\\d))").findAll(lower).forEach { m ->
            val words = m.groupValues[2].trim().split(' ').filter { it.isNotBlank() && it !in setOf("music", "songs", "tracks") }
            // Longest suffix/prefix that is a known genre.
            val g = (words.size downTo 1).asSequence().flatMap { n -> (0..words.size - n).asSequence().map { s -> words.subList(s, s + n).joinToString(" ") } }
                .map { TextNormalizer.matchKey(it) }.firstOrNull { it in genreKeys }
            if (g != null) out[GenreVocabulary.synonyms[g] ?: g] = m.groupValues[1].toDouble()
        }
        return out
    }

    internal fun parseRecencyExclusion(lower: String): Long? {
        val neg = Regex("\\b(avoid|without|except|not|skip|exclude|excluding|no)\\b").containsMatchIn(lower)
        if (!neg) return null
        return when {
            "yesterday" in lower -> 48 * 3_600_000L // everything since the start of yesterday, approximately
            "today" in lower -> 24 * 3_600_000L
            "this week" in lower || "last week" in lower -> 7 * 86_400_000L
            Regex("\\b(recently|lately|recent)\\b").containsMatchIn(lower) -> 3 * 86_400_000L
            else -> null
        }
    }

    private fun buildTitle(mode: MixMode, artists: List<CanonicalArtist>, genres: Set<String>, years: IntRange?, duration: Int?, moods: List<String>, current: CatalogTrack?): String {
        val parts = mutableListOf<String>()
        duration?.let { parts += "${it / 60}-minute" }
        parts += moods.take(1)
        years?.let { parts += if (it.last - it.first == 9 && it.first % 10 == 0) "${it.first}s" else "${it.first}–${it.last}" }
        parts += genres.take(2)
        val subject = when (mode) {
            MixMode.REDISCOVER -> "Rediscover"
            MixMode.FORGOTTEN_GEMS -> "Forgotten Gems"
            MixMode.DEEP_CUTS -> "Deep Cuts"
            MixMode.SURPRISE -> "Surprise Mix"
            MixMode.COLLABORATIONS -> "${artists.firstOrNull()?.displayName ?: "Artist"} collaborations"
            MixMode.REMIXES -> "Remixes of ${current?.title ?: "this song"}"
            MixMode.ARTIST_RADIO -> "${artists.joinToString(" & ") { it.displayName }} radio"
            MixMode.TRACK_RADIO -> "More like ${current?.title ?: "this"}"
            MixMode.FLOW -> "Flow mix"
            else -> if (artists.isNotEmpty()) artists.joinToString(", ") { it.displayName } + " mix" else "mix"
        }
        return (parts + subject).joinToString(" ").replaceFirstChar { it.uppercase() }
    }
}
