@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.mymusic.ui.library

import app.mymusic.util.safeFlow
import app.mymusic.musicbrainz.FastSources
import app.mymusic.sync.NetPolicy
import app.mymusic.sync.HubSyncWorker
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import app.mymusic.download.MusicDownloadService
import app.mymusic.sync.HubSync
import app.mymusic.data.db.DeletedTrackEntity
import app.mymusic.data.db.TrackFile
import app.mymusic.data.db.TrackMetaEntity
import app.mymusic.core.meta.TrackIdentifier
import app.mymusic.core.meta.ReleaseMatcher
import app.mymusic.subsonic.SubsonicClient
import app.mymusic.musicbrainz.MusicBrainz
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.mymusic.MyMusicApp
import app.mymusic.core.text.TextNormalizer
import app.mymusic.data.db.ArtistEntity
import app.mymusic.data.db.ArtistTrackRow
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.OfflineRuleEntity
import app.mymusic.data.db.PlaylistEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.data.settings.SyncSummary
import app.mymusic.download.DownloadSnapshot
import app.mymusic.download.OfflineManager
import app.mymusic.backup.AutoBackupWorker
import app.mymusic.podcast.PodcastRefreshWorker
import app.mymusic.musicbrainz.AlbumCheckWorker
import app.mymusic.data.sync.LibrarySync
import app.mymusic.data.sync.SyncWorker
import app.mymusic.data.sync.WeeklyPlaylistsWorker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.async

data class SyncUi(val running: Boolean, val phase: String?, val done: Int?, val error: String?, val details: String?)

class LibraryViewModel(private val app: Application) : AndroidViewModel(app) {
    private val container = (app as MyMusicApp).container

    val query = MutableStateFlow("")

    enum class ArtistSort { AZ, POPULAR, TRACKS }
    val artistSort = MutableStateFlow(ArtistSort.AZ)
    val mainArtistsOnly = MutableStateFlow(true)
    val rebuilding = MutableStateFlow(false)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val artists: StateFlow<List<ArtistEntity>> = combine(
        combine(artistSort, mainArtistsOnly) { sort, main -> sort to main }.flatMapLatest { (sort, main) ->
            when (sort) {
                ArtistSort.AZ -> container.db.derived().artistsByName(main)
                ArtistSort.POPULAR -> container.db.derived().artistsByPopularity(main)
                ArtistSort.TRACKS -> container.db.derived().artistsByTrackCount(main)
            }
        },
        query,
        container.world.onlyClassicalArtists,
    ) { all, q, classical ->
        // Composers and orchestras live in the "Klassik" tab.
        val list = all.filter { it.id !in classical }
        val key = TextNormalizer.matchKey(q)
        if (q.isBlank()) list else list.filter { TextNormalizer.matchKey(it.displayName).contains(key) }
    }.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun topTracks(artistId: String): Flow<List<TrackEntity>> = container.db.derived().topTracksForArtist(artistId, 5)

    suspend fun trackById(id: String): TrackEntity? = container.db.library().tracksByIds(listOf(id)).firstOrNull()

    data class Suggestion(val title: String, val artist: String, val album: String?, val year: Int?)

    /**
     * Candidates from MusicBrainz for what's in the fields — also with only a title. Best first: matching title,
     * matching artist (if given), and a length close to this song's.
     */
    suspend fun candidates(trackId: String, title: String, artist: String): List<Suggestion> = withContext(Dispatchers.IO) {
        if (title.isBlank()) return@withContext emptyList()
        val api = MusicBrainz(SubsonicClient.defaultHttp)
        val duration = trackById(trackId)?.durationSec
        val q = { s: String -> "\"" + s.replace("\"", " ").replace("\\", " ").trim() + "\"" }
        val queries = buildList {
            if (artist.isNotBlank() && !ReleaseMatcher.isPlaceholderArtist(artist)) add("recording:${q(title)} AND artist:${q(artist)}")
            add("recording:${q(title)}")
        }
        // Deezer (fast) and MusicBrainz side by side; if MusicBrainz is overloaded, Deezer's answers are enough.
        val fast = FastSources(SubsonicClient.defaultHttp)
        val found = kotlinx.coroutines.coroutineScope {
            val dz = async { runCatching { fast.deezerTracks(title, artist.takeIf { it.isNotBlank() && !ReleaseMatcher.isPlaceholderArtist(it) }) }.getOrDefault(emptyList()) +
                runCatching { if (artist.isNotBlank()) fast.deezerTracks("$title $artist", null) else emptyList() }.getOrDefault(emptyList()) }
            val mb = async {
                queries.flatMapIndexed { i, query ->
                    if (i > 0) kotlinx.coroutines.delay(1100) // MusicBrainz: one request per second
                    runCatching { api.searchRecordings(query) }.getOrDefault(emptyList())
                }
            }
            dz.await() + mb.await()
        }
        found.map { c ->
            val t = ReleaseMatcher.similarity(ReleaseMatcher.cleanTitle(title), ReleaseMatcher.cleanTitle(c.title))
            val a = if (artist.isBlank()) 0.5 else ReleaseMatcher.similarity(artist, c.artistCredit)
            val cl = c.lengthSec // local copy: smart casts don't work across modules
            val len = if (duration != null && cl != null) (1.0 - minOf(1.0, kotlin.math.abs(duration - cl) / 30.0)) else 0.5
            c to (t * 0.5 + a * 0.3 + len * 0.2)
        }.filter { it.second > 0.45 }.sortedByDescending { it.second }
            .map { (c, _) -> Suggestion(c.title, c.artistCredit, c.album, c.year) }.distinct().take(6)
    }

    /** Asks MusicBrainz which song this is (from what's in the fields now). */
    suspend fun identify(trackId: String, title: String, artist: String): Suggestion? = withContext(Dispatchers.IO) {
        val api = MusicBrainz(SubsonicClient.defaultHttp)
        val duration = trackById(trackId)?.durationSec
        val splits = buildList {
            if (!ReleaseMatcher.isPlaceholderArtist(artist)) add(TrackIdentifier.Split(title, artist))
            addAll(TrackIdentifier.splits(if (artist.isBlank()) title else "$title $artist"))
        }.distinct().take(4)
        for ((i, sp) in splits.withIndex()) {
            if (i > 0) kotlinx.coroutines.delay(1100) // MusicBrainz: one request per second
            val found = runCatching { api.searchRecordings(TrackIdentifier.query(sp)) }.getOrDefault(emptyList())
            TrackIdentifier.best(sp, duration, found)?.candidate?.let { c -> return@withContext Suggestion(c.title, c.artistCredit, c.album, c.year) }
        }
        null
    }

    /** Your correction: applied at once everywhere in the app, kept across syncs, and sent to the hub. */
    fun saveMeta(t: TrackEntity, title: String, artist: String, album: String, year: Int?) = viewModelScope.launch {
        val m = TrackMetaEntity(t.id, title.trim().ifBlank { null }, artist.trim().ifBlank { null }, album.trim().ifBlank { null }, year,
            "manual", null, t.title, t.artistCredit, 1.0, System.currentTimeMillis())
        container.db.trackMeta().upsert(m)
        container.db.library().applyMeta(t.id, m.title, m.artist, m.album, m.year)
        runCatching { LibrarySync(container.db, null).resolveArtists() }
        container.brain.catalogChanged()
        container.hubSync.record("meta", t.id, HubSync.metaJson(m.title, m.artist, m.album, m.year, "manual"))
    }

    /** Adds a song to a playlist (or a new one); synced through the hub. */
    fun addToPlaylist(t: TrackEntity, playlistId: String?, newName: String?, done: (String) -> Unit) = viewModelScope.launch {
        if (playlistId == null) {
            val name = newName?.trim()?.ifBlank { null } ?: "Neue Playlist"
            container.outbox.savePlaylist(name, listOf(t.id)); done("Neue Playlist „$name“ ✓")
        } else {
            val p = playlists.value.firstOrNull { it.id == playlistId }
            val ids = container.db.library().playlistTrackIds(playlistId).filter { it != t.id } + t.id
            container.outbox.savePlaylistOnHub(playlistId, p?.name ?: "Playlist", ids)
            done("Zu „${p?.name ?: "Playlist"}“ hinzugefügt ✓")
        }
    }

    /** Deletes a song: gone here at once; at the next home sync also on the NAS (recycle bin there, 30 days). */
    fun deleteTrack(t: TrackEntity, done: (String) -> Unit) = viewModelScope.launch {
        val rel = container.hubSync.relativePath(TrackFile(t.id, t.path, t.title, t.artistCredit, t.albumTitle, t.trackNumber, t.suffix, t.sizeBytes))
        container.db.sync().markDeleted(DeletedTrackEntity(t.id, rel, System.currentTimeMillis()))
        container.db.library().hideDeleted()
        runCatching { androidx.media3.exoplayer.offline.DownloadService.sendRemoveDownload(app, MusicDownloadService::class.java, t.id, false) }
        container.hubSync.record("deleted", t.id, org.json.JSONObject().put("path", rel).toString())
        container.hubSync.record("file", rel, null)
        container.brain.catalogChanged()
        done("„${t.title}“ gelöscht – beim nächsten Heim-Sync auch auf dem NAS")
    }

    /** Album covers chosen from MusicBrainz (albumId → URL). */
    val coverOverrides: StateFlow<Map<String, String>> = container.db.checks().coverOverrides()
        .map { list -> list.associate { it.albumId to it.coverUrl } }
        .safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val lastSync: StateFlow<SyncSummary?> = container.settings.lastSync.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val sync: StateFlow<SyncUi> = WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(SyncWorker.UNIQUE).map { infos ->
        val w = infos.firstOrNull()
        when (w?.state) {
            WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED ->
                SyncUi(true, w.progress.getString(SyncWorker.KEY_PHASE) ?: "Sync startet …", w.progress.getInt(SyncWorker.KEY_DONE, 0).takeIf { it > 0 }, null, null)
            WorkInfo.State.FAILED -> SyncUi(false, null, null, w.outputData.getString(SyncWorker.KEY_ERROR), w.outputData.getString(SyncWorker.KEY_DETAILS))
            else -> SyncUi(false, null, null, null, null)
        }
    }.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncUi(false, null, null, null, null))

    init {
        // First start after setup: make sure there is a library.
        viewModelScope.launch { if (container.settings.lastSync.first() == null) SyncWorker.start(app) }
        // After an app update that changed how artists are computed: rebuild locally, no network needed.
        viewModelScope.launch {
            if (container.settings.lastSync.first() != null && container.settings.derivedVersion() < LibrarySync.DERIVED_VERSION) {
                rebuilding.value = true
                try {
                    LibrarySync(container.db, null).resolveArtists()
                    container.settings.setDerivedVersion(LibrarySync.DERIVED_VERSION)
                    container.brain.catalogChanged()
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
                    // A failed rebuild keeps the previous data; the next sync recomputes it.
                } finally { rebuilding.value = false }
            }
        }
        // New album rules: rebuilt once on the phone and the whole collection checked again.
        viewModelScope.launch(Dispatchers.IO) { container.upgradeLibraryOnce() }
        // Keep background jobs in line with the settings (idempotent).
        viewModelScope.launch {
            val p = container.settings.currentPrefs()
            NetPolicy.init(!container.settings.wifiOnlyDownloads.first())
            SyncWorker.schedule(app, p.autoSyncHours)
            AutoBackupWorker.schedule(app, if (p.autoBackupFolder == null) "off" else p.autoBackup)
            WeeklyPlaylistsWorker.schedule(app, p.weeklyPlaylists)
            PodcastRefreshWorker.schedule(app)
            AlbumCheckWorker.schedule(app, p.mbAuto)
            if (container.settings.hub.first() != null) { HubSyncWorker.schedule(app); HubSyncWorker.kick(app) } // opening the app = fresh data from the hub
            // First time: create the weekly playlists right away instead of waiting a week.
            if (p.weeklyPlaylists && p.weeklyUpdatedAtMs == 0L && container.settings.lastSync.first() != null) WeeklyPlaylistsWorker.runNow(app)
        }
        // Bring up the download manager (resumes unfinished downloads) with the saved network rule.
        viewModelScope.launch {
            container.downloads.setWifiOnly(container.settings.wifiOnlyDownloads.first())
            container.offline.startService()
        }
    }

    // ---- albums
    val albumQuery = MutableStateFlow("")
    enum class AlbumSort { NAME, ARTIST, YEAR, ADDED }
    val albumSort = MutableStateFlow(AlbumSort.NAME)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val albums: StateFlow<List<AlbumEntity>> = combine(
        albumSort.flatMapLatest { sort ->
            when (sort) {
                AlbumSort.NAME -> container.db.albums().albumsByName()
                AlbumSort.ARTIST -> container.db.albums().albumsByArtist()
                AlbumSort.YEAR -> container.db.albums().albumsByYear()
                AlbumSort.ADDED -> container.db.albums().albumsByAdded()
            }
        },
        albumQuery,
        container.world.classicalAlbums,
    ) { all, q, classical ->
        val list = all.filter { it.id !in classical }
        val key = TextNormalizer.matchKey(q)
        if (q.isBlank()) list else list.filter { TextNormalizer.matchKey(it.name + " " + (it.artistCredit ?: "")).contains(key) }
    }.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    fun album(id: String): Flow<AlbumEntity?> = container.db.albums().album(id)
    /** Albums in the classical world (the "Klassik" tab). */
    val classicalAlbums: StateFlow<Set<String>> = container.world.classicalAlbums
    /** "Zu Klassik" / "Gehört nicht zu Klassik". */
    fun sortAlbum(id: String, classical: Boolean) = viewModelScope.launch { container.world.sort(id, classical) }
    fun albumTracks(id: String): Flow<List<TrackEntity>> = container.db.albums().albumTracks(id)
    fun albumsForArtist(id: String): Flow<List<AlbumEntity>> = container.db.albums().albumsForArtist(id)
    fun appearsOn(id: String): Flow<List<AlbumEntity>> = container.db.albums().appearsOn(id)
    fun artistsForAlbum(id: String): Flow<List<ArtistEntity>> = container.db.derived().artistsForAlbum(id)

    // ---- playlists
    enum class SongSort(val label: String) { ADDED("Zuletzt hinzugefügt"), TITLE("A–Z"), ARTIST("Künstler"), ALBUM("Album"), PLAYS("Meistgehört") }
    val songSort = MutableStateFlow(SongSort.ADDED)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val songs: StateFlow<List<TrackEntity>> = songSort.flatMapLatest { s ->
        val l = container.db.library()
        when (s) { SongSort.ADDED -> l.songsByAdded(); SongSort.TITLE -> l.songsByTitle(); SongSort.ARTIST -> l.songsByArtist(); SongSort.ALBUM -> l.songsByAlbum(); SongSort.PLAYS -> l.songsByPlays() }
    }.combine(container.world.classicalAlbums) { list, classical -> list.filter { it.albumId !in classical } }.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The newest albums, for "Zuletzt hinzugefügt" on the library overview. */
    val recentAlbums: StateFlow<List<AlbumEntity>> = container.db.albums().albumsByAdded()
        .combine(container.world.classicalAlbums) { list, classical -> list.filter { it.id !in classical }.take(8) }
        .safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val liked: StateFlow<List<TrackEntity>> = container.db.library().starredTracks()
        .combine(container.world.classicalAlbums) { list, classical -> list.filter { it.albumId !in classical } }
        .safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val playlists: StateFlow<List<PlaylistEntity>> = container.db.library().playlists()
        .safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    fun playlist(id: String): Flow<PlaylistEntity?> = container.db.library().playlist(id)
    fun playlistTracks(id: String): Flow<List<TrackEntity>> = container.db.library().playlistTracks(id)

    // ---- offline
    val rules: StateFlow<List<OfflineRuleEntity>> = container.db.offline().rules()
        .safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val downloads: StateFlow<DownloadSnapshot> = container.downloads.snapshot
    val wifiOnly: StateFlow<Boolean> = container.settings.wifiOnlyDownloads.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    val trackCount: StateFlow<Int> = container.db.library().trackCount().safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun setOffline(kind: String, refId: String?, label: String, enabled: Boolean) = viewModelScope.launch {
        if (enabled) container.offline.addRule(kind, refId, label) else container.offline.removeRule(OfflineManager.key(kind, refId))
    }
    fun removeRule(key: String) = viewModelScope.launch { container.offline.removeRule(key) }
    fun removeAllOffline() = viewModelScope.launch { container.offline.removeAll() }
    fun setWifiOnly(v: Boolean) = viewModelScope.launch {
        container.settings.setWifiOnlyDownloads(v)
        container.downloads.setWifiOnly(v)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { NetPolicy.apply(app, !v) }
        SyncWorker.schedule(app, container.settings.currentPrefs().autoSyncHours)
    }

    fun startSync() = SyncWorker.start(app)
    fun artist(id: String): Flow<ArtistEntity?> = container.db.derived().artist(id)
    fun tracks(id: String): Flow<List<ArtistTrackRow>> = container.db.derived().tracksForArtist(id)
}
