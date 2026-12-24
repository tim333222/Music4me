package app.mymusic.ui.discover

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.mymusic.MyMusicApp
import app.mymusic.discover.PreviewTrack
import app.mymusic.discover.Release
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover
import app.mymusic.ui.design.Ds
import kotlinx.coroutines.launch
import java.net.URLEncoder

class DiscoverViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as MyMusicApp).container
    val state = c.discovery.state
    fun refresh() = viewModelScope.launch { c.discovery.refresh() }
    fun toggleWish(r: Release) = c.discovery.toggleWish(r)
    suspend fun tracks(r: Release): List<PreviewTrack> = runCatching { c.discovery.tracks(r.id).map { PreviewTrack(it.title, it.artist.ifBlank { r.artist }, it.preview, r.cover) } }.getOrDefault(emptyList())
    suspend fun topTracks(id: Long, picture: String?): List<PreviewTrack> = runCatching { c.discovery.topTracks(id).map { PreviewTrack(it.title, it.artist, it.preview, picture) } }.getOrDefault(emptyList())
    init { if (System.currentTimeMillis() - state.value.updatedAt > 7 * 86_400_000L && !state.value.running) refresh() }
}

/** "Entdecken": new from your artists, what's missing from your collection, artists you might like, your wishlist. */
@Composable
fun DiscoverScreen(onBack: () -> Unit, open: (String) -> Unit, onPlayPreview: (List<PreviewTrack>, Int) -> Unit, vm: DiscoverViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    var album by remember { mutableStateOf<Release?>(null) }
    var page by rememberSaveable { mutableStateOf("home") }
    BackHandler { when { album != null -> album = null; page != "home" -> page = "home"; else -> onBack() } }
    album?.let { r -> ReleaseSheet(r, vm, onPlayPreview) { album = null }; return }
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item { app.mymusic.ui.design.BackBar(if (page == "home") null else "Entdecken", onBack = { if (page != "home") page = "home" else onBack() }) }
        if (page == "wishes") {
            item { app.mymusic.ui.design.LargeTitle("Wunschliste") }
            item { Hint("Was du kaufst und deiner Bibliothek hinzufügst, verschwindet von selbst von der Liste.") }
            if (s.wishlist.isEmpty()) item { Hint("Noch leer – tippe bei einem Album auf ♡.") }
            items(s.wishlist, key = { "w-${it.id}" }) { r -> ReleaseRow(r) { album = r } }
            item { Spacer(Modifier.height(40.dp).navigationBarsPadding()) }
            return@LazyColumn
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { app.mymusic.ui.design.LargeTitle("Entdecken") }
                TextButton(onClick = { page = "wishes" }, modifier = Modifier.padding(end = 12.dp)) { Text("Wunschliste (${s.wishlist.size})") }
            }
        }
        if (s.running) item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                Text(s.progress ?: "Lädt …", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        } else item {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (s.updatedAt == 0L) "Noch nicht geladen" else "Stand: " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(s.updatedAt)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::refresh) { Text("Aktualisieren") }
            }
        }
        if (s.newReleases.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Neu von deinen Künstlern") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(s.newReleases, key = { "n-${it.id}" }) { r -> ReleaseTile(r) { album = r } }
                }
            }
        }
        if (s.gaps.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Dir fehlt") }
            items(s.gaps.take(15), key = { "g-${it.artist}" }) { g ->
                Column(Modifier.padding(vertical = 6.dp)) {
                    Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(g.artist, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${g.have} von ${g.total} Alben", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(g.missing, key = { "gm-${it.id}" }) { r -> ReleaseTile(r, small = true) { album = r } }
                    }
                }
            }
        }
        if (s.similar.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Könnte dir gefallen") }
            items(s.similar, key = { "s-${it.id}" }) { a ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(a.picture, Modifier.size(52.dp), size = 300, shape = CircleShape, title = a.name)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(a.because, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(onClick = { scope.launch { vm.topTracks(a.id, a.picture).takeIf { it.isNotEmpty() }?.let { onPlayPreview(it, 0) } } }) {
                        Icon(AppIcons.Play, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("Reinhören")
                    }
                }
            }
        }
        if (!s.running && s.updatedAt > 0 && s.newReleases.isEmpty() && s.gaps.isEmpty() && s.similar.isEmpty()) item {
            Hint("Nichts gefunden – vielleicht kennt Deezer deine Künstler unter anderem Namen. Die Sammlungsprüfung hilft, Namen zu vereinheitlichen.")
        }
        item { Spacer(Modifier.height(40.dp).navigationBarsPadding()) }
    }
}

@Composable
private fun ReleaseTile(r: Release, small: Boolean = false, onClick: () -> Unit) {
    val w = if (small) 116.dp else if (Ds.isShort()) 132.dp else 156.dp
    Column(Modifier.width(w).clickable(onClick = onClick)) {
        Cover(r.cover, Modifier.size(w), size = 300, shape = RoundedCornerShape(10.dp), title = r.title)
        Text(r.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        Text(listOfNotNull(if (small) null else r.artist, r.year?.toString(), typeLabel(r.type)).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ReleaseRow(r: Release, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(r.cover, Modifier.size(56.dp), size = 300, shape = RoundedCornerShape(8.dp), title = r.title)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(r.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(r.artist, r.year?.toString()).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(AppIcons.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun typeLabel(t: String) = when (t) { "album" -> null; "ep" -> "EP"; "single" -> "Single"; "compile" -> "Sampler"; else -> null }

/** One album you don't have: cover, songs with previews, wishlist, where to buy it. */
@Composable
private fun ReleaseSheet(r: Release, vm: DiscoverViewModel, onPlayPreview: (List<PreviewTrack>, Int) -> Unit, onClose: () -> Unit) {
    val uri = LocalUriHandler.current
    var tracks by remember { mutableStateOf<List<PreviewTrack>?>(null) }
    val s by vm.state.collectAsStateWithLifecycle()
    val wished = s.wishlist.any { it.id == r.id }
    LaunchedEffect(r.id) { tracks = vm.tracks(r) }
    val q = URLEncoder.encode("${r.artist} ${r.title}", "UTF-8")
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item { app.mymusic.ui.design.BackBar("Entdecken", onClose) }
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(r.cover, Modifier.size(if (Ds.isShort()) 150.dp else 240.dp), size = 600, shape = RoundedCornerShape(12.dp), title = r.title)
                Text(r.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 12.dp, start = 24.dp, end = 24.dp))
                Text(listOfNotNull(r.artist, r.year?.toString(), typeLabel(r.type)).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { tracks?.let { onPlayPreview(it, 0) } }, enabled = tracks?.any { it.url != null } == true, modifier = Modifier.weight(1f)) {
                    Icon(AppIcons.Play, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Hörproben")
                }
                FilledTonalButton(onClick = { vm.toggleWish(r) }, modifier = Modifier.weight(1f)) {
                    Icon(if (wished) AppIcons.Favorite else AppIcons.FavoriteBorder, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text(if (wished) "Auf der Liste" else "Wunschliste")
                }
            }
        }
        item { app.mymusic.ui.design.SectionHeader("Kaufen") }
        item {
            app.mymusic.ui.design.InsetGroup {
                listOf("Bandcamp" to "https://bandcamp.com/search?q=$q", "Qobuz (Hi-Res)" to "https://www.qobuz.com/ch-de/search?q=$q",
                    "iTunes Store" to "https://music.apple.com/ch/search?term=$q", "7digital" to "https://ch.7digital.com/search?q=$q").forEachIndexed { i, (name, url) ->
                    app.mymusic.ui.design.NavRow(AppIcons.Cloud, name, null, divider = i < 3) { uri.openUri(url) }
                }
            }
        }
        item { app.mymusic.ui.design.SectionHeader("Songs") }
        if (tracks == null) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp)) }
        itemsIndexed(tracks.orEmpty(), key = { i, t -> "t-$i-${t.title}" }) { i, t ->
            Row(Modifier.fillMaxWidth().clickable(enabled = t.url != null) { onPlayPreview(tracks!!, i) }.padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(28.dp))
                Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (t.url != null) Icon(AppIcons.Play, "Hörprobe", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
        item { Spacer(Modifier.height(40.dp).navigationBarsPadding()) }
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))

