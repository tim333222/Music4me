@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.mymusic.ui.library

import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.combinedClickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.exoplayer.offline.Download
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.download.OfflineManager
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover
import app.mymusic.ui.smart.ArtistPick
import app.mymusic.ui.smart.DiscoverScreen
import app.mymusic.ui.smart.HomeScreen
import app.mymusic.ui.smart.MixScreen
import app.mymusic.ui.smart.SearchScreen
import app.mymusic.ui.smart.SmartViewModel
import androidx.compose.material3.AssistChip
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.style.TextAlign
import java.text.DateFormat
import java.util.Date

enum class Section(val label: String, val icon: ImageVector) {
    HOME("Start", AppIcons.Home),
    SEARCH("Suche", AppIcons.Search),
    LIBRARY("Bibliothek", AppIcons.Library),
}

/** Filter chips of the library (one place for everything you own, like Spotify's "Your Library"). */
private enum class LibraryFilter(val label: String) {
    SONGS("Alle Titel"), PLAYLISTS("Playlists"), ALBUMS("Alben"), ARTISTS("Künstler"), PODCASTS("Podcasts"), DOWNLOADED("Heruntergeladen"),
}

typealias PlayAction = (List<TrackEntity>, Int, Boolean) -> Unit

private fun bytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
    else -> "${b / 1024} KB"
}

private fun minutes(sec: Int?): String? = sec?.let { if (it >= 3600) "%d h %02d min".format(it / 3600, it % 3600 / 60) else "${it / 60} min" }

// ------------------------------------------------------------------ section screens

@Composable
fun SectionScreen(section: Section, vm: LibraryViewModel, smart: SmartViewModel, currentTrackId: () -> String?, open: (String) -> Unit, onPlay: PlayAction) {
    when (section) {
        Section.HOME -> HomeScreen(smart, currentTrackId, open, onPlay)
        Section.SEARCH -> SearchScreen(smart, onBack = {}, open = open, onPlay = onPlay, asTab = true)
        Section.LIBRARY -> PullToSync(vm) { LibraryHome(vm, open, onPlay) }
    }
}

@Composable
private fun LibraryHome(vm: LibraryViewModel, open: (String) -> Unit, onPlay: PlayAction) {
    var filterName by rememberSaveable { mutableStateOf(LibraryFilter.SONGS.name) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    val filter = LibraryFilter.entries.firstOrNull { it.name == filterName } ?: LibraryFilter.PLAYLISTS
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        LibraryHeader(vm, "Bibliothek", open, onSearch = { searching = !searching; if (!searching) query = "" })
        if (searching) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true, placeholder = { Text("In deiner Bibliothek suchen") },
                leadingIcon = { Icon(AppIcons.Search, null) },
                trailingIcon = { IconButton(onClick = { query = ""; searching = false }) { Icon(AppIcons.Close, "Schließen") } },
                shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(LibraryFilter.entries.toList(), key = { it.name }) { f ->
                FilterChip(selected = f == filter, onClick = { filterName = f.name }, label = { Text(f.label) })
            }
        }
        if (query.isNotBlank()) { LibrarySearch(vm, query, open); return@Column }
        when (filter) {
            LibraryFilter.PLAYLISTS -> { LikedSongsRow(vm) { open("liked") }; PlaylistsList(vm, open) }
            LibraryFilter.SONGS -> SongsList(vm, onPlay)
            LibraryFilter.ALBUMS -> AlbumsGrid(vm, open)
            LibraryFilter.ARTISTS -> ArtistsList(vm, open)
            LibraryFilter.PODCASTS -> app.mymusic.ui.podcast.PodcastsSection(open, embedded = true)
            LibraryFilter.DOWNLOADED -> OfflinePanel(vm)
        }
    }
}

/** Pull down to fetch the newest data from your hub (like Spotify's refresh gesture). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun PullToSync(vm: LibraryViewModel, content: @Composable () -> Unit) {
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(isRefreshing = refreshing, onRefresh = {
        refreshing = true; vm.startSync()
        scope.launch { kotlinx.coroutines.delay(2500); refreshing = false }
    }) { content() }
}

/** Every song in your library, sortable. */
@Composable
private fun SongsList(vm: LibraryViewModel, onPlay: PlayAction) {
    val songs by vm.songs.collectAsStateWithLifecycle()
    val sort by vm.songSort.collectAsStateWithLifecycle()
    val snap by vm.downloads.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(LibraryViewModel.SongSort.entries.toList(), key = { it.name }) { s ->
                    FilterChip(selected = s == sort, onClick = { vm.songSort.value = s }, label = { Text(s.label) })
                }
            }
        }
        if (songs.isNotEmpty()) item {
            Text("${songs.size} Titel", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, top = 6.dp))
            ActionRow(songs, snap.states, false, onPlay, null)
        }
        itemsIndexed(songs, key = { _, t -> t.id }) { i, t ->
            TrackRow(t, cover = true, number = null, showCredit = true, offlineState = snap.states[t.id]) { onPlay(songs, i, false) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** One search across playlists, albums and artists of your own library. */
@Composable
private fun LibrarySearch(vm: LibraryViewModel, query: String, open: (String) -> Unit) {
    val artists by vm.artists.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val key = app.mymusic.core.text.TextNormalizer.matchKey(query)
    fun hit(s: String?) = s != null && app.mymusic.core.text.TextNormalizer.matchKey(s).contains(key)
    val rows = remember(query, artists, albums, playlists) {
        playlists.filter { hit(it.name) }.map { Triple("playlist:${it.id}", it.name, "Playlist" to it.coverArt) } +
            artists.filter { hit(it.displayName) }.take(30).map { Triple("artist:${it.id}", it.displayName, "Künstler" to it.coverArt) } +
            albums.filter { hit(it.name) || hit(it.artistCredit) }.take(50).map { Triple("album:${it.id}", it.name, "Album · ${it.artistCredit ?: ""}" to it.coverArt) }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (rows.isEmpty()) item { Text("Nichts in deiner Bibliothek gefunden.", modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(rows, key = { it.first }) { (route, title, meta) ->
            ListItem(
                headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(meta.first, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingContent = { Cover(meta.second, Modifier.size(48.dp), size = 128, shape = if (route.startsWith("artist:")) CircleShape else MaterialTheme.shapes.small) },
                modifier = Modifier.clickable { open(route) },
            )
        }
    }
}

/** "Lieblingssongs" — always on top of your playlists. */
@Composable
private fun LikedSongsRow(vm: LibraryViewModel, onClick: () -> Unit) {
    val liked by vm.liked.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp).background(Brush.linearGradient(listOf(Color(0xFF5B3CC4), Color(0xFFB8E1F5))), MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
            Icon(AppIcons.Favorite, null, tint = Color.White)
        }
        Column(Modifier.padding(start = 12.dp)) {
            Text("Lieblingssongs", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text("Playlist · ${liked.size} Titel", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LikedScreen(vm: LibraryViewModel, onBack: () -> Unit, onPlay: PlayAction) {
    val tracks by vm.liked.collectAsStateWithLifecycle()
    val snap by vm.downloads.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xFF5B3CC4), MaterialTheme.colorScheme.background))).statusBarsPadding()) {
                Column(Modifier.padding(bottom = 8.dp)) {
                    IconButton(onClick = onBack) { Icon(AppIcons.Back, "Zurück") }
                    Text("Lieblingssongs", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp))
                    Text("${tracks.size} Titel · alles, was du mit ♥ markiert hast", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
        if (tracks.isNotEmpty()) item { ActionRow(tracks, snap.states, false, onPlay, null) }
        else item { Text("Tippe im Player oder im Titel-Menü auf ♥, dann landet der Song hier.", modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        itemsIndexed(tracks, key = { _, t -> t.id }) { i, t ->
            TrackRow(t, cover = true, number = null, showCredit = true, offlineState = snap.states[t.id]) { onPlay(tracks, i, false) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun LibraryHeader(vm: LibraryViewModel, title: String, open: (String) -> Unit, onSearch: (() -> Unit)? = null) {
    val sync by vm.sync.collectAsStateWithLifecycle()
    val summary by vm.lastSync.collectAsStateWithLifecycle()
    Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            if (sync.running) CircularProgressIndicator(Modifier.size(22.dp).padding(end = 4.dp), strokeWidth = 2.dp)
            else IconButton(onClick = vm::startSync) { Icon(AppIcons.Refresh, "Bibliothek aktualisieren") }
            onSearch?.let { IconButton(onClick = it) { Icon(AppIcons.Search, "In der Bibliothek suchen") } }
            IconButton(onClick = { open("settings") }) { Icon(AppIcons.Settings, "Einstellungen") }
        }
        val line = when {
            sync.running -> "${sync.phase}${sync.done?.let { " · $it" } ?: ""}"
            sync.error != null -> sync.error
            else -> summary?.let { s ->
                "${s.tracks} Titel · ${s.artists} Künstler · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.lastSyncAtMs)) +
                    (if (s.missing > 0) " · ${s.missing} nicht mehr auf dem Server" else "")
            }
        }
        line?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (sync.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (sync.error != null) sync.details?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = true, label = { Text(label) },
        leadingIcon = { Icon(AppIcons.Search, null) },
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun ArtistsList(vm: LibraryViewModel, open: (String) -> Unit) {
    val artists by vm.artists.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val sort by vm.artistSort.collectAsStateWithLifecycle()
    val mainOnly by vm.mainArtistsOnly.collectAsStateWithLifecycle()
    val rebuilding by vm.rebuilding.collectAsStateWithLifecycle()
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { FilterChip(selected = sort == LibraryViewModel.ArtistSort.AZ, onClick = { vm.artistSort.value = LibraryViewModel.ArtistSort.AZ }, label = { Text("A–Z") }) }
        item { FilterChip(selected = sort == LibraryViewModel.ArtistSort.POPULAR, onClick = { vm.artistSort.value = LibraryViewModel.ArtistSort.POPULAR }, label = { Text("Meistgehört") }) }
        item { FilterChip(selected = sort == LibraryViewModel.ArtistSort.TRACKS, onClick = { vm.artistSort.value = LibraryViewModel.ArtistSort.TRACKS }, label = { Text("Meiste Titel") }) }
        item { FilterChip(selected = mainOnly, onClick = { vm.mainArtistsOnly.value = !mainOnly }, label = { Text("Nur Hauptkünstler") }) }
    }
    SearchField(query, { vm.query.value = it }, "Künstler suchen")
    if (rebuilding) Text("Künstler werden neu sortiert …", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 16.dp))
    LazyColumn(Modifier.fillMaxSize()) {
        var lastLetter: Char? = null
        var headers = 0 // header keys must be unique even if a letter group appears twice
        for (a in artists) {
            if (sort == LibraryViewModel.ArtistSort.AZ && query.isBlank()) {
                val letter = a.sortKey.firstOrNull()?.takeIf { it in 'a'..'z' }?.uppercaseChar() ?: '#'
                if (letter != lastLetter) {
                    lastLetter = letter
                    item(key = "letter-$letter-${headers++}") {
                        Text(letter.toString(), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 2.dp))
                    }
                }
            }
            item(key = a.id) {
            val parts = buildList {
                if (a.primaryCount > 0) add("${a.primaryCount} Titel")
                if (a.featuredCount > 0) add("${a.featuredCount}× als Gast")
                if (a.remixCount > 0) add("${a.remixCount} Remixe")
                if (a.primaryCount == 0 && a.albumCount > 0) add("${a.albumCount} Alben")
            }
            ListItem(
                leadingContent = { Cover(a.coverArt, Modifier.size(52.dp), size = 128, shape = CircleShape) },
                headlineContent = { Text(a.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(parts.joinToString(" · "), maxLines = 1) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable { open("artist:${a.id}") },
            )
            }
        }
    }
}

@Composable
private fun AlbumsGrid(vm: LibraryViewModel, open: (String) -> Unit) {
    val albums by vm.albums.collectAsStateWithLifecycle()
    val query by vm.albumQuery.collectAsStateWithLifecycle()
    val sort by vm.albumSort.collectAsStateWithLifecycle()
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            LibraryViewModel.AlbumSort.NAME to "A–Z", LibraryViewModel.AlbumSort.ARTIST to "Künstler",
            LibraryViewModel.AlbumSort.YEAR to "Erscheinungsjahr", LibraryViewModel.AlbumSort.ADDED to "Neu hinzugefügt",
        ).forEach { (value, label) -> item { FilterChip(selected = sort == value, onClick = { vm.albumSort.value = value }, label = { Text(label) }) } }
    }
    SearchField(query, { vm.albumQuery.value = it }, "Album oder Künstler suchen")
    LazyVerticalGrid(
        columns = GridCells.Adaptive(150.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(albums, key = { it.id }) { a -> AlbumCard(a, Modifier.fillMaxWidth()) { open("album:${a.id}") } }
    }
}

@Composable
private fun AlbumCard(a: AlbumEntity, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clickable(onClick = onClick)) {
        Cover(app.mymusic.ui.components.albumCover(a.id, a.coverArt), Modifier.fillMaxWidth().aspectRatio(1f), size = 300, shape = MaterialTheme.shapes.medium, title = a.name)
        Spacer(Modifier.height(6.dp))
        Text(a.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(a.artistCredit, a.year?.toString()).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlaylistsList(vm: LibraryViewModel, open: (String) -> Unit) {
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    if (playlists.isEmpty()) {
        Text("Keine Playlists auf dem Server gefunden. Nach dem nächsten Aktualisieren erscheinen sie hier.",
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(playlists, key = { it.id }) { p ->
            val offline = rules.any { it.key == OfflineManager.key(OfflineManager.PLAYLIST, p.id) }
            ListItem(
                leadingContent = { Cover(p.coverArt, Modifier.size(56.dp), size = 128) },
                headlineContent = { Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(listOfNotNull(p.songCount?.let { "$it Titel" }, minutes(p.durationSec)).joinToString(" · ")) },
                trailingContent = {
                    if (p.id.startsWith("local:")) Text("⏳", style = MaterialTheme.typography.titleMedium)
                    else if (offline) Icon(AppIcons.DownloadDone, "Offline", tint = MaterialTheme.colorScheme.primary)
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable { open("playlist:${p.id}") },
            )
        }
    }
}

@Composable
private fun OfflinePanel(vm: LibraryViewModel) {
    val snap by vm.downloads.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    val wifi by vm.wifiOnly.collectAsStateWithLifecycle()
    val total by vm.trackCount.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Alle Offline-Daten löschen?") },
            text = { Text("Alle heruntergeladenen Titel werden vom Gerät entfernt (${bytes(snap.bytesOnDevice)}). Auf deinem Server bleibt alles erhalten.") },
            confirmButton = { TextButton(onClick = { confirm = false; vm.removeAllOffline() }) { Text("Löschen") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen") } },
        )
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("${snap.completed} von $total Titeln", style = MaterialTheme.typography.headlineSmall)
        Text("${bytes(snap.bytesOnDevice)} auf dem Gerät", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (snap.pending > 0) Text("${snap.pending} Titel werden geladen …", color = MaterialTheme.colorScheme.primary)
        if (snap.failed > 0) Text("${snap.failed} fehlgeschlagen – werden beim nächsten Aktualisieren erneut versucht.", color = MaterialTheme.colorScheme.error)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Nur über WLAN laden", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(checked = wifi, onCheckedChange = vm::setWifiOnly)
        }
        if (rules.none { it.kind == OfflineManager.LIBRARY }) {
            Button(onClick = { vm.setOffline(OfflineManager.LIBRARY, null, "Ganze Bibliothek", true) }, modifier = Modifier.fillMaxWidth()) {
                Icon(AppIcons.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Ganze Bibliothek offline speichern")
            }
        }
        Text("Offline gespeichert", style = MaterialTheme.typography.titleMedium)
        if (rules.isEmpty()) {
            Text("Noch nichts. Tippe bei einem Künstler, Album oder einer Playlist auf das Download-Symbol – oder speichere oben die ganze Bibliothek. Neue Titel werden bei jedem Aktualisieren automatisch nachgeladen.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        rules.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.DownloadDone, null, tint = MaterialTheme.colorScheme.primary)
                Text(r.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(start = 12.dp))
                TextButton(onClick = { vm.removeRule(r.key) }) { Text("Entfernen") }
            }
        }
        if (snap.states.isNotEmpty()) OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Alle Offline-Daten löschen") }
    }
}

// ------------------------------------------------------------------ detail screens

/** route = "artist:ID" | "album:ID" | "playlist:ID" | "mix" | "search" | "discover" */
@Composable
fun DetailScreen(route: String, vm: LibraryViewModel, smart: SmartViewModel, onBack: () -> Unit, open: (String) -> Unit, onPlay: PlayAction) {
    BackHandler(onBack = onBack)
    val kind = route.substringBefore(':')
    val id = route.substringAfter(':')
    when (kind) {
        "mix" -> MixScreen(smart, onBack, onPlay)
        "search" -> SearchScreen(smart, onBack, open, onPlay)
        "liked" -> LikedScreen(vm, onBack, onPlay)
        "discover" -> DiscoverScreen(smart, onBack, open)
        "artist" -> ArtistDetail(vm, smart, id, onBack, open, onPlay)
        "album" -> AlbumDetail(vm, smart, id, onBack, open, onPlay)
        "playlist" -> PlaylistDetail(vm, id, onBack, onPlay)
        "offline" -> Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(AppIcons.Back, "Zurück") }
                Text("Offline", style = MaterialTheme.typography.headlineMedium)
            }
            OfflinePanel(vm)
        }
        "podcast" -> app.mymusic.ui.podcast.PodcastDetail(id, onBack)
        "podcast-search" -> app.mymusic.ui.podcast.PodcastSearch(onBack, open)
    }
}

@Composable
private fun Hero(coverArt: String?, title: String, subtitle: String?, onBack: () -> Unit) {
    val bg = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().height(300.dp)) {
        Cover(coverArt, Modifier.fillMaxSize(), size = 600, shape = RectangleShape)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(bg.copy(alpha = 0.35f), Color.Transparent, bg.copy(alpha = 0.75f), bg))))
        IconButton(
            onClick = onBack,
            colors = IconButtonDefaults.iconButtonColors(containerColor = bg.copy(alpha = 0.6f)),
            modifier = Modifier.statusBarsPadding().padding(8.dp),
        ) { Icon(AppIcons.Back, "Zurück") }
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.headlineLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun ActionRow(tracks: List<TrackEntity>, states: Map<String, Int>, offline: Boolean, onPlay: PlayAction, onToggleOffline: (() -> Unit)?) {
    val done = tracks.count { states[it.id] == Download.STATE_COMPLETED }
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        onToggleOffline?.let {
            IconButton(onClick = it) {
                Icon(if (offline) AppIcons.DownloadDone else AppIcons.Download, if (offline) "Offline gespeichert – entfernen" else "Offline speichern",
                    tint = if (offline) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (offline || done > 0) Text("$done/${tracks.size} offline", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        IconButton(onClick = { onPlay(tracks, 0, true) }, modifier = Modifier.size(52.dp)) {
            Icon(AppIcons.Shuffle, "Zufällig abspielen", Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(8.dp))
        androidx.compose.material3.FilledIconButton(onClick = { onPlay(tracks, 0, false) }, modifier = Modifier.size(58.dp), shape = CircleShape) {
            Icon(AppIcons.Play, "Abspielen", Modifier.size(32.dp))
        }
    }
}

@Composable
private fun ArtistDetail(vm: LibraryViewModel, smart: SmartViewModel, artistId: String, onBack: () -> Unit, open: (String) -> Unit, onPlay: PlayAction) {
    val related by produceState(emptyList<ArtistPick>(), artistId) { value = smart.related(artistId) }
    val hasCollabs by produceState(false, artistId) { value = smart.hasCollaborations(artistId) }
    val artist by remember(artistId) { vm.artist(artistId) }.collectAsStateWithLifecycle(initialValue = null)
    val rows by remember(artistId) { vm.tracks(artistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val albums by remember(artistId) { vm.albumsForArtist(artistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val top by remember(artistId) { vm.topTracks(artistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val rules by vm.rules.collectAsStateWithLifecycle()
    val snap by vm.downloads.collectAsStateWithLifecycle()
    val offline = rules.any { it.key == OfflineManager.key(OfflineManager.ARTIST, artistId) || it.kind == OfflineManager.LIBRARY }
    val all = rows.map { it.track }.distinctBy { it.id }
    val sections = listOf("PRIMARY" to "Titel", "FEATURED" to "Als Gast", "REMIXER" to "Remixe")
    val subtitle = artist?.let { a ->
        listOfNotNull(
            a.primaryCount.takeIf { it > 0 }?.let { "$it Titel" },
            a.featuredCount.takeIf { it > 0 }?.let { "$it× als Gast" },
            a.remixCount.takeIf { it > 0 }?.let { "$it Remixe" },
        ).joinToString(" · ")
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item { Hero(artist?.coverArt, artist?.displayName ?: "", subtitle, onBack) }
        if (all.isNotEmpty()) item {
            Column {
                ActionRow(all, snap.states, offline, onPlay) { vm.setOffline(OfflineManager.ARTIST, artistId, artist?.displayName ?: "Künstler", !offline) }
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        AssistChip(onClick = { smart.artistRadio(artistId) { open("mix") } }, label = { Text("Radio") },
                            leadingIcon = { Icon(AppIcons.Spark, null, Modifier.size(18.dp)) })
                    }
                    if (hasCollabs) item {
                        AssistChip(onClick = { smart.collaborations(artistId) { open("mix") } }, label = { Text("Kollaborationen") },
                            leadingIcon = { Icon(AppIcons.Person, null, Modifier.size(18.dp)) })
                    }
                }
            }
        }
        if (top.size >= 3 && all.size > 5) {
            item(key = "h-top") { SectionTitle("Beliebt") }
            itemsIndexed(top, key = { _, t -> "top-${t.id}" }) { i, t ->
                TrackRow(t, cover = true, number = null, showCredit = false, offlineState = snap.states[t.id]) { onPlay(top, i, false) }
            }
        }
        if (albums.isNotEmpty()) item {
            Column {
                SectionTitle("Alben (${albums.size})")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(albums, key = { it.id }) { a -> AlbumCard(a, Modifier.width(140.dp)) { open("album:${a.id}") } }
                }
            }
        }
        for ((role, label) in sections) {
            val list = rows.filter { it.role == role }
            if (list.isEmpty()) continue
            item(key = "h-$role") { SectionTitle("$label (${list.size})") }
            val tracks = list.map { it.track }
            itemsIndexed(list, key = { _, r -> "$role-${r.track.id}" }) { i, row ->
                TrackRow(row.track, cover = true, number = null, showCredit = role != "PRIMARY", offlineState = snap.states[row.track.id]) { onPlay(tracks, i, false) }
            }
        }
        if (related.isNotEmpty()) item {
            Column {
                SectionTitle("Ähnliche Künstler")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(related, key = { it.artist.id }) { p ->
                        Column(Modifier.width(110.dp).clickable { open("artist:${p.artist.id}") }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Cover(p.artist.coverArt, Modifier.size(96.dp), size = 300, shape = CircleShape)
                            Text(p.artist.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                            Text(p.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun AlbumDetail(vm: LibraryViewModel, smart: SmartViewModel, albumId: String, onBack: () -> Unit, open: (String) -> Unit, onPlay: PlayAction) {
    val albumArtists by remember(albumId) { vm.artistsForAlbum(albumId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val mainArtistId = albumArtists.firstOrNull()?.id
    val moreByArtist by remember(mainArtistId) { mainArtistId?.let { vm.albumsForArtist(it) } ?: kotlinx.coroutines.flow.flowOf(emptyList()) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val album by remember(albumId) { vm.album(albumId) }.collectAsStateWithLifecycle(initialValue = null)
    val tracks by remember(albumId) { vm.albumTracks(albumId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val rules by vm.rules.collectAsStateWithLifecycle()
    val snap by vm.downloads.collectAsStateWithLifecycle()
    val offline = rules.any { it.key == OfflineManager.key(OfflineManager.ALBUM, albumId) || it.kind == OfflineManager.LIBRARY }
    val subtitle = album?.let { a -> listOfNotNull(a.artistCredit, a.year?.toString(), "${tracks.size} Titel", minutes(a.durationSec)).joinToString(" · ") }
    val multiDisc = tracks.mapNotNull { it.discNumber }.toSet().size > 1

    LazyColumn(Modifier.fillMaxSize()) {
        item { Hero(app.mymusic.ui.components.albumCover(albumId, album?.coverArt), album?.name ?: "", subtitle, onBack) }
        if (tracks.isNotEmpty()) item {
            Column {
                ActionRow(tracks, snap.states, offline, onPlay) { vm.setOffline(OfflineManager.ALBUM, albumId, "Album: ${album?.name ?: ""}", !offline) }
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        AssistChip(onClick = { smart.albumJourney(albumId) { open("mix") } }, label = { Text("Album + Ähnliches") },
                            leadingIcon = { Icon(AppIcons.Spark, null, Modifier.size(18.dp)) })
                    }
                    items(albumArtists, key = { "aa-${it.id}" }) { a ->
                        AssistChip(onClick = { open("artist:${a.id}") }, label = { Text(a.displayName) },
                            leadingIcon = { Cover(a.coverArt, Modifier.size(22.dp), size = 128, shape = CircleShape) })
                    }
                }
            }
        }
        itemsIndexed(tracks, key = { _, t -> t.id }) { i, t ->
            Column {
                if (multiDisc && (i == 0 || tracks[i - 1].discNumber != t.discNumber)) SectionTitle("CD ${t.discNumber ?: 1}")
                val showCredit = album?.artistCredit != null && t.artistCredit != album?.artistCredit
                TrackRow(t, cover = false, number = t.trackNumber, showCredit = showCredit, offlineState = snap.states[t.id], hideAlbum = true) { onPlay(tracks, i, false) }
            }
        }
        val others = moreByArtist.filter { it.id != albumId }
        if (others.isNotEmpty()) item {
            Column {
                SectionTitle("Mehr von ${albumArtists.firstOrNull()?.displayName ?: ""}")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(others, key = { it.id }) { a -> AlbumCard(a, Modifier.width(140.dp)) { open("album:${a.id}") } }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun PlaylistDetail(vm: LibraryViewModel, playlistId: String, onBack: () -> Unit, onPlay: PlayAction) {
    val playlist by remember(playlistId) { vm.playlist(playlistId) }.collectAsStateWithLifecycle(initialValue = null)
    val tracks by remember(playlistId) { vm.playlistTracks(playlistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val rules by vm.rules.collectAsStateWithLifecycle()
    val snap by vm.downloads.collectAsStateWithLifecycle()
    val offline = rules.any { it.key == OfflineManager.key(OfflineManager.PLAYLIST, playlistId) || it.kind == OfflineManager.LIBRARY }
    val subtitle = listOfNotNull("${tracks.size} Titel", minutes(playlist?.durationSec), playlist?.comment,
        if (playlistId.startsWith("local:")) "⏳ wartet auf Upload zu deinem Server" else null).joinToString(" · ")

    LazyColumn(Modifier.fillMaxSize()) {
        item { Hero(playlist?.coverArt, playlist?.name ?: "", subtitle, onBack) }
        if (tracks.isNotEmpty()) item {
            ActionRow(tracks, snap.states, offline, onPlay) { vm.setOffline(OfflineManager.PLAYLIST, playlistId, "Playlist: ${playlist?.name ?: ""}", !offline) }
        }
        itemsIndexed(tracks, key = { i, t -> "$i-${t.id}" }) { i, t ->
            TrackRow(t, cover = true, number = null, showCredit = true, offlineState = snap.states[t.id]) { onPlay(tracks, i, false) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp))
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TrackRow(
    t: TrackEntity, cover: Boolean, number: Int?, showCredit: Boolean, offlineState: Int?,
    hideAlbum: Boolean = false, onClick: () -> Unit,
) {
    val meta = listOfNotNull(
        if (showCredit) t.artistCredit else null,
        if (hideAlbum) null else t.albumTitle,
        if (hideAlbum) null else t.year?.toString(),
        t.durationSec?.let { "%d:%02d".format(it / 60, it % 60) },
    ).joinToString(" · ")
    app.mymusic.ui.components.SwipeToQueue(t) {
    val menu = app.mymusic.ui.components.LocalTrackMenu.current
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = { menu?.track = t }).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        when {
            cover -> Cover(app.mymusic.ui.components.albumCover(t.albumId, t.coverArt), Modifier.size(46.dp), size = 128, title = t.albumTitle ?: t.title)
            else -> Text(number?.toString() ?: "–", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(32.dp))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when (offlineState) {
            Download.STATE_COMPLETED -> Icon(AppIcons.DownloadDone, "Offline", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING ->
                Icon(AppIcons.Download, "Wird geladen", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        app.mymusic.ui.components.TrackMenuButton(t)
    }
    }
}
