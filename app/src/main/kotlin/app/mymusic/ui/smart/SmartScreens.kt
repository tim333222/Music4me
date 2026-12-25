package app.mymusic.ui.smart

import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.combinedClickable
import app.mymusic.ui.sources.externalResults
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.Switch
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.ArtistEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover
import java.util.Calendar

typealias Play = (List<TrackEntity>, Int, Boolean) -> Unit

private fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
    in 5..10 -> "Guten Morgen"
    in 11..17 -> "Hallo"
    in 18..22 -> "Guten Abend"
    else -> "Gute Nacht"
}

@Composable
private fun Title(text: String) = app.mymusic.ui.design.SectionHeader(text)

// ------------------------------------------------------------------ home

private data class PresetCard(val preset: SmartViewModel.Preset, val title: String, val subtitle: String, val from: Color, val to: Color)

private val presetCards = listOf(
    PresetCard(SmartViewModel.Preset.FOR_NOW, "Für jetzt", "Was du um diese Zeit gern hörst", Color(0xFF1DB954), Color(0xFF0B6E99)),
    PresetCard(SmartViewModel.Preset.DAILY1, "Daily Mix 1", "Deine Favoriten & Verwandtes", Color(0xFFFF8A3D), Color(0xFFB8336A)),
    PresetCard(SmartViewModel.Preset.DAILY2, "Daily Mix 2", "Noch mehr von dir", Color(0xFF7B5CFF), Color(0xFF2E9BFF)),
    PresetCard(SmartViewModel.Preset.DAILY3, "Daily Mix 3", "Deine dritte Seite", Color(0xFF00B894), Color(0xFF0B6E99)),
    PresetCard(SmartViewModel.Preset.REDISCOVER, "Wiederentdecken", "Früher geliebt, lange nicht gehört", Color(0xFFFFC145), Color(0xFFFF5E62)),
    PresetCard(SmartViewModel.Preset.GEMS, "Vergessene Perlen", "Kaum gehört – mit gutem Grund dabei", Color(0xFF43C6AC), Color(0xFF191654)),
    PresetCard(SmartViewModel.Preset.DEEP_CUTS, "Deep Cuts", "Abseits der Hits deiner Lieblinge", Color(0xFF8E2DE2), Color(0xFF4A00E0)),
    PresetCard(SmartViewModel.Preset.SURPRISE, "Überrasch mich", "Vertraut trifft Neues", Color(0xFFF953C6), Color(0xFFB91D73)),
    PresetCard(SmartViewModel.Preset.FLOW, "Flow 60", "Eine Stunde ohne Brüche", Color(0xFF11998E), Color(0xFF38EF7D)),
)

private val djExamples = listOf("Deutschrap fürs Auto", "Chillen am Abend, ohne Rap", "Oldies mit Papa", "Gute Laune zum Putzen",
    "Regentag", "Mehr wie das hier", "Überrasch mich", "Vergessene Lieblingssongs")

@Composable
fun HomeScreen(smart: SmartViewModel, currentTrackId: () -> String?, open: (String) -> Unit, onPlay: Play) {
    val recent by smart.recent.collectAsStateWithLifecycle()
    val newAlbums by smart.newAlbums.collectAsStateWithLifecycle()
    val top by smart.topArtists.collectAsStateWithLifecycle()
    val discoveries by smart.discoveries.collectAsStateWithLifecycle()
    val busy by smart.busy.collectAsStateWithLifecycle()
    val message by smart.djMessage.collectAsStateWithLifecycle()
    var input by rememberSaveable { mutableStateOf("") }
    val appPrefs = app.mymusic.ui.theme.LocalAppPrefs.current
    val submit = { text: String ->
        smart.ask(text, currentTrackId(), openMix = { open("mix") }, openSearch = { open("search") }, openDiscover = { open("discover") })
        Unit
    }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item {
            app.mymusic.ui.design.LargeTitle(greeting()) {
                IconButton(onClick = { open("settings") }) { Icon(AppIcons.Settings, "Einstellungen", tint = MaterialTheme.colorScheme.primary) }
            }
        }
        // The DJ first: the heart of the app, one tap away.
        item {
            DjPrompt(input, { input = it }, busy, message, onSubmit = { submit(it) }, onFocus = { if (!busy) { input = ""; smart.prewarmAi() } })
        }
        item { FeatureTiles(open) }
        item {
            // Quick access, like the tile grid at the top of Spotify's home: liked songs + recently played albums.
            val albums = recent.filter { it.albumId != null }.distinctBy { it.albumId }.take(5)
            val tiles = listOf(Triple("liked", "Lieblingssongs", null as String?)) +
                albums.map { Triple("album:${it.albumId}", it.albumTitle ?: it.title, app.mymusic.ui.components.albumCover(it.albumId, it.coverArt)) }
            if (!appPrefs.tipsSeen) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("So geht's", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        listOf(
                            "Titel nach rechts wischen → Warteschlange, nach links → als Nächstes",
                            "Lange auf einen Titel drücken → alle Optionen",
                            "Im Player das Cover wischen → Titel wechseln, nach unten → schließen",
                            "Dem DJ einfach schreiben, z. B. „Deutschrap fürs Auto“ oder „Oldies mit Papa“",
                        ).forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer) }
                        TextButton(onClick = { smart.dismissTips() }) { Text("Verstanden") }
                    }
                }
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                tiles.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { (route, name, cover) -> QuickTile(name, cover, route == "liked", Modifier.weight(1f)) { open(route) } }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        item {
            Title("Deine Mixe")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(presetCards) { c -> MixCard(c.title, c.subtitle, c.from, c.to, enabled = !busy) { smart.openPreset(c.preset) { open("mix") } } }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        }
        val weekly = appPrefs.let { p ->
            listOfNotNull(p.weeklyTopId?.let { Triple(it, "Weekly Top Hits", "Deine Lieblinge dieser Woche") },
                p.weeklyLtnhId?.let { Triple(it, "Long Time No Hear", "Lange nicht gehört, früher geliebt") })
        }
        if (weekly.isNotEmpty()) item {
            Title("Deine Wochen-Playlists")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(weekly, key = { it.first }) { (id, name, sub) ->
                    Box(
                        Modifier.size(width = 220.dp, height = 96.dp)
                            .background(Brush.linearGradient(listOf(Color(0xFFFF375F), Color(0xFFAF52DE))), MaterialTheme.shapes.large)
                            .clickable { open("playlist:$id") }.padding(14.dp)
                    ) {
                        Column(Modifier.align(Alignment.BottomStart)) {
                            Text(name, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
                            Text(sub, color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        if (recent.isNotEmpty()) item {
            Title("Zuletzt gehört")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(recent, key = { _, t -> t.id }) { i, t ->
                    app.mymusic.ui.design.MediaTile(app.mymusic.ui.components.albumCover(t.albumId, t.coverArt), t.title, t.artistCredit, Modifier.width(128.dp)) { onPlay(recent, i, false) }
                }
            }
        }
        if (top.isNotEmpty()) item {
            Title("Radio für dich")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(top, key = { it.id }) { a -> ArtistBubble(a, "Radio") { smart.artistRadio(a.id) { open("mix") } } }
            }
        }
        if (newAlbums.isNotEmpty()) item {
            Title("Neu in deiner Bibliothek")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(newAlbums, key = { it.id }) { a -> AlbumTile(a) { open("album:${a.id}") } }
            }
        }
        if (discoveries.isNotEmpty()) item {
            Title("Könnte dir gefallen")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(discoveries, key = { it.artist.id }) { p -> ArtistBubble(p.artist, p.reason) { open("artist:${p.artist.id}") } }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun ArtistBubble(a: ArtistEntity, caption: String?, onClick: () -> Unit) {
    Column(Modifier.width(104.dp).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Cover(a.coverArt, Modifier.size(96.dp), size = 300, shape = CircleShape)
        Text(a.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
        if (!caption.isNullOrBlank()) Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun AlbumTile(a: AlbumEntity, onClick: () -> Unit) {
    app.mymusic.ui.design.MediaTile(app.mymusic.ui.components.albumCover(a.id, a.coverArt), a.name, a.artistCredit, Modifier.width(132.dp), onClick = onClick)
}

// ------------------------------------------------------------------ mix

@Composable
fun MixScreen(smart: SmartViewModel, onBack: () -> Unit, onPlay: Play) {
    BackHandler(onBack = onBack)
    val m by smart.mix.collectAsStateWithLifecycle()
    val busy by smart.busy.collectAsStateWithLifecycle()
    val failure by smart.djMessage.collectAsStateWithLifecycle()
    val endless by smart.endlessDj.collectAsStateWithLifecycle()
    val showReasons = app.mymusic.ui.theme.LocalAppPrefs.current.showReasons
    val saveMessage by smart.saveMessage.collectAsStateWithLifecycle()
    var saving by remember { mutableStateOf(false) }
    var why by remember { mutableStateOf(false) }
    var wish by remember { mutableStateOf("") }
    val mix = m

    if (saving && mix != null) {
        var name by remember { mutableStateOf(mix.playlist.spec.title) }
        AlertDialog(
            onDismissRequest = { saving = false },
            title = { Text("Als Playlist speichern") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(onClick = { saving = false; smart.saveMix(name.ifBlank { mix.playlist.spec.title }) }) { Text("Speichern") } },
            dismissButton = { TextButton(onClick = { saving = false }) { Text("Abbrechen") } },
        )
    }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item { app.mymusic.ui.design.BackBar("DJ", onBack) }
        if (mix == null) {
            item { Text(if (busy) "Der DJ mischt …" else "Kein Mix geladen.", modifier = Modifier.padding(20.dp)) }
            return@LazyColumn
        }
        item { MixHeader(mix) }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) }
        failure?.let { msg -> item { Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) } }
        if (mix.tracks.isNotEmpty()) item {
            app.mymusic.ui.design.PlayButtons(onPlay = { onPlay(mix.tracks, 0, false) }, onShuffle = { onPlay(mix.tracks, 0, true) })
        }
        item {
            // Endless: the DJ keeps adding fitting songs when the mix is nearly over.
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Repeat, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text("Endlos-DJ", style = MaterialTheme.typography.bodyLarge)
                    Text("Wenn der Mix zu Ende geht, kommen passende neue Songs dazu", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = endless, onCheckedChange = smart::setEndlessDj)
            }
        }
        item { app.mymusic.ui.design.SectionHeader("Nachsteuern") }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { RefineChip("Ruhiger", enabled = !busy, onClick = smart::calmer) }
                item { RefineChip("Mehr Energie", enabled = !busy, onClick = smart::livelier) }
                item { RefineChip("Bekannter", enabled = !busy, onClick = smart::moreFamiliar) }
                item { RefineChip("Mehr Neues", enabled = !busy, onClick = smart::moreDiscovery) }
                item { RefineChip("Ganz andere Songs", enabled = !busy, onClick = smart::freshSongs) }
                item { RefineChip("Neu mischen", enabled = !busy, onClick = smart::regenerate) }
            }
        }
        item {
            // In your own words: "ohne Rap", "eher 90er", "nur deutsch" — added to the request.
            OutlinedTextField(
                value = wish, onValueChange = { wish = it }, singleLine = true, enabled = !busy,
                placeholder = { Text("Sag dem DJ, was anders sein soll …") },
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { if (wish.isNotBlank()) { smart.refine(wish.trim(), null) {}; wish = "" } }),
                trailingIcon = { if (wish.isNotBlank()) IconButton(onClick = { smart.refine(wish.trim(), null) {}; wish = "" }) { Icon(AppIcons.Spark, "Anpassen", tint = MaterialTheme.colorScheme.primary) } },
            )
        }
        item {
            Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { saving = true }) { Icon(AppIcons.PlaylistAdd, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Als Playlist speichern") }
                val lines = (mix.understood + mix.playlist.explanation).distinct()
                if (lines.isNotEmpty() || mix.playlist.warnings.isNotEmpty()) TextButton(onClick = { why = !why }) { Text(if (why) "Weniger" else "Warum diese Songs?") }
            }
            saveMessage?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)) }
        }
        if (why) item {
            app.mymusic.ui.design.InsetGroup {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    (mix.understood + mix.playlist.explanation).distinct().forEach {
                        Text("• $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    mix.playlist.warnings.forEach { Text("⚠ $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        item { app.mymusic.ui.design.SectionHeader("Songs") }
        itemsIndexed(mix.tracks, key = { i, t -> "$i-${t.id}" }) { i, t ->
            SmartTrackRow(t, reason = if (showReasons) mix.playlist.trackReasons[t.id]?.take(2)?.joinToString(" · ") else null) { onPlay(mix.tracks, i, false) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** The mix's "cover": four of its albums as a mosaic, with the DJ spark — like a playlist in Apple Music. */
@Composable
internal fun MixHeader(mix: MixUi) {
    val covers = mix.tracks.map { app.mymusic.ui.components.albumCover(it.albumId, it.coverArt) to (it.albumTitle ?: it.title) }.distinctBy { it.first ?: it.second }.take(4)
    val short = app.mymusic.ui.design.Ds.isShort()
    val size = if (short) 116.dp else 200.dp
    val min = mix.playlist.totalDurationSec / 60
    val meta = "DJ-Mix · ${mix.tracks.size} Titel · ${if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"}"
    val mosaic: @Composable () -> Unit = {
        Box(Modifier.size(size).clip(RoundedCornerShape(12.dp))) {
            if (covers.size >= 4) Column {
                Row { Cover(covers[0].first, Modifier.size(size / 2), size = 300, shape = RectangleShape, title = covers[0].second); Cover(covers[1].first, Modifier.size(size / 2), size = 300, shape = RectangleShape, title = covers[1].second) }
                Row { Cover(covers[2].first, Modifier.size(size / 2), size = 300, shape = RectangleShape, title = covers[2].second); Cover(covers[3].first, Modifier.size(size / 2), size = 300, shape = RectangleShape, title = covers[3].second) }
            } else Cover(covers.firstOrNull()?.first, Modifier.fillMaxSize(), size = 300, shape = RectangleShape, title = mix.playlist.spec.title)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))))
            Icon(AppIcons.Spark, null, Modifier.align(Alignment.BottomStart).padding(10.dp).size(22.dp), tint = Color.White)
        }
    }
    if (short) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        mosaic()
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(mix.playlist.spec.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        mosaic()
        Text(mix.playlist.spec.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 14.dp, start = 24.dp, end = 24.dp))
        Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RefineChip(label: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp))
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SmartTrackRow(t: TrackEntity, reason: String?, onClick: () -> Unit) = app.mymusic.ui.components.SwipeToQueue(t) {
    val menu = app.mymusic.ui.components.LocalTrackMenu.current
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = { menu?.track = t }).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(app.mymusic.ui.components.albumCover(t.albumId, t.coverArt), Modifier.size(48.dp), size = 128, title = t.albumTitle ?: t.title)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.artistCredit ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!reason.isNullOrBlank()) Text(reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        app.mymusic.ui.components.TrackMenuButton(t)
    }
}

// ------------------------------------------------------------------ search

@Composable
fun SearchScreen(smart: SmartViewModel, onBack: () -> Unit, open: (String) -> Unit, onPlay: Play, asTab: Boolean = false) {
    BackHandler(enabled = !asTab, onBack = onBack)
    val topGenres by smart.topGenres.collectAsStateWithLifecycle()
    val recentSearches = app.mymusic.ui.theme.LocalAppPrefs.current.recentSearches.lines().filter { it.isNotBlank() }
    LaunchedEffect(Unit) { if (topGenres.isEmpty()) smart.loadTopGenres() }
    val query by smart.searchQuery.collectAsStateWithLifecycle()
    val r by smart.search.collectAsStateWithLifecycle()
    // External sources: searched in parallel, shown under your own results.
    val sourcesVm: app.mymusic.ui.sources.SourcesViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val playerVm: app.mymusic.ui.player.PlayerViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val external by sourcesVm.external.collectAsStateWithLifecycle()
    val webDav by sourcesVm.webDav.collectAsStateWithLifecycle()
    LaunchedEffect(query) { sourcesVm.search(query) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (!asTab) runCatching { focus.requestFocus() } } // as a tab: no keyboard until you tap the field
    LaunchedEffect(query) { kotlinx.coroutines.delay(1500); if (query.trim().length >= 2) smart.rememberSearch(query) }

    var filter by remember { mutableStateOf("Alles") }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (asTab) app.mymusic.ui.design.LargeTitle("Suchen") else app.mymusic.ui.design.BackBar(null, onBack)
        // Apple-style: a soft grey pill, no outline; "Abbrechen" when there's something to clear.
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    if (query.isEmpty()) Text("Künstler, Songs, Alben – oder ein Wunsch", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    androidx.compose.foundation.text.BasicTextField(
                        value = query, onValueChange = { smart.searchQuery.value = it }, singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                }
                if (query.isNotEmpty()) Icon(AppIcons.Close, "Leeren", Modifier.size(20.dp).clip(CircleShape).clickable { smart.searchQuery.value = "" }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (query.isNotEmpty()) TextButton(onClick = { smart.searchQuery.value = ""; filter = "Alles" }) { Text("Abbrechen") }
        }
        if (query.isBlank()) {
            BrowseStart(recentSearches, topGenres,
                onRecent = { smart.searchQuery.value = it },
                onClear = { smart.clearSearches() },
                onGenre = { g -> smart.ask(g, null, openMix = { open("mix") }, openSearch = {}, openDiscover = { open("discover") }) })
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(listOf("Alles", "Künstler", "Alben", "Titel", "Playlists")) { f ->
                        val on = f == filter
                        Surface(onClick = { filter = f }, shape = CircleShape, color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Text(f, style = MaterialTheme.typography.labelLarge, color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
                        }
                    }
                }
            }
            r.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) } }
            // Top hit: the best artist, big — one tap away (like Apple Music).
            if (filter == "Alles") r.artists.firstOrNull()?.let { a ->
                item {
                    Title("Top-Treffer")
                    Surface(onClick = { open("artist:${a.id}") }, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Cover(a.coverArt, Modifier.size(72.dp), size = 300, shape = CircleShape, title = a.displayName)
                            Column(Modifier.padding(start = 14.dp)) {
                                Text(a.displayName, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Künstler", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            r.didYouMean?.let { dym ->
                item {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Meintest du ", style = MaterialTheme.typography.bodyMedium)
                        SuggestionChip(onClick = { smart.searchQuery.value = dym }, label = { Text(dym) })
                    }
                }
            }
            if (r.artists.isNotEmpty() && filter in setOf("Alles", "Künstler")) {
                item { Title("Künstler") }
                items(if (filter == "Alles") r.artists.drop(1).take(4) else r.artists, key = { "a-${it.id}" }) { a ->
                    Row(Modifier.fillMaxWidth().clickable { open("artist:${a.id}") }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(a.coverArt, Modifier.size(48.dp), size = 128, shape = CircleShape)
                        Text(a.displayName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
            if (r.albums.isNotEmpty() && filter in setOf("Alles", "Alben")) item {
                Title("Alben")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(r.albums, key = { it.id }) { a -> AlbumTile(a) { open("album:${a.id}") } }
                }
            }
            if (r.tracks.isNotEmpty() && filter in setOf("Alles", "Titel")) {
                item { Title("Titel") }
                itemsIndexed(if (filter == "Alles") r.tracks.take(8) else r.tracks, key = { _, t -> "t-${t.id}" }) { i, t ->
                    SmartTrackRow(t, reason = r.trackWhy[t.id]?.takeIf { it.isNotBlank() }) { onPlay(r.tracks, i, false) }
                }
            }
            if (r.playlists.isNotEmpty() && filter in setOf("Alles", "Playlists")) {
                item { Title("Playlists") }
                items(r.playlists, key = { "p-${it.first}" }) { (id, name) ->
                    Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth().clickable { open("playlist:$id") }.padding(horizontal = 16.dp, vertical = 10.dp))
                }
            }
            if (!r.busy && r.error == null && r.artists.isEmpty() && r.albums.isEmpty() && r.tracks.isEmpty() && r.playlists.isEmpty() && r.didYouMean == null) {
                item { Text("In deiner Bibliothek nichts gefunden für „$query“." + if (r.classical.isNotEmpty()) " Aber in deiner Klassik:" else "", modifier = Modifier.padding(16.dp)) }
            }
            // Classical lives in its own world — found here too, clearly apart.
            if (r.classical.isNotEmpty() && filter in setOf("Alles", "Titel")) {
                item { Title("In deiner Klassik") }
                itemsIndexed(r.classical, key = { _, t -> "c-${t.id}" }) { i, t ->
                    SmartTrackRow(t, reason = app.mymusic.data.db.composerOf(t.contributorsJson)) { onPlay(r.classical, i, false) }
                }
            }
            if (filter == "Alles") externalResults(external, webDav != null, sourcesVm, playerVm)
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

// ------------------------------------------------------------------ discover

@Composable
fun DiscoverScreen(smart: SmartViewModel, onBack: () -> Unit, open: (String) -> Unit) {
    BackHandler(onBack = onBack)
    val picks by smart.discoveries.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item {
            IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) { Icon(AppIcons.Back, "Zurück") }
            Text("Könnte dir gefallen", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(horizontal = 16.dp))
            Text("Künstler aus deiner Bibliothek, die du kaum hörst, die aber zu deinen Lieblingen passen.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
        }
        if (picks.isEmpty()) item { Text("Noch zu wenig Hörverlauf – hör ein bisschen, dann wird es hier spannend.", modifier = Modifier.padding(16.dp)) }
        items(picks, key = { it.artist.id }) { p ->
            Row(Modifier.fillMaxWidth().clickable { open("artist:${p.artist.id}") }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(p.artist.coverArt, Modifier.size(56.dp), size = 128, shape = CircleShape)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(p.artist.displayName, style = MaterialTheme.typography.titleMedium)
                    Text(p.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}


/** Three doors on the home screen: discover new music, look back, tidy up. */
@Composable
internal fun FeatureTiles(open: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(Triple("Entdecken", "discover", listOf(Color(0xFFFF375F), Color(0xFFFF9F0A))),
            Triple("Rückblick", "review", listOf(Color(0xFF5E5CE6), Color(0xFFBF5AF2))),
            Triple("Aufräumen", "cleanup", listOf(Color(0xFF30B0C7), Color(0xFF34C759)))).forEach { (label, route, colors) ->
            Box(Modifier.weight(1f).height(if (app.mymusic.ui.design.Ds.isShort()) 52.dp else 64.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                .background(Brush.linearGradient(colors)).clickable { open(route) }.padding(10.dp)) {
                Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.BottomStart))
            }
        }
    }
}

/** A compact tile of the quick-access grid on the home screen. */
@Composable
internal fun QuickTile(name: String, cover: String?, liked: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.height(52.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainer).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (liked) Box(Modifier.size(52.dp).background(Brush.linearGradient(listOf(Color(0xFFFF375F), Color(0xFFAF52DE)))), contentAlignment = Alignment.Center) {
            Icon(AppIcons.Favorite, null, tint = Color.White)
        } else Cover(cover, Modifier.size(52.dp), size = 128, shape = androidx.compose.ui.graphics.RectangleShape, title = name)
        // Breaks at the hyphen ("Goldberg-" / "Variationen"), never in the middle of a word.
        Text(name, style = MaterialTheme.typography.labelLarge.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Paragraph,
            hyphens = androidx.compose.ui.text.style.Hyphens.Auto), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp))
    }
}

private val genreColors = listOf(
    Color(0xFFE13300), Color(0xFF1E3264), Color(0xFF8D67AB), Color(0xFF148A08),
    Color(0xFFDC148C), Color(0xFF477D95), Color(0xFFBA5D07), Color(0xFF509BF5),
)

/** Start of the search tab: recent searches and your top genres as colourful tiles. */
@Composable
internal fun BrowseStart(recent: List<String>, genres: List<String>, onRecent: (String) -> Unit, onClear: () -> Unit, onGenre: (String) -> Unit) {
    val short = app.mymusic.ui.design.Ds.isShort()
    LazyColumn(Modifier.fillMaxSize()) {
        if (recent.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Zuletzt gesucht", action = "Löschen", onAction = onClear) }
            items(recent.take(5), key = { "r-$it" }) { q ->
                Row(Modifier.fillMaxWidth().clickable { onRecent(q) }.padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Search, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(q, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        // Moods and moments: one tap and the DJ mixes it from your music.
        item { app.mymusic.ui.design.SectionHeader("Stimmungen & Momente") }
        items(moods.chunked(2), key = { "m-" + it.joinToString { m -> m.first } }) { pair ->
            TileRow(pair.map { it.first to it.second }, if (short) 72.dp else 96.dp, onGenre)
        }
        if (genres.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Deine Genres") }
            items(genres.chunked(2), key = { "g-" + it.joinToString() }) { pair ->
                TileRow(pair.map { g -> g.replaceFirstChar { it.uppercase() } to genreColors[(g.hashCode() and 0x7fffffff) % genreColors.size] }, if (short) 72.dp else 96.dp, onGenre)
            }
        }
        item {
            Text("Tipp auf eine Kachel – der DJ macht sofort einen Mix daraus. Oder schreib einen Wunsch ins Suchfeld.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
        }
    }
}

private val moods = listOf(
    "Zum Einschlafen" to Color(0xFF3A4A8C), "Konzentration" to Color(0xFF2E7D6B), "Gute Laune" to Color(0xFFE08A1E),
    "Workout" to Color(0xFFD13A4A), "Chillen" to Color(0xFF5A7FA8), "Autofahrt" to Color(0xFF7B4FB0),
    "Party" to Color(0xFFC2358B), "Regentag" to Color(0xFF4F6372),
)

@Composable
private fun TileRow(tiles: List<Pair<String, Color>>, height: androidx.compose.ui.unit.Dp, onTap: (String) -> Unit) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        tiles.forEach { (label, color) ->
            Box(Modifier.weight(1f).height(height).clip(RoundedCornerShape(12.dp))
                .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.72f)))).clickable { onTap(label) }.padding(12.dp)) {
                Text(label, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.BottomStart))
            }
        }
        if (tiles.size == 1) Spacer(Modifier.weight(1f))
    }
}

/** The DJ prompt: one calm field with a spark, example wishes underneath. */
@Composable
internal fun DjPrompt(input: String, onInput: (String) -> Unit, busy: Boolean, message: String?, onSubmit: (String) -> Unit, onFocus: () -> Unit) {
    Column(Modifier.padding(top = 6.dp)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(32.dp).background(Brush.linearGradient(listOf(Color(0xFFFF375F), Color(0xFFAF52DE))), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(AppIcons.Spark, null, tint = Color.White, modifier = Modifier.size(18.dp))
                }
                androidx.compose.material3.TextField(
                    value = input, onValueChange = onInput, singleLine = true,
                    placeholder = { Text("Was möchtest du hören?") },
                    colors = androidx.compose.material3.TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSubmit(input) }),
                    modifier = Modifier.weight(1f).onFocusChanged { if (it.isFocused) onFocus() },
                )
                if (busy) CircularProgressIndicator(Modifier.size(20.dp).padding(end = 8.dp), strokeWidth = 2.dp)
                else if (input.isNotBlank()) IconButton(onClick = { onSubmit(input) }) { Icon(AppIcons.Send, "Los", tint = MaterialTheme.colorScheme.primary) }
            }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
            items(djExamples) { ex ->
                Text(ex, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable { onInput(ex); onSubmit(ex) }.padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }
    }
}

/** A mix as a colourful card (like the mixes in Apple Music). */
@Composable
internal fun MixCard(title: String, subtitle: String, from: Color, to: Color, enabled: Boolean = true, onClick: () -> Unit) {
    val side = if (app.mymusic.ui.design.Ds.isShort()) 136.dp else 152.dp
    Box(
        Modifier.size(side).clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(Brush.linearGradient(listOf(from, to)))
            .clickable(enabled = enabled, onClick = onClick).padding(12.dp)
    ) {
        Icon(AppIcons.Spark, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(20.dp))
        Column(Modifier.align(Alignment.BottomStart)) {
            Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Sample data for screenshot tests of the home screen. */
internal val PresetSamples: List<Triple<String, String, Pair<Color, Color>>> get() = presetCards.map { Triple(it.title, it.subtitle, it.from to it.to) }
