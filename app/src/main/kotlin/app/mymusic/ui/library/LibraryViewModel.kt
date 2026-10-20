package app.mymusic.ui.library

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
    ) { list, q ->
        val key = TextNormalizer.matchKey(q)
        if (q.isBlank()) list else list.filter { TextNormalizer.matchKey(it.displayName).contains(key) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun topTracks(artistId: String): Flow<List<TrackEntity>> = container.db.derived().topTracksForArtist(artistId, 5)

    /** Album covers chosen from MusicBrainz (albumId → URL). */
    val coverOverrides: StateFlow<Map<String, String>> = container.db.checks().coverOverrides()
        .map { list -> list.associate { it.albumId to it.coverUrl } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val lastSync: StateFlow<SyncSummary?> = container.settings.lastSync.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val sync: StateFlow<SyncUi> = WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(SyncWorker.UNIQUE).map { infos ->
        val w = infos.firstOrNull()
        when (w?.state) {
            WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED ->
                SyncUi(true, w.progress.getString(SyncWorker.KEY_PHASE) ?: "Sync startet …", w.progress.getInt(SyncWorker.KEY_DONE, 0).takeIf { it > 0 }, null, null)
            WorkInfo.State.FAILED -> SyncUi(false, null, null, w.outputData.getString(SyncWorker.KEY_ERROR), w.outputData.getString(SyncWorker.KEY_DETAILS))
            else -> SyncUi(false, null, null, null, null)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncUi(false, null, null, null, null))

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
        // Keep background jobs in line with the settings (idempotent).
        viewModelScope.launch {
            val p = container.settings.currentPrefs()
            SyncWorker.schedule(app, p.autoSyncHours)
            AutoBackupWorker.schedule(app, if (p.autoBackupFolder == null) "off" else p.autoBackup)
            WeeklyPlaylistsWorker.schedule(app, p.weeklyPlaylists)
            PodcastRefreshWorker.schedule(app)
            AlbumCheckWorker.schedule(app, p.mbAuto)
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
    ) { list, q ->
        val key = TextNormalizer.matchKey(q)
        if (q.isBlank()) list else list.filter { TextNormalizer.matchKey(it.name + " " + (it.artistCredit ?: "")).contains(key) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    fun album(id: String): Flow<AlbumEntity?> = container.db.albums().album(id)
    fun albumTracks(id: String): Flow<List<TrackEntity>> = container.db.albums().albumTracks(id)
    fun albumsForArtist(id: String): Flow<List<AlbumEntity>> = container.db.albums().albumsForArtist(id)
    fun artistsForAlbum(id: String): Flow<List<ArtistEntity>> = container.db.derived().artistsForAlbum(id)

    // ---- playlists
    val liked: StateFlow<List<TrackEntity>> = container.db.library().starredTracks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val playlists: StateFlow<List<PlaylistEntity>> = container.db.library().playlists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    fun playlist(id: String): Flow<PlaylistEntity?> = container.db.library().playlist(id)
    fun playlistTracks(id: String): Flow<List<TrackEntity>> = container.db.library().playlistTracks(id)

    // ---- offline
    val rules: StateFlow<List<OfflineRuleEntity>> = container.db.offline().rules()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val downloads: StateFlow<DownloadSnapshot> = container.downloads.snapshot
    val wifiOnly: StateFlow<Boolean> = container.settings.wifiOnlyDownloads.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    val trackCount: StateFlow<Int> = container.db.library().trackCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun setOffline(kind: String, refId: String?, label: String, enabled: Boolean) = viewModelScope.launch {
        if (enabled) container.offline.addRule(kind, refId, label) else container.offline.removeRule(OfflineManager.key(kind, refId))
    }
    fun removeRule(key: String) = viewModelScope.launch { container.offline.removeRule(key) }
    fun removeAllOffline() = viewModelScope.launch { container.offline.removeAll() }
    fun setWifiOnly(v: Boolean) = viewModelScope.launch {
        container.settings.setWifiOnlyDownloads(v)
        container.downloads.setWifiOnly(v)
    }

    fun startSync() = SyncWorker.start(app)
    fun artist(id: String): Flow<ArtistEntity?> = container.db.derived().artist(id)
    fun tracks(id: String): Flow<List<ArtistTrackRow>> = container.db.derived().tracksForArtist(id)
}
