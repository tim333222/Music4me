@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.mymusic.ui.podcast

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.exoplayer.offline.Download
import app.mymusic.data.db.EpisodeEntity
import app.mymusic.data.db.EpisodeRow
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover
import app.mymusic.ui.player.PlayerViewModel
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private fun date(ms: Long?) = ms?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) }
private fun mins(sec: Int?) = sec?.takeIf { it > 0 }?.let { if (it >= 3600) "${it / 3600} h ${(it % 3600) / 60} min" else "${(it + 59) / 60} min" }

/** Status line of an episode: date · length · "noch 23 min" / "gehört". */
private fun status(e: EpisodeEntity): String = listOfNotNull(
    date(e.publishedAtMs), mins(e.durationSec),
    when {
        e.played -> "gehört ✓"
        e.positionMs > 0 && (e.durationSec ?: 0) > 0 -> "noch ${mins(((e.durationSec!! * 1000L - e.positionMs) / 1000).toInt().coerceAtLeast(60))}"
        else -> null
    },
).joinToString(" · ")

@Composable
private fun Message(vm: PodcastViewModel) {
    val msg by vm.message.collectAsStateWithLifecycle()
    LaunchedEffect(msg) { if (msg != null) { kotlinx.coroutines.delay(3500); vm.message.value = null } }
    msg?.let {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(it, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.padding(12.dp))
        }
    }
}

/** The "Podcasts" section: new episodes across all subscriptions, then the subscriptions. */
@Composable
fun PodcastsSection(open: (String) -> Unit, embedded: Boolean = false, vm: PodcastViewModel = viewModel(), player: PlayerViewModel = viewModel()) {
    val resume by vm.inProgress.collectAsStateWithLifecycle()
    val subs by vm.subscriptions.collectAsStateWithLifecycle()
    val fresh by vm.newEpisodes.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importOpml) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri -> uri?.let(vm::exportOpml) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row((if (embedded) Modifier else Modifier.statusBarsPadding()).padding(start = 16.dp, end = 4.dp, top = if (embedded) 0.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (embedded) "Deine Podcasts" else "Podcasts",
                    style = if (embedded) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { open("podcast-search") }) { Icon(AppIcons.Add, "Podcast hinzufügen") }
                IconButton(onClick = vm::refresh) { Icon(AppIcons.Refresh, "Nach neuen Folgen suchen") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(AppIcons.More, "Mehr") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Abos importieren (OPML)") }, onClick = { menu = false; importer.launch(arrayOf("*/*")) })
                        DropdownMenuItem(text = { Text("Abos exportieren (OPML)") }, onClick = { menu = false; exporter.launch("MyMusic-Podcasts.opml") })
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            Message(vm)
        }
        if (subs.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(AppIcons.Podcast, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Noch keine Podcasts", style = MaterialTheme.typography.titleLarge)
                Text("Suche nach Podcasts oder übernimm deine Abos aus einer anderen App (OPML-Datei, dort meist unter „Exportieren“).",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { open("podcast-search") }) { Text("Podcast suchen") }
                OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) { Text("Abos importieren (OPML)") }
            }
        }
        if (resume.isNotEmpty()) {
            item { Text("Weiterhören", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp)) }
            items(resume, key = { "r-${it.episode.id}" }) { row ->
                EpisodeLine(row.episode, row.podcastTitle, row.episode.imageUrl ?: row.podcastImage, null) {
                    scope.launch { player.playItems(vm.itemsFor(listOf(row)), 0, row.episode.positionMs) }
                }
            }
        }
        if (fresh.isNotEmpty()) {
            item { Text("Neue Folgen", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp)) }
            items(fresh.filter { f -> resume.none { it.episode.id == f.episode.id } }, key = { "n-${it.episode.id}" }) { row ->
                EpisodeLine(row.episode, row.podcastTitle, row.episode.imageUrl ?: row.podcastImage, null) {
                    scope.launch { player.playItems(vm.itemsFor(listOf(row)), 0, if (row.episode.played) 0 else row.episode.positionMs) }
                }
            }
        }
        if (subs.isNotEmpty()) {
            item {
                Text("Deine Abos", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp))
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(subs, key = { it.podcast.id }) { s ->
                        Column(Modifier.width(132.dp).clickable { open("podcast:${s.podcast.id}") }) {
                            Box {
                                Cover(s.podcast.imageUrl, Modifier.size(132.dp), size = 300, shape = MaterialTheme.shapes.medium)
                                if (s.unplayed > 0) Badge(Modifier.align(Alignment.TopEnd).padding(6.dp)) { Text("${s.unplayed}") }
                            }
                            Text(s.podcast.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun EpisodeLine(e: EpisodeEntity, podcastTitle: String?, image: String?, downloadState: Int?, menu: (@Composable () -> Unit)? = null, onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(image, Modifier.size(56.dp), size = 128)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            podcastTitle?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(e.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (e.played) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            Text(status(e) + when (downloadState) { Download.STATE_COMPLETED -> " · offline"; Download.STATE_DOWNLOADING, Download.STATE_QUEUED -> " · lädt …"; else -> "" },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val total = (e.durationSec ?: 0) * 1000L
            if (!e.played && e.positionMs > 0 && total > 0) {
                LinearProgressIndicator(progress = { (e.positionMs.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }
        menu?.invoke()
    }
}

/** One podcast: description, auto-download, all episodes. */
@Composable
fun PodcastDetail(id: String, onBack: () -> Unit, vm: PodcastViewModel = viewModel(), player: PlayerViewModel = viewModel()) {
    BackHandler(onBack = onBack)
    val podcast by remember(id) { vm.podcast(id) }.collectAsStateWithLifecycle(initialValue = null)
    val episodes by remember(id) { vm.episodes(id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val p = podcast

    fun play(e: EpisodeEntity) = scope.launch {
        // This episode, then the following older ones — like an audiobook shelf, not a random mix.
        val list = episodes.dropWhile { it.id != e.id }.filter { it.id == e.id || !it.played }.take(20)
        player.playItems(vm.itemsFor(vm.rowsFor(list)), 0, if (e.played) 0 else e.positionMs)
    }

    if (confirm && p != null) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Abo beenden?") },
        text = { Text("„${p.title}“ und heruntergeladene Folgen werden vom Gerät entfernt.") },
        confirmButton = { TextButton(onClick = { confirm = false; vm.unsubscribe(id); onBack() }) { Text("Beenden", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen") } },
    )

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.statusBarsPadding()) {
                IconButton(onClick = onBack) { Icon(AppIcons.Back, "Zurück") }
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(p?.imageUrl, Modifier.size(112.dp), size = 300, shape = MaterialTheme.shapes.large)
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(p?.title ?: "", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        p?.author?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Text("${episodes.size} Folgen", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                p?.description?.takeIf { it.isNotBlank() }?.let { d ->
                    Text(d, style = MaterialTheme.typography.bodyMedium, maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(16.dp).clickable { expanded = !expanded })
                }
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    episodes.firstOrNull { !it.played }?.let { e -> FilledTonalButton(onClick = { play(e) }) { Icon(AppIcons.Play, null); Text(" Neueste abspielen") } }
                    TextButton(onClick = { confirm = true }) { Text("Abo beenden") }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Neue Folgen automatisch laden", style = MaterialTheme.typography.bodyLarge)
                        Text("Die 2 neuesten ungehörten Folgen, nach deinen Download-Einstellungen", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = p?.autoDownload == true, onCheckedChange = { vm.setAutoDownload(id, it) })
                }
                Message(vm)
            }
        }
        items(episodes, key = { it.id }) { e ->
            val state = downloads.states["ep:${e.id}"]
            var open by remember { mutableStateOf(false) }
            EpisodeLine(e, null, e.imageUrl ?: p?.imageUrl, state, menu = {
                Box {
                    IconButton(onClick = { open = true }) { Icon(AppIcons.More, "Optionen") }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        if (state == Download.STATE_COMPLETED || state == Download.STATE_DOWNLOADING || state == Download.STATE_QUEUED)
                            DropdownMenuItem(text = { Text("Download entfernen") }, onClick = { open = false; vm.removeDownload(e) })
                        else DropdownMenuItem(text = { Text("Herunterladen") }, onClick = { open = false; vm.download(e) })
                        DropdownMenuItem(text = { Text(if (e.played) "Als ungehört markieren" else "Als gehört markieren") }, onClick = { open = false; vm.setPlayed(e, !e.played) })
                    }
                }
            }) { play(e) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** Find podcasts (Apple's public directory) or add a feed address directly. */
@Composable
fun PodcastSearch(onBack: () -> Unit, open: (String) -> Unit, vm: PodcastViewModel = viewModel()) {
    BackHandler(onBack = onBack)
    val st by vm.search.collectAsStateWithLifecycle()
    val subscribed by vm.subscribedFeeds.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var rss by rememberSaveable { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.statusBarsPadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(AppIcons.Back, "Zurück") }
                    Text("Podcast hinzufügen", style = MaterialTheme.typography.headlineSmall)
                }
                OutlinedTextField(value = st.query, onValueChange = vm::searchFor, singleLine = true, label = { Text("Name, Thema oder Person") },
                    leadingIcon = { Icon(AppIcons.Search, null) }, modifier = Modifier.fillMaxWidth())
                Text("Die Suche nutzt das öffentliche Podcast-Verzeichnis von Apple; gesendet wird nur dein Suchbegriff.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                if (st.busy || busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                st.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
                Message(vm)
            }
        }
        items(st.results, key = { it.feedUrl }) { r ->
            val isSub = r.feedUrl in subscribed
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(r.imageUrl, Modifier.size(64.dp), size = 128, shape = MaterialTheme.shapes.medium)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(r.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(r.author, r.genre, r.episodes?.let { "$it Folgen" }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                }
                if (isSub) Text("Abonniert ✓", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                else FilledTonalButton(onClick = { vm.subscribe(r.feedUrl) { id -> open("podcast:$id") } }, enabled = !busy) { Text("Abonnieren") }
            }
        }
        item {
            Column(Modifier.padding(16.dp)) {
                Text("Oder direkt per RSS-Adresse", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(value = rss, onValueChange = { rss = it }, singleLine = true, label = { Text("https://…/feed") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (rss.isNotBlank()) vm.subscribe(rss) { id -> open("podcast:$id") } }),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                Button(onClick = { vm.subscribe(rss) { id -> open("podcast:$id") } }, enabled = rss.isNotBlank() && !busy, modifier = Modifier.padding(top = 8.dp)) { Text("Hinzufügen") }
            }
        }
    }
}
