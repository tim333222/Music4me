package app.mymusic.core.recommend

import app.mymusic.core.text.TextNormalizer

/**
 * What a song is, for the DJ — worked out from everything known about it: genre tags, title, album, artist and
 * composer. Recognises classical music even without any genre tag (catalogue numbers, movement and form names,
 * ensembles, composers) and reads the tempo from movement markings (Adagio = slow, Presto = fast).
 */
object MusicCharacter {
    private val catalogue = Regex(
        "(?i)\\b(op\\.?\\s*\\d+|opus\\s*\\d+|bwv\\s*\\d+|kv\\.?\\s*\\d+|k\\.\\s*\\d+|hob\\.?\\s*[ivx]+|rv\\s*\\d+|d\\.\\s*\\d{2,3}|woo\\s*\\d+|hwv\\s*\\d+|s\\.\\s*\\d{2,3}|l\\.\\s*\\d{2,3}|bb\\s*\\d+|sz\\s*\\d+|tro\\s*\\d+)\\b"
    )
    private val forms = setOf(
        "sinfonie", "symphonie", "symphony", "sinfonia", "sonate", "sonata", "sonatina", "konzert", "concerto", "concierto", "nocturne", "notturno",
        "prelude", "praludium", "preludio", "etude", "fuge", "fugue", "fuga", "partita", "requiem", "kantate", "cantata", "oratorium", "oratorio",
        "ballade", "impromptu", "mazurka", "polonaise", "gymnopedie", "gnossienne", "serenade", "variationen", "variations", "streichquartett",
        "quartett", "quartet", "klaviertrio", "divertimento", "rondo", "scherzo", "menuett", "minuet", "sarabande", "gigue", "allemande", "courante",
        "passacaglia", "chaconne", "toccata", "rhapsodie", "rhapsody", "barcarolle", "berceuse", "pavane", "magnificat", "messe", "missa", "stabat",
        "lieder", "arabesque", "intermezzo", "capriccio", "fantasie", "fantasia", "ouverture", "overture", "adagio", "andante", "largo", "larghetto",
        "lento", "allegro", "allegretto", "presto", "vivace", "moderato", "grave", "andantino", "clairdelune", "mondscheinsonate",
    )
    private val ensembles = setOf(
        "orchester", "orchestra", "orchestre", "philharmoni", "symphon", "sinfoniker", "kammer", "chamber", "quartett", "quartet", "ensemble",
        "consort", "choir", "chor", "chorus", "sinfonietta", "staatskapelle", "gewandhaus", "concertgebouw", "academyof", "camerata", "baroque", "barock",
        "virtuosi", "solisti", "musicaeterna", "lesarts", "concentus",
    )
    private val composers = setOf(
        "bach", "mozart", "beethoven", "chopin", "debussy", "satie", "schubert", "brahms", "tchaikovsky", "tschaikowsky", "vivaldi", "handel", "handel",
        "haendel", "haydn", "liszt", "mendelssohn", "schumann", "rachmaninoff", "rachmaninov", "ravel", "grieg", "dvorak", "mahler", "bruckner",
        "verdi", "puccini", "wagner", "elgar", "faure", "part", "glass", "einaudi", "monteverdi", "purcell", "telemann", "pachelbel", "scarlatti",
        "corelli", "albinoni", "rossini", "bizet", "saintsaens", "sibelius", "strauss", "prokofiev", "shostakovich", "schostakowitsch", "stravinsky",
        "strawinsky", "bartok", "janacek", "smetana", "borodin", "mussorgsky", "rimskykorsakov", "berlioz", "gounod", "massenet", "offenbach",
        "paganini", "boccherini", "gluck", "weber", "bellini", "donizetti", "holst", "vaughanwilliams", "britten", "barber", "copland", "gershwin",
        "rameau", "couperin", "lully", "buxtehude", "gabrieli", "palestrina", "byrd", "dowland", "tallis", "hildegard", "arvopart", "gorecki",
        "richter", "arnalds", "frahm", "yiruma", "tiersen", "nyman", "morricone", "zimmer", "debussyclaude",
    )

    /** Classical family keys (genre tags that already say "classical"). */
    private val classicalGenres = setOf("classical", "klassik", "klassisch", "classique", "clasica", "classica", "klassiek", "baroque", "barock", "romantic",
        "opera", "oper", "choral", "chamber", "kammermusik", "symphony", "orchestral", "orchester", "neoclassical", "modernclassical", "contemporaryclassical",
        "earlymusic", "alte musik", "altemusik", "renaissance", "minimalism", "piano", "lied", "kunstlied", "geistlichemusik", "sacred",
        // ID3v1 genre numbers as old rips store them ("(32)" = Classical, 103 Opera, 104 Chamber Music, 105 Sonata, 106 Symphony).
        "32", "103", "104", "105", "106")

    fun hasClassicalGenre(genres: Collection<String>) = genres.any { g ->
        classicalGenres.any { c -> g == c || g.removeSuffix("classical") == c || (c.length >= 5 && g.contains(c) && listOf("pop", "rock", "metal", "core", "punk", "house").none { g.contains(it) }) } ||
            Regex("^\\(?(32|103|104|105|106)\\)?").containsMatchIn(g)
    }

    /** Composer names that are also common words or pop names — only trusted as a composer credit, not as an artist. */
    private val ambiguous = setOf("glass", "part", "weber", "richter", "barber", "strauss", "zimmer", "byrd", "gluck", "holst", "berg", "bach", "wagner", "bellini", "morricone", "nyman")

    private fun words(s: String?) = s?.lowercase()?.split(Regex("[^\\p{L}\\p{N}]+"))?.filter { it.isNotBlank() }?.map { TextNormalizer.matchKey(it) } ?: emptyList()

    /**
     * Is this classical (or neo-classical / modern classical) music? Requires real evidence: a catalogue number,
     * a classical form together with an ensemble/composer, a known composer credit, or two independent hints.
     */
    fun isClassical(title: String, album: String?, artists: String?, composer: String?, genres: Collection<String>): Boolean {
        if (hasClassicalGenre(genres)) return true
        val popGenre = genres.any { g -> listOf("pop", "rock", "hiphop", "rap", "dance", "house", "techno", "electro", "metal", "schlager", "rnb", "reggae", "country").any { g.contains(it) } }
        if (popGenre) return false // a pop song called "Adagio" stays pop
        val text = "$title ${album ?: ""}"
        var hints = 0
        if (catalogue.containsMatchIn(text)) hints += 2
        val tw = words(text)
        if (tw.any { it in forms } || TextNormalizer.matchKey(text).let { k -> forms.any { f -> f.length >= 8 && k.contains(f) } }) hints++
        val aw = TextNormalizer.matchKey(artists ?: "")
        if (ensembles.any { aw.contains(it) }) hints++
        val composerKey = words(composer)
        if (composerKey.any { it in composers }) hints += 2
        // The artist IS a composer (common on classical rips: "Frédéric Chopin") — strong, unless the name is ambiguous.
        words(artists).filter { it in composers }.let { hit -> if (hit.any { it !in ambiguous }) hints += 2 else if (hit.isNotEmpty()) hints++ }
        return hints >= 2
    }

    /** Tempo from movement markings and titles: -1 slow/soothing, +1 fast/loud, 0 unknown. */
    fun tempoHint(title: String): Int {
        val k = TextNormalizer.matchKey(title)
        val w = words(title)
        val slow = listOf("adagio", "largo", "larghetto", "lento", "grave", "andante", "nocturne", "notturno", "berceuse", "wiegenlied", "lullaby",
            "schlaflied", "gymnopedie", "gnossienne", "clairdelune", "reverie", "traumerei", "sarabande", "air", "aria", "pavane", "elegie", "elegy",
            "meditation", "sleep", "schlaf", "ambient", "calm", "ruhe", "stille", "silence", "night", "nacht")
        val fast = listOf("allegro", "presto", "vivace", "vivo", "toccata", "finale", "molto", "furioso", "con fuoco", "galop", "tarantella",
            "cancan", "rondoallaturca", "walkuren", "valkyries", "hallofthemountainking", "diesirae", "ofortuna", "summer", "sommer", "storm", "sturm")
        return when {
            w.any { it in slow } || slow.any { it.length >= 7 && k.contains(it) } -> -1
            w.any { it in fast } || fast.any { it.length >= 7 && k.contains(it) } -> 1
            else -> 0
        }
    }

    /** Genres that suit falling asleep / winding down — favoured in sleep mixes. */
    val SLEEP_GENRES = setOf("classical", "ambient", "piano", "newage", "meditation", "sleep", "neoclassical", "acoustic", "lullaby", "minimalism")
    /** Genres for relaxing — calm, but not only quiet. */
    val CALM_GENRES = SLEEP_GENRES + setOf("lofi", "chill", "downtempo", "jazz", "bossanova", "lounge", "folk", "singersongwriter", "soundtrack", "triphop")
}
