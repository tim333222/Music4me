package app.mymusic.core.recommend

import app.mymusic.core.artist.CreditRole
import app.mymusic.core.artist.RawTrack
import app.mymusic.core.artist.Resolution
import app.mymusic.core.catalog.TitleParser
import app.mymusic.core.catalog.VersionTag
import app.mymusic.core.text.TextNormalizer
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/** Everything the recommender may know about a track. Absent evidence stays null — never guessed. */
data class CatalogTrack(
    val id: String,
    val title: String,
    val baseTitleKey: String,
    val albumId: String?,
    val discNumber: Int?,
    val trackNumber: Int?,
    val primaryArtistIds: Set<String>,
    val featuredArtistIds: Set<String>,
    val remixerArtistIds: Set<String> = emptySet(),
    val genres: Set<String> = emptySet(),
    val year: Int? = null,
    val durationSec: Int = 0,
    val bpm: Int? = null,
    /** Measured energy 0..1 from a real analysis source only. */
    val energy: Double? = null,
    val versionTags: Set<VersionTag> = emptySet(),
    val favorite: Boolean = false,
    val rating: Int? = null,
    val serverPlayCount: Int? = null,
    val addedAtMs: Long? = null,
    val available: Boolean = true,
    val albumTitle: String? = null,
    /** Composer credit (classical music), when the file says so. */
    val composer: String? = null,
    /** The artist credit as written ("Berliner Philharmoniker, Herbert von Karajan"). */
    val artistCredit: String? = null,
) {
    /** Computed once at construction (hot path in similarity scoring). */
    val artistIds: Set<String> = primaryArtistIds + featuredArtistIds
}

object GenreVocabulary {
    /** Family name → member keywords (match keys). Used to widen a request such as "electronic". */
    val families: Map<String, Set<String>> = mapOf(
        // Traditional / folk music of the Alps (Swiss, Austrian, Bavarian): Ländler, Jodel, Alphorn …
        "volksmusik" to setOf("volksmusik", "volkstumlich", "volkstuemlich", "landler", "laendler", "landlermusik", "jodel", "jodler", "yodel",
            "alphorn", "schwyzerorgeli", "hackbrett", "blasmusik", "brassband", "swissfolk", "alpenlandisch", "alpinefolk", "polka", "oberkrainer",
            "traditional", "traditionalfolk", "folklore"),
        "electronic" to setOf("electronic", "electronica", "edm", "dance", "house", "techno", "trance", "dubstep", "electro", "drumandbass", "dnb", "bigroom", "futurebass", "synthwave", "progressivehouse", "deephouse", "electrohouse", "eurodance", "breakbeat", "idm", "ambient", "downtempo"),
        "pop" to setOf("pop", "synthpop", "dancepop", "electropop", "indiepop", "kpop", "jpop", "teenpop"),
        "rock" to setOf("rock", "alternativerock", "indierock", "hardrock", "classicrock", "punk", "poprock", "grunge", "postrock"),
        "hiphop" to setOf("hiphop", "rap", "trap", "grime", "drill", "deutschrap"),
        "rnb" to setOf("rnb", "randb", "soul", "neosoul", "funk"),
        "metal" to setOf("metal", "heavymetal", "metalcore", "deathmetal", "blackmetal", "thrashmetal"),
        "jazz" to setOf("jazz", "smoothjazz", "bebop", "fusion"),
        "classical" to setOf("classical", "orchestral", "baroque", "opera", "chamber"),
        "country" to setOf("country", "americana", "bluegrass", "folk"),
    )
    val synonyms: Map<String, String> = mapOf(
        "edm" to "electronic", "dance" to "electronic", "hiphop" to "hiphop", "rap" to "hiphop", "randb" to "rnb",
        "traditionell" to "volksmusik", "traditionelle" to "volksmusik", "traditionellen" to "volksmusik", "volkstumliche" to "volksmusik",
        "jodeln" to "volksmusik", "landler" to "volksmusik", "laendler" to "volksmusik", "jodel" to "volksmusik", "alphorn" to "volksmusik",
        "schwyzerorgeli" to "volksmusik", "blasmusik" to "volksmusik", "volksmusik" to "volksmusik", "folklore" to "volksmusik",
        // German request words
        "elektronisch" to "electronic", "elektronische" to "electronic", "elektronischer" to "electronic", "elektro" to "electronic",
        "klassik" to "classical", "klassische" to "classical", "deutschrap" to "hiphop", "tanzmusik" to "electronic",
    )

    fun key(genre: String): String = TextNormalizer.matchKey(genre)

    /** Does a track genre satisfy a requested genre? */
    fun matches(requested: String, trackGenre: String): Boolean {
        val r = synonyms[requested] ?: requested
        if (trackGenre == r || trackGenre == requested) return true
        if (r.length >= 3 && (trackGenre.contains(r) || (trackGenre.length >= 4 && r.contains(trackGenre)))) return true
        return families[r]?.any { trackGenre == it || (it.length >= 4 && trackGenre.contains(it)) } == true
    }
}

enum class EnergySource { MEASURED, TEMPO, GENRE }

data class EnergyEstimate(val value: Double, val source: EnergySource) {
    companion object { val UNKNOWN = EnergyEstimate(-1.0, EnergySource.GENRE) }
}

/** Typical energy of a genre (0 calm … 1 intense). An estimate, labelled as such wherever it is used. */
object GenreEnergy {
    private val table: List<Pair<String, Double>> = listOf(
        "hardstyle" to 0.95, "hardcore" to 0.92, "drumandbass" to 0.9, "dnb" to 0.9, "dubstep" to 0.88, "metal" to 0.88, "punk" to 0.85,
        "techno" to 0.85, "trance" to 0.82, "bigroom" to 0.85, "electrohouse" to 0.82, "hardrock" to 0.82, "drill" to 0.8, "trap" to 0.78,
        "electro" to 0.78, "edm" to 0.8, "eurodance" to 0.78, "house" to 0.74, "dance" to 0.74, "grime" to 0.75, "hiphop" to 0.7, "rap" to 0.7,
        "electronic" to 0.7, "futurebass" to 0.72, "rock" to 0.7, "reggaeton" to 0.72, "partyschlager" to 0.75, "disco" to 0.68, "funk" to 0.65,
        "pop" to 0.6, "latin" to 0.65, "schlager" to 0.6, "kpop" to 0.68, "synthwave" to 0.58, "indie" to 0.52, "rnb" to 0.48, "soul" to 0.45,
        "reggae" to 0.5, "country" to 0.5, "blues" to 0.42, "deephouse" to 0.6, "triphop" to 0.35, "downtempo" to 0.3, "lofi" to 0.25,
        "chill" to 0.25, "jazz" to 0.35, "folk" to 0.35, "acoustic" to 0.28, "singersongwriter" to 0.32, "bossanova" to 0.3, "soundtrack" to 0.35,
        "newage" to 0.18, "lounge" to 0.28, "ambient" to 0.15, "classical" to 0.2, "orchestral" to 0.3, "piano" to 0.2, "meditation" to 0.1,
        "sleep" to 0.08, "instrumental" to 0.3, "idm" to 0.55, "breakbeat" to 0.75,
        "klassik" to 0.2, "baroque" to 0.3, "barock" to 0.3, "romantic" to 0.3, "opera" to 0.45, "oper" to 0.45, "choral" to 0.25,
        "chamber" to 0.22, "kammermusik" to 0.22, "symphony" to 0.4, "neoclassical" to 0.15, "modernclassical" to 0.15, "minimalism" to 0.18,
        "lullaby" to 0.05, "volksmusik" to 0.55, "gospel" to 0.5, "musical" to 0.55, "worldmusic" to 0.45,
    ).sortedByDescending { it.first.length } // most specific first ("deephouse" before "house")

    fun of(genreKey: String): Double? =
        table.firstOrNull { (k, _) -> genreKey == k || (k.length >= 3 && genreKey.contains(k)) }?.second
}

class Catalog(tracks: List<CatalogTrack>, artistCountry: Map<String, String> = emptyMap()) {
    /** Country of origin per artist ID (kept so derived catalogs can carry it along). */
    val artistCountryById: Map<String, String> = artistCountry
    val tracks: List<CatalogTrack> = tracks
    val byId: Map<String, CatalogTrack> = tracks.associateBy { it.id }
    val byArtist: Map<String, List<CatalogTrack>> = HashMap<String, MutableList<CatalogTrack>>().also { m ->
        tracks.forEach { t -> t.artistIds.forEach { a -> m.getOrPut(a) { mutableListOf() } += t } }
    }
    val byAlbum: Map<String, List<CatalogTrack>> = tracks.filter { it.albumId != null }.groupBy { it.albumId!! }
        .mapValues { e -> e.value.sortedWith(compareBy({ it.discNumber ?: 1 }, { it.trackNumber ?: Int.MAX_VALUE }, { it.title })) }

    /** Genre shares per artist, from tracks that actually carry genre tags. */
    val artistGenres: Map<String, Map<String, Double>> = byArtist.mapValues { (_, ts) ->
        val counts = HashMap<String, Int>()
        ts.forEach { t -> t.genres.forEach { counts.merge(it, 1, Int::plus) } }
        val total = counts.values.sum().toDouble()
        if (total == 0.0) emptyMap() else counts.mapValues { it.value / total }
    }

    val collaborators: Map<String, Set<String>> = HashMap<String, MutableSet<String>>().also { m ->
        tracks.forEach { t ->
            val ids = t.artistIds + t.remixerArtistIds
            if (ids.size > 1) ids.forEach { a -> m.getOrPut(a) { mutableSetOf() } += (ids - a) }
        }
    }

    val genreKeys: Set<String> = tracks.flatMap { it.genres }.toSet()

    /** Sorted release years of the library (for "oldies", "new music", … relative to what you actually own). */
    val sortedYears: IntArray = tracks.mapNotNull { it.year }.sorted().toIntArray()

    fun countInYears(range: IntRange): Int = sortedYears.count { it in range }

    /** Year at a quantile (0..1) of the library, or null if no track has a year. */
    fun yearQuantile(q: Double): Int? = if (sortedYears.isEmpty()) null else sortedYears[((sortedYears.size - 1) * q.coerceIn(0.0, 1.0)).toInt()]

    /**
     * Language per artist: genre tags first, then the clear majority of their titles, then (from MusicBrainz)
     * the country they come from. So a German rapper's "Roller" counts as German, 2Pac's songs as English.
     */
    val artistLanguage: Map<String, String> by lazy {
        val out = HashMap<String, String>()
        for ((artistId, list) in byArtist) {
            val byGenre = list.mapNotNull { LanguageGuess.fromGenres(it.genres) }
            if (byGenre.size * 2 >= list.size && byGenre.isNotEmpty()) { out[artistId] = byGenre.groupingBy { it }.eachCount().maxBy { it.value }.key; continue }
            val votes = list.mapNotNull { LanguageGuess.fromText(it.title + " " + (it.albumTitle ?: ""))?.first }
            val top = votes.groupingBy { it }.eachCount().maxByOrNull { it.value }
            if (top != null && votes.size >= 3 && top.value >= votes.size * 0.7) { out[artistId] = top.key; continue }
            LanguageGuess.ofCountry(artistCountry[artistId])?.let { out[artistId] = it }
        }
        out
    }

    private val languageCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Best estimate of a track's language ("" cached as "unknown"). Clear title evidence wins over the artist. */
    fun languageOf(t: CatalogTrack): String? = languageCache.getOrPut(t.id) {
        LanguageGuess.fromGenres(t.genres)
            ?: LanguageGuess.fromText(t.title)?.takeIf { it.second >= 2.0 }?.first
            ?: t.primaryArtistIds.firstNotNullOfOrNull { artistLanguage[it] }
            ?: LanguageGuess.fromText(t.title + " " + (t.albumTitle ?: ""))?.first
            ?: ""
    }.ifEmpty { null }

    /** Highest server play count in the library, for "popular" scoring. */
    val maxServerPlays: Int = tracks.maxOfOrNull { it.serverPlayCount ?: 0 } ?: 0

    /**
     * Genres with weights. Tagged genres weigh 1.0. An untagged track inherits its artists' genres
     * at reduced weight, flagged as inferred — so a missing tag never hides a song entirely.
     */
    // Thread-safe: one catalogue is shared by DJ, search and home screen running concurrently.
    private val effectiveGenreCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Map<String, Double>, Boolean>>()
    private val energyCache = java.util.concurrent.ConcurrentHashMap<String, EnergyEstimate>()

    /**
     * How energetic a track is, 0..1, with where that knowledge comes from. Measured energy beats BPM,
     * BPM beats a genre-based estimate. Null when nothing at all is known — never invented.
     */
    fun energy(t: CatalogTrack): EnergyEstimate? = energyCache.getOrPut(t.id) { computeEnergy(t) ?: EnergyEstimate.UNKNOWN }.takeIf { it !== EnergyEstimate.UNKNOWN }

    private fun computeEnergy(t: CatalogTrack): EnergyEstimate? {
        t.energy?.let { return EnergyEstimate(it.coerceIn(0.0, 1.0), EnergySource.MEASURED) }
        t.bpm?.let { return EnergyEstimate(((it - 70) / 110.0).coerceIn(0.0, 1.0), EnergySource.TEMPO) }
        val (genres, _) = effectiveGenres(t)
        var sum = 0.0
        var weight = 0.0
        for ((g, w) in genres) GenreEnergy.of(g)?.let { sum += it * w; weight += w }
        if (weight == 0.0) return null
        var e = sum / weight
        if (VersionTag.ACOUSTIC in t.versionTags) e -= 0.2
        if (VersionTag.INSTRUMENTAL in t.versionTags) e -= 0.05
        if (VersionTag.REMIX in t.versionTags || VersionTag.EXTENDED in t.versionTags) e += 0.08
        // Movement markings say a lot about classical pieces: an Adagio is calm, a Presto is not.
        if (MusicCharacter.hasClassicalGenre(genres.keys)) e += when (MusicCharacter.tempoHint(t.title)) { -1 -> -0.1; 1 -> 0.25; else -> 0.0 }
        return EnergyEstimate(e.coerceIn(0.0, 1.0), EnergySource.GENRE)
    }

    fun effectiveGenres(t: CatalogTrack): Pair<Map<String, Double>, Boolean> = effectiveGenreCache.getOrPut(t.id) { computeEffectiveGenres(t) }

    private fun computeEffectiveGenres(t: CatalogTrack): Pair<Map<String, Double>, Boolean> {
        // Classical music is recognised from the song itself (catalogue numbers, forms, ensembles, composers).
        val classical = MusicCharacter.isClassical(t.title, t.albumTitle, t.artistCredit, t.composer, t.genres)
        if (t.genres.isNotEmpty()) {
            val g = t.genres.associateWith { 1.0 }
            return (if (classical && !MusicCharacter.hasClassicalGenre(t.genres)) g + ("classical" to 1.0) else g) to false
        }
        if (classical) return mapOf("classical" to 1.0) to false
        val acc = HashMap<String, Double>()
        t.primaryArtistIds.forEach { a -> artistGenres[a]?.forEach { (g, s) -> acc.merge(g, s * 0.6, ::max) } }
        return acc to acc.isNotEmpty()
    }

    companion object {
        /** [artistCountries]: ISO country per artist name key (from MusicBrainz), used for language estimates. */
        /** Every genre word the vocabulary knows (families, members, synonyms). */
        private val knownGenreKeys: Set<String> by lazy {
            GenreVocabulary.families.keys + GenreVocabulary.families.values.flatten() + GenreVocabulary.synonyms.keys + GenreVocabulary.synonyms.values
        }

        /** MusicBrainz tags of an artist → genre keys we understand ("german hip hop" → germanhiphop/hiphop). */
        fun genresFromTags(tags: List<String>): Set<String> = tags.asSequence()
            .map { TextNormalizer.matchKey(it) }.filter { it.isNotEmpty() }
            .mapNotNull { k -> GenreVocabulary.synonyms[k] ?: k.takeIf { it in knownGenreKeys } ?: knownGenreKeys.filter { it.length >= 4 && k.contains(it) }.maxByOrNull { it.length } }
            .distinct().take(3).toSet()

        /**
         * [artistCountries] and [artistTags] come from MusicBrainz (by artist name key). Countries help estimate the
         * language; tags give songs without genre information a genre (from their artist).
         */
        fun from(raw: List<RawTrack>, resolution: Resolution, availableIds: Set<String>? = null, artistCountries: Map<String, String> = emptyMap(),
                 artistTags: Map<String, List<String>> = emptyMap()): Catalog = fromInternal(raw, resolution, availableIds, artistCountries, artistTags)

        private fun fromInternal(raw: List<RawTrack>, resolution: Resolution, availableIds: Set<String>?, artistCountries: Map<String, String>,
                                 artistTags: Map<String, List<String>>): Catalog {
            val tagGenresByArtist: Map<String, Set<String>> = if (artistTags.isEmpty()) emptyMap() else resolution.artists.values.mapNotNull { a ->
                (artistTags[a.matchKey] ?: artistTags[TextNormalizer.matchKey(a.displayName)])?.let { a.id to genresFromTags(it) }
            }.filter { it.second.isNotEmpty() }.toMap()
            val base = fromBase(raw, resolution, availableIds, artistCountries)
            if (tagGenresByArtist.isEmpty()) return base
            return Catalog(base.tracks.map { t ->
                if (t.genres.isNotEmpty()) t else t.copy(genres = t.primaryArtistIds.flatMap { tagGenresByArtist[it] ?: emptySet() }.toSet())
            }, base.artistCountryById)
        }

        private fun fromBase(raw: List<RawTrack>, resolution: Resolution, availableIds: Set<String>?, artistCountries: Map<String, String>): Catalog = Catalog(raw.map { r ->
            val ti = resolution.titles[r.serverId] ?: TitleParser.parse(r.title)
            CatalogTrack(
                id = r.serverId, title = r.title, baseTitleKey = ti.baseKey, albumId = r.albumId,
                discNumber = r.discNumber, trackNumber = r.trackNumber,
                primaryArtistIds = resolution.artistIdsForTrack(r.serverId, CreditRole.PRIMARY),
                featuredArtistIds = resolution.artistIdsForTrack(r.serverId, CreditRole.FEATURED),
                remixerArtistIds = resolution.artistIdsForTrack(r.serverId, CreditRole.REMIXER),
                genres = r.genres.flatMap { g -> g.split(';', '/', ',') }.map { GenreVocabulary.key(it) }.filter { it.isNotEmpty() }.toSet(),
                year = r.year?.takeIf { it in 1900..2100 }, durationSec = r.durationSec ?: 0, bpm = r.bpm?.takeIf { it in 30..300 },
                versionTags = ti.versionTags, favorite = r.starred, rating = r.userRating, serverPlayCount = r.serverPlayCount,
                addedAtMs = r.createdAtEpochMs, available = availableIds?.contains(r.serverId) ?: true,
                albumTitle = r.albumTitle, artistCredit = r.artistCredit,
                composer = r.contributors.firstOrNull { it.role == app.mymusic.core.artist.CreditRole.COMPOSER }?.artist?.name,
            )
        }, artistCountries.let { c ->
            if (c.isEmpty()) emptyMap()
            else resolution.artists.values.mapNotNull { a ->
                (c[a.matchKey] ?: c[app.mymusic.core.text.TextNormalizer.matchKey(a.displayName)]
                    ?: a.names.firstNotNullOfOrNull { c[app.mymusic.core.text.TextNormalizer.matchKey(it)] })?.let { a.id to it }
            }.toMap()
        })
    }
}

/** One playback, as recorded by the player service. */
data class ListeningEvent(
    val trackId: String,
    val startedAtMs: Long,
    val listenedMs: Long,
    val trackDurationMs: Long,
    /** The user pressed next / chose another track before the end. */
    val skippedByUser: Boolean,
)

data class TrackStats(
    val plays: Int = 0,
    val completions: Int = 0,
    val skips: Int = 0,
    val lastPlayedMs: Long? = null,
    val decayedCompletions: Double = 0.0,
    val decayedSkips: Double = 0.0,
    /** Plays more than 60 days ago — what "used to listen a lot" means. */
    val historicPlays: Int = 0,
    val recentPlays: Int = 0,
)

/**
 * Explainable preference model built only from local data: favourites, ratings, completions, skips
 * and their recency. No network, no hidden state.
 */
/** Your rating of a song: +1 "passt", -1 "passt nicht"; [context] = the mix theme it was given in ("fokus"), null = in general. */
data class Feedback(val trackId: String, val value: Int, val context: String?, val atMs: Long)

/** Parts of the day the app learns your habits for. */
enum class Daypart(val label: String) { MORNING("morgen"), AFTERNOON("nachmittag"), EVENING("abend"), NIGHT("nacht") }

class TasteProfile(
    private val catalog: Catalog, events: List<ListeningEvent>, val nowMs: Long, halfLifeDays: Double = 90.0,
    feedback: List<Feedback> = emptyList(),
    /** Time zone for "morning/evening" (the phone's own zone in the app; UTC in tests). */
    private val zone: java.time.ZoneId = java.time.ZoneOffset.UTC,
) {
    val stats: Map<String, TrackStats>
    private val allEvents = events

    /**
     * Your most-played tracks since [sinceMs]: full listens count, skips subtract. Ties go to the more recent listen.
     */
    // ---- What you told the app ("passt" / "passt nicht"), newest rating per song and theme wins.
    private val feedbackByTrack: Map<String, Map<String?, Int>> = feedback.sortedBy { it.atMs }
        .groupBy { it.trackId }.mapValues { (_, list) -> list.associate { it.context to it.value } }
    val feedbackCount: Int = feedback.size

    /**
     * +1 / -1 / 0 for a song in a DJ theme. Ratings only ever count for the theme they were given in
     * ("passt nicht zu Fokus" says nothing about the song in general) — outside DJ mixes they're not used.
     */
    fun feedbackFor(trackId: String, context: String?): Int {
        if (context == null) return 0
        return (feedbackByTrack[trackId]?.get(context) ?: 0).coerceIn(-1, 1)
    }

    /** Sum of your ratings for an artist's songs in a theme (e.g. Einaudi -2 in "fokus"). */
    fun artistFeedbackIn(artistId: String, context: String?): Int = context?.let { c -> artistFeedback[artistId]?.get(c) } ?: 0

    private val artistFeedback: Map<String, Map<String?, Int>> by lazy {
        val out = HashMap<String, HashMap<String?, Int>>()
        for ((trackId, byCtx) in feedbackByTrack) {
            val t = catalog.byId[trackId] ?: continue
            for (a in t.primaryArtistIds) for ((ctx, v) in byCtx) out.getOrPut(a) { HashMap() }.merge(ctx, v, Int::plus)
        }
        out
    }

    /** Short notes for the AI: which artists fit or don't fit which theme, learned from your ratings. */
    fun learnedNotes(name: (String) -> String?, limit: Int = 12): List<String> = artistFeedback.entries
        .flatMap { (a, byCtx) -> byCtx.entries.filter { it.value != 0 }.map { Triple(a, it.key, it.value) } }
        .sortedByDescending { kotlin.math.abs(it.third) }.take(limit)
        .mapNotNull { (a, ctx, v) -> name(a)?.let { n -> "$n " + (if (v > 0) "passt" else "passt nicht") + (ctx?.let { " bei „$it“" } ?: "") } }

    // ---- When you listen to what: morning / afternoon / evening / night.
    fun daypartOf(ms: Long): Daypart = when (java.time.Instant.ofEpochMilli(ms).atZone(zone).hour) {
        in 5..10 -> Daypart.MORNING; in 11..16 -> Daypart.AFTERNOON; in 17..21 -> Daypart.EVENING; else -> Daypart.NIGHT
    }
    val nowDaypart: Daypart get() = daypartOf(nowMs)
    val nowIsWeekend: Boolean get() = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).dayOfWeek.value >= 6

    private val artistDayparts: Map<String, IntArray> by lazy {
        val out = HashMap<String, IntArray>()
        for (e in allEvents) {
            if (e.skippedByUser) continue
            val t = catalog.byId[e.trackId] ?: continue
            val d = daypartOf(e.startedAtMs).ordinal
            for (a in t.primaryArtistIds) out.getOrPut(a) { IntArray(4) }[d]++
        }
        out
    }

    /** How much more than usual you listen to this song's artist at this time of day (0 = no habit, 1 = strong). */
    fun daypartAffinity(t: CatalogTrack): Double = t.primaryArtistIds.maxOfOrNull { a ->
        val counts = artistDayparts[a] ?: return@maxOfOrNull 0.0
        val total = counts.sum()
        if (total < 5) 0.0 else ((counts[nowDaypart.ordinal].toDouble() / total) - 0.25).coerceAtLeast(0.0) / 0.75
    } ?: 0.0

    fun topPlayed(sinceMs: Long, limit: Int): List<Pair<String, Int>> {
        val score = HashMap<String, Int>()
        val last = HashMap<String, Long>()
        for (e in allEvents) {
            if (e.startedAtMs < sinceMs || e.trackId !in catalog.byId) continue
            val dur = e.trackDurationMs.coerceAtLeast(1)
            val played = e.listenedMs >= minOf(dur / 2, 4 * 60_000L)
            val skipped = e.skippedByUser && !played
            val delta = if (played) 1 else if (skipped) -1 else 0
            if (delta != 0) score.merge(e.trackId, delta, Int::plus)
            last.merge(e.trackId, e.startedAtMs, ::maxOf)
        }
        return score.entries.filter { it.value > 0 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenByDescending { last[it.key] ?: 0 })
            .take(limit).map { it.key to it.value }
    }

    init {
        val m = HashMap<String, TrackStats>()
        for (e in events.sortedBy { it.startedAtMs }) {
            val dur = e.trackDurationMs.coerceAtLeast(1)
            val completed = e.listenedMs >= dur * 0.8 || e.listenedMs >= 4 * 60_000
            val played = completed || e.listenedMs >= minOf(dur / 2, 4 * 60_000L)
            val skipped = e.skippedByUser && !played && (e.listenedMs < 30_000 || e.listenedMs < dur / 4)
            val ageDays = (nowMs - e.startedAtMs) / 86_400_000.0
            val w = 0.5.pow(ageDays.coerceAtLeast(0.0) / halfLifeDays)
            val s = m[e.trackId] ?: TrackStats()
            m[e.trackId] = s.copy(
                plays = s.plays + if (played) 1 else 0,
                completions = s.completions + if (completed) 1 else 0,
                skips = s.skips + if (skipped) 1 else 0,
                lastPlayedMs = if (played || skipped) maxOf(s.lastPlayedMs ?: 0, e.startedAtMs) else s.lastPlayedMs,
                decayedCompletions = s.decayedCompletions + if (completed) w else 0.0,
                decayedSkips = s.decayedSkips + if (skipped) w else 0.0,
                historicPlays = s.historicPlays + if (played && ageDays > 60) 1 else 0,
                recentPlays = s.recentPlays + if (played && ageDays <= 30) 1 else 0,
            )
        }
        stats = m
    }

    fun statsOf(id: String) = stats[id] ?: TrackStats()

    /** Roughly -1..2. Positive = the user likes it. Every term is listed by [affinityReasons]. */
    fun trackAffinity(t: CatalogTrack): Double {
        val s = statsOf(t.id)
        var a = 0.0
        if (t.favorite) a += 1.0
        t.rating?.let { a += (it - 3) * 0.3 }
        a += 0.5 * ln(1 + s.decayedCompletions)
        if (s.plays == 0 && (t.serverPlayCount ?: 0) > 0) a += 0.15 * ln(1.0 + t.serverPlayCount!!)
        val skipRatio = s.skips / (s.skips + s.completions + 1.0)
        a -= 0.9 * ln(1 + s.decayedSkips) * (0.5 + skipRatio)
        return a
    }

    fun affinityReasons(t: CatalogTrack): List<String> = buildList {
        val s = statsOf(t.id)
        if (t.favorite) add("Favorit")
        t.rating?.takeIf { it >= 4 }?.let { add("mit $it★ bewertet") }
        if (s.completions >= 3) add("${s.completions}× komplett gehört")
        if (s.skips >= 2 && s.skips > s.completions) add("oft übersprungen")
    }

    private val artistAffinityMap: Map<String, Double> by lazy {
        val raw = HashMap<String, Double>()
        catalog.tracks.forEach { t ->
            val a = trackAffinity(t)
            if (a > 0) {
                t.primaryArtistIds.forEach { raw.merge(it, a, Double::plus) }
                t.featuredArtistIds.forEach { raw.merge(it, a * 0.5, Double::plus) }
            }
        }
        val mx = raw.values.maxOrNull() ?: 0.0
        if (mx <= 0) emptyMap() else raw.mapValues { it.value / mx }
    }

    private val genreAffinityMap: Map<String, Double> by lazy {
        val raw = HashMap<String, Double>()
        catalog.tracks.forEach { t -> val a = trackAffinity(t); if (a > 0) t.genres.forEach { raw.merge(it, a, Double::plus) } }
        val mx = raw.values.maxOrNull() ?: 0.0
        if (mx <= 0) emptyMap() else raw.mapValues { it.value / mx }
    }

    fun artistAffinity(artistId: String): Double = artistAffinityMap[artistId] ?: 0.0
    fun genreAffinity(genre: String): Double = genreAffinityMap[genre] ?: 0.0
    fun topArtists(n: Int): List<String> = artistAffinityMap.entries.sortedByDescending { it.value }.take(n).map { it.key }

    /** 0 = never heard, → 1 = very familiar. */
    fun familiarity(t: CatalogTrack): Double {
        val s = statsOf(t.id)
        val plays = s.plays + 0.3 * (if (s.plays == 0) (t.serverPlayCount ?: 0) else 0)
        return 1 - exp(-plays / 4.0)
    }

    fun playedWithin(id: String, windowMs: Long): Boolean = statsOf(id).lastPlayedMs?.let { nowMs - it <= windowMs } == true
    fun daysSincePlayed(id: String): Double? = statsOf(id).lastPlayedMs?.let { (nowMs - it) / 86_400_000.0 }
}
