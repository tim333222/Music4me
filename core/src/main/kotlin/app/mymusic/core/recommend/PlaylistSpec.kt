package app.mymusic.core.recommend

import app.mymusic.core.catalog.VersionTag

enum class MixMode {
    GENERAL, ARTIST_RADIO, TRACK_RADIO, REDISCOVER, FORGOTTEN_GEMS, DEEP_CUTS, DAILY, SURPRISE,
    COLLABORATIONS, REMIXES, FLOW,
}

enum class EnergyCurve { NONE, ASCENDING, DESCENDING, STEADY }
enum class EnergyPreference { NONE, HIGH, LOW }

/**
 * A structured, editable description of a playlist. Produced by smart-mix presets, the local intent
 * parser, or a validated AI draft; consumed by [PlaylistEngine]. Persisted as a dynamic playlist
 * definition (regenerated over time) or used once to produce a saved snapshot.
 */
data class PlaylistSpec(
    val title: String,
    val mode: MixMode = MixMode.GENERAL,
    val seedTrackIds: List<String> = emptyList(),
    val seedArtistIds: List<String> = emptyList(),
    /** Only tracks credited (primary or featured) to these artists. */
    val artistIds: Set<String> = emptySet(),
    /** Requested genres with relative weights. */
    val genreWeights: Map<String, Double> = emptyMap(),
    /** If true, [genreWeights] are hard shares of the playlist duration (e.g. 70/30). */
    val genreQuotas: Boolean = false,
    val yearRange: IntRange? = null,
    val targetDurationSec: Int? = null,
    val maxTracks: Int = 40,
    val excludeArtistIds: Set<String> = emptySet(),
    val excludeTrackIds: Set<String> = emptySet(),
    val excludePlayedWithinMs: Long? = null,
    val pinnedTrackIds: List<String> = emptyList(),
    /** 0 = discoveries, 1 = familiar favourites. */
    val familiarity: Double = 0.5,
    /** 0 = only the best matches, 1 = wide variety. */
    val variety: Double = 0.5,
    val energyCurve: EnergyCurve = EnergyCurve.NONE,
    val energyPreference: EnergyPreference = EnergyPreference.NONE,
    val excludeSeedArtists: Boolean = false,
    /** Favour tracks that were loved in the past but have not been played recently. */
    val preferNeglected: Boolean = false,
    val requireVersionTags: Set<VersionTag> = emptySet(),
    val baseTitleKey: String? = null,
    /** Per-artist weight adjustments from "more X / less Y" (multiplier, 0 excludes). */
    val artistBoosts: Map<String, Double> = emptyMap(),
    /** Words that must appear in title, album or genre (e.g. "christmas", "weihnacht"). */
    val keywords: Set<String> = emptySet(),
    /** Favour what is popular in *your* library (server plays, your listens, favourites). */
    val preferPopular: Boolean = false,
    /** "de" / "en": only tracks whose language is (estimated to be) that one. */
    val language: String? = null,
    /** "ohne Trap", "kein Schlager": genres that must not appear. */
    val excludeGenres: Set<String> = emptySet(),
    /** "nichts Englisches": languages that must not appear. */
    val excludeLanguages: Set<String> = emptySet(),
    /** Soft wish: these genres are favoured, others still allowed (unlike [genreWeights], which filters). */
    val preferGenres: Set<String> = emptySet(),
    /**
     * Upper energy limit for mood mixes (sleep 0.32, relax 0.45, focus 0.5). Only songs whose calm is known take part —
     * a song nobody knows anything about never ends up in a sleep mix.
     */
    val maxEnergy: Double? = null,
    /** Only artists from these countries (ISO codes, e.g. "CH"), known from MusicBrainz. */
    val countries: Set<String> = emptySet(),
    /** Theme of the mix ("Fokus", "Regentag") — your ratings are learned per theme. */
    val context: String? = null,
    /** Favour what you usually listen to at this time of day. */
    val useDaypart: Boolean = false,
    val genreBoosts: Map<String, Double> = emptyMap(),
    val randomSeed: Long = 0,
)

data class GeneratedPlaylist(
    val spec: PlaylistSpec,
    val trackIds: List<String>,
    val totalDurationSec: Int,
    /** What was actually applied, in plain language. Built from the spec and the result, never boilerplate. */
    val explanation: List<String>,
    val trackReasons: Map<String, List<String>>,
    val warnings: List<String>,
)

/** "More variety", "more familiar", "less of artist X" ... as pure spec transformations. */
object SpecAdjustments {
    fun moreVariety(s: PlaylistSpec) = s.copy(variety = (s.variety + 0.25).coerceAtMost(1.0), randomSeed = s.randomSeed + 1)
    fun moreFamiliar(s: PlaylistSpec) = s.copy(familiarity = (s.familiarity + 0.25).coerceAtMost(1.0), randomSeed = s.randomSeed + 1)
    fun moreDiscovery(s: PlaylistSpec) = s.copy(familiarity = (s.familiarity - 0.25).coerceAtLeast(0.0), randomSeed = s.randomSeed + 1)
    fun regenerate(s: PlaylistSpec) = s.copy(randomSeed = s.randomSeed + 1)
    /** "Ruhiger": lower ceiling, calm songs first. */
    fun calmer(s: PlaylistSpec) = s.copy(energyPreference = EnergyPreference.LOW, maxEnergy = ((s.maxEnergy ?: 0.7) - 0.15).coerceAtLeast(0.25), randomSeed = s.randomSeed + 1)
    /** "Mehr Energie": no ceiling, lively songs first. */
    fun livelier(s: PlaylistSpec) = s.copy(energyPreference = EnergyPreference.HIGH, maxEnergy = null, randomSeed = s.randomSeed + 1)
    /** "Ganz andere Songs": same idea, none of the songs you just saw. */
    fun freshSongs(s: PlaylistSpec, shown: Collection<String>) = s.copy(excludeTrackIds = s.excludeTrackIds + shown, variety = (s.variety + 0.15).coerceAtMost(1.0), randomSeed = s.randomSeed + 1)
    fun boostArtist(s: PlaylistSpec, artistId: String, factor: Double) = s.copy(artistBoosts = s.artistBoosts + (artistId to (s.artistBoosts[artistId] ?: 1.0) * factor))
    fun boostGenre(s: PlaylistSpec, genre: String, factor: Double) = s.copy(genreBoosts = s.genreBoosts + (genre to (s.genreBoosts[genre] ?: 1.0) * factor))
    fun excludeArtist(s: PlaylistSpec, artistId: String) = s.copy(excludeArtistIds = s.excludeArtistIds + artistId)
    fun excludeTrack(s: PlaylistSpec, trackId: String) = s.copy(excludeTrackIds = s.excludeTrackIds + trackId, pinnedTrackIds = s.pinnedTrackIds - trackId)
    fun pin(s: PlaylistSpec, trackId: String) = s.copy(pinnedTrackIds = (s.pinnedTrackIds + trackId).distinct())
    fun limitDuration(s: PlaylistSpec, seconds: Int) = s.copy(targetDurationSec = seconds)
    fun excludeRecent(s: PlaylistSpec, windowMs: Long) = s.copy(excludePlayedWithinMs = windowMs)
}
