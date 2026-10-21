package app.mymusic.data.sync

import app.mymusic.core.artist.ArtistResolver
import app.mymusic.core.artist.AssociationStatus
import app.mymusic.core.artist.CreditRole
import app.mymusic.core.artist.OverrideCodec
import app.mymusic.core.artist.ServerArtistRef
import app.mymusic.core.text.TextNormalizer
import app.mymusic.data.db.AlbumArtistEntity
import app.mymusic.data.db.ArtistEntity
import app.mymusic.data.db.ArtistNameEntity
import app.mymusic.data.db.MusicDatabase
import app.mymusic.data.db.SuggestionEntity
import app.mymusic.data.db.TrackArtistEntity
import app.mymusic.data.settings.SyncSummary
import app.mymusic.subsonic.SubsonicClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SyncProgress(val phase: String, val done: Int, val total: Int?)

/**
 * Brings the local catalogue up to date. Incremental by design: unchanged tracks are only "touched",
 * changed ones rewritten, vanished ones marked missing. User data (corrections, history) is never touched.
 */
class LibrarySync(private val db: MusicDatabase, private val client: SubsonicClient?) {
    /** Tracks that already existed and whose file/metadata changed — offline copies of these are refreshed. */
    var changedExistingTrackIds: List<String> = emptyList()
        private set

    suspend fun run(progress: suspend (SyncProgress) -> Unit): SyncSummary {
        val client = client ?: error("Kein Server")
        val generation = System.currentTimeMillis()
        val lib = db.library()

        // 1. Artists (small) — replaced completely.
        progress(SyncProgress("Künstler werden geladen", 0, null))
        val artistsJson = client.call("getArtists").optJSONObject("artists")
        val serverArtists = buildList {
            val idx = artistsJson?.optJSONArray("index")
            if (idx != null) for (i in 0 until idx.length()) {
                val arr = idx.getJSONObject(i).optJSONArray("artist") ?: continue
                for (j in 0 until arr.length()) add(SubsonicMapping.artist(arr.getJSONObject(j)))
            }
        }
        lib.clearServerArtists(); lib.insertServerArtists(serverArtists)

        // 2. Albums, paged.
        var offset = 0
        var albumCount = 0
        while (true) {
            progress(SyncProgress("Alben werden geladen", albumCount, null))
            val page = client.call("getAlbumList2", listOf("type" to "alphabeticalByName", "size" to "$PAGE", "offset" to "$offset"))
                .optJSONObject("albumList2")?.optJSONArray("album")
            if (page == null || page.length() == 0) break
            lib.upsertAlbums((0 until page.length()).map { SubsonicMapping.album(page.getJSONObject(it), generation) })
            albumCount += page.length(); offset += PAGE
            if (page.length() < PAGE) break
        }
        lib.markMissingAlbums(generation)

        // 3. Songs, paged via search3 with an empty query (supported by Navidrome); fallback: album by album.
        val known = lib.trackHashes().associate { it.id to it.contentHash }
        var seen = 0
        var changed = 0
        val changedExisting = mutableListOf<String>()
        suspend fun ingest(songs: List<org.json.JSONObject>) {
            val entities = songs.map { SubsonicMapping.song(it, generation) }
            val (same, diff) = entities.partition { known[it.id] == it.contentHash }
            // Only a changed *file* (not a new star or rating) means the offline copy must be refreshed.
            val existing = diff.filter { known.containsKey(it.id) }
            if (existing.isNotEmpty()) {
                val old = lib.tracksByIds(existing.map { it.id }).associateBy { it.id }
                changedExisting += existing.filter { n ->
                    val o = old[n.id]
                    o != null && (o.sizeBytes != n.sizeBytes || o.suffix != n.suffix || o.bitRate != n.bitRate || o.durationSec != n.durationSec || o.path != n.path)
                }.map { it.id }
            }
            if (diff.isNotEmpty()) lib.upsertTracks(diff)
            same.map { it.id }.chunked(500).forEach { lib.touchTracks(it, generation) }
            seen += entities.size; changed += diff.size
        }
        offset = 0
        while (true) {
            progress(SyncProgress("Titel werden abgeglichen", seen, null))
            val page = client.call("search3", listOf("query" to "", "songCount" to "$PAGE", "songOffset" to "$offset", "artistCount" to "0", "albumCount" to "0"))
                .optJSONObject("searchResult3")?.optJSONArray("song")
            if (page == null || page.length() == 0) break
            ingest((0 until page.length()).map { page.getJSONObject(it) })
            offset += PAGE
            if (page.length() < PAGE) break
        }
        if (seen == 0 && albumCount > 0) {
            val albums = lib.presentAlbums()
            albums.forEachIndexed { i, a ->
                if (i % 20 == 0) progress(SyncProgress("Titel werden albumweise geladen", i, albums.size))
                val songs = client.call("getAlbum", listOf("id" to a.id)).optJSONObject("album")?.optJSONArray("song") ?: return@forEachIndexed
                ingest((0 until songs.length()).map { songs.getJSONObject(it) })
            }
        }
        lib.markMissingTracks(generation)
        val missing = lib.missingTrackCount()
        changedExistingTrackIds = changedExisting

        // 4. Playlists: entries are only re-fetched when the server's "changed" stamp moved.
        progress(SyncProgress("Playlists werden abgeglichen", 0, null))
        val stamps = lib.playlistStamps().associate { it.id to it.changedAt }
        val pls = client.call("getPlaylists").optJSONObject("playlists")?.optJSONArray("playlist")
        if (pls != null) for (i in 0 until pls.length()) {
            val p = SubsonicMapping.playlist(pls.getJSONObject(i), generation)
            lib.upsertPlaylists(listOf(p))
            if (!stamps.containsKey(p.id) || stamps[p.id] != p.changedAt) {
                val entries = client.call("getPlaylist", listOf("id" to p.id)).optJSONObject("playlist")?.optJSONArray("entry")
                val rows = if (entries == null) emptyList() else (0 until entries.length()).mapNotNull { idx ->
                    entries.optJSONObject(idx)?.optString("id")?.takeIf { it.isNotEmpty() }?.let { app.mymusic.data.db.PlaylistEntryEntity(p.id, idx, it) }
                }
                lib.replacePlaylistEntries(p.id, rows)
            }
        }
        lib.markMissingPlaylists(generation)

        // 5. Artist intelligence over the whole library (CPU-bound, off the main thread).
        progress(SyncProgress("Künstler werden erkannt", 0, null))
        val (artistCount, suggestionCount) = resolveArtists(serverArtists.map { ServerArtistRef(it.id, it.name, it.musicBrainzId) })

        return SyncSummary(System.currentTimeMillis(), seen, changed, missing, artistCount, suggestionCount)
    }

    /** Re-runs the resolver from stored data and current user corrections (also used after a correction). */
    suspend fun resolveArtists(serverArtists: List<ServerArtistRef>? = null): Pair<Int, Int> = withContext(Dispatchers.Default) {
        val lib = db.library()
        // The app's own corrections (identified songs) win over poor server tags — also after the server changed something.
        runCatching { db.trackMeta().matched().forEach { m -> lib.applyMeta(m.trackId, m.title, m.artist, m.album, m.year) } }
        runCatching { lib.hideDeleted() } // songs you deleted stay deleted, even if the old server still lists them
        val albums = lib.presentAlbums().associateBy { it.id }
        val present = lib.presentTracks()
        val coverByTrack = present.associate { it.id to it.coverArt }
        val serverCover = lib.serverArtists().associate { it.id to it.coverArt }
        val localPlays = db.user().playsPerTrack().associate { it.trackId to it.plays }
        val trackById = present.associateBy { it.id }
        fun trackScore(id: String): Int {
            val t = trackById[id] ?: return 0
            return (t.playCount ?: 0) + (localPlays[id] ?: 0) * 3 + (if (t.starred) 10 else 0) + (t.userRating ?: 0) * 3
        }
        val raw = present.map { SubsonicMapping.toRaw(it, it.albumId?.let { id -> albums[id]?.artistCredit }) }
        val artists = serverArtists ?: lib.serverArtists().map { ServerArtistRef(it.id, it.name, it.musicBrainzId) }
        val overrides = db.user().overrides().mapNotNull { OverrideCodec.decode(it.payload) }
        val r = ArtistResolver().resolve(raw, artists, overrides)

        val visible = setOf(AssociationStatus.CONFIRMED, AssociationStatus.AUTO_ACCEPTED)
        val byArtist = r.trackLinks.filter { it.status in visible }.groupBy { it.artistId }
        val albumsByArtist = r.albumLinks.groupBy { it.artistId }
        val artistRows = r.artists.values.map { a ->
            val links = byArtist[a.id].orEmpty()
            ArtistEntity(
                id = a.id, displayName = a.displayName, sortKey = sortKey(a.displayName), musicBrainzId = a.musicBrainzId,
                primaryCount = links.count { it.role == CreditRole.PRIMARY },
                featuredCount = links.count { it.role == CreditRole.FEATURED },
                remixCount = links.count { it.role == CreditRole.REMIXER },
                albumCount = albumsByArtist[a.id].orEmpty().size,
                coverArt = a.serverArtistIds.firstNotNullOfOrNull { serverCover[it] }
                    ?: (links.filter { it.role == CreditRole.PRIMARY }.ifEmpty { links })
                        .mapNotNull { coverByTrack[it.trackId] }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key,
                popularity = links.sumOf { l -> if (l.role == CreditRole.FEATURED) trackScore(l.trackId) / 2 else if (l.role == CreditRole.PRIMARY) trackScore(l.trackId) else 0 },
            )
        }
        val names = r.artists.values.flatMap { a -> a.names.map { n -> ArtistNameEntity(a.id, TextNormalizer.matchKey(n), n) } }.distinctBy { it.artistId to it.nameKey }
        val trackRows = r.trackLinks.map { TrackArtistEntity(it.trackId, it.artistId, it.role.name, it.originalCredit, it.parsedName, it.source.name, it.confidence, it.status.name) }
        val albumRows = r.albumLinks.map { AlbumArtistEntity(it.albumId, it.artistId, it.originalCredit, it.source.name, it.confidence) }
        val suggestionRows = r.suggestions.map { SuggestionEntity(kind = it.kind.name, artistIds = it.artistIds.joinToString(","), trackIds = it.trackIds.take(50).joinToString(","), description = it.description, confidence = it.confidence) }
        db.derived().replaceAll(artistRows, names, trackRows, albumRows, suggestionRows)
        artistRows.count { it.primaryCount + it.featuredCount + it.remixCount + it.albumCount > 0 } to suggestionRows.size
    }

    companion object {
        const val PAGE = 500
        /** Bump when derived data must be recomputed after an app update (no network needed). */
        const val DERIVED_VERSION = 2

        private val articles = listOf("the ", "die ", "der ", "das ", "les ", "los ", "las ", "el ", "la ", "le ")

        /** Record-shop order: leading articles ignored, accents folded, numbers and symbols after Z. */
        fun sortKey(name: String): String {
            val cleaned = TextNormalizer.clean(name)
            val lower = cleaned.lowercase()
            val base = articles.firstOrNull { lower.startsWith(it) && lower.length > it.length + 1 }?.let { cleaned.substring(it.length) } ?: cleaned
            val key = TextNormalizer.matchKey(base)
            return if (key.firstOrNull()?.let { it in 'a'..'z' } == true) key else "~$key"
        }
    }
}
