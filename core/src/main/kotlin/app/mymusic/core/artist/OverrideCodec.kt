package app.mymusic.core.artist

/**
 * Stable, line-based encoding of [ArtistOverride]s. The Room layer stores one row per override
 * (type + payload); this codec is the single place that defines the payload format so that
 * corrections survive app restarts, upgrades and full re-syncs.
 */
object OverrideCodec {
    private const val SEP = '\u001F' // unit separator: cannot appear in normal tag text

    fun encode(o: ArtistOverride): String = when (o) {
        is ArtistOverride.Merge -> listOf("merge", o.displayName) + o.names.sorted()
        is ArtistOverride.KeepSeparate -> listOf("keep_separate") + o.serverArtistIds.sorted()
        is ArtistOverride.Alias -> listOf("alias", o.alias, o.canonicalName)
        is ArtistOverride.NoSplit -> listOf("no_split", o.credit)
        is ArtistOverride.ForceSplit -> listOf("force_split", o.credit) + o.parts
        is ArtistOverride.AddTrackArtist -> listOf("add_track_artist", o.trackId, o.artistName, o.role.name)
        is ArtistOverride.ExcludeTrackArtist -> listOf("exclude_track_artist", o.trackId, o.artistName)
    }.joinToString(SEP.toString())

    fun decode(s: String): ArtistOverride? {
        val f = s.split(SEP)
        return runCatching {
            when (f[0]) {
                "merge" -> ArtistOverride.Merge(f.drop(2).toSet(), f[1])
                "keep_separate" -> ArtistOverride.KeepSeparate(f.drop(1).toSet())
                "alias" -> ArtistOverride.Alias(f[1], f[2])
                "no_split" -> ArtistOverride.NoSplit(f[1])
                "force_split" -> ArtistOverride.ForceSplit(f[1], f.drop(2))
                "add_track_artist" -> ArtistOverride.AddTrackArtist(f[1], f[2], CreditRole.valueOf(f[3]))
                "exclude_track_artist" -> ArtistOverride.ExcludeTrackArtist(f[1], f[2])
                else -> null
            }
        }.getOrNull() // An unknown/corrupt row is skipped rather than crashing the sync.
    }
}
