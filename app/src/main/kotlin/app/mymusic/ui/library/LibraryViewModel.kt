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
import app.mymusic.data.settings.SyncSummary
import app.mymusic.data.sync.SyncWorker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SyncUi(val running: Boolean, val phase: String?, val done: Int?, val error: String?, val details: String?)

class LibraryViewModel(private val app: Application) : AndroidViewModel(app) {
    private val container = (app as MyMusicApp).container

    val query = MutableStateFlow("")

    val artists: StateFlow<List<ArtistEntity>> = combine(container.db.derived().artists(), query) { list, q ->
        val key = TextNormalizer.matchKey(q)
        if (q.isBlank()) list else list.filter { TextNormalizer.matchKey(it.displayName).contains(key) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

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
    }

    fun startSync() = SyncWorker.start(app)
    fun artist(id: String): Flow<ArtistEntity?> = container.db.derived().artist(id)
    fun tracks(id: String): Flow<List<ArtistTrackRow>> = container.db.derived().tracksForArtist(id)
}
