package app.mymusic.core.recommend

/**
 * Estimates the language of songs. Audio files almost never carry a language tag, so several signals are
 * combined: writing system, genre tags (Deutschrap, Chanson …), typical words in titles — and, per artist,
 * the majority of their titles or (from MusicBrainz) their country of origin.
 */
object LanguageGuess {
    private val words: Map<String, Set<String>> = mapOf(
        "de" to setOf(
            "und", "der", "die", "das", "ich", "du", "nicht", "mit", "ein", "eine", "mein", "meine", "dein", "deine", "wir", "ihr", "auf", "für",
            "von", "zu", "zum", "zur", "im", "ist", "bin", "nur", "noch", "wie", "was", "wenn", "dich", "mich", "dir", "mir", "uns", "alles", "immer",
            "nie", "liebe", "herz", "kein", "keine", "sein", "schön", "leben", "nacht", "zeit", "auch", "aber", "doch", "hier", "jetzt", "heute",
            "morgen", "geht", "gib", "komm", "bleib", "lass", "weil", "über", "ohne", "allein", "wieder", "welt", "himmel", "sommer", "tag", "tage",
            "lied", "land", "stadt", "freund", "freunde", "glück", "traum", "träume", "einmal", "warum", "wo", "wer", "nichts", "viel", "mehr",
            "auch", "bis", "dass", "denn", "einfach", "ganz", "gut", "hab", "habe", "hast", "jeder", "kann", "keiner", "kommt", "nacht", "oder", "sag",
            "sind", "so", "straße", "strasse", "wieso", "wird", "zusammen", "mama", "brudi", "bruder", "geld", "block", "kiez", "junge",
        ),
        "en" to setOf(
            "the", "and", "you", "love", "me", "my", "i", "your", "of", "in", "on", "is", "it", "to", "we", "all", "be", "dont", "cant", "never",
            "night", "time", "heart", "baby", "girl", "boy", "feel", "go", "get", "let", "up", "down", "out", "this", "that", "with", "for", "what",
            "when", "come", "back", "only", "just", "like", "life", "world", "home", "away", "tonight", "forever", "dance", "say", "know", "want",
            "dear", "changes", "california", "keep", "ya", "head", "nobody", "everybody", "somebody", "without", "where", "are", "yeah",
        ),
        "fr" to setOf("je", "tu", "il", "elle", "nous", "vous", "le", "la", "les", "un", "une", "des", "et", "est", "pas", "ne", "mon", "ma", "mes",
            "ton", "ta", "sur", "dans", "pour", "avec", "qui", "que", "moi", "toi", "amour", "coeur", "vie", "rien", "tout", "plus", "jamais", "ça", "c'est"),
        "es" to setOf("yo", "tú", "el", "los", "las", "una", "y", "es", "no", "mi", "mí", "tu", "te", "que", "con", "por", "para", "amor", "corazón",
            "vida", "noche", "baila", "quiero", "como", "cuando", "más", "todo", "nada", "sin", "contigo", "mami", "papi"),
        "it" to setOf("io", "il", "lo", "gli", "di", "che", "non", "sono", "mio", "mia", "tuo", "tua", "con", "per", "amore", "cuore", "vita", "notte",
            "sempre", "ancora", "come", "quando", "più", "tutto", "niente", "ciao", "bella", "senza", "della", "nel", "è", "uno", "una", "sei", "voglio"),
    )
    private val genreLanguage: List<Pair<String, String>> = listOf(
        "deutschrap" to "de", "germanrap" to "de", "germanhiphop" to "de", "schlager" to "de", "deutschpop" to "de", "neuedeutschewelle" to "de",
        "ndw" to "de", "liedermacher" to "de", "volksmusik" to "de", "deutschrock" to "de", "austropop" to "de", "mundart" to "de",
        "chanson" to "fr", "frenchrap" to "fr", "rapfrancais" to "fr", "variete" to "fr", "frenchpop" to "fr",
        "reggaeton" to "es", "latinpop" to "es", "bachata" to "es", "salsa" to "es", "cumbia" to "es", "flamenco" to "es",
        "italopop" to "it", "cantautor" to "it", "kpop" to "ko", "jpop" to "ja", "jrock" to "ja", "anime" to "ja",
    )

    /** Language from genre tags alone (strong evidence). */
    fun fromGenres(genres: Collection<String>): String? =
        genres.firstNotNullOfOrNull { g -> genreLanguage.firstOrNull { (k, _) -> g.contains(k) }?.second }

    /** Language from a title plus how sure we are (0 = no evidence). */
    fun fromText(text: String): Pair<String, Double>? {
        if (text.any { it in '\uAC00'..'\uD7AF' }) return "ko" to 3.0                          // Hangul
        if (text.any { it in '\u3040'..'\u30FF' }) return "ja" to 3.0                          // Hiragana / Katakana
        val lower = text.lowercase()
        val tokens = lower.split(Regex("[^\\p{L}']+")).map { it.replace("'", "") }.filter { it.isNotBlank() }
        val score = HashMap<String, Double>()
        for ((lang, set) in words) score[lang] = tokens.count { it in set }.toDouble()
        if (lower.any { it in "äöüß" }) score.merge("de", 1.5, Double::plus)
        if (lower.any { it in "ñ¿¡" }) score.merge("es", 1.5, Double::plus)
        if (lower.any { it in "çœàèùâêîôû" }) score.merge("fr", 1.0, Double::plus)
        val sorted = score.entries.sortedByDescending { it.value }
        val best = sorted.first()
        val second = sorted.getOrNull(1)?.value ?: 0.0
        return if (best.value >= 1.0 && best.value > second * 1.2) best.key to (best.value - second) else null
    }

    /** Title/genre-level guess for a single track ("de", "en", … or null). */
    fun guess(t: CatalogTrack): String? = fromGenres(t.genres) ?: fromText(t.title + " " + (t.albumTitle ?: ""))?.first

    /** Language most artists from this country sing in (only where that is clear). */
    fun ofCountry(iso: String?): String? = when (iso?.uppercase()) {
        "DE", "AT", "LI" -> "de"
        "US", "GB", "AU", "NZ", "IE", "JM" -> "en"
        "FR", "MC" -> "fr"
        "ES", "MX", "AR", "CO", "CL", "PE", "VE", "CU", "PR", "DO", "EC", "UY", "BO", "PY", "GT", "CR", "PA", "SV", "HN", "NI" -> "es"
        "IT", "SM" -> "it"
        "KR" -> "ko"
        "JP" -> "ja"
        else -> null // e.g. Switzerland, Belgium, Canada: several languages
    }

    fun label(code: String) = when (code) {
        "de" -> "deutschsprachig"; "en" -> "englischsprachig"; "fr" -> "französischsprachig"; "es" -> "spanischsprachig"
        "it" -> "italienischsprachig"; "ko" -> "koreanisch"; "ja" -> "japanisch"; else -> code
    }
}
