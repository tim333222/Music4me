@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.mymusic.ui.library

import app.mymusic.ui.design.tileRows
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.combinedClickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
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
import app.mymusic.data.db.ArtistEntity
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
    /** Classical music: its own world, never mixed with the rest. */
    CLASSICAL("Klassik", AppIcons.Classical),
}

/** Filter chips of the library (one place for everything you own, like Spotify's "Your Library"). */
internal enum class LibraryFilter(val label: String) {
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
        Section.CLASSICAL -> app.mymusic.ui.classical.ClassicalHome(smart, open, onPlay)
    }
}

@Composable
private fun LibraryHome(vm: LibraryViewModel, open: (String) -> Unit, onPlay: PlayAction) {
    var categoryName by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    val category = categoryName?.let { n -> LibraryFilter.entries.firstOrNull { it.name == n } }
    BackHandler(enabled = category != null) { categoryName = null }
    if (category != null) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            app.mymusic.ui.design.BackBar(category.label, onBack = { categoryName = null })
            when (category) {
                LibraryFilter.PLAYLISTS -> PlaylistsList(vm, open)
                LibraryFilter.SONGS -> SongsList(vm, onPlay)
                LibraryFilter.ALBUMS -> AlbumsGrid(vm, open)
                LibraryFilter.ARTISTS -> ArtistsList(vm, open)
                LibraryFilter.PODCASTS -> app.mymusic.ui.podcast.PodcastsSection(open, embedded = true)
                LibraryFilter.DOWNLOADED -> OfflinePanel(vm)
            }
        }
        return
    }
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
        if (query.isNotBlank()) { LibrarySearch(vm, query, open); return@Column }
        val summary by vm.lastSync.collectAsStateWithLifecycle()
        val albums by vm.albums.collectAsStateWithLifecycle()
        val playlists by vm.playlists.collectAsStateWithLifecycle()
        val liked by vm.liked.collectAsStateWithLifecycle()
        val recent by vm.recentAlbums.collectAsStateWithLifecycle()
        LibraryOverview(
            LibraryCounts(songs = summary?.tracks, albums = albums.size.takeIf { it > 0 }, artists = summary?.artists,
                playlists = playlists.size.takeIf { it > 0 }, liked = liked.size.takeIf { it > 0 }),
            recent, onCategory = { categoryName = it.name }, onLiked = { open("liked") }, onAlbum = { open("album:$it") }, onComposers = { open("composers") },
        )
    }
}

/** How much of each kind the library holds (null = unknown, not shown). */
internal data class LibraryCounts(val songs: Int? = null, val albums: Int? = null, val artists: Int? = null, val playlists: Int? = null, val liked: Int? = null)

/** The library at a glance, like Apple Music: categories as clear rows, newest albums as tiles. */
@Composable
internal fun LibraryOverview(counts: LibraryCounts, recent: List<AlbumEntity>, onCategory: (LibraryFilter) -> Unit, onLiked: () -> Unit, onAlbum: (String) -> Unit,
                             onComposers: (() -> Unit)? = null) {
    val columns = if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600) 4 else 2
    LazyColumn(Modifier.fillMaxSize()) {
        item { app.mymusic.ui.design.NavRow(AppIcons.Playlist, "Playlists", value = counts.playlists?.toString()) { onCategory(LibraryFilter.PLAYLISTS) } }
        item { app.mymusic.ui.design.NavRow(AppIcons.Mic, "Künstler", value = counts.artists?.toString()) { onCategory(LibraryFilter.ARTISTS) } }
        item { app.mymusic.ui.design.NavRow(AppIcons.Album, "Alben", value = counts.albums?.toString()) { onCategory(LibraryFilter.ALBUMS) } }
        item { app.mymusic.ui.design.NavRow(AppIcons.Note, "Titel", value = counts.songs?.toString()) { onCategory(LibraryFilter.SONGS) } }
        item { app.mymusic.ui.design.NavRow(AppIcons.Favorite, "Lieblingssongs", value = counts.liked?.toString(), onClick = onLiked) }
        onComposers?.let { go -> item { app.mymusic.ui.design.NavRow(AppIcons.Classical, "Klassik", "Eigener Bereich: Komponisten, Werke, Epochen") { go() } } }
        item { app.mymusic.ui.design.NavRow(AppIcons.Podcast, "Podcasts") { onCategory(LibraryFilter.PODCASTS) } }
        item { app.mymusic.ui.design.NavRow(AppIcons.DownloadDone, "Heruntergeladen", divider = false) { onCategory(LibraryFilter.DOWNLOADED) } }
        if (recent.isNotEmpty()) {
            item { app.mymusic.ui.design.SectionHeader("Zuletzt hinzugefügt", "Alle") { onCategory(LibraryFilter.ALBUMS) } }
            tileRows(recent, columns, key = { it.id }) { a, m ->
                app.mymusic.ui.design.MediaTile(app.mymusic.ui.components.albumCover(a.id, a.coverArt), a.name, a.artistCredit, m) { onAlbum(a.id) }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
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
private fun LikedScreen(vm: LibraryViewModel, onBack: () -> Unit, onPlay: PlayAction) {
    val tracks by vm.liked.collectAsStateWithLifecycle()
    val snap by vm.downloads.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.statusBarsPadding()) {
                app.mymusic.ui.design.BackBar(null, onBack)
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(if (app.mymusic.ui.design.Ds.isShort()) 124.dp else 160.dp)
                        .background(Brush.linearGradient(listOf(Color(0xFFFF375F), Color(0xFFAF52DE))), androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center) { Icon(AppIcons.Favorite, null, tint = Color.White, modifier = Modifier.size(52.dp)) }
                    Column(Modifier.weight(1f).padding(start = 16.dp)) {
                        Text("Lieblingssongs", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                        Text("${tracks.size} Titel · alles mit ♥", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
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
    Column {
        app.mymusic.ui.design.LargeTitle(title) {
            if (sync.running) CircularProgressIndicator(Modifier.size(22.dp).padding(end = 4.dp), strokeWidth = 2.dp)
            onSearch?.let { IconButton(onClick = it) { Icon(AppIcons.Search, "In der Bibliothek suchen", tint = MaterialTheme.colorScheme.primary) } }
            IconButton(onClick = { open("settings") }) { Icon(AppIcons.Settings, "Einstellungen", tint = MaterialTheme.colorScheme.primary) }
        }
        // Only what matters right now: progress while syncing, or a problem. (Counts are in the rows.)
        val line = when {
            sync.running -> "${sync.phase}${sync.done?.let { " · $it" } ?: ""}"
            sync.error != null -> sync.error
            else -> summary?.takeIf { it.missing > 0 }?.let { "${it.missing} Titel nicht mehr auf dem Server" }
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
        item { FilterChip(selected = mainOnly, onClick = { vm.mainArtistsOnly.value = !mainOnly }, label = { Text("Nur Albumkünstler") }) }
    }
    SearchField(query, { vm.query.value = it }, "Künstler suchen")
    if (rebuilding) Text("Künstler werden neu sortiert …", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 16.dp))
    // Apple Music style: letters as headers, round pictures, names — and an A–Z strip on the right to jump.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = rememberCoroutineScope()
    val byLetter = sort == LibraryViewModel.ArtistSort.AZ && query.isBlank()
    fun letterOf(a: ArtistEntity) = a.sortKey.firstOrNull()?.takeIf { it in 'a'..'z' }?.uppercaseChar() ?: '#'
    val letterIndex = remember(artists, byLetter) {
        val m = LinkedHashMap<Char, Int>()
        if (byLetter) { var i = 0; var last: Char? = null
            for (a in artists) { val l = letterOf(a); if (l != last) { m[l] = i; i++; last = l }; i++ } }
        m
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(end = if (letterIndex.size > 4) 18.dp else 0.dp), state = listState) {
            var lastLetter: Char? = null
            var headers = 0 // header keys must be unique even if a letter group appears twice
            for (a in artists) {
                if (byLetter) {
                    val letter = letterOf(a)
                    if (letter != lastLetter) {
                        lastLetter = letter
                        item(key = "letter-$letter-${headers++}") {
                            Text(letter.toString(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 2.dp))
                        }
                    }
                }
                item(key = a.id) {
                    Row(Modifier.fillMaxWidth().clickable { open("artist:${a.id}") }.padding(horizontal = 16.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(a.coverArt, Modifier.size(46.dp), size = 128, shape = CircleShape, title = a.displayName)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(a.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (sort != LibraryViewModel.ArtistSort.AZ || !mainOnly) {
                                val parts = buildList {
                                    if (a.albumCount > 0) add("${a.albumCount} ${if (a.albumCount == 1) "Album" else "Alben"}")
                                    if (a.primaryCount > 0) add("${a.primaryCount} Titel")
                                    if (a.featuredCount > 0 && a.primaryCount == 0) add("${a.featuredCount}× als Gast")
                                }
                                Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
        if (letterIndex.size > 4) {
            Column(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(18.dp), verticalArrangement = Arrangement.SpaceEvenly,
                horizontalAlignment = Alignment.CenterHorizontally) {
                letterIndex.forEach { (l, idx) ->
                    Text(l.toString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { scope.launch { listState.scrollToItem(idx) } })
                }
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
    app.mymusic.ui.design.MediaTile(app.mymusic.ui.components.albumCover(a.id, a.coverArt), a.name,
        listOfNotNull(a.artistCredit, a.year?.toString()).joinToString(" · ").ifEmpty { null }, modifier, onClick = onClick)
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
            Column(Modifier.weight(1f)) {
                Text("Auch über mobile Daten laden", style = MaterialTheme.typography.bodyLarge)
                Text("Nie im Roaming", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = !wifi, onCheckedChange = { vm.setWifiOnly(!it) })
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
        "artist-songs" -> ArtistSongs(vm, id, onBack, onPlay)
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
internal fun Hero(coverArt: String?, title: String, subtitle: String?, onBack: () -> Unit, meta: String? = null, round: Boolean = false) {
    Column(Modifier.statusBarsPadding()) {
        app.mymusic.ui.design.BackBar(null, onBack)
        app.mymusic.ui.design.CollectionHeader(coverArt, title, subtitle, meta, round)
    }
}

@Composable
internal fun ActionRow(tracks: List<TrackEntity>, states: Map<String, Int>, offline: Boolean, onPlay: PlayAction, onToggleOffline: (() -> Unit)?) {
    val done = tracks.count { states[it.id] == Download.STATE_COMPLETED }
    Column(Modifier.padding(bottom = 6.dp)) {
        app.mymusic.ui.design.PlayButtons(onPlay = { onPlay(tracks, 0, false) }, onShuffle = { onPlay(tracks, 0, true) })
        onToggleOffline?.let { toggle ->
            Row(Modifier.fillMaxWidth().clickable(onClick = toggle).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (offline) AppIcons.DownloadDone else AppIcons.Download, null, Modifier.size(20.dp),
                    tint = if (offline) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Text(if (offline) "Offline gespeichert · $done von ${tracks.size}" else if (done > 0) "$done von ${tracks.size} offline · alle laden" else "Offline verfügbar machen",
                    style = MaterialTheme.typography.bodyMedium, color = if (offline) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A single (or EP) rather than an album: few songs and short — the way Apple Music sorts an artist's releases. */
private fun isSingleOrEp(a: AlbumEntity): Boolean = (a.songCount ?: 99) <= 6 && (a.durationSec ?: 0) < 30 * 60

/** The artist page, like Apple Music: big picture, top songs, albums, singles & EPs, "Erscheint auf", similar artists. */
@Composable
private fun ArtistDetail(vm: LibraryViewModel, smart: SmartViewModel, artistId: String, onBack: () -> Unit, open: (String) -> Unit, onPlay: PlayAction) {
    val related by produceState(emptyList<ArtistPick>(), artistId) { value = smart.related(artistId) }
    val hasCollabs by produceState(false, artistId) { value = smart.hasCollaborations(artistId) }
    val artist by remember(artistId) { vm.artist(artistId) }.collectAsStateWithLifecycle(initialValue = null)
    val rows by remember(artistId) { vm.tracks(artistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val albums by remember(artistId) { vm.albumsForArtist(artistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val appears by remember(artistId) { vm.appearsOn(artistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val top by remember(artistId) { vm.topTracks(artistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val rules by vm.rules.collectAsStateWithLifecycle()
    val snap by vm.downloads.collectAsStateWithLifecycle()
    val offline = rules.any { it.key == OfflineManager.key(OfflineManager.ARTIST, artistId) || it.kind == OfflineManager.LIBRARY }
    val all = rows.filter { it.role == "PRIMARY" }.map { it.track }.distinctBy { it.id }.ifEmpty { rows.map { it.track }.distinctBy { it.id } }
    val newestFirst = albums.sortedWith(compareByDescending<AlbumEntity> { it.year ?: 0 }.thenBy { it.name })
    val fullAlbums = newestFirst.filter { !isSingleOrEp(it) }
    val singles = newestFirst.filter { isSingleOrEp(it) }

    LazyColumn(Modifier.fillMaxSize()) {
        item { ArtistHeader(artist?.coverArt, artist?.displayName ?: "", onBack) }
        if (all.isNotEmpty()) item {
            Column {
                app.mymusic.ui.design.PlayButtons(onPlay = { onPlay(all, 0, false) }, onShuffle = { onPlay(all, 0, true) })
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        AssistChip(onClick = { smart.artistRadio(artistId) { open("mix") } }, label = { Text("Radio") },
                            leadingIcon = { Icon(AppIcons.Spark, null, Modifier.size(18.dp)) })
                    }
                    if (hasCollabs) item {
                        AssistChip(onClick = { smart.collaborations(artistId) { open("mix") } }, label = { Text("Kollaborationen") },
                            leadingIcon = { Icon(AppIcons.Person, null, Modifier.size(18.dp)) })
                    }
                    item {
                        AssistChip(onClick = { vm.setOffline(OfflineManager.ARTIST, artistId, artist?.displayName ?: "Künstler", !offline) },
                            label = { Text(if (offline) "Offline gespeichert" else "Offline") },
                            leadingIcon = { Icon(if (offline) AppIcons.DownloadDone else AppIcons.Download, null, Modifier.size(18.dp)) })
                    }
                }
            }
        }
        val topList = top.ifEmpty { all.take(5) }
        if (topList.isNotEmpty()) {
            item(key = "h-top") { app.mymusic.ui.design.SectionHeader("Top-Titel", if (rows.size > topList.size) "Alle" else null) { open("artist-songs:$artistId") } }
            itemsIndexed(topList.take(5), key = { _, t -> "top-${t.id}" }) { i, t ->
                TrackRow(t, cover = true, number = null, showCredit = false, offlineState = snap.states[t.id]) { onPlay(topList, i, false) }
            }
        }
        if (fullAlbums.isNotEmpty()) item(key = "albums") { AlbumShelf("Alben", fullAlbums, open) }
        if (singles.isNotEmpty()) item(key = "singles") { AlbumShelf("Singles & EPs", singles, open) }
        if (appears.isNotEmpty()) item(key = "appears") { AlbumShelf("Erscheint auf", appears, open) }
        if (rows.isNotEmpty()) item(key = "allsongs") {
            app.mymusic.ui.design.InsetGroup {
                app.mymusic.ui.design.NavRow(AppIcons.Note, "Alle Titel", value = "${rows.distinctBy { it.track.id }.size}") { open("artist-songs:$artistId") }
            }
        }
        if (related.isNotEmpty()) item {
            Column {
                SectionTitle("Ähnliche Künstler")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(related, key = { it.artist.id }) { p ->
                        Column(Modifier.width(110.dp).clickable { open("artist:${p.artist.id}") }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Cover(p.artist.coverArt, Modifier.size(96.dp), size = 300, shape = CircleShape, title = p.artist.displayName)
                            Text(p.artist.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        }
        item {
            artist?.let { a ->
                val parts = listOfNotNull(
                    a.primaryCount.takeIf { it > 0 }?.let { "$it Titel" },
                    albums.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "Album" else "Alben"}" },
                    a.featuredCount.takeIf { it > 0 }?.let { "$it× als Gast" },
                )
                Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** Big artist picture with the name on it (Apple Music style); sized for small screens too. */
@Composable
private fun ArtistHeader(coverArt: String?, name: String, onBack: () -> Unit) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
        val h = minOf(maxWidth * 0.8f, screenH * 0.5f, 360.dp)
        Box(Modifier.fillMaxWidth().height(h)) {
            Cover(coverArt, Modifier.fillMaxSize(), size = 900, shape = androidx.compose.ui.graphics.RectangleShape, title = name)
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
                0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.72f))))
            Text(name, color = Color.White, style = MaterialTheme.typography.headlineMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomStart).padding(start = 20.dp, end = 20.dp, bottom = 14.dp))
            Box(Modifier.statusBarsPadding().padding(8.dp).size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)).clickable(onClick = onBack),
                contentAlignment = Alignment.Center) {
                Icon(AppIcons.Back, "Zurück", tint = Color.White, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun AlbumShelf(title: String, albums: List<AlbumEntity>, open: (String) -> Unit) {
    Column {
        SectionTitle(title)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(albums, key = { it.id }) { a ->
                app.mymusic.ui.design.MediaTile(app.mymusic.ui.components.albumCover(a.id, a.coverArt), a.name,
                    listOfNotNull(a.year?.toString(), a.artistCredit.takeIf { title == "Erscheint auf" }).joinToString(" · ").ifEmpty { null },
                    Modifier.width(140.dp)) { open("album:${a.id}") }
            }
        }
    }
}

/** All songs of an artist: their own, as a guest, as remixer. */
@Composable
private fun ArtistSongs(vm: LibraryViewModel, artistId: String, onBack: () -> Unit, onPlay: PlayAction) {
    val artist by remember(artistId) { vm.artist(artistId) }.collectAsStateWithLifecycle(initialValue = null)
    val rows by remember(artistId) { vm.tracks(artistId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val snap by vm.downloads.collectAsStateWithLifecycle()
    val sections = listOf("PRIMARY" to "Titel", "FEATURED" to "Als Gast", "REMIXER" to "Remixe")
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item { app.mymusic.ui.design.BackBar(null, onBack) }
        item { app.mymusic.ui.design.LargeTitle(artist?.displayName ?: "Titel") }
        val all = rows.map { it.track }.distinctBy { it.id }
        if (all.isNotEmpty()) item { app.mymusic.ui.design.PlayButtons(onPlay = { onPlay(all, 0, false) }, onShuffle = { onPlay(all, 0, true) }) }
        for ((role, label) in sections) {
            val list = rows.filter { it.role == role }.distinctBy { it.track.id }.sortedBy { it.track.title.lowercase() }
            if (list.isEmpty()) continue
            item(key = "h-$role") { SectionTitle("$label (${list.size})") }
            val tracks = list.map { it.track }
            itemsIndexed(list, key = { _, r -> "$role-${r.track.id}" }) { i, row ->
                TrackRow(row.track, cover = true, number = null, showCredit = role != "PRIMARY", offlineState = snap.states[row.track.id]) { onPlay(tracks, i, false) }
            }
        }
        item { Spacer(Modifier.height(32.dp)) }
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
    val albumMeta = album?.let { a -> listOfNotNull(a.year?.toString(), "${tracks.size} Titel", minutes(a.durationSec)).joinToString(" · ") }
    val multiDisc = tracks.mapNotNull { it.discNumber }.toSet().size > 1
    val classicalSet by vm.classicalAlbums.collectAsStateWithLifecycle()
    val isClassical = albumId in classicalSet

    LazyColumn(Modifier.fillMaxSize()) {
        item { Hero(app.mymusic.ui.components.albumCover(albumId, album?.coverArt), album?.name ?: "", album?.artistCredit, onBack, meta = albumMeta) }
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
                    // Classical or the rest: sorted automatically — one tap if the app got it wrong (synced to every device).
                    item {
                        AssistChip(onClick = { vm.sortAlbum(albumId, !isClassical) },
                            label = { Text(if (isClassical) "Gehört nicht zu Klassik" else "Zu Klassik") },
                            leadingIcon = { Icon(AppIcons.Classical, null, Modifier.size(18.dp)) })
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
        item { Hero(playlist?.coverArt, playlist?.name ?: "", null, onBack, meta = subtitle) }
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
private fun SectionTitle(text: String) = app.mymusic.ui.design.SectionHeader(text)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun TrackRow(
    t: TrackEntity, cover: Boolean, number: Int?, showCredit: Boolean, offlineState: Int?,
    hideAlbum: Boolean = false, onClick: () -> Unit,
) {
    val duration = t.durationSec?.let { "%d:%02d".format(it / 60, it % 60) }
    val details = listOfNotNull(
        if (showCredit) t.artistCredit else null,
        if (hideAlbum) null else t.albumTitle,
        if (hideAlbum) null else t.year?.toString(),
    )
    // Inside an album with nothing else to say: duration on the right, one line per song (like Apple Music).
    val oneLine = details.isEmpty()
    val meta = (details + listOfNotNull(duration)).joinToString(" · ")
    app.mymusic.ui.components.SwipeToQueue(t) {
    val menu = app.mymusic.ui.components.LocalTrackMenu.current
    Column {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = { menu?.track = t }).padding(start = 20.dp, end = 4.dp, top = if (oneLine) 11.dp else 7.dp, bottom = if (oneLine) 11.dp else 7.dp), verticalAlignment = Alignment.CenterVertically) {
        when {
            cover -> Cover(app.mymusic.ui.components.albumCover(t.albumId, t.coverArt), Modifier.size(44.dp), size = 128,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp), title = t.albumTitle ?: t.title)
            else -> Text(number?.toString() ?: "", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.width(26.dp))
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = if (oneLine) 2 else 1, overflow = TextOverflow.Ellipsis)
            if (!oneLine) Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (oneLine && duration != null) Text(duration, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
        when (offlineState) {
            Download.STATE_COMPLETED -> Icon(AppIcons.DownloadDone, "Offline", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING ->
                Icon(AppIcons.Download, "Wird geladen", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        app.mymusic.ui.components.TrackMenuButton(t)
    }
    androidx.compose.material3.HorizontalDivider(Modifier.padding(start = if (cover) 78.dp else 60.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
    }
}
