package app.mymusic.core.classical

import app.mymusic.core.recommend.MusicCharacter
import app.mymusic.core.text.TextNormalizer

/** Musical periods, the way a record shop sorts classical music. */
enum class Epoch(val label: String, val from: Int, val to: Int) {
    EARLY("Mittelalter & Renaissance", 0, 1599),
    BAROQUE("Barock", 1600, 1749),
    CLASSICAL("Wiener Klassik", 1750, 1819),
    ROMANTIC("Romantik", 1820, 1909),
    MODERN("Moderne", 1910, 1974),
    CONTEMPORARY("Gegenwart", 1975, 3000);

    companion object {
        /** The period a composer belongs to: where their creative years (from about 25) mostly fall. */
        fun of(born: Int, died: Int?): Epoch {
            val mid = (born + 25 + (died ?: (born + 70))) / 2
            return entries.first { mid in it.from..it.to }
        }
    }
}

/** Kinds of work ("Gattungen"). */
enum class Form(val label: String) {
    SYMPHONY("Sinfonien"), CONCERTO("Konzerte"), CHAMBER("Kammermusik"), PIANO("Klavier"), OPERA("Oper & Gesang"),
    SACRED("Geistliche Musik & Chor"), ORCHESTRAL("Orchesterwerke"), OTHER("Weitere Werke");
}

/** A composer the app knows (dates for the period, a short name for lists). */
data class KnownComposer(val name: String, val short: String, val born: Int, val died: Int?) {
    val epoch: Epoch get() = Epoch.of(born, died)
}

/** The parts of a classical track title: work, movement, catalogue number. */
data class ClassicalTitle(
    /** "Symphony No. 5 in C minor, Op. 67" (or the whole title when there's no movement). */
    val work: String,
    /** "I. Allegro con brio", or null for one-movement pieces. */
    val movement: String?,
    /** 1 for "I." / "1." movements. */
    val movementNo: Int?,
    /** Normalised catalogue number: "op67", "bwv988", "k525", "d960", "hwv56" … */
    val catalogue: String?,
    /** "No. 5" → 5 (number within a genre or opus). */
    val number: Int?,
)

object Classical {
    // ------------------------------------------------------------------ composers

    val composers: List<KnownComposer> = listOf(
        KnownComposer("Hildegard von Bingen", "Hildegard", 1098, 1179), KnownComposer("Guillaume de Machaut", "Machaut", 1300, 1377),
        KnownComposer("Josquin des Prez", "Josquin", 1450, 1521), KnownComposer("Giovanni Pierluigi da Palestrina", "Palestrina", 1525, 1594),
        KnownComposer("Orlando di Lasso", "Lasso", 1532, 1594), KnownComposer("Thomas Tallis", "Tallis", 1505, 1585), KnownComposer("William Byrd", "Byrd", 1540, 1623),
        KnownComposer("John Dowland", "Dowland", 1563, 1626), KnownComposer("Tomás Luis de Victoria", "Victoria", 1548, 1611),
        KnownComposer("Claudio Monteverdi", "Monteverdi", 1567, 1643), KnownComposer("Heinrich Schütz", "Schütz", 1585, 1672),
        KnownComposer("Jean-Baptiste Lully", "Lully", 1632, 1687), KnownComposer("Dieterich Buxtehude", "Buxtehude", 1637, 1707),
        KnownComposer("Arcangelo Corelli", "Corelli", 1653, 1713), KnownComposer("Johann Pachelbel", "Pachelbel", 1653, 1706),
        KnownComposer("Henry Purcell", "Purcell", 1659, 1695), KnownComposer("François Couperin", "Couperin", 1668, 1733),
        KnownComposer("Tomaso Albinoni", "Albinoni", 1671, 1751), KnownComposer("Antonio Vivaldi", "Vivaldi", 1678, 1741),
        KnownComposer("Georg Philipp Telemann", "Telemann", 1681, 1767), KnownComposer("Jean-Philippe Rameau", "Rameau", 1683, 1764),
        KnownComposer("Johann Sebastian Bach", "Bach", 1685, 1750), KnownComposer("Georg Friedrich Händel", "Händel", 1685, 1759),
        KnownComposer("Domenico Scarlatti", "Scarlatti", 1685, 1757), KnownComposer("Giovanni Battista Pergolesi", "Pergolesi", 1710, 1736),
        KnownComposer("Carl Philipp Emanuel Bach", "C. P. E. Bach", 1714, 1788), KnownComposer("Christoph Willibald Gluck", "Gluck", 1714, 1787),
        KnownComposer("Joseph Haydn", "Haydn", 1732, 1809), KnownComposer("Luigi Boccherini", "Boccherini", 1743, 1805),
        KnownComposer("Wolfgang Amadeus Mozart", "Mozart", 1756, 1791), KnownComposer("Antonio Salieri", "Salieri", 1750, 1825),
        KnownComposer("Muzio Clementi", "Clementi", 1752, 1832), KnownComposer("Ludwig van Beethoven", "Beethoven", 1770, 1827),
        KnownComposer("Johann Nepomuk Hummel", "Hummel", 1778, 1837), KnownComposer("Niccolò Paganini", "Paganini", 1782, 1840),
        KnownComposer("Carl Maria von Weber", "Weber", 1786, 1826), KnownComposer("Gioachino Rossini", "Rossini", 1792, 1868),
        KnownComposer("Franz Schubert", "Schubert", 1797, 1828), KnownComposer("Gaetano Donizetti", "Donizetti", 1797, 1848),
        KnownComposer("Vincenzo Bellini", "Bellini", 1801, 1835), KnownComposer("Hector Berlioz", "Berlioz", 1803, 1869),
        KnownComposer("Mikhail Glinka", "Glinka", 1804, 1857), KnownComposer("Fanny Hensel", "Hensel", 1805, 1847),
        KnownComposer("Felix Mendelssohn Bartholdy", "Mendelssohn", 1809, 1847), KnownComposer("Frédéric Chopin", "Chopin", 1810, 1849),
        KnownComposer("Robert Schumann", "Schumann", 1810, 1856), KnownComposer("Franz Liszt", "Liszt", 1811, 1886),
        KnownComposer("Richard Wagner", "Wagner", 1813, 1883), KnownComposer("Giuseppe Verdi", "Verdi", 1813, 1901),
        KnownComposer("Clara Schumann", "Clara Schumann", 1819, 1896), KnownComposer("Jacques Offenbach", "Offenbach", 1819, 1880),
        KnownComposer("César Franck", "Franck", 1822, 1890), KnownComposer("Bedřich Smetana", "Smetana", 1824, 1884),
        KnownComposer("Anton Bruckner", "Bruckner", 1824, 1896), KnownComposer("Johann Strauss II", "Johann Strauss", 1825, 1899),
        KnownComposer("Alexander Borodin", "Borodin", 1833, 1887), KnownComposer("Johannes Brahms", "Brahms", 1833, 1897),
        KnownComposer("Camille Saint-Saëns", "Saint-Saëns", 1835, 1921), KnownComposer("Georges Bizet", "Bizet", 1838, 1875),
        KnownComposer("Max Bruch", "Bruch", 1838, 1920), KnownComposer("Modest Mussorgsky", "Mussorgsky", 1839, 1881),
        KnownComposer("Pjotr Iljitsch Tschaikowsky", "Tschaikowsky", 1840, 1893), KnownComposer("Antonín Dvořák", "Dvořák", 1841, 1904),
        KnownComposer("Edvard Grieg", "Grieg", 1843, 1907), KnownComposer("Nikolai Rimski-Korsakow", "Rimski-Korsakow", 1844, 1908),
        KnownComposer("Gabriel Fauré", "Fauré", 1845, 1924), KnownComposer("Leoš Janáček", "Janáček", 1854, 1928),
        KnownComposer("Edward Elgar", "Elgar", 1857, 1934), KnownComposer("Giacomo Puccini", "Puccini", 1858, 1924),
        KnownComposer("Gustav Mahler", "Mahler", 1860, 1911), KnownComposer("Hugo Wolf", "Wolf", 1860, 1903),
        KnownComposer("Isaac Albéniz", "Albéniz", 1860, 1909), KnownComposer("Claude Debussy", "Debussy", 1862, 1918),
        KnownComposer("Richard Strauss", "Richard Strauss", 1864, 1949), KnownComposer("Carl Nielsen", "Nielsen", 1865, 1931),
        KnownComposer("Jean Sibelius", "Sibelius", 1865, 1957), KnownComposer("Erik Satie", "Satie", 1866, 1925),
        KnownComposer("Enrique Granados", "Granados", 1867, 1916), KnownComposer("Alexander Skrjabin", "Skrjabin", 1872, 1915),
        KnownComposer("Ralph Vaughan Williams", "Vaughan Williams", 1872, 1958), KnownComposer("Sergei Rachmaninow", "Rachmaninow", 1873, 1943),
        KnownComposer("Max Reger", "Reger", 1873, 1916), KnownComposer("Arnold Schönberg", "Schönberg", 1874, 1951),
        KnownComposer("Gustav Holst", "Holst", 1874, 1934), KnownComposer("Charles Ives", "Ives", 1874, 1954),
        KnownComposer("Maurice Ravel", "Ravel", 1875, 1937), KnownComposer("Manuel de Falla", "de Falla", 1876, 1946),
        KnownComposer("Ottorino Respighi", "Respighi", 1879, 1936), KnownComposer("Béla Bartók", "Bartók", 1881, 1945),
        KnownComposer("Igor Strawinsky", "Strawinsky", 1882, 1971), KnownComposer("Zoltán Kodály", "Kodály", 1882, 1967),
        KnownComposer("Karol Szymanowski", "Szymanowski", 1882, 1937), KnownComposer("Anton Webern", "Webern", 1883, 1945),
        KnownComposer("Alban Berg", "Berg", 1885, 1935), KnownComposer("Heitor Villa-Lobos", "Villa-Lobos", 1887, 1959),
        KnownComposer("Sergei Prokofjew", "Prokofjew", 1891, 1953), KnownComposer("Arthur Honegger", "Honegger", 1892, 1955),
        KnownComposer("Darius Milhaud", "Milhaud", 1892, 1974), KnownComposer("Paul Hindemith", "Hindemith", 1895, 1963),
        KnownComposer("Carl Orff", "Orff", 1895, 1982), KnownComposer("George Gershwin", "Gershwin", 1898, 1937),
        KnownComposer("Francis Poulenc", "Poulenc", 1899, 1963), KnownComposer("Aaron Copland", "Copland", 1900, 1990),
        KnownComposer("Kurt Weill", "Weill", 1900, 1950), KnownComposer("Aram Chatschaturjan", "Chatschaturjan", 1903, 1978),
        KnownComposer("Dmitri Schostakowitsch", "Schostakowitsch", 1906, 1975), KnownComposer("Olivier Messiaen", "Messiaen", 1908, 1992),
        KnownComposer("Samuel Barber", "Barber", 1910, 1981), KnownComposer("Benjamin Britten", "Britten", 1913, 1976),
        KnownComposer("Leonard Bernstein", "Bernstein", 1918, 1990), KnownComposer("Astor Piazzolla", "Piazzolla", 1921, 1992),
        KnownComposer("György Ligeti", "Ligeti", 1923, 2006), KnownComposer("Pierre Boulez", "Boulez", 1925, 2016),
        KnownComposer("Karlheinz Stockhausen", "Stockhausen", 1928, 2007), KnownComposer("Sofia Gubaidulina", "Gubaidulina", 1931, 2025),
        KnownComposer("Henryk Górecki", "Górecki", 1933, 2010), KnownComposer("Alfred Schnittke", "Schnittke", 1934, 1998),
        KnownComposer("Arvo Pärt", "Pärt", 1935, null), KnownComposer("Steve Reich", "Reich", 1936, null),
        KnownComposer("Philip Glass", "Glass", 1937, null), KnownComposer("John Adams", "John Adams", 1947, null),
        KnownComposer("John Rutter", "Rutter", 1945, null), KnownComposer("Michael Nyman", "Nyman", 1944, null),
        KnownComposer("Karl Jenkins", "Jenkins", 1944, null), KnownComposer("Ludovico Einaudi", "Einaudi", 1955, null),
        KnownComposer("Max Richter", "Richter", 1966, null), KnownComposer("Jóhann Jóhannsson", "Jóhannsson", 1969, 2018),
        KnownComposer("Ólafur Arnalds", "Arnalds", 1986, null), KnownComposer("Nils Frahm", "Frahm", 1982, null),
    )

    private fun key(s: String) = TextNormalizer.matchKey(s)

    // Compiled once (these run for every song of the library).
    private val personSplitRx = Regex("\\s*[;/&]\\s*|\\s+(?:und|and)\\s+")
    private val wordSplitRx = Regex("[\\s.]+")
    private val colonRx = Regex(":\\s+")
    private val dashRomanRx = Regex("\\s[-–]\\s(?=[IVXL]{1,5}[.:)]\\s)")
    private val nonAlnumRx = Regex("[^a-z0-9]")
    private val nonLetterRx = Regex("[^\\p{L}]+")
    private val performerSplitRx = Regex("\\s*[,;/&]\\s*|\\s+feat\\.?\\s+")
    private val albumComposerRx = Regex("^([^:–-]{3,40}?)\\s*[:–-]\\s+")
    private val titleComposerRx = Regex("^([^:]{3,40}?)\\s*:\\s+")
    private val catalogueWordRx = Regex("(?i)\\b(op|opus|bwv|kv|k|hob|rv|hwv|woo|d)\\.?\\s*\\d")
    private val keyRx = Regex("(?i)\\b(in\\s)?[a-h]([\\s-]?(sharp|flat|is|es|b|#))?[\\s-]?(major|minor|dur|moll)\\b")
    /** Kinds of work whose name alone is a strong hint ("Rhapsody", "Song", "Walzer" are not: pop uses them too). */
    private val formHintRx = Regex("(?i)\\b(sinfonie|symphonie|symphony|sinfonia|klavierkonzert|violinkonzert|cellokonzert|konzert für|concerto|concierto|sonate|sonata|sonatine|" +
        "streichquartett|string quartet|klaviertrio|piano trio|quintett|quintet|nocturne|prélude|prelude|präludium|etude|étude|mazurka|polonaise|requiem|messe in|mass in|missa|" +
        "kantate|cantata|oratorium|oratorio|ouvertüre|ouverture|overture|fuge|fugue|toccata|partita|variationen|variations on|serenade|divertimento|impromptu|scherzo|" +
        "bagatelle|magnificat|stabat mater|passacaglia|chaconne|ciaccona|bwv|arie|aria|lieder|liederkreis|intermezzo|rondo|menuett|minuet|gavotte|sarabande|allemande|courante|gigue|suite no|suite nr)\\b")
    private val byFullKey: Map<String, KnownComposer> by lazy { composers.flatMap { c -> listOf(key(c.name) to c, key(c.short) to c) }.toMap() }
    private val composerMemo = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private val NONE = Any()
    private val bySurname: Map<String, List<KnownComposer>> = composers.groupBy { key(it.short.substringAfterLast(' ')) }
    private val aliases = mapOf(
        "tchaikovsky" to "Tschaikowsky", "tchaikowsky" to "Tschaikowsky", "rachmaninoff" to "Rachmaninow", "rachmaninov" to "Rachmaninow",
        "prokofiev" to "Prokofjew", "shostakovich" to "Schostakowitsch", "stravinsky" to "Strawinsky", "scriabin" to "Skrjabin",
        "handel" to "Händel", "haendel" to "Händel", "rimskykorsakov" to "Rimski-Korsakow", "khachaturian" to "Chatschaturjan",
        "mendelssohnbartholdy" to "Mendelssohn", "schoenberg" to "Schönberg", "dvorak" to "Dvořák", "bartok" to "Bartók", "faure" to "Fauré",
        "saintsaens" to "Saint-Saëns", "janacek" to "Janáček", "part" to "Pärt", "gorecki" to "Górecki", "schutz" to "Schütz",
    )

    /**
     * Surnames that pop, rock and schlager share with composers ("Bryan Adams", "Andrea Berg", "Sebastian Bach", "Glass Animals"):
     * they only count with the composer's own first name (or as a composer credit when [strict] is false and they stand alone).
     */
    private val risky = setOf("bach", "adams", "berg", "wolf", "weber", "glass", "reich", "ives", "byrd", "barber", "jenkins", "richter",
        "wagner", "strauss", "nielsen", "bernstein", "franck", "gluck", "holst", "victoria", "lasso", "weill", "frahm", "rutter", "hensel",
        "bellini", "part", "berlioz", "schumann", "nyman", "arnalds", "johannsson", "reger", "orff", "wolf", "bruch", "handel", "field")

    /**
     * "J. S. Bach", "Bach, Johann Sebastian", "Tchaikovsky" → the known composer (or null).
     * [strict] (artist fields): a shared surname needs the right first name; a composer credit ([strict] = false) may be the surname alone.
     */
    fun composer(name: String?, strict: Boolean = false): KnownComposer? {
        if (name.isNullOrBlank()) return null
        val memoKey = (if (strict) "1" else "0") + name
        composerMemo[memoKey]?.let { return it as? KnownComposer }
        val r = findComposer(name, strict)
        if (composerMemo.size < 50_000) composerMemo[memoKey] = r ?: NONE
        return r
    }

    private fun findComposer(name: String, strict: Boolean): KnownComposer? {
        // "Adams, Bryan; Lange, Mutt" / "Bach & Gounod": the first person counts.
        val first = name.split(personSplitRx).first().trim()
        val n = if (first.count { it == ',' } == 1) first.substringAfter(',').trim() + " " + first.substringBefore(',').trim() else first
        val full = key(n)
        byFullKey[full]?.let { return it }
        aliases[full]?.let { a -> return composers.first { it.short == a } }
        val words = n.split(wordSplitRx).filter { it.isNotBlank() }
        val last = key(words.lastOrNull() ?: return null)
        // Foreign spellings ("Pyotr Ilyich Tchaikovsky", "Sergei Rachmaninoff") are unmistakable.
        aliases[last]?.let { a -> return composers.first { it.short == a } }
        val cands = bySurname[last].orEmpty()
        if (cands.isEmpty()) return null
        // A surname alone ("Bach", "Berg", "Glass") is the composer — the pop names that share it always come with a first name.
        if (words.size == 1) return cands.first()
        // With a first name: it has to fit ("J. S." / "Johann Sebastian" fit Bach; "Sebastian" alone, "Bryan" or "Andrea" do not).
        val given = key(words.first())
        val fits = cands.firstOrNull { c ->
            val g = c.name.split(' ').dropLast(1).map(::key).filter { it.isNotEmpty() && it != "van" && it != "von" && it != "de" && it != "da" && it != "di" }
            val firstGiven = g.firstOrNull() ?: return@firstOrNull false
            if (words.first().trimEnd('.').length <= 2) firstGiven.startsWith(given.take(1)) else given == firstGiven || (last !in risky && given in g)
        }
        if (fits != null) return fits
        // A distinctive surname with another first name ("Franz Joseph Haydn") is still that composer.
        return if (last !in risky && cands.size == 1) cands.single() else null
    }

    // ------------------------------------------------------------------ titles

    private val catalogueRx = Regex("(?i)\\b(op(?:us)?|bwv|kv|k|hob|rv|d|woo|hwv|s|l|sz|bb|trv|wq|h|fwv|m)\\.?\\s*((?:[ivx]+[:\\s]*)?\\d+[a-z]?)(?:\\s*(?:no|nr)\\.?\\s*(\\d+))?")
    private val numberRx = Regex("(?i)\\b(?:no|nr|n°|num)\\.?\\s*(\\d+)")
    private val romanRx = Regex("^\\s*([IVXL]{1,5})[.:)]\\s+")
    private val arabicMovRx = Regex("^\\s*(\\d{1,2})[.)]\\s+(?=\\p{L})")

    /** Splits "Symphony No. 5 in C minor, Op. 67: I. Allegro con brio" into work and movement. */
    fun parseTitle(title: String): ClassicalTitle {
        val t = title.trim()
        var work = t; var movement: String? = null
        // "Work: Movement" (the usual MusicBrainz/Apple form) or "Work - I. Movement".
        val colon = colonRx.findAll(t).lastOrNull()
        val dashRoman = dashRomanRx.find(t)
        val cut = dashRoman ?: colon
        if (cut != null && cut.range.first > 2) {
            work = t.substring(0, cut.range.first).trim().trimEnd('-', '–').trim()
            movement = t.substring(cut.range.last + 1).trim().ifEmpty { null }
        } else if (romanRx.containsMatchIn(t)) { movement = t; work = "" }
        val movNo = movement?.let { m -> romanRx.find(m)?.groupValues?.get(1)?.let(::roman) ?: arabicMovRx.find(m)?.groupValues?.get(1)?.toIntOrNull() }
        val catSource = if (work.isNotBlank()) work else t
        val cat = catalogueRx.find(catSource)?.let { m ->
            val kind = m.groupValues[1].lowercase().let { if (it == "opus") "op" else if (it == "kv") "k" else it }
            kind + m.groupValues[2].lowercase().replace(nonAlnumRx, "") + (m.groupValues[3].takeIf { it.isNotEmpty() }?.let { "n$it" } ?: "")
        }
        val number = numberRx.find(catSource)?.groupValues?.get(1)?.toIntOrNull()
        return ClassicalTitle(work.ifBlank { t }, movement, movNo, cat, number)
    }

    private fun roman(s: String): Int? {
        val v = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50)
        var total = 0; var prev = 0
        for (c in s.reversed()) { val x = v[c] ?: return null; if (x < prev) total -= x else { total += x; prev = x } }
        return total.takeIf { it in 1..60 }
    }

    private val tempoWords = setOf("allegro", "allegretto", "adagio", "adagietto", "andante", "andantino", "largo", "larghetto", "lento", "presto",
        "prestissimo", "vivace", "vivo", "moderato", "grave", "maestoso", "scherzo", "menuetto", "menuett", "minuet", "minuetto", "rondo", "finale",
        "trio", "aria", "variation", "variatio", "fuga", "fugue", "praeludium", "prelude", "gigue", "sarabande", "allemande", "courante", "gavotte",
        "bourree", "romanze", "romance", "marcia", "tempo", "assai", "molto", "brio", "cantabile", "sostenuto", "agitato", "espressivo", "non", "troppo",
        "ma", "con", "poco", "piu", "sehr", "langsam", "schnell", "lebhaft", "ruhig", "mässig", "massig", "bewegt")

    /**
     * Do two titles name the same piece? Understands languages and styles: "Sinfonie Nr. 5 c-Moll op. 67: I. Allegro con brio"
     * ~ "Symphony No. 5 in C Minor, Op. 67: I. Allegro con brio" ~ "I. Allegro con brio". 0..1, or null when it can't tell.
     */
    fun titleSimilarity(a: String, b: String): Double? {
        val x = parseTitle(a); val y = parseTitle(b)
        val bothMov = x.movementNo != null && y.movementNo != null
        if (x.catalogue != null && y.catalogue != null && x.catalogue != y.catalogue) return 0.1 // different works
        if (x.catalogue == null && y.catalogue == null && x.number != null && y.number != null && x.number != y.number &&
            x.movement != null && y.movement != null) return 0.1 // "Sonata No. 8: I." vs "Sonata No. 14: I."
        val words = { s: String? -> s.orEmpty().lowercase().split(nonLetterRx).map { key(it) }.filter { it in tempoWords }.toSet() }
        val wx = words(x.movement ?: a); val wy = words(y.movement ?: b)
        val tempo = if (wx.isEmpty() || wy.isEmpty()) null else (wx intersect wy).size.toDouble() / maxOf(wx.size, wy.size)
        val sameCat = x.catalogue != null && x.catalogue == y.catalogue
        return when {
            bothMov && x.movementNo != y.movementNo -> if (sameCat) 0.2 else null
            bothMov && sameCat -> 0.9 + 0.1 * (tempo ?: 0.5)
            bothMov && tempo != null && tempo >= 0.5 -> 0.8 + 0.15 * tempo
            sameCat && !bothMov && x.movement == null && y.movement == null -> 0.9
            else -> null
        }
    }

    // ------------------------------------------------------------------ forms

    private val formWords: List<Pair<Form, List<String>>> = listOf(
        Form.OPERA to listOf("oper", "opera", "opéra", "aria", "arie", "akt", "act", "atto", "scene", "szene", "recitativ", "recitative", "libretto", "singspiel", "operette", "zarzuela", "lied", "lieder", "song", "chanson", "mélodie", "winterreise", "dichterliebe"),
        Form.SACRED to listOf("messe", "mass", "missa", "requiem", "kantate", "cantata", "oratorium", "oratorio", "passion", "magnificat", "stabat", "motette", "motet", "psalm", "te deum", "gloria", "vesper", "choral", "chor", "choir", "ave maria", "agnus", "kyrie", "credo"),
        Form.SYMPHONY to listOf("sinfonie", "symphonie", "symphony", "sinfonia", "symphonic"),
        Form.CONCERTO to listOf("konzert", "concerto", "concierto", "concert ", "concertante", "doppelkonzert"),
        Form.CHAMBER to listOf("quartett", "quartet", "quatuor", "quintett", "quintet", "trio", "sextett", "sextet", "septett", "oktett", "octet", "duo", "violinsonate", "violin sonata", "cellosonate", "cello sonata", "sonata for violin", "sonate für violine", "cello suite", "cellosuite", "partita for violin", "flute sonata", "flötensonate"),
        Form.PIANO to listOf("klaviersonate", "piano sonata", "sonate pour piano", "klavier", "piano", "nocturne", "prélude", "prelude", "präludium", "etude", "étude", "mazurka", "polonaise", "walzer", "waltz", "valse", "impromptu", "ballade", "bagatelle", "intermezzo", "goldberg", "wohltemperierte", "well-tempered", "kinderszenen", "gymnopédie", "gymnopedie", "gnossienne", "songs without words", "lieder ohne worte", "moments musicaux", "études"),
        Form.ORCHESTRAL to listOf("ouvertüre", "ouverture", "overture", "suite", "serenade", "divertimento", "ballett", "ballet", "symphonische dichtung", "tone poem", "poème", "rhapsodie", "rhapsody", "marsch", "march", "tänze", "dances", "variations", "variationen", "concerto grosso", "orchester"),
    )

    /** The kind of work, from its title (and the performers: a pianist alone means piano music). */
    fun formOf(work: String, performers: String? = null): Form {
        val w = " " + work.lowercase() + " "
        for ((f, list) in formWords) if (list.any { w.contains(it) }) return f
        val p = performers.orEmpty().lowercase()
        if (p.contains("quartet") || p.contains("quartett") || p.contains("trio")) return Form.CHAMBER
        return Form.OTHER
    }

    // ------------------------------------------------------------------ is it classical?

    /** One song as the classifier needs it. */
    data class Song(val title: String, val album: String?, val artist: String?, val albumArtist: String?, val composer: String?, val genres: List<String>)

    /** Performers who (almost) only record classical music — their name alone says "classical". Crossover stars are left out. */
    private val performers = setOf(
        "langlang", "glenngould", "marthaargerich", "annesophiemutter", "yoyoma", "hilaryhahn", "danielbarenboim", "maurziopollini", "maurizopollini",
        "mauriziopollini", "igorlevit", "khatiabuniatishvili", "yujawang", "itzhakperlman", "ceciliabartoli", "annanetrebko", "jonaskaufmann",
        "rolandovillazon", "daniiltrifonov", "vikingurolafsson", "grigorysokolov", "arthurrubinstein", "vladimirhorowitz", "krystianzimerman",
        "mischamaisky", "jacquelinedupre", "gidonkremer", "herbertvonkarajan", "leonardbernsteinconductor", "claudioabbado", "simonrattle",
        "gustavodudamel", "kirillpetrenko", "riccardomuti", "sergiucelibidache", "carloskleiber", "nikolausharnoncourt", "johneliotgardiner",
        "philippeherreweghe", "jordisavall", "teodorcurrentzis", "andrisnelsons", "yannicknezetseguin", "marissjansons", "danielhope",
        "alfredbrendel", "wilhelmkempff", "emilgilels", "sviatoslavrichter", "andrasschiff", "muraymperahia", "murrayperahia", "evgenykissin",
        "lucaslieberman", "janinejansen", "juliafischer", "maximvengerov", "joshuabell", "renaudcapucon", "gautiercapucon", "solgabetta",
        "sheku", "shekukannehmason", "isatakannehmason", "albrechtmayer", "emmanuelpahud", "sabinemeyer", "christianthielemann",
        "zubinmehta", "georgsolti", "otmarsuitner", "kurtmasur", "bernardhaitink", "valerygergiev", "lucianopavarotti", "placidodomingo",
        "josecarreras", "mariacallas", "renefleming", "dianadamrau", "elinagaranca", "joycedidonato", "philippejaroussky", "andreasscholl",
        "fritzwunderlich", "dietrichfischerdieskau", "thekingssingers", "kingssingers", "hilliardensemble", "talisscholars", "thetallisscholars",
        "gergiev", "pollini", "argerich", "rachmaninoffplays", "alicesaraott", "beatriceana", "hélènegrimaud", "helenegrimaud", "lisitsa", "valentinalisitsa",
    )

    private val ensembleWords = listOf("philharmoni", "symphonyorchestra", "sinfonieorchester", "kammerorchester", "chamberorchestra", "orchestre", "staatskapelle",
        "gewandhaus", "concertgebouw", "rundfunkchor", "thomanerchor", "wienersangerknaben", "streichquartett", "stringquartet", "quatuor",
        "barockorchester", "baroqueorchestra", "academyofstmartin", "musicaeterna", "lesartsflorissants", "concentusmusicus", "englishconcert",
        "berlinerphilharmoniker", "wienerphilharmoniker", "londonsymphony", "orchestra", "orchester")

    /** Is this a classical performer (by name, or an orchestra/ensemble/choir)? */
    fun isClassicalPerformer(artist: String?): Boolean {
        if (artist.isNullOrBlank()) return false
        return artist.split(performerSplitRx).any { p ->
            val k = key(p)
            k in performers || ensembleWords.any { k.contains(it) }
        }
    }

    /**
     * Who composed this song, from everything a file may say: composer tag, "Beethoven: …" in the title,
     * the album title ("Mozart: Requiem", "Chopin Nocturnes"), the album artist or the artist.
     */
    fun composerOf(composerTag: String?, title: String, album: String?, albumArtist: String?, artist: String?): String? {
        composer(composerTag)?.let { return it.name }
        if (!composerTag.isNullOrBlank()) return composerTag
        titleComposerRx.find(title)?.groupValues?.get(1)?.let { composer(it) }?.let { return it.name }
        album?.let { a ->
            albumComposerRx.find(a)?.groupValues?.get(1)?.let { composer(it) }?.let { return it.name }
            a.split(nonLetterRx).filter { it.length >= 4 }.firstNotNullOfOrNull { w -> bySurname[key(w)]?.singleOrNull()?.takeIf { key(w) !in risky } }?.let { return it.name }
        }
        composer(albumArtist, strict = true)?.let { return it.name }
        composer(artist, strict = true)?.let { return it.name }
        return null
    }

    /** A title that is only a movement ("I. Allegro con brio", "Andante con moto") names no work: null. Otherwise the work. */
    fun workOf(title: String): String? {
        val t = parseTitle(title)
        if (t.movement != null && t.work != title && t.work.isNotBlank() && t.work != t.movement) return t.work
        val words = title.lowercase().split(nonLetterRx).filter { it.isNotBlank() }
        val tempo = words.count { key(it) in tempoWords }
        val bare = romanRx.containsMatchIn(title) || arabicMovRx.containsMatchIn(title) || (tempo >= 1 && tempo * 2 >= words.size)
        return if (bare) null else title
    }

    /** The album title without its composer ("Beethoven: Symphonien 5 & 7" → "Symphonien 5 & 7"). */
    fun albumWork(album: String): String = albumComposerRx.find(album)?.let { m -> if (composer(m.groupValues[1]) != null) album.substring(m.range.last + 1).trim() else null } ?: album

    /** Why an album is (or isn't) classical: the share of songs that look classical and the signs found. */
    data class Verdict(val classical: Boolean, val share: Double, val reasons: List<String>)

    /**
     * Is this album classical? Decided for the whole album (a symphony doesn't lose a movement to "the rest"):
     * at least half its songs look classical, or its genre tag says so. Pop that only borrows a word ("Symphony",
     * "Rhapsody", "Adagio") or a surname ("Bryan Adams", "Andrea Berg") stays where it is.
     */
    fun isClassicalAlbum(songs: List<Song>): Boolean = judge(songs).classical

    fun judge(songs: List<Song>): Verdict {
        if (songs.isEmpty()) return Verdict(false, 0.0, emptyList())
        if (songs.all { popGenre(it.genres) }) return Verdict(false, 0.0, listOf("Genre: " + songs.first().genres.joinToString()))
        val reasons = LinkedHashMap<String, Int>()
        fun hit(r: String) { reasons[r] = (reasons[r] ?: 0) + 1 }
        val genreHits = songs.count { MusicCharacter.hasClassicalGenre(it.genres.map(::key)) && !popGenre(it.genres) }
        if (genreHits * 2 >= songs.size) return Verdict(true, 1.0, listOf("Genre: " + songs.first { MusicCharacter.hasClassicalGenre(it.genres.map(::key)) }.genres.joinToString()))
        val album = songs.firstNotNullOfOrNull { it.album }.orEmpty()
        // "Beethoven: Symphonien 5 & 7", "Bach – Goldberg-Variationen": the album names its composer …
        val albumComposer = albumComposerRx.find(album)?.groupValues?.get(1)?.let { composer(it) }
        // … or mentions one ("Mozart Requiem", "The Best of Chopin").
        val albumMentions = if (albumComposer != null) null else album.split(nonLetterRx).filter { it.length >= 4 }.firstNotNullOfOrNull { w ->
            bySurname[key(w)]?.firstOrNull()?.takeIf { key(w) !in risky || formHintRx.containsMatchIn(album) }
        }
        val albumForm = formHintRx.containsMatchIn(album)
        val looks = songs.count { s ->
            if (popGenre(s.genres)) return@count false
            val t = parseTitle(s.title)
            val lower = s.title.lowercase()
            val tempoAll = lower.split(nonLetterRx).map(::key).count { it in tempoWords }
            val movPart = t.movement?.lowercase()?.split(nonLetterRx)?.filter { it.isNotBlank() }.orEmpty()
            val movTempo = movPart.count { key(it) in tempoWords }
            var score = 0
            fun sign(points: Int, why: String) { score += points; hit(why) }
            // "I. Allegro con brio", "Spring: Allegro", "Allegro con brio" (a title of tempo words alone).
            if ((t.movementNo != null && tempoAll > 0) || (t.movement != null && movTempo >= 1 && movTempo * 2 >= movPart.size) ||
                (tempoAll >= 2 && tempoAll * 2 >= lower.split(nonLetterRx).count { it.isNotBlank() })) sign(2, "Satzbezeichnungen")
            if (composer(s.composer) != null) sign(2, "Komponist: " + composer(s.composer)!!.short)
            (composer(s.albumArtist, strict = true) ?: composer(s.artist, strict = true))?.let { sign(2, "Komponist als Künstler: " + it.short) }
            titleComposerRx.find(s.title)?.groupValues?.get(1)?.let { composer(it) }?.let { sign(2, "Komponist im Titel: " + it.short) }
            albumComposer?.let { sign(2, "Komponist im Albumtitel: " + it.short) }
            albumMentions?.let { sign(if (it.short.substringAfterLast(' ').let(::key) in risky) 1 else 2, "Albumtitel nennt " + it.short) }
            if (isClassicalPerformer(s.artist) || isClassicalPerformer(s.albumArtist)) sign(2, "Klassik-Interpret/Orchester")
            if (t.catalogue != null && s.title.contains(catalogueWordRx)) sign(2, "Werkverzeichnis (op., BWV, KV …)")
            if (formHintRx.containsMatchIn(s.title)) sign(1, "Gattung im Titel")
            else if (albumForm) sign(1, "Gattung im Albumtitel")
            if (keyRx.containsMatchIn(s.title)) sign(1, "Tonart")
            if (score < 2 && MusicCharacter.isClassical(s.title, s.album, listOfNotNull(s.artist, s.albumArtist).joinToString(" "), s.composer, s.genres.map(::key))) sign(1, "Wörter")
            score >= 2
        }
        val share = looks.toDouble() / songs.size
        return Verdict(share >= 0.5, share, reasons.entries.sortedByDescending { it.value }.map { it.key }.take(4))
    }

    private fun popGenre(genres: List<String>) = genres.map(::key).any { g ->
        listOf("pop", "rock", "hiphop", "rap", "dance", "house", "techno", "electro", "metal", "schlager", "rnb", "reggae", "country", "soundtrack").any { g.contains(it) } &&
            listOf("classical", "klassik", "orchestral").none { g.contains(it) }
    }

    /** Grouping key for "the same work" across albums: composer + catalogue number, else composer + work title. */
    fun workKey(composer: String?, title: String): String {
        val p = parseTitle(title)
        val c = composer(composer)?.short ?: composer ?: ""
        return key(c) + "|" + (p.catalogue ?: key(p.work.replace(keyRx, "")))
    }

    /**
     * Shuffle for classical: whole works in random order, movements in their order — a symphony is never torn apart.
     * [key] groups tracks into works (album + work), [random] picks the order.
     */
    fun <T> shuffleWorks(tracks: List<T>, key: (T) -> String, random: kotlin.random.Random = kotlin.random.Random.Default): List<T> =
        tracks.groupBy(key).values.shuffled(random).flatten()
}
