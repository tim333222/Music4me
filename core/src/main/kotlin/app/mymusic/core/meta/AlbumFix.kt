package app.mymusic.core.meta

import app.mymusic.core.text.TextNormalizer

/** What changes for one song (null = stays as it is). */
data class TrackFix(
    val trackId: String,
    val recordingId: String,
    val title: String?,
    val artist: String?,
    val trackNo: Int?,
    val disc: Int?,
    val oldTitle: String,
    val oldArtist: String?,
    val oldTrackNo: Int?,
    val oldDisc: Int?,
) {
    val changes: Boolean get() = title != null || artist != null || trackNo != null || disc != null
}

/** A complete, checked correction for one album — shown to you before anything changes. */
data class AlbumFix(
    val releaseId: String,
    val groupId: String?,
    val album: String,
    val albumArtist: String,
    val year: Int?,
    val genres: List<String>,
    val tracks: List<TrackFix>,
    val missing: List<ReleaseTrack>,
    val extraIds: List<String>,
    val confidence: Double,
    val sure: Boolean,
    val oldAlbum: String,
    val oldAlbumArtist: String?,
    val oldYear: Int?,
) {
    val albumChanged: Boolean get() = differs(oldAlbum, album)
    val artistChanged: Boolean get() = oldAlbumArtist == null || TextNormalizer.matchKey(oldAlbumArtist) != TextNormalizer.matchKey(albumArtist)
    val yearChanged: Boolean get() = year != null && year != oldYear
    /** Number of individual corrections (album title, artist, year and each changed song). */
    val changeCount: Int get() = listOf(albumChanged, artistChanged, yearChanged).count { it } + tracks.count { it.changes }

    companion object {
        private fun typographic(s: String) = s.replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"')
            .replace('–', '-').replace('—', '-').replace('…', '.').replace(Regex("\\s+"), " ").trim()
        fun differs(a: String?, b: String?): Boolean = a == null || b == null || typographic(a) != typographic(b)
    }
}

object AlbumFixer {
    private val variousNames = setOf("variousartists", "various", "va", "verschiedeneinterpreten", "diverse")

    /**
     * Builds the correction from a track-list match. [keepArtists]: for classical albums the song artist stays
     * as you have it (MusicBrainz names the composer there; your files usually name the performers).
     */
    fun propose(r: TracklistMatcher.Result, oldAlbum: String, oldAlbumArtist: String?, oldYear: Int?, keepArtists: Boolean): AlbumFix {
        val rel = r.release
        val albumArtist = if (TextNormalizer.matchKey(rel.artistCredit) in variousNames) "Verschiedene Interpreten" else rel.artistCredit
        val tracks = r.pairs.map { p ->
            val l = p.local; val t = p.track
            val artistDiffers = l.artist == null || ReleaseMatcher.isPlaceholderArtist(l.artist) ||
                TextNormalizer.matchKey(l.artist) != TextNormalizer.matchKey(t.artistCredit)
            TrackFix(
                trackId = l.id, recordingId = t.recordingId,
                title = t.title.takeIf { AlbumFix.differs(l.title, it) },
                artist = t.artistCredit.takeIf { !keepArtists && artistDiffers && it.isNotBlank() },
                trackNo = t.position.takeIf { it != l.trackNumber },
                disc = t.disc.takeIf { (l.discNumber ?: 1) != it || (rel.discCount > 1 && l.discNumber == null) },
                oldTitle = l.title, oldArtist = l.artist, oldTrackNo = l.trackNumber, oldDisc = l.discNumber,
            )
        }
        return AlbumFix(rel.id, rel.groupId, rel.title, albumArtist, rel.year, rel.genres, tracks, r.missing, r.extra.map { it.id },
            r.confidence, r.sure, oldAlbum, oldAlbumArtist, oldYear)
    }
}
