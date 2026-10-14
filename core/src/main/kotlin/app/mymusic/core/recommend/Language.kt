package app.mymusic.core.recommend

import app.mymusic.core.text.TextNormalizer

/**
 * A rough guess of a song's language from its title, album and genres. Audio files rarely carry a language
 * tag, so this is an estimate — used only when the user asks for it ("deutsche Musik") and labelled as such.
 */
object LanguageGuess {
    private val german = setOf(
        "und", "der", "die", "das", "ich", "du", "nicht", "mit", "ein", "eine", "mein", "meine", "dein", "deine", "wir", "ihr", "auf", "für",
        "von", "zu", "zum", "zur", "im", "ist", "bin", "nur", "noch", "wie", "was", "wenn", "dich", "mich", "dir", "mir", "uns", "alles", "immer",
        "nie", "liebe", "herz", "kein", "keine", "sein", "schön", "leben", "nacht", "zeit", "auch", "aber", "doch", "hier", "jetzt", "heute",
        "morgen", "geht", "gib", "komm", "bleib", "lass", "weil", "über", "ohne", "allein", "wieder", "welt", "himmel", "sommer", "tag", "tage",
        "lied", "land", "stadt", "freund", "freunde", "glück", "traum", "träume", "einmal", "warum", "wo", "wer", "nichts", "viel", "mehr",
    )
    private val english = setOf(
        "the", "and", "you", "love", "me", "my", "i", "your", "of", "in", "on", "is", "it", "to", "we", "all", "be", "dont", "cant", "never",
        "night", "time", "heart", "baby", "girl", "boy", "feel", "go", "get", "let", "up", "down", "out", "this", "that", "with", "for", "what",
        "when", "come", "back", "only", "just", "like", "life", "world", "home", "away", "tonight", "forever", "dance", "say", "know", "want",
    )
    private val germanGenres = listOf("deutschrap", "schlager", "deutschpop", "neuedeutschewelle", "ndw", "liedermacher", "volksmusik", "krautrock", "deutschrock")

    /** "de", "en" or null when there is no clear evidence. */
    fun guess(t: CatalogTrack): String? {
        if (t.genres.any { g -> germanGenres.any { g.contains(it) } }) return "de"
        val text = (t.title + " " + (t.albumTitle ?: "")).lowercase()
        val words = text.split(Regex("[^\\p{L}']+")).map { it.replace("'", "") }.filter { it.isNotBlank() }
        var de = words.count { it in german } * 1.0
        val en = words.count { it in english } * 1.0
        if (text.any { it in "äöüß" }) de += 1.5
        return when {
            de >= 1.0 && de > en * 1.2 -> "de"
            en >= 1.0 && en > de * 1.2 -> "en"
            else -> null
        }
    }

    fun label(code: String) = when (code) { "de" -> "deutschsprachig"; "en" -> "englischsprachig"; else -> code }
    @Suppress("unused") private fun key(s: String) = TextNormalizer.matchKey(s)
}
