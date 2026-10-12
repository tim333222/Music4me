package app.mymusic.core.artist

/** How a person or group relates to a recording. Kept distinct; never collapsed into one "artist" field. */
enum class CreditRole { PRIMARY, FEATURED, REMIXER, ALBUM_ARTIST, COMPOSER, OTHER }

/**
 * Where an association came from, in default priority order (lower ordinal wins).
 * See docs/ARTIST_RESOLUTION.md for the full hierarchy.
 */
enum class EvidenceSource {
    USER_OVERRIDE,
    SERVER_STRUCTURED,
    KNOWN_IDENTITY,
    TRACK_AND_ALBUM_FIELDS,
    CREDIT_PARSE,
    TITLE_PARSE,
    EXTERNAL_METADATA,
    FUZZY_MATCH,
}

enum class AssociationStatus { CONFIRMED, AUTO_ACCEPTED, SUGGESTED }

/** An artist entry as the server reports it (Subsonic getArtists / OpenSubsonic ArtistID3). */
data class ServerArtistRef(
    val id: String?,
    val name: String,
    val musicBrainzId: String? = null,
)

data class Contributor(val role: CreditRole, val artist: ServerArtistRef, val subRole: String? = null)

/** A song exactly as the server described it. Never mutated by the app. */
data class RawTrack(
    val serverId: String,
    val title: String,
    val artistCredit: String?,
    val albumId: String? = null,
    val albumTitle: String? = null,
    val albumArtistCredit: String? = null,
    /** OpenSubsonic `artists` array, when the server provides it. */
    val structuredArtists: List<ServerArtistRef> = emptyList(),
    /** OpenSubsonic `albumArtists` array. */
    val structuredAlbumArtists: List<ServerArtistRef> = emptyList(),
    /** OpenSubsonic `contributors` (composer, remixer, ...). */
    val contributors: List<Contributor> = emptyList(),
    val durationSec: Int? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    val bpm: Int? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val musicBrainzRecordingId: String? = null,
    val starred: Boolean = false,
    val userRating: Int? = null,
    val serverPlayCount: Int? = null,
    val createdAtEpochMs: Long? = null,
)

data class CreditPart(
    val name: String,
    val role: CreditRole,
    val confidence: Double,
    val source: EvidenceSource,
    val note: String? = null,
)

data class ParsedCredit(
    val original: String,
    /** Parts the parser is confident enough to accept automatically. */
    val accepted: List<CreditPart>,
    /** Plausible alternative interpretation (e.g. a split) that needs confirmation. */
    val suggested: List<CreditPart>,
    val versionNotes: List<String>,
)

/**
 * A local correction. Stored in the app database, keyed by stable values (normalized names and
 * server track/artist IDs) so it survives every future synchronization. Never written to files/tags.
 */
sealed interface ArtistOverride {
    /** "These names are the same person/group." [displayName] becomes the canonical display name. */
    data class Merge(val names: Set<String>, val displayName: String) : ArtistOverride

    /** "These server artist entries are different artists even though their names match." */
    data class KeepSeparate(val serverArtistIds: Set<String>) : ArtistOverride

    /** "[alias] is another name for [canonicalName]." */
    data class Alias(val alias: String, val canonicalName: String) : ArtistOverride

    /** "Do not split this credit; it is a single artist." */
    data class NoSplit(val credit: String) : ArtistOverride

    /** "This credit is these artists." Used when the parser could not split correctly. */
    data class ForceSplit(val credit: String, val parts: List<String>) : ArtistOverride

    data class AddTrackArtist(val trackId: String, val artistName: String, val role: CreditRole = CreditRole.PRIMARY) : ArtistOverride

    data class ExcludeTrackArtist(val trackId: String, val artistName: String) : ArtistOverride
}

/** Optional cached external knowledge (e.g. MusicBrainz aliases). The resolver works fully without it. */
interface ExternalArtistKnowledge {
    /** Returns the canonical display name if [name] is a known alias of another artist, else null. */
    fun canonicalNameFor(name: String): String?

    /** True if [name] is a known, independently existing artist. */
    fun isKnownArtist(name: String): Boolean
}
