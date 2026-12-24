package app.mymusic.ui.review

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.mymusic.MyMusicApp
import app.mymusic.core.tidy.Listen
import app.mymusic.core.tidy.Review
import app.mymusic.core.tidy.ReviewResult
import app.mymusic.core.tidy.ReviewSong
import app.mymusic.data.db.TrackEntity
import app.mymusic.ui.components.Cover
import app.mymusic.ui.design.Ds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.time.LocalDate
import java.time.ZoneId

data class ReviewUi(val period: String = "month", val result: ReviewResult? = null, val yearAgo: List<ReviewSong> = emptyList(), val tracks: Map<String, TrackEntity> = emptyMap())

class ReviewViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as MyMusicApp).container
    val ui = MutableStateFlow(ReviewUi())
    init { load("month") }

    fun load(period: String) = viewModelScope.launch(Dispatchers.Default) {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val from = when (period) { "month" -> today.withDayOfMonth(1); "year" -> today.withDayOfYear(1); else -> today.minusDays(29) }
        val fromMs = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val listens = c.db.user().allListeningEvents().map { Listen(c.appIdOf(it.trackId), it.startedAtMs, it.listenedMs, it.skippedByUser) }
        val tracks = c.db.library().presentTracks().associateBy { it.id }
        val songs = tracks.mapValues { (_, t) ->
            ReviewSong(t.id, t.title, t.artistCredit, t.albumTitle, t.albumId, t.coverArt,
                t.genresJson?.let { g -> runCatching { JSONArray(g).let { a -> (0 until a.length()).map(a::getString) } }.getOrNull() }.orEmpty())
        }
        ui.value = ReviewUi(period, Review.of(listens, songs, fromMs, System.currentTimeMillis() + 1), Review.yearAgo(listens, songs, System.currentTimeMillis()), tracks)
    }
}

/** "Rückblick": your month or year in music — top songs, artists, albums, genres, when you listen, new favourites. */
@Composable
fun ReviewScreen(onBack: () -> Unit, open: (String) -> Unit, onPlay: (List<TrackEntity>, Int, Boolean) -> Unit, vm: ReviewViewModel = viewModel()) {
    BackHandler(onBack = onBack)
    val ui by vm.ui.collectAsStateWithLifecycle()
    val r = ui.result
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item { app.mymusic.ui.design.BackBar(null, onBack) }
        item { app.mymusic.ui.design.LargeTitle("Rückblick") }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("month" to "Dieser Monat", "30" to "30 Tage", "year" to LocalDate.now().year.toString())) { (k, label) ->
                    val on = ui.period == k
                    Surface(onClick = { vm.load(k) }, shape = RoundedCornerShape(50), color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
                    }
                }
            }
        }
        if (r == null) return@LazyColumn
        item {
            // The big numbers, on a gradient card.
            Box(Modifier.fillMaxWidth().padding(16.dp).background(Brush.linearGradient(listOf(Color(0xFFFF375F), Color(0xFF5E5CE6))), RoundedCornerShape(18.dp)).padding(20.dp)) {
                Column {
                    Text("${r.minutes}", style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Black, color = Color.White)
                    Text("Minuten Musik · ${r.plays} Songs gehört", style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.9f))
                    r.topArtists.firstOrNull()?.let { Text("Am meisten: ${it.first}", style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.85f), modifier = Modifier.padding(top = 6.dp)) }
                }
            }
        }
        if (r.plays == 0) item {
            Text("In diesem Zeitraum noch nichts gehört – oder der Verlauf ist ausgeschaltet (Einstellungen → Privatsphäre).", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
        }
        if (r.topSongs.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Top-Songs") }
            itemsIndexed(r.topSongs, key = { _, p -> "s-${p.first.id}" }) { i, (s, n) ->
                Row(Modifier.fillMaxWidth().clickable {
                    val list = r.topSongs.mapNotNull { ui.tracks[it.first.id] }; onPlay(list, list.indexOfFirst { it.id == s.id }.coerceAtLeast(0), false)
                }.padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(28.dp))
                    Cover(s.cover, Modifier.size(44.dp), size = 128, shape = RoundedCornerShape(6.dp), title = s.album ?: s.title)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(s.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(s.artist ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    Text("$n×", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (r.topAlbums.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Top-Alben") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(r.topAlbums, key = { "a-${it.first.albumId}" }) { (s, n) ->
                        Column(Modifier.width(120.dp).clickable { s.albumId?.let { open("album:$it") } }) {
                            Cover(s.cover, Modifier.size(120.dp), size = 300, shape = RoundedCornerShape(10.dp), title = s.album)
                            Text(s.album ?: "", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                            Text("$n× gehört", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (r.topArtists.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Top-Künstler") }
            item { Bars(r.topArtists.take(6), Ds.Pink) }
        }
        if (r.topGenres.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Genres") }
            item { Bars(r.topGenres, Ds.Purple) }
        }
        if (r.plays > 0) {
            item { app.mymusic.ui.design.SectionHeader("Wann du hörst") }
            item {
                val max = r.dayParts.maxOf { it.second }.coerceAtLeast(1)
                Row(Modifier.fillMaxWidth().height(120.dp).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
                    r.dayParts.forEach { (label, n) ->
                        Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                            Text("$n", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Box(Modifier.fillMaxWidth().height((70f * n / max).dp.coerceAtLeast(3.dp)).background(Ds.Blue, RoundedCornerShape(6.dp)))
                            Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
        }
        if (r.discoveries.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Neu für dich entdeckt") }
            items(r.discoveries, key = { "d-${it.id}" }) { s -> SongLine(s) { ui.tracks[s.id]?.let { onPlay(listOf(it), 0, false) } } }
        }
        if (ui.yearAgo.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Heute vor einem Jahr") }
            items(ui.yearAgo.take(10), key = { "y-${it.id}" }) { s -> SongLine(s) {
                val list = ui.yearAgo.mapNotNull { ui.tracks[it.id] }; onPlay(list, list.indexOfFirst { it.id == s.id }.coerceAtLeast(0), false)
            } }
        }
        item { Spacer(Modifier.height(40.dp).navigationBarsPadding()) }
    }
}

@Composable
private fun SongLine(s: ReviewSong, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(s.cover, Modifier.size(44.dp), size = 128, shape = RoundedCornerShape(6.dp), title = s.album ?: s.title)
        Column(Modifier.padding(start = 12.dp)) {
            Text(s.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(s.artist, s.album).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun Bars(items: List<Pair<String, Int>>, color: Color) {
    val max = items.maxOfOrNull { it.second }?.coerceAtLeast(1) ?: 1
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (label, n) ->
            Column {
                Row { Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("$n", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Box(Modifier.fillMaxWidth().height(8.dp).padding(top = 2.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(4.dp))) {
                    Box(Modifier.fillMaxWidth(n.toFloat() / max).height(8.dp).background(color, RoundedCornerShape(4.dp)))
                }
            }
        }
    }
}
