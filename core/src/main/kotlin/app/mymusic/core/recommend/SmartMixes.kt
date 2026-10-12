package app.mymusic.core.recommend

/**
 * Smart-mix definitions. Each is a [PlaylistSpec] (a dynamic playlist definition): saving one
 * stores the spec and regenerates it over time; "save snapshot" stores the resulting track IDs.
 * Seeds change daily so mixes evolve without being random.
 */
class SmartMixes(private val taste: TasteProfile, private val catalog: Catalog) {
    private val daySeed get() = taste.nowMs / 86_400_000L

    fun dailyMix(index: Int = 0): PlaylistSpec {
        val top = taste.topArtists(12)
        val group = top.drop(index * 4).take(4).ifEmpty { top.take(4) }
        return PlaylistSpec(
            title = "Daily Mix ${index + 1}", mode = MixMode.DAILY, seedArtistIds = group, maxTracks = 30,
            familiarity = 0.55, variety = 0.6, excludePlayedWithinMs = 86_400_000L, randomSeed = daySeed * 31 + index,
        )
    }

    fun rediscover() = PlaylistSpec("Wiederentdecken", MixMode.REDISCOVER, maxTracks = 30, familiarity = 0.8, preferNeglected = true, randomSeed = daySeed)
    fun forgottenGems() = PlaylistSpec("Vergessene Perlen", MixMode.FORGOTTEN_GEMS, maxTracks = 30, familiarity = 0.2, variety = 0.6, randomSeed = daySeed)
    fun deepCuts() = PlaylistSpec("Deep Cuts", MixMode.DEEP_CUTS, maxTracks = 30, familiarity = 0.2, randomSeed = daySeed)
    fun surpriseMe() = PlaylistSpec("Überrasch mich", MixMode.SURPRISE, maxTracks = 30, familiarity = 0.4, variety = 0.95, randomSeed = System.nanoTime())
    fun artistRadio(artistId: String) = PlaylistSpec("Künstler-Radio", MixMode.ARTIST_RADIO, seedArtistIds = listOf(artistId), maxTracks = 50, familiarity = 0.5, variety = 0.5, randomSeed = daySeed)
    fun trackRadio(trackId: String) = PlaylistSpec("Titel-Radio", MixMode.TRACK_RADIO, seedTrackIds = listOf(trackId), pinnedTrackIds = listOf(trackId), maxTracks = 50, variety = 0.4, energyCurve = EnergyCurve.STEADY, randomSeed = daySeed)
    fun collaborations(artistId: String) = PlaylistSpec("Kollaborationen", MixMode.COLLABORATIONS, seedArtistIds = listOf(artistId), maxTracks = 200, variety = 0.2)
    fun flowMix(minutes: Int = 60) = PlaylistSpec("Flow-Mix", MixMode.FLOW, seedArtistIds = taste.topArtists(6), targetDurationSec = minutes * 60, energyCurve = EnergyCurve.STEADY, familiarity = 0.6, randomSeed = daySeed)
    fun remixesOf(trackId: String): PlaylistSpec? {
        val t = catalog.byId[trackId] ?: return null
        // Same base title AND a shared artist, so unrelated songs that share a title are not included.
        return PlaylistSpec("Remixe von ${t.title}", MixMode.REMIXES, baseTitleKey = t.baseTitleKey, artistIds = t.primaryArtistIds,
            requireVersionTags = setOf(app.mymusic.core.catalog.VersionTag.REMIX), excludeTrackIds = setOf(trackId), maxTracks = 100, variety = 0.0)
    }
}
