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
) {
    /** Computed once at construction (hot path in similarity scoring). */
    val artistIds: Set<String> = primaryArtistIds + featuredArtistIds
}

object GenreVocabulary {
    /** Family name → member keywords (match keys). Used to widen a request such as "electronic". */
    val families: Map<String, Set<String>> = mapOf(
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

class Catalog(tracks: List<CatalogTrack>) {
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

    /**
     * Genres with weights. Tagged genres weigh 1.0. An untagged track inherits its artists' genres
     * at reduced weight, flagged as inferred — so a missing tag never hides a song entirely.
     */
    private val effectiveGenreCache = HashMap<String, Pair<Map<String, Double>, Boolean>>()

    fun effectiveGenres(t: CatalogTrack): Pair<Map<String, Double>, Boolean> = effectiveGenreCache.getOrPut(t.id) { computeEffectiveGenres(t) }

    private fun computeEffectiveGenres(t: CatalogTrack): Pair<Map<String, Double>, Boolean> {
        if (t.genres.isNotEmpty()) return t.genres.associateWith { 1.0 } to false
        val acc = HashMap<String, Double>()
        t.primaryArtistIds.forEach { a -> artistGenres[a]?.forEach { (g, s) -> acc.merge(g, s * 0.6, ::max) } }
        return acc to acc.isNotEmpty()
    }

    companion object {
        fun from(raw: List<RawTrack>, resolution: Resolution, availableIds: Set<String>? = null): Catalog = Catalog(raw.map { r ->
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
            )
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
class TasteProfile(private val catalog: Catalog, events: List<ListeningEvent>, val nowMs: Long, halfLifeDays: Double = 90.0) {
    val stats: Map<String, TrackStats>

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
