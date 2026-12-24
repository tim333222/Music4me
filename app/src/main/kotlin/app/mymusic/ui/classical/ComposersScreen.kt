package app.mymusic.ui.classical

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.mymusic.MyMusicApp
import app.mymusic.data.db.TrackEntity
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray

/** A work ("Goldberg-Variationen, BWV 988") with its movements and the recordings you have. */
data class Work(val name: String, val tracks: List<TrackEntity>) {
    val performers: List<String> get() = tracks.mapNotNull { it.albumArtistCredit ?: it.artistCredit }.distinct()
}
data class Composer(val name: String, val works: List<Work>) { val songs get() = works.sumOf { it.tracks.size } }

class ComposersViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as MyMusicApp).container
    val composers = MutableStateFlow<List<Composer>?>(null)

    init {
        viewModelScope.launch(Dispatchers.Default) {
            val tracks = c.db.library().presentTracks()
            val byComposer = tracks.mapNotNull { t -> composerOf(t)?.let { it to t } }.groupBy({ it.first }, { it.second })
            composers.value = byComposer.map { (name, ts) ->
                // The work is the part before ":" ("Klavierkonzert Nr. 2, op. 18: II. Adagio") — otherwise the album.
                val works = ts.groupBy { t -> t.title.substringBefore(':', "").trim().ifEmpty { t.albumTitle ?: t.title } }
                    .map { (w, list) -> Work(w, list.sortedWith(compareBy({ it.albumId }, { it.discNumber ?: 1 }, { it.trackNumber ?: 0 }))) }
                    .sortedBy { it.name.lowercase() }
                Composer(name, works)
            }.sortedBy { it.name.substringAfterLast(' ').lowercase() } // by surname, like a record shop
        }
    }

    private fun composerOf(t: TrackEntity): String? = t.contributorsJson?.let { j ->
        runCatching {
            val a = JSONArray(j)
            (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("role") == "composer" }?.optJSONObject("artist")?.optString("name")?.ifBlank { null }
        }.getOrNull()
    }
}

/** Classical the way it's meant to be browsed: composer → work → movements, with every recording you own. */
@Composable
fun ComposersScreen(onBack: () -> Unit, onPlay: (List<TrackEntity>, Int, Boolean) -> Unit, vm: ComposersViewModel = viewModel()) {
    val list by vm.composers.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler { if (selected != null) selected = null else onBack() }
    val composer = list?.firstOrNull { it.name == selected }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item { app.mymusic.ui.design.BackBar(if (composer != null) "Komponisten" else null, onBack = { if (selected != null) selected = null else onBack() }) }
        if (composer == null) {
            item { app.mymusic.ui.design.LargeTitle("Komponisten") }
            if (list?.isEmpty() == true) item {
                Text("Noch keine Komponisten bekannt. Sie kommen aus dem Komponisten-Feld deiner Dateien – die Sammlungsprüfung und „Korrekturen in die Dateien schreiben“ helfen dabei.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
            }
            items(list.orEmpty(), key = { "c-${it.name}" }) { c ->
                app.mymusic.ui.design.NavRow(AppIcons.Note, c.name, "${c.works.size} ${if (c.works.size == 1) "Werk" else "Werke"} · ${c.songs} Sätze") { selected = c.name }
            }
        } else {
            item { app.mymusic.ui.design.LargeTitle(composer.name) }
            composer.works.forEach { w ->
                item(key = "w-${w.name}") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Cover(w.tracks.firstOrNull()?.coverArt, Modifier.size(52.dp), size = 128, shape = RoundedCornerShape(8.dp), title = w.name)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(w.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(w.performers.take(2).joinToString(" · ").ifEmpty { "${w.tracks.size} Sätze" }, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(AppIcons.Play, "Ganzes Werk spielen", Modifier.size(28.dp).clickable { onPlay(w.tracks, 0, false) }, tint = MaterialTheme.colorScheme.primary)
                        }
                        w.tracks.forEachIndexed { i, t ->
                            Row(Modifier.fillMaxWidth().clickable { onPlay(w.tracks, i, false) }.padding(start = 64.dp, top = 6.dp, bottom = 6.dp)) {
                                Text(t.title.substringAfter(':', t.title).trim(), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(40.dp).navigationBarsPadding()) }
    }
}

