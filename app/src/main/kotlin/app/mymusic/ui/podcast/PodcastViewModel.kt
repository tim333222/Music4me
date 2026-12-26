package app.mymusic.ui.podcast

import app.mymusic.util.safeFlow
import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mymusic.MyMusicApp
import app.mymusic.data.db.EpisodeEntity
import app.mymusic.data.db.EpisodeRow
import app.mymusic.data.db.PodcastEntity
import app.mymusic.podcast.PodcastRefreshWorker
import app.mymusic.podcast.PodcastRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SubscriptionUi(val podcast: PodcastEntity, val unplayed: Int)

data class SearchUi(
    val query: String = "",
    val busy: Boolean = false,
    val results: List<PodcastRepository.SearchResult> = emptyList(),
    val error: String? = null,
)

class PodcastViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as MyMusicApp).container
    private val repo = container.podcasts
    private val dao = container.db.podcasts()

    val subscriptions: StateFlow<List<SubscriptionUi>> = combine(dao.podcasts(), dao.unplayedCounts()) { list, counts ->
        val byId = counts.associate { it.podcastId to it.n }
        list.map { SubscriptionUi(it, byId[it.id] ?: 0) }
    }.safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val inProgress: StateFlow<List<EpisodeRow>> = dao.inProgress(10).safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val newEpisodes: StateFlow<List<EpisodeRow>> = dao.newEpisodes(15).safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val subscribedFeeds: StateFlow<Set<String>> = dao.podcasts().map { l -> l.map { it.feedUrl }.toSet() }
        .safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Which episodes are on the device ("ep:<id>" download IDs). */
    val downloads = container.downloads.snapshot

    val message = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val search = MutableStateFlow(SearchUi())
    private var searchJob: Job? = null

    fun podcast(id: String): Flow<PodcastEntity?> = dao.podcast(id)
    fun episodes(id: String): Flow<List<EpisodeEntity>> = dao.episodes(id)

    fun searchFor(q: String) {
        search.value = search.value.copy(query = q, error = null)
        searchJob?.cancel()
        if (q.isBlank()) { search.value = SearchUi(q); return }
        searchJob = viewModelScope.launch {
            delay(400) // wait until typing pauses
            search.value = search.value.copy(busy = true)
            search.value = try { search.value.copy(busy = false, results = repo.search(q)) }
            catch (e: Exception) { search.value.copy(busy = false, error = e.message ?: "Suche fehlgeschlagen") }
        }
    }

    fun subscribe(feedUrl: String, then: (String) -> Unit = {}) = viewModelScope.launch {
        busy.value = true
        try {
            val id = repo.subscribe(feedUrl)
            message.value = "Abonniert ✓"
            then(id)
        } catch (e: Exception) {
            message.value = "Abonnieren fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
        } finally { busy.value = false }
    }

    fun unsubscribe(id: String) = viewModelScope.launch { repo.unsubscribe(id); message.value = "Abo beendet" }

    fun refresh() = viewModelScope.launch {
        busy.value = true
        message.value = try { val n = repo.refreshAll(); if (n > 0) "$n neue Folgen" else "Alles aktuell" }
        catch (e: Exception) { "Aktualisieren fehlgeschlagen: ${e.message}" } finally { busy.value = false }
    }

    fun setAutoDownload(id: String, on: Boolean) = viewModelScope.launch { repo.setAutoDownload(id, on) }
    fun setPlayed(e: EpisodeEntity, played: Boolean) = viewModelScope.launch { repo.setPlayed(e.id, played) }
    fun download(e: EpisodeEntity) = viewModelScope.launch { repo.download(e.id, e.audioUrl); message.value = "Folge wird geladen …" }
    fun removeDownload(e: EpisodeEntity) = viewModelScope.launch { repo.removeDownload(e.id) }

    /** Media items for episodes plus where to start the first one. */
    suspend fun itemsFor(rows: List<EpisodeRow>) = rows.map(repo::mediaItem)

    suspend fun rowsFor(episodes: List<EpisodeEntity>): List<EpisodeRow> =
        dao.episodeRows(episodes.map { it.id }).associateBy { it.episode.id }.let { m -> episodes.mapNotNull { m[it.id] } }

    fun importOpml(uri: Uri) = viewModelScope.launch {
        busy.value = true
        message.value = "Abos werden importiert …"
        message.value = try {
            val text = withContext(Dispatchers.IO) { getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } }
                ?: throw IllegalStateException("Datei nicht lesbar")
            val (ok, total) = repo.importOpml(text)
            "$ok von $total Podcasts importiert ✓"
        } catch (e: Exception) { "Import fehlgeschlagen: ${e.message}" } finally { busy.value = false }
    }

    fun exportOpml(uri: Uri) = viewModelScope.launch {
        message.value = try {
            val text = repo.exportOpml()
            withContext(Dispatchers.IO) { getApplication<Application>().contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } }
            "Abos exportiert ✓"
        } catch (e: Exception) { "Export fehlgeschlagen: ${e.message}" }
    }

    init { PodcastRefreshWorker.schedule(app) }
}
