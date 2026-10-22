package app.mymusic.playback

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.session.MediaConstants
import app.mymusic.AppContainer
import app.mymusic.core.recommend.IntentContext
import app.mymusic.core.recommend.IntentKind
import app.mymusic.core.recommend.PlaylistSpec
import app.mymusic.core.recommend.SmartMixes
import app.mymusic.data.db.TrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The library as Android Auto (and other media browsers) sees it. Kept shallow and short for safe in-car
 * use: four tabs, large lists paged from the database, every collection directly playable.
 *
 * Media IDs: folders ("home", "recent", …), collections ("album:ID", "playlist:ID", "artist:ID", "mix:NAME"),
 * tracks inside a collection ("t:CONTEXT|TRACKID", so tapping one plays the whole collection from there).
 * Items that actually get played always carry the plain track ID.
 */
@OptIn(UnstableApi::class)
class AutoLibrary(private val container: AppContainer) {

    private data class Preset(val id: String, val title: String, val subtitle: String, val spec: (SmartMixes) -> PlaylistSpec)

    private val presets = listOf(
        Preset("fornow", "Für jetzt", "Was du um diese Zeit gern hörst") { it.forNow() },
        Preset("daily1", "Daily Mix 1", "Deine Favoriten & Verwandtes") { it.dailyMix(0) },
        Preset("daily2", "Daily Mix 2", "Noch mehr von dir") { it.dailyMix(1) },
        Preset("rediscover", "Wiederentdecken", "Früher geliebt, lange nicht gehört") { it.rediscover() },
        Preset("flow", "Flow 60", "Eine Stunde ohne Brüche") { it.flowMix(60) },
        Preset("gems", "Vergessene Perlen", "Kaum gehört – mit gutem Grund") { it.forgottenGems() },
        Preset("surprise", "Überrasch mich", "Vertraut trifft Neues") { it.surpriseMe() },
        Preset("deepcuts", "Deep Cuts", "Abseits der Hits") { it.deepCuts() },
    )

    fun root(): MediaItem = folder(ROOT, "MyMusic", browsableStyle = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)

    suspend fun children(parentId: String, page: Int, pageSize: Int): List<MediaItem> {
        val limit = pageSize.coerceIn(1, 500)
        val offset = (page.coerceAtLeast(0)) * limit
        fun <T> List<T>.page() = drop(offset).take(limit)
        val db = container.db
        return when {
            parentId == ROOT -> listOf(
                folder(HOME, "Für dich", browsableStyle = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM, playableStyle = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM),
                folder(PLAYLISTS, "Playlists", browsableStyle = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM),
                folder(ARTISTS, "Künstler"),
                folder(ALBUMS, "Alben", browsableStyle = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM),
            ).page()
            parentId == HOME -> (presets.take(1).map { p -> playableCollection("mix:${p.id}", p.title, p.subtitle, null).group("Für jetzt") } +
                playableCollection(LIKED, "Lieblingssongs", "Alles mit ♥", null).group("Deine Musik") +
                presets.drop(1).map { p -> playableCollection("mix:${p.id}", p.title, p.subtitle, null).group("Deine Mixe") } +
                folder(RECENT, "Zuletzt gehört").group("Mehr") + folder(OFFLINE, "Offline auf dem Gerät").group("Mehr") + folder(PODCASTS, "Podcasts").group("Mehr")).page()
            parentId == PODCASTS -> (listOf(folder(NEW_EPISODES, "Neue Folgen")) + db.podcasts().allPodcasts().sortedBy { it.title.lowercase() }.map { p ->
                MediaItem.Builder().setMediaId("podcast:${p.id}").setMediaMetadata(
                    MediaMetadata.Builder().setTitle(p.title).setArtist(p.author).setSubtitle(p.author)
                        .setIsBrowsable(true).setIsPlayable(false).setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST)
                        .apply { p.imageUrl?.let { setArtworkUri(AppContainer.urlContentUri(it)) } }.build()
                ).build()
            }).page()
            // Episodes are playable directly; the service continues where you stopped.
            parentId == NEW_EPISODES -> db.podcasts().newEpisodesOnce(50).map(container.podcasts::mediaItem).page()
            parentId.startsWith("podcast:") -> db.podcasts().episodesOnce(parentId.removePrefix("podcast:"), 300).map(container.podcasts::mediaItem).page()
            parentId == RECENT -> db.user().recentlyPlayedOnce(100).map { browseTrack(it, RECENT) }.page()
            parentId == OFFLINE -> offlineTracks().map { browseTrack(it, OFFLINE) }.page()
            parentId == PLAYLISTS -> db.library().allPlaylists().sortedBy { it.name.lowercase() }
                .map { browsableCollection("playlist:${it.id}", it.name, it.songCount?.let { n -> "$n Titel" }, it.coverArt) }.page()
            parentId == ARTISTS -> db.derived().artistsPage(limit, offset)
                .map { browsableCollection("artist:${it.id}", it.displayName, "${it.primaryCount + it.featuredCount} Titel", it.coverArt) }
            parentId == ALBUMS -> db.albums().albumsPage(limit, offset)
                .map { browsableCollection("album:${it.id}", it.name, it.artistCredit, it.coverArt) }
            parentId.startsWith("album:") || parentId.startsWith("playlist:") || parentId.startsWith("artist:") ->
                tracksOf(parentId).map { browseTrack(it, parentId) }.page()
            else -> emptyList()
        }
    }

    suspend fun item(mediaId: String): MediaItem? = when {
        mediaId == ROOT -> root()
        mediaId.startsWith("t:") -> container.db.library().tracksByIds(listOf(mediaId.substringAfter('|'))).firstOrNull()?.let { browseTrack(it, mediaId.substringAfter("t:").substringBefore('|')) }
        mediaId.startsWith("album:") -> container.db.albums().albumOnce(mediaId.substringAfter(':'))?.let { browsableCollection(mediaId, it.name, it.artistCredit, it.coverArt) }
        mediaId.startsWith("playlist:") -> container.db.library().playlistOnce(mediaId.substringAfter(':'))?.let { browsableCollection(mediaId, it.name, null, it.coverArt) }
        mediaId.startsWith("artist:") -> container.db.derived().artistOnce(mediaId.substringAfter(':'))?.let { browsableCollection(mediaId, it.displayName, null, it.coverArt) }
        else -> null
    }

    /** A tapped/played ID → the tracks to play and where to start. Null if the ID is a plain track ID. */
    suspend fun expand(mediaId: String): Pair<List<MediaItem>, Int>? {
        if (mediaId.startsWith("t:")) {
            val context = mediaId.removePrefix("t:").substringBefore('|')
            val trackId = mediaId.substringAfter('|')
            val tracks = if (context.isEmpty()) container.db.library().tracksByIds(listOf(trackId)) else tracksOf(context)
            val index = tracks.indexOfFirst { it.id == trackId }.coerceAtLeast(0)
            return tracks.map(MediaItems::fromTrack) to index
        }
        if (mediaId.startsWith("mix:") || mediaId == RECENT || mediaId == OFFLINE || mediaId == LIKED ||
            mediaId.startsWith("album:") || mediaId.startsWith("playlist:") || mediaId.startsWith("artist:") || mediaId.startsWith("search:")
        ) return tracksOf(mediaId).map(MediaItems::fromTrack) to 0
        return null
    }

    /** "Hey Google, spiel … auf MyMusic": the sentence goes to the DJ; unknown things fall back to search. */
    suspend fun voice(query: String): List<MediaItem> {
        val brain = container.brain
        val b = brain.get()
        val tracks = withContext(Dispatchers.Default) {
            val r = if (query.isBlank()) null else b.library.parser.parse(query, IntentContext(System.currentTimeMillis()))
            when {
                query.isBlank() -> b.engine.generate(b.mixes.dailyMix(0)).trackIds
                r?.kind == IntentKind.PLAYLIST && r.spec != null -> b.engine.generate(r.spec!!).trackIds
                else -> b.library.search.search(query, 50).tracks.map { it.id }
            }
        }.ifEmpty { withContext(Dispatchers.Default) { b.engine.generate(b.mixes.dailyMix(0)).trackIds } }
        return brain.tracksInOrder(tracks).map(MediaItems::fromTrack)
    }

    suspend fun search(query: String): List<MediaItem> {
        val b = container.brain.get()
        val r = withContext(Dispatchers.Default) { b.library.search.search(query, 10) }
        val artists = r.artists.mapNotNull { b.library.artists[it.id] }.map { browsableCollection("artist:${it.id}", it.displayName, "Künstler", it.coverArt) }
        val albums = container.db.albums().albumsByIds(r.albums.map { it.id }).map { browsableCollection("album:${it.id}", it.name, it.artistCredit, it.coverArt) }
        val tracks = container.brain.tracksInOrder(r.tracks.take(30).map { it.id }).map { browseTrack(it, "search:$query") }
        return artists + albums + tracks
    }

    private suspend fun tracksOf(context: String): List<TrackEntity> {
        val db = container.db
        return when {
            context.startsWith("album:") -> db.albums().albumTracksOnce(context.substringAfter(':'))
            context.startsWith("playlist:") -> db.library().playlistTracksOnce(context.substringAfter(':'))
            context.startsWith("artist:") -> db.derived().tracksForArtistOnce(context.substringAfter(':')).map { it.track }.distinctBy { it.id }
            context == RECENT -> db.user().recentlyPlayedOnce(100)
            context == OFFLINE -> offlineTracks()
            context.startsWith("search:") -> {
                val b = container.brain.get()
                val ids = withContext(Dispatchers.Default) { b.library.search.search(context.substringAfter(':'), 50).tracks.map { it.id } }
                container.brain.tracksInOrder(ids)
            }
            context == LIKED -> container.db.library().starredTracksOnce()
            context.startsWith("mix:") -> {
                val preset = presets.firstOrNull { it.id == context.substringAfter(':') } ?: return emptyList()
                val b = container.brain.get()
                val ids = withContext(Dispatchers.Default) { b.engine.generate(preset.spec(b.mixes)).trackIds }
                container.brain.tracksInOrder(ids)
            }
            else -> emptyList()
        }
    }

    private suspend fun offlineTracks(): List<TrackEntity> {
        val manager = container.downloads.manager()
        val ids = withContext(Dispatchers.IO) {
            val out = ArrayList<String>()
            manager.downloadIndex.getDownloads(Download.STATE_COMPLETED).use { c -> while (c.moveToNext()) out += c.download.request.id }
            out
        }
        return container.brain.tracksInOrder(ids).sortedBy { it.title.lowercase() }
    }

    // ---------------------------------------------------------------- item builders

    /** Android Auto shows items with the same group title under one heading ("Deine Mixe", "Mehr" …). */
    private fun MediaItem.group(title: String): MediaItem = buildUpon().setMediaMetadata(
        mediaMetadata.buildUpon().setExtras(Bundle(mediaMetadata.extras ?: Bundle()).apply {
            putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, title)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM) // songs inside: a clear list
        }).build()
    ).build()

    private fun folder(id: String, title: String, browsableStyle: Int? = null, playableStyle: Int? = null): MediaItem {
        val extras = Bundle().apply {
            browsableStyle?.let { putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, it) }
            playableStyle?.let { putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, it) }
        }
        return MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).setExtras(extras).build()
        ).build()
    }

    private fun browsableCollection(id: String, title: String, subtitle: String?, coverArt: String?): MediaItem =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setArtist(subtitle)
                .setExtras(Bundle().apply { putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM) })
                .setIsBrowsable(true).setIsPlayable(true)
                .setMediaType(
                    when {
                        id.startsWith("album:") -> MediaMetadata.MEDIA_TYPE_ALBUM
                        id.startsWith("artist:") -> MediaMetadata.MEDIA_TYPE_ARTIST
                        else -> MediaMetadata.MEDIA_TYPE_PLAYLIST
                    }
                )
                .apply { coverArt?.let { setArtworkUri(AppContainer.coverContentUri(it, 300)) } }
                .build()
        ).build()

    private fun playableCollection(id: String, title: String, subtitle: String?, coverArt: String?): MediaItem =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setArtist(subtitle)
                .setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                .apply { coverArt?.let { setArtworkUri(AppContainer.coverContentUri(it, 300)) } }
                .build()
        ).build()

    private fun browseTrack(t: TrackEntity, context: String): MediaItem =
        MediaItems.fromTrack(t).buildUpon().setMediaId("t:$context|${t.id}").build()

    companion object {
        const val ROOT = "root"
        const val HOME = "home"
        const val RECENT = "recent"
        const val PODCASTS = "podcasts"
        const val LIKED = "liked"
        const val NEW_EPISODES = "podcasts-new"
        const val OFFLINE = "offline"
        const val PLAYLISTS = "playlists"
        const val ARTISTS = "artists"
        const val ALBUMS = "albums"
    }
}
