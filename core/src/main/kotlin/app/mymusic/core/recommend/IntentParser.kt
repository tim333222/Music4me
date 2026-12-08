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
/**
 * Unicode word boundary that behaves identically on the JVM and on Android. Android's regex engine (ICU)
 * rejects the `(?U)` flag, and a plain `\b` is ASCII-only on the JVM ("überrasch" would never match).
 * Never use `(?U)` in this codebase — a test enforces it.
 */
internal const val WB = "(?:(?<![\\p{L}\\p{N}_])(?=[\\p{L}\\p{N}_])|(?<=[\\p{L}\\p{N}_])(?![\\p{L}\\p{N}_]))"
internal const val WC = "[\\p{L}\\p{N}_]"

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
        // German
        "spiel", "spiele", "spielen", "mach", "mache", "mir", "mich", "ein", "eine", "einen", "einem", "einer", "der", "die", "das", "den", "dem",
        "lieder", "lied", "titel", "musik", "von", "mit", "und", "oder", "für", "wie", "dies", "diese", "dieser", "dieses", "ähnlich", "mehr",
        "aus", "im", "zum", "zur", "bei", "beim", "gib", "zeig", "finde", "alle", "bitte", "etwas", "was", "auto", "ohne", "nicht", "keine",
        "gestern", "heute", "neu", "neue", "alte", "gute", "laune", "minuten", "stunde", "stunden", "hier", "jetzt", "noch", "auch", "nur",
        "ich", "du", "habe", "hab", "hast", "gehört", "lang", "lange", "zeit", "sehr", "ganz", "so", "sowas", "radio", "künstler", "album",
    )
    private val negators = setOf("no", "without", "except", "avoid", "not", "excluding", "minus", "ohne", "nicht", "nichts", "kein", "keine", "keinen", "außer", "ausser", "vermeide")

    private data class Token(val raw: String, val lower: String, val start: Int)

    fun parse(text: String, ctx: IntentContext): IntentResult {
        val lower = text.lowercase().replace('’', '\'')
        val notes = mutableListOf<String>()
        val tokens = Regex("[^\\s,;!?]+").findAll(text).map { Token(it.value.trim('.', '"', '\''), it.value.lowercase().trim('.', '"', '\''), it.range.first) }.toList()

        // ---- Entities ---------------------------------------------------------------------------
        val (artistHits, excludedArtists, genreFromNgrams) = scanEntities(tokens)
        val corrected = if (artistHits.isEmpty()) fuzzyArtist(lower) else null
        val artists = (artistHits + listOfNotNull(corrected)).distinctBy { it.id }
        corrected?.let { notes += "Ich nehme an, du meinst ${it.displayName}" }
        val current = ctx.currentTrackId?.let { catalog.byId[it] }
        val refersToThis = Regex("${WB}this (song|track|one)${WB}|${WB}like this${WB}|${WB}this${WB}\\s*$|${WB}diese[mnrs]? (lied|song|titel|track|stück)${WB}|${WB}wie (das|dies|diese[mnrs]?)${WB}|${WB}das hier${WB}|${WB}davon${WB}|${WB}daraus${WB}|${WB}aus diese[mnrs]? (song|titel|lied|track)").containsMatchIn(lower)
        val refersToThisArtist = "this artist" in lower || Regex("diese[mnrs]? (künstler|künstlerin|band|interpret)").containsMatchIn(lower)
        val refersToThisAlbum = "this album" in lower || Regex("diese[mns]? album").containsMatchIn(lower)

        // ---- Quantities -------------------------------------------------------------------------
        val duration = parseDuration(lower)
        var years = parseYears(lower, ctx.nowMs)
        val ratios = parseRatios(lower)
        var genres: Map<String, Double> = if (ratios.isNotEmpty()) ratios else genreFromNgrams.associateWith { 1.0 }
        val excludeWindow = parseRecencyExclusion(lower)

        // ---- Mood / shape vocabulary --------------------------------------------------------------
        var energyPref = EnergyPreference.NONE
        var curve = EnergyCurve.NONE
        var familiarity = 0.5
        var variety = 0.5
        var preferNeglected = false
        val moodWords = mutableListOf<String>()
        fun has(vararg w: String) = w.any { Regex("${WB}${Regex.escape(it)}").containsMatchIn(lower) }
        /** Whole word only ("wie" must not match "wieder"). */
        fun hasWord(vararg w: String) = w.any { Regex("${WB}${Regex.escape(it)}${WB}").containsMatchIn(lower) }
        if (has("workout", "gym", "running", "exercise", "hype", "party", "training", "sport", "laufen", "joggen", "fitness", "trainieren")) { energyPref = EnergyPreference.HIGH; familiarity = 0.6; moodWords += "Power" }
        if (has("upbeat", "energetic", "euphoric", "uplifting", "pump", "gute laune", "fröhlich", "energiegeladen", "energisch", "energetisch", "euphorisch", "motivier", "power", "tanzbar", "schnell", "härter", "hart", "energischer", "wilder", "lauter", "feiern")) { energyPref = EnergyPreference.HIGH; moodWords += "Gute-Laune" }
        if (has("chill", "relax", "calm", "mellow", "sleep", "late-night", "late night", "focus", "entspann", "ruhig", "gemütlich", "einschlafen", "schlafen", "nachts", "nachtfahrt", "spät", "konzentr", "lernen", "abends")) { energyPref = EnergyPreference.LOW; moodWords += "Chill" }
        if (has("late-night", "late night", "nachts", "nachtfahrt", "spät")) curve = EnergyCurve.STEADY
        if (has("driving", "drive", "road trip", "autofahrt", "autofahr", "fahrt", "fahren", "im auto", "roadtrip")) { familiarity = maxOf(familiarity, 0.65); moodWords += "Fahrt" }
        if (has("gradually", "build up", "builds up", "ramp", "allmählich", "nach und nach", "steiger", "immer energi", "immer schneller", "aufbau")) curve = if (has("calm", "wind down", "slower", "softer", "ruhiger", "langsamer", "runterkommen")) EnergyCurve.DESCENDING else EnergyCurve.ASCENDING
        if (has("wind down", "winding down", "cool down", "runterkommen", "ausklingen", "ruhiger werden")) curve = EnergyCurve.DESCENDING
        if (has("without abrupt", "no abrupt", "smooth", "no sudden", "seamless", "ohne abrupt", "keine abrupt", "ohne brüche", "sanft", "fließend", "ohne harte")) curve = EnergyCurve.STEADY
        if (has("nostalgic", "nostalgia", "throwback", "nostalgisch", "nostalgie", "alte zeiten")) { preferNeglected = true; familiarity = 0.8; moodWords += "Nostalgie" }
        val wantsFamiliar = has("familiar", "favorites", "favourites", "know well", "vertraut", "bekannte", "lieblings", "favoriten", "kenne")
        val wantsDiscovery = has("discover", "barely played", "rarely played", "new to me", "haven't heard much", "unheard", "entdeck", "kaum gehört", "selten gehört", "wenig gehört", "neues", "unbekannt")
        when {
            wantsFamiliar && wantsDiscovery -> { familiarity = 0.5; variety = 0.65; notes += "Mischt Vertrautes mit selten Gehörtem" }
            wantsDiscovery -> familiarity = 0.2
            wantsFamiliar && !has("forgotten", "vergessen") -> familiarity = 0.8
        }
        if (has("variety", "varied", "diverse", "abwechslung", "vielfalt", "bunt", "gemischt")) variety = 0.85

        // ---- Concepts: eras, people, occasions. Mapped to constraints, adapted to *your* library. ------
        var keywords = emptySet<String>()
        var preferGenres = emptySet<String>()
        var maxEnergy: Double? = null
        var preferPopular = false
        var titleOverride: String? = null
        val thisYear = java.time.Instant.ofEpochMilli(ctx.nowMs).atZone(java.time.ZoneOffset.UTC).year
        fun era(from: Int, to: Int, label: String, oldEnd: Boolean = true): IntRange? {
            if (catalog.sortedYears.isEmpty()) { notes += "$label: in deiner Bibliothek fehlen Erscheinungsjahre – ich wähle ohne Zeitfilter"; return null }
            if (catalog.countInYears(from..to) >= 15) { notes += "$label: Musik von $from bis $to"; return from..to }
            // Too little music from that time: take the oldest (or newest) part of what you own instead of returning nothing.
            val range = if (oldEnd) catalog.yearQuantile(0.0)!!..catalog.yearQuantile(0.3)!! else catalog.yearQuantile(0.7)!!..catalog.yearQuantile(1.0)!!
            notes += "$label: von $from–$to hast du kaum etwas, darum deine ${if (oldEnd) "ältesten" else "neuesten"} Titel (${range.first}–${range.last})"
            return range
        }
        val parents = has("papa", "vater", "vati", "dad", "mama", "mutter", "mutti", "mum", "mom", "eltern", "parents", "schwiegerelt")
        val grandparents = has("opa", "oma", "großeltern", "grosseltern", "großvater", "großmutter", "grandpa", "grandma", "grandparents")
        when {
            years != null -> {}
            grandparents -> {
                years = era(1950, 1979, "Für die Großeltern"); preferPopular = true; familiarity = maxOf(familiarity, 0.7)
                if (curve == EnergyCurve.NONE) curve = EnergyCurve.STEADY
                titleOverride = "Für Oma & Opa"
            }
            parents -> {
                years = era(1965, 1995, "Musik aus der Jugend deiner Eltern"); preferPopular = true; familiarity = maxOf(familiarity, 0.7)
                if (curve == EnergyCurve.NONE) curve = EnergyCurve.STEADY
                val who = when { has("papa", "vater", "vati", "dad") -> "Papa"; has("mama", "mutter", "mutti", "mum", "mom") -> "Mama"; else -> "die Eltern" }
                titleOverride = if (has("auto", "fahrt", "fahren", "unterwegs", "roadtrip", "drive")) "Mit $who unterwegs" else "Für $who"
            }
            has("oldie", "golden oldie", "evergreen", "alte musik", "alte lieder", "alte songs", "alte hits", "alten hits", "alten songs", "von früher",
                "retro", "klassiker", "classic hits", "classics", "throwback", "nostalgie-hits") -> {
                years = era(1950, 1989, "Oldies"); preferPopular = true; familiarity = maxOf(familiarity, 0.65)
                titleOverride = "Oldies"
            }
            has("neuheiten", "neue musik", "neue songs", "neue lieder", "neueste", "neuste", "aktuelle musik", "aktuelle hits", "aktuelles", "latest", "new music", "frisch") -> {
                years = era(thisYear - 2, thisYear, "Neuheiten", oldEnd = false); familiarity = minOf(familiarity, 0.4)
                titleOverride = "Neu & frisch"
            }
        }
        if (has("hits", "beliebteste", "bekannteste", "charts", "greatest", "best of", "meistgehört", "lieblingslieder", "top songs")) {
            preferPopular = true; familiarity = maxOf(familiarity, 0.8)
            if (titleOverride == null) titleOverride = "Deine Hits"
        }
        // ---- Moods with a clear limit: these filter strictly (a sleep mix never contains dance-pop, however loved).
        when {
            has("einschlaf", "schlafen", "zum schlaf", "schlafenszeit", "bettzeit", "gute nacht", "gutenacht", "wiegenlied", "schlaflied",
                "sleep", "bedtime", "lullaby", "zur ruhe kommen", "beruhigend", "beruhigen", "schlummer") -> {
                energyPref = EnergyPreference.LOW; curve = EnergyCurve.DESCENDING; maxEnergy = 0.32
                preferGenres = MusicCharacter.SLEEP_GENRES; variety = minOf(variety, 0.55)
                notes += "Nur nachweislich ruhige Musik – Klassik, Ambient, Klavier bevorzugt"
                if (titleOverride == null) titleOverride = "Zum Einschlafen"
            }
            has("entspann", "relax", "abschalten", "runterkommen", "herunterkommen", "zur ruhe", "durchatmen", "wellness", "meditat", "yoga", "spa") -> {
                energyPref = EnergyPreference.LOW; curve = EnergyCurve.STEADY; maxEnergy = if (has("meditat", "yoga")) 0.3 else 0.45
                preferGenres = MusicCharacter.CALM_GENRES
                if (titleOverride == null) titleOverride = if (has("meditat")) "Meditation" else if (has("yoga")) "Yoga" else "Entspannen"
            }
            has("ruhig", "chill", "gemütlich", "gemuetlich", "mellow", "calm", "leise", "sanft", "soft") && energyPref != EnergyPreference.HIGH -> {
                maxEnergy = 0.5; preferGenres = MusicCharacter.CALM_GENRES
            }
        }
        when {
            has("weihnacht", "christmas", "xmas", "advent", "nikolaus", "heiligabend") -> {
                keywords = setOf("christmas", "weihnacht", "xmas", "santa", "jingle", "advent", "noel", "navidad", "snow")
                titleOverride = "Weihnachten"
            }
            has("party", "feiern", "geburtstag", "hochzeit", "festival", "club", "vorglühen", "abriss") -> {
                energyPref = EnergyPreference.HIGH; preferPopular = true; familiarity = maxOf(familiarity, 0.65); variety = maxOf(variety, 0.6)
                if (titleOverride == null) titleOverride = "Party"
            }
            has("grill", "sommer", "strand", "pool", "sonne", "urlaub", "beach", "summer") -> {
                if (energyPref == EnergyPreference.NONE) energyPref = EnergyPreference.HIGH; familiarity = maxOf(familiarity, 0.6)
                if (titleOverride == null) titleOverride = "Sommer"
            }
            has("date", "romantisch", "romantik", "kuschel", "candlelight", "verliebt", "romantic") -> {
                energyPref = EnergyPreference.LOW; curve = EnergyCurve.STEADY
                if (titleOverride == null) titleOverride = "Romantisch"
            }
            has("traurig", "melanchol", "herzschmerz", "liebeskummer", "sad", "heartbreak") -> {
                energyPref = EnergyPreference.LOW
                if (titleOverride == null) titleOverride = "Für schwere Tage"
            }
            has("arbeit", "büro", "buero", "homeoffice", "lernen", "fokus", "focus", "konzentr", "study") || hasWord("work", "working") -> {
                // Calm and even, but varied — and instrumental styles favoured, not forced (one pianist must not fill the mix).
                energyPref = EnergyPreference.LOW; curve = EnergyCurve.STEADY; variety = maxOf(variety, 0.6)
                preferGenres = FOCUS_GENRES; if (maxEnergy == null) maxEnergy = 0.5
                if (titleOverride == null) titleOverride = "Fokus"
            }
            has("putzen", "aufräumen", "aufraeumen", "haushalt", "cleaning") -> {
                energyPref = EnergyPreference.HIGH; familiarity = maxOf(familiarity, 0.7)
                if (titleOverride == null) titleOverride = "Putz-Power"
            }
            has("kochen", "abendessen", "dinner", "cooking") -> {
                curve = EnergyCurve.STEADY; familiarity = maxOf(familiarity, 0.6)
                if (titleOverride == null) titleOverride = "Zum Kochen"
            }
            has("kinder", "kids", "familie", "family", "kindergeburtstag") -> {
                preferPopular = true; familiarity = maxOf(familiarity, 0.7); if (energyPref == EnergyPreference.NONE) energyPref = EnergyPreference.HIGH
                notes += "Ob Texte kindgerecht sind, kann ich nicht prüfen – dazu gibt es in deiner Bibliothek keine Angaben"
                if (titleOverride == null) titleOverride = "Für die ganze Familie"
            }
        }
        // Compound styles carry a language: "Deutschrap" = hip-hop AND German (2Pac is hip-hop, but not Deutschrap).
        val compounds: List<Triple<Array<String>, String?, String>> = listOf(
            Triple(arrayOf("deutschrap", "deutsch-rap", "deutsch rap", "deutscher rap", "deutschen rap", "deutschem rap", "deutscher hip", "deutschen hip", "deutschem hip", "deutsch hip", "deutschhiphop", "german rap", "german hip"), "hiphop", "de"),
            Triple(arrayOf("deutschpop", "deutsch-pop", "deutscher pop", "deutschen pop", "deutschem pop", "austropop"), "pop", "de"),
            Triple(arrayOf("deutschrock", "deutsch-rock", "deutscher rock", "deutschen rock", "deutschem rock"), "rock", "de"),
            Triple(arrayOf("mundart", "schweizerdeutsch", "neue deutsche welle", "ndw", "liedermacher", "schlager", "volksmusik"), null, "de"),
            Triple(arrayOf("rap français", "rap francais", "französischer rap", "franzoesischer rap", "french rap", "französischen rap"), "hiphop", "fr"),
            Triple(arrayOf("chanson", "französisch", "franzoesisch", "french music", "musique"), null, "fr"),
            Triple(arrayOf("italo", "italienisch", "italian"), null, "it"),
            Triple(arrayOf("reggaeton", "latin", "spanisch", "spanish", "latino"), null, "es"),
            Triple(arrayOf("k-pop", "kpop", "koreanisch", "korean"), null, "ko"),
            Triple(arrayOf("j-pop", "jpop", "japanisch", "japanese", "anime"), null, "ja"),
        )
        // "nichts Englisches", "ohne deutsche Songs", "no german" → leave a language out (checked before the positive forms).
        val negLang = Regex("${WB}(ohne|kein|keine|keinen|nichts|nicht|no|without|außer|ausser)\\s+(auf\\s+)?(\\p{L}+)").findAll(lower)
            .mapNotNull { m -> m.groupValues[3].let { w -> when {
                w.startsWith("englisch") || w == "english" -> "en"; w.startsWith("deutsch") || w == "german" -> "de"
                w.startsWith("französisch") || w.startsWith("franzoesisch") || w == "french" -> "fr"; w.startsWith("spanisch") || w == "spanish" -> "es"
                w.startsWith("italienisch") || w == "italian" -> "it"; else -> null } } }.toSet()
        val compound = compounds.firstOrNull { (words, _, _) -> has(*words) }
        compound?.second?.let { g -> if (genres.keys.none { GenreVocabulary.matches(g, it) || it == g }) genres = genres + (g to 1.0) }
        val languageRaw = compound?.third ?: when {
            has("deutschsprachig", "auf deutsch", "deutsche musik", "deutsche lieder", "deutsche songs", "deutsche hits", "german") || hasWord("deutsch", "deutsche") -> "de"
            has("englischsprachig", "auf englisch", "english") || hasWord("englisch", "englische") -> "en"
            else -> null
        }
        // Where the artists come from (MusicBrainz knows each artist's country): "Schweizer …", "aus Österreich" …
        val countries = buildSet {
            if (has("schweizer", "schweizerisch", "aus der schweiz", "swiss", "schwiiz", "schwizer", "mundart", "schweizerdeutsch", "schwiizerd")) add("CH")
            if (has("österreich", "oesterreich", "austria", "austro")) add("AT")
            if (has("amerikanisch", "american", "aus den usa", "us-amerikan")) add("US")
            if (has("britisch", "british", "aus england", "aus grossbritannien", "uk-")) add("GB")
            if (has("schwedisch", "swedish", "aus schweden")) add("SE")
            if (has("irisch", "irish", "aus irland")) add("IE")
            if (has("kanadisch", "canadian")) add("CA")
            if (has("australisch", "australian")) add("AU")
        }
        if (countries.isNotEmpty()) {
            notes += "Herkunft der Künstler: " + countries.joinToString { PlaylistEngine.COUNTRY_NAMES[it] ?: it }
            if (titleOverride == null) titleOverride = when {
                "CH" in countries && genres.keys.any { it == "volksmusik" || GenreVocabulary.matches("volksmusik", it) } -> "Schweizer Volksmusik"
                "CH" in countries -> "Aus der Schweiz"
                else -> "Aus " + countries.joinToString(" & ") { PlaylistEngine.COUNTRY_NAMES[it] ?: it }
            }
        }
        val language = languageRaw?.takeIf { it !in negLang }
        if (negLang.isNotEmpty()) notes += "Ohne " + negLang.joinToString { LanguageGuess.label(it) } + "e Titel"
        if (language != null) {
            notes += "Sprache: ${LanguageGuess.label(language)} – geschätzt aus Titeln, Genres und Künstlern, weil Dateien selten eine Sprache angeben"
            if (titleOverride == null) titleOverride = when {
                compound != null && compound.second == "hiphop" && language == "de" -> "Deutschrap"
                language == "de" -> "Auf Deutsch"
                language == "en" -> "In English"
                else -> "Musik: ${LanguageGuess.label(language)}"
            }
        }
        // ---- Larger vocabulary: moods, times of day, weather, activities (also Swiss German), tolerant to typos.
        val words = tokens.map { it.lower }
        fun hasFuzzy(vararg w: String): Boolean = has(*w) || w.any { target -> target.length >= 6 && !target.contains(' ') &&
            words.any { it.length >= 5 && TextNormalizer.editDistance(it, target, 1) <= 1 } }
        data class Concept(val words: Array<String>, val energy: EnergyPreference? = null, val curve: EnergyCurve? = null,
                           val familiar: Double? = null, val title: String? = null)
        val lexicon = listOf(
            Concept(arrayOf("aufwachen", "guten morgen", "frühstück", "zmorge", "morgens", "morning", "wake up", "breakfast"), EnergyPreference.NONE, EnergyCurve.ASCENDING, 0.6, "Guten Morgen"),
            Concept(arrayOf("feierabend", "nach der arbeit", "after work", "afterwork"), EnergyPreference.NONE, EnergyCurve.STEADY, 0.65, "Feierabend"),
            Concept(arrayOf("abends", "am abend", "abendstimmung", "evening", "znacht", "sonnenuntergang", "sunset", "golden hour"), EnergyPreference.LOW, EnergyCurve.STEADY, null, "Abendstimmung"),
            Concept(arrayOf("mitternacht", "spät nachts", "late night", "midnight", "nachts", "night drive"), EnergyPreference.LOW, EnergyCurve.STEADY, null, "Late Night"),
            Concept(arrayOf("regen", "regnerisch", "regentag", "rainy", "rain", "grau", "herbst", "autumn", "nebel"), EnergyPreference.LOW, EnergyCurve.STEADY, null, "Regentag"),
            Concept(arrayOf("winter", "schnee", "kalt", "kamin", "cozy", "gemütlich", "gmüetlich", "kuschelig", "hygge"), EnergyPreference.LOW, EnergyCurve.STEADY, 0.6, "Gemütlich"),
            Concept(arrayOf("frühling", "spring", "frisch in den tag", "aufbruch"), EnergyPreference.HIGH, EnergyCurve.ASCENDING, null, "Frühling"),
            Concept(arrayOf("joggen", "laufen gehen", "rennen", "running", "jogging", "velo", "radfahren", "biken", "cycling", "spinning"), EnergyPreference.HIGH, EnergyCurve.ASCENDING, null, "Laufen"),
            Concept(arrayOf("wandern", "hiking", "spaziergang", "spazieren", "walk", "natur"), EnergyPreference.NONE, EnergyCurve.STEADY, null, "Unterwegs"),
            Concept(arrayOf("yoga", "meditation", "meditieren", "achtsam", "atmen", "spa", "badewanne", "sauna", "massage"), EnergyPreference.LOW, EnergyCurve.DESCENDING, null, "Zur Ruhe kommen"),
            Concept(arrayOf("zocken", "gaming", "gamen", "game", "zocke"), EnergyPreference.HIGH, EnergyCurve.STEADY, null, "Gaming"),
            Concept(arrayOf("lesen", "reading", "buch", "bibliothek", "schreiben", "programmieren", "coden", "coding", "hausaufgaben"), EnergyPreference.LOW, EnergyCurve.STEADY, null, "Konzentriert"),
            Concept(arrayOf("chillen", "chille", "chill", "entspannen", "entspannt", "relax", "abschalten", "abschalte", "runterkommen", "lofi", "lo-fi"), EnergyPreference.LOW, EnergyCurve.STEADY, null, "Chill"),
            Concept(arrayOf("motivation", "motiviert", "pushen", "pump", "power", "energie", "hype", "aufdrehen", "gas geben"), EnergyPreference.HIGH, EnergyCurve.ASCENDING, null, "Power"),
            Concept(arrayOf("wütend", "wuetend", "wut", "aggressiv", "frust", "angry", "rage"), EnergyPreference.HIGH, EnergyCurve.STEADY, null, "Dampf ablassen"),
            Concept(arrayOf("glücklich", "gute laune", "happy", "fröhlich", "froh", "sonnig", "feelgood", "feel good"), EnergyPreference.HIGH, EnergyCurve.STEADY, 0.6, "Gute Laune"),
            Concept(arrayOf("einsam", "sehnsucht", "nachdenklich", "melancholie", "verträumt", "dreamy", "lonely"), EnergyPreference.LOW, EnergyCurve.STEADY, null, "Nachdenklich"),
            Concept(arrayOf("episch", "epic", "gänsehaut", "hymne", "hymnen", "stadion", "anthem"), EnergyPreference.HIGH, EnergyCurve.ASCENDING, 0.7, "Gänsehaut"),
            Concept(arrayOf("fiire", "fiiren", "usgang", "ausgang", "clubbing", "tanzen", "dance floor", "tanzfläche"), EnergyPreference.HIGH, EnergyCurve.ASCENDING, 0.6, "Tanzen"),
            Concept(arrayOf("roadtrip", "autobahn", "lange fahrt", "pendeln", "zugfahrt", "flug", "reise", "unterwegs sein"), EnergyPreference.NONE, EnergyCurve.STEADY, 0.6, "Auf Reisen"),
        )
        val hit = lexicon.firstOrNull { c -> hasFuzzy(*c.words) }
        if (hit != null) {
            if (energyPref == EnergyPreference.NONE && hit.energy != null && hit.energy != EnergyPreference.NONE) energyPref = hit.energy
            if (curve == EnergyCurve.NONE && hit.curve != null) curve = hit.curve
            hit.familiar?.let { familiarity = maxOf(familiarity, it) }
            if (titleOverride == null) titleOverride = hit.title
        }
        val excludedGenres = negatedGenres.get().toSet()
        if (excludedGenres.isNotEmpty()) notes += "Ohne: " + excludedGenres.joinToString()

        if (preferPopular) notes += "Bevorzugt, was in deiner Bibliothek beliebt ist"
        if (energyPref != EnergyPreference.NONE || curve == EnergyCurve.ASCENDING || curve == EnergyCurve.DESCENDING)
            notes += "Energie wird aus BPM bzw. gemessener Energie beurteilt, wenn vorhanden – sonst aus Hörverhalten und Genre"

        // ---- Mode ---------------------------------------------------------------------------------
        var mode = MixMode.GENERAL
        var seedTracks = emptyList<String>()
        var seedArtists = emptyList<String>()
        var artistFilter = artists.map { it.id }.toSet()
        var excludeSeedArtists = has("different artist", "other artists", "by others", "andere künstler", "anderen künstler", "von anderen", "andere interpreten")
        var baseTitle: String? = null
        val thisArtistIds = current?.primaryArtistIds.orEmpty()

        if (has("artists", "künstler", "bands") && has("might like", "recommend", "discover", "should listen", "should try", "gefallen könnte", "gefallen", "empfiehl", "empfehl", "entdeck", "sollte ich hören")) {
            return IntentResult(IntentKind.ARTIST_RECOMMENDATIONS, null, listOf("Künstler in deiner Bibliothek, die denen ähneln, die du am meisten hörst"))
        }
        when {
            has("remix") && (refersToThis || current != null && artists.isEmpty()) -> {
                if (current == null) return clarify("Welcher Titel? Spiel ihn ab oder nenn ihn.")
                mode = MixMode.REMIXES; baseTitle = current.baseTitleKey; artistFilter = current.primaryArtistIds
            }
            has("featuring", "feat", "collaborat", "collabs", "features", "kollabor", "zusammenarbeit", "gastauftritt", "gemeinsam mit", "als gast") -> {
                val target = artists.map { it.id }.ifEmpty { if (refersToThisArtist || refersToThis) thisArtistIds.toList() else emptyList() }
                if (target.isEmpty()) return clarify("Von welchem Künstler soll ich Kollaborationen suchen?")
                mode = MixMode.COLLABORATIONS; seedArtists = target; artistFilter = emptySet()
            }
            has("rediscover", "used to listen", "used to play", "haven't heard", "havent heard", "haven't played", "not heard", "forgotten favorite", "forgotten favourite",
                "wiederentdeck", "früher oft", "früher viel", "lange nicht gehört", "länger nicht gehört", "nicht mehr gehört", "vergessene lieblings", "vergessene favoriten") -> {
                mode = MixMode.REDISCOVER; preferNeglected = true; familiarity = 0.8
            }
            has("forgotten gem", "hidden gem", "gems", "forgotten", "vergessen", "perlen", "versteckte", "geheimtipp") -> { mode = MixMode.FORGOTTEN_GEMS; familiarity = 0.2 }
            has("deep cut", "less obvious", "lesser known", "lesser-known", "b-side", "unbekanntere", "weniger bekannt", "b-seite", "abseits der hits") -> { mode = MixMode.DEEP_CUTS; familiarity = 0.2 }
            has("surprise", "überrasch") -> { mode = MixMode.SURPRISE; variety = 0.95; familiarity = 0.4 }
            refersToThisAlbum && has("like", "similar", "ähnlich", "wie") -> {
                val album = current?.albumId?.let { catalog.byAlbum[it] } ?: return clarify("Welches Album? Spiel einen Titel daraus ab.")
                mode = MixMode.TRACK_RADIO; seedTracks = album.map { it.id }
                notes += "Basierend auf dem Album des aktuellen Titels"
            }
            (has("like", "similar", "more of", "ähnlich", "so wie", "sowas wie", "so was wie", "mehr von", "im stil") || hasWord("wie")) &&
                artists.isNotEmpty() && !has("playlist with", "mix with", "playlist mit", "mix mit") -> {
                mode = MixMode.ARTIST_RADIO; seedArtists = artists.map { it.id }; artistFilter = emptySet()
            }
            (refersToThis || has("more like", "similar", "ähnlich", "mehr davon", "mehr wie")) && artists.isEmpty() -> {
                if (current == null) return clarify("Auf welchem Titel soll das basieren? Spiel ihn ab oder nenn ihn.")
                mode = MixMode.TRACK_RADIO; seedTracks = listOf(current.id)
            }
            has("radio") && artists.isNotEmpty() -> { mode = MixMode.ARTIST_RADIO; seedArtists = artists.map { it.id }; artistFilter = emptySet() }
            curve != EnergyCurve.NONE && artists.isEmpty() && genres.isEmpty() -> mode = MixMode.FLOW
        }
        if (mode == MixMode.ARTIST_RADIO || mode == MixMode.TRACK_RADIO) artistFilter = emptySet()

        val understoodSomething = artists.isNotEmpty() || genres.isNotEmpty() || years != null || duration != null ||
            mode != MixMode.GENERAL || moodWords.isNotEmpty() || excludeWindow != null || curve != EnergyCurve.NONE || wantsFamiliar || wantsDiscovery ||
            keywords.isNotEmpty() || preferPopular || titleOverride != null || energyPref != EnergyPreference.NONE || language != null || countries.isNotEmpty() || maxEnergy != null ||
            negLang.isNotEmpty() || negatedGenres.get().isNotEmpty()
        if (!understoodSomething) {
            // Free text: maybe it's a song title ("Wake Me Up") → radio from that song.
            titleMatch(text)?.let { hit ->
                return IntentResult(
                    IntentKind.PLAYLIST,
                    PlaylistSpec(title = "Radio: ${hit.title}", mode = MixMode.TRACK_RADIO, seedTrackIds = listOf(hit.id), pinnedTrackIds = listOf(hit.id),
                        maxTracks = 40, variety = 0.45, energyCurve = EnergyCurve.STEADY, randomSeed = ctx.nowMs / 60_000),
                    listOf("Titel „${hit.title}“ gefunden – Radio ab diesem Titel"),
                )
            }
            return IntentResult(IntentKind.SEARCH, null, listOf("Keine Mix-Kriterien erkannt – ich durchsuche stattdessen deine Bibliothek"), searchQuery = text.trim())
        }

        // ---- Interpretation summary --------------------------------------------------------------
        if (artistFilter.isNotEmpty()) notes.add(0, "Künstler: ${artists.filter { it.id in artistFilter }.joinToString { it.displayName }}")
        if (seedArtists.isNotEmpty()) notes.add(0, "Basierend auf: ${seedArtists.joinToString { id -> artists.firstOrNull { it.id == id }?.displayName ?: "dem aktuellen Künstler" }}")
        if (excludedArtists.isNotEmpty()) notes += "Ohne: ${excludedArtists.joinToString { it.displayName }}"
        if (genres.isNotEmpty()) notes += "Genres: " + genres.entries.joinToString { (g, w) -> if (ratios.isNotEmpty()) "$g ${w.toInt()}%" else g }
        years?.let { notes += "Jahre: ${it.first}–${it.last}" }
        duration?.let { notes += "Länge: etwa ${it / 60} min" }
        excludeWindow?.let { notes += "Ohne das, was du in den letzten ${it / 3_600_000} h gehört hast" }

        val title = titleOverride?.let { t -> listOfNotNull(duration?.let { "${it / 60} Min." }, t).joinToString(" · ") }
            ?: buildTitle(mode, artists, genres.keys, years, duration, moodWords, current)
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
            keywords = keywords, preferPopular = preferPopular, language = language,
            excludeGenres = negatedGenres.get().toSet(), excludeLanguages = negLang, preferGenres = preferGenres, maxEnergy = maxEnergy,
            context = titleOverride, countries = countries,
        )
        return IntentResult(IntentKind.PLAYLIST, spec, notes.distinct())
    }

    private fun clarify(q: String) = IntentResult(IntentKind.CLARIFY, null, emptyList(), clarification = q)

    /** Best track whose (base) title matches the free text exactly, else one that contains it. Original versions preferred. */
    private fun titleMatch(text: String): CatalogTrack? {
        val key = TextNormalizer.matchKey(text)
        if (key.length < 3) return null
        val exact = catalog.tracks.filter { it.baseTitleKey == key }
        val pool = exact.ifEmpty { if (key.length >= 5) catalog.tracks.filter { it.baseTitleKey.contains(key) } else emptyList() }
        return pool.minWithOrNull(compareBy<CatalogTrack> { it.versionTags.size }.thenByDescending { it.serverPlayCount ?: 0 }.thenBy { it.id })
    }

    /** Genres the user asked to leave out ("ohne Trap"), collected by [scanEntities]. */
    private val negatedGenres = ThreadLocal.withInitial { mutableListOf<String>() }

    private fun scanEntities(tokens: List<Token>): Triple<List<CanonicalArtist>, List<CanonicalArtist>, List<String>> {
        val found = mutableListOf<CanonicalArtist>()
        val excluded = mutableListOf<CanonicalArtist>()
        val genres = mutableListOf<String>()
        val noGenres = negatedGenres.get().apply { clear() }
        var i = 0
        while (i < tokens.size) {
            var matched = 0
            for (n in minOf(6, tokens.size - i) downTo 1) {
                val slice = tokens.subList(i, i + n)
                if (slice.all { it.lower in stop || it.lower == "&" }) continue
                val key = TextNormalizer.matchKey(slice.joinToString(" ") { it.raw })
                val genreKey = GenreVocabulary.synonyms[key] ?: key
                val precededByBy = i > 0 && tokens[i - 1].lower == "by"
                if ((key in genreKeys || key in GenreVocabulary.families || key in GenreVocabulary.synonyms) && !precededByBy && n <= 3) {
                    val negated = (maxOf(0, i - 2) until i).any { tokens[it].lower in negators }
                    if (negated) noGenres += genreKey else genres += genreKey
                    matched = n; break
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
        Regex("(\\d+(?:[.,]\\d+)?)\\s*-?\\s*(minutes?|mins?|minuten|minütig${WC}*|hours?|hrs?|h|stunden?|std)${WB}").find(lower)?.let { m ->
            val v = m.groupValues[1].replace(',', '.').toDouble()
            val unit = m.groupValues[2]
            return (if (unit.startsWith("h") || unit.startsWith("stund") || unit == "std") v * 3600 else v * 60).toInt()
        }
        if ("hour and a half" in lower || "anderthalb stunde" in lower || "eineinhalb stunde" in lower) return 5400
        if ("halbe stunde" in lower) return 1800
        Regex("${WB}(eine|einer|zwei|drei|vier)\\s+stunden?${WB}").find(lower)?.let { m ->
            return (mapOf("eine" to 1, "einer" to 1, "zwei" to 2, "drei" to 3, "vier" to 4)[m.groupValues[1]]!! * 3600)
        }
        Regex("\\b(half an|half a|an|a|one|two|three|four)\\s+hours?\\b").find(lower)?.let { m ->
            return ((numberWords[m.groupValues[1]] ?: 1.0) * 3600).toInt()
        }
        return null
    }

    internal fun parseYears(lower: String, nowMs: Long): IntRange? {
        val thisYear = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).year
        Regex("\\b((?:19|20)\\d{2})\\s*(?:-|–|to|until|through|and|bis|und)\\s*((?:19|20)?\\d{2})\\b").find(lower)?.let { m ->
            val a = m.groupValues[1].toInt()
            var b = m.groupValues[2].toInt()
            if (b < 100) b += (a / 100) * 100
            return minOf(a, b)..maxOf(a, b)
        }
        Regex("\\b(?:the\\s+)?((?:19|20)?\\d0)(?:'?s|er|ern|er-jahre\\w*)\\b").find(lower)?.let { m ->
            var d = m.groupValues[1].toInt()
            if (d < 100) d += if (d >= 30) 1900 else 2000
            return d..d + 9
        }
        Regex("${WB}(?:since|after|from|seit|nach|ab)\\s+((?:19|20)\\d{2})${WB}").find(lower)?.let { return it.groupValues[1].toInt()..thisYear }
        Regex("${WB}(?:before|until|vor|bis)\\s+((?:19|20)\\d{2})${WB}").find(lower)?.let { return 1900..it.groupValues[1].toInt() }
        Regex("${WB}(?:around|circa|about|in|um|rund um|ca\\.?|etwa|aus)\\s+((?:19|20)\\d{2})${WB}").find(lower)?.let { val y = it.groupValues[1].toInt(); val v = it.value; return if (listOf("around", "circa", "about", "um", "ca", "etwa").any { w -> v.startsWith(w) }) y - 2..y + 2 else y..y }
        return null
    }

    internal fun parseRatios(lower: String): Map<String, Double> {
        val out = LinkedHashMap<String, Double>()
        Regex("(\\d{1,3})\\s*%\\s*(?:of\\s+)?(\\p{L}[\\p{L}&\\- ]*?)(?=\\s*(?:music|songs|tracks|musik|lieder|titel)?\\s*(?:,|${WB}and${WB}|${WB}und${WB}|${WB}with${WB}|${WB}mit${WB}|\\.|$|\\d))").findAll(lower).forEach { m ->
            val words = m.groupValues[2].trim().split(' ').filter { it.isNotBlank() && it !in setOf("music", "songs", "tracks", "musik", "lieder", "titel") }
            // Longest suffix/prefix that is a known genre.
            val g = (words.size downTo 1).asSequence().flatMap { n -> (0..words.size - n).asSequence().map { s -> words.subList(s, s + n).joinToString(" ") } }
                .map { TextNormalizer.matchKey(it) }.firstOrNull { it in genreKeys }
            val pct = m.groupValues[1].toDouble()
            if (g != null && pct in 1.0..100.0) out[GenreVocabulary.synonyms[g] ?: g] = pct
        }
        return out
    }

    internal fun parseRecencyExclusion(lower: String): Long? {
        val neg = Regex("${WB}(avoid|without|except|not|skip|exclude|excluding|no|ohne|nicht|nichts|kein|keine|keinen|außer|vermeide|weglassen)${WB}").containsMatchIn(lower)
        if (!neg) return null
        return when {
            "yesterday" in lower || "gestern" in lower -> 48 * 3_600_000L // everything since the start of yesterday, approximately
            "today" in lower || "heute" in lower -> 24 * 3_600_000L
            "this week" in lower || "last week" in lower || "diese woche" in lower || "dieser woche" in lower || "letzte woche" in lower || "letzten woche" in lower -> 7 * 86_400_000L
            Regex("${WB}(recently|lately|recent|kürzlich|zuletzt|neulich|in letzter zeit)${WB}").containsMatchIn(lower) -> 3 * 86_400_000L
            else -> null
        }
    }

    private fun buildTitle(mode: MixMode, artists: List<CanonicalArtist>, genres: Set<String>, years: IntRange?, duration: Int?, moods: List<String>, current: CatalogTrack?): String {
        val parts = mutableListOf<String>()
        duration?.let { parts += "${it / 60}-Minuten" }
        parts += moods.take(1)
        years?.let { parts += if (it.last - it.first == 9 && it.first % 10 == 0) "${it.first}s" else "${it.first}–${it.last}" }
        parts += genres.take(2)
        val subject = when (mode) {
            MixMode.REDISCOVER -> "Wiederentdecken"
            MixMode.FORGOTTEN_GEMS -> "Vergessene Perlen"
            MixMode.DEEP_CUTS -> "Deep Cuts"
            MixMode.SURPRISE -> "Überraschungs-Mix"
            MixMode.COLLABORATIONS -> "${artists.firstOrNull()?.displayName ?: "Künstler"} – Kollaborationen"
            MixMode.REMIXES -> "Remixe von ${current?.title ?: "diesem Titel"}"
            MixMode.ARTIST_RADIO -> "${artists.joinToString(" & ") { it.displayName }}-Radio"
            MixMode.TRACK_RADIO -> "Mehr wie ${current?.title ?: "das"}"
            MixMode.FLOW -> "Flow-Mix"
            else -> if (artists.isNotEmpty()) artists.joinToString(", ") { it.displayName } + "-Mix" else "Mix"
        }
        return (parts + subject).joinToString(" ").replaceFirstChar { it.uppercase() }
    }

    private companion object {
        /** Styles that help concentration: favoured in focus mixes. */
        val FOCUS_GENRES = setOf("lofi", "chillhop", "jazzhop", "ambient", "downtempo", "chillout", "instrumental", "idm", "postrock",
            "soundtrack", "jazz", "electronic", "triphop")
    }
}
