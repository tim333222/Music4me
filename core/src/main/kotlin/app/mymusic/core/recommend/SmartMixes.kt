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

    /** Your top tracks of the last 7 days; topped up from 30 days, then from all-time favourites if you listened little. */
    fun weeklyTopHits(limit: Int = 30): List<String> {
        val day = 86_400_000L
        val out = LinkedHashSet<String>()
        taste.topPlayed(taste.nowMs - 7 * day, limit).forEach { out += it.first }
        if (out.size < limit) taste.topPlayed(taste.nowMs - 30 * day, limit).forEach { if (out.size < limit) out += it.first }
        if (out.size < limit / 2) catalog.tracks.filter { it.available && (it.favorite || (it.serverPlayCount ?: 0) > 0) }
            .sortedByDescending { taste.trackAffinity(it) + (it.serverPlayCount ?: 0) / 100.0 }
            .forEach { if (out.size < limit) out += it.id }
        return out.toList()
    }

    /** Loved in the past, not heard for a long time. */
    fun longTimeNoHear() = PlaylistSpec("Long Time No Hear", MixMode.REDISCOVER, maxTracks = 40, familiarity = 0.85, variety = 0.4,
        preferNeglected = true, randomSeed = daySeed / 7)

    /** "Für jetzt": what you usually like at this time of day, in a matching energy. */
    fun forNow(): PlaylistSpec {
        val d = taste.nowDaypart
        val day = java.time.Instant.ofEpochMilli(taste.nowMs).atZone(java.time.ZoneId.systemDefault()).dayOfWeek
        val dayName = listOf("Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag")[day.value - 1]
        return PlaylistSpec(
            title = "Für jetzt · $dayName${d.label}", context = "für jetzt ${d.label}", useDaypart = true, maxTracks = 30, familiarity = 0.6, variety = 0.6,
            energyPreference = if (d == Daypart.NIGHT) EnergyPreference.LOW else EnergyPreference.NONE,
            energyCurve = when (d) { Daypart.MORNING -> EnergyCurve.ASCENDING; Daypart.NIGHT -> EnergyCurve.DESCENDING; else -> EnergyCurve.STEADY },
            randomSeed = daySeed,
        )
    }
}
