package app.mymusic.ui.classical

import app.mymusic.util.safeFlow
import android.app.Application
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.mymusic.MyMusicApp
import app.mymusic.core.classical.Classical
import app.mymusic.core.classical.Epoch
import app.mymusic.core.classical.Form
import app.mymusic.core.classical.KnownComposer
import app.mymusic.core.text.TextNormalizer
import app.mymusic.data.db.AlbumEntity
import app.mymusic.data.db.TrackEntity
import app.mymusic.data.db.composer
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover
import app.mymusic.ui.design.BackBar
import app.mymusic.ui.design.InsetGroup
import app.mymusic.ui.design.LargeTitle
import app.mymusic.ui.design.NavRow
import app.mymusic.ui.design.PlayButtons
import app.mymusic.ui.design.SectionHeader
import app.mymusic.ui.smart.SmartViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

typealias PlayTracks = (List<TrackEntity>, Int, Boolean) -> Unit

// ------------------------------------------------------------------ model

/** One recording of a work: an album, its performers, the movements in order. */
data class Recording(val albumId: String?, val album: String?, val performers: String, val year: Int?, val cover: String?, val tracks: List<TrackEntity>) {
    val durationSec: Int get() = tracks.sumOf { it.durationSec ?: 0 }
}

/** A work ("Symphony No. 5 in C minor, Op. 67") with every recording you own. */
data class Work(val key: String, val title: String, val composer: String, val form: Form, val recordings: List<Recording>) {
    val tracks: List<TrackEntity> get() = recordings.first().tracks
    val cover: String? get() = recordings.firstNotNullOfOrNull { it.cover }
}

data class Composer(val name: String, val known: KnownComposer?, val works: List<Work>) {
    val epoch: Epoch? get() = known?.epoch
    val dates: String? get() = known?.let { k -> "${k.born}–${k.died ?: ""}".trimEnd('–').let { if (k.died == null) "geb. ${k.born}" else it } }
    val tracks: List<TrackEntity> get() = works.flatMap { it.recordings.flatMap { r -> r.tracks } }
}

data class ClassicalLibrary(
    val composers: List<Composer>,
    val works: List<Work>,
    val performers: Map<String, List<Work>>,
    val albums: List<AlbumEntity>,
    val trackCount: Int,
) {
    fun composer(name: String) = composers.firstOrNull { it.name == name }
    fun work(key: String) = works.firstOrNull { it.key == key }
    val epochs: List<Pair<Epoch, List<Composer>>> get() = Epoch.entries.map { e -> e to composers.filter { it.epoch == e } }.filter { it.second.isNotEmpty() }
    val forms: List<Pair<Form, List<Work>>> get() = Form.entries.map { f -> f to works.filter { it.form == f } }.filter { it.second.isNotEmpty() }

    companion object {
        const val UNKNOWN = "Weitere Komponisten"

        /** Your classical songs, the way a classical collection is browsed: composer → work → recordings → movements. */
        fun build(tracks: List<TrackEntity>, albums: List<AlbumEntity>): ClassicalLibrary {
            val albumById = albums.associateBy { it.id }
            fun composerName(t: TrackEntity): String =
                Classical.composerOf(t.composer, t.title, t.albumTitle ?: albumById[t.albumId]?.name, t.albumArtistCredit, t.artistCredit) ?: UNKNOWN
            fun performers(t: TrackEntity, composer: String): String {
                val k = Classical.composer(composer)?.name ?: composer
                fun isComposer(s: String?) = s != null && (Classical.composer(s)?.name == k || TextNormalizer.matchKey(s) == TextNormalizer.matchKey(composer))
                return listOf(t.artistCredit, t.albumArtistCredit).firstOrNull { !it.isNullOrBlank() && !isComposer(it) && it != "Verschiedene Interpreten" }.orEmpty()
            }
            // The work of each song. Titles that are only a movement ("I. Allegro", "Andante con moto") belong to the work the
            // album is about; when the movements start again at I., the next work begins.
            val workTitle = HashMap<String, String>()
            tracks.groupBy { it.albumId }.forEach { (albumId, ts) ->
                val albumName = Classical.albumWork(ts.first().albumTitle ?: albumById[albumId]?.name ?: "Werk")
                val sorted = ts.sortedWith(compareBy({ it.discNumber ?: 1 }, { it.trackNumber ?: 0 }))
                var part = 1; var last = 0; var sawBare = false
                val bareIds = ArrayList<Pair<String, Int>>()
                for (t in sorted) {
                    val w = Classical.workOf(t.title)
                    if (w != null) { workTitle[t.id] = w; continue }
                    val no = Classical.parseTitle(t.title).movementNo
                    if (no != null && no <= last && sawBare) part++
                    if (no != null) last = no
                    sawBare = true
                    bareIds += t.id to part
                }
                val parts = bareIds.map { it.second }.distinct().size
                bareIds.forEach { (id, p) -> workTitle[id] = if (parts > 1) "$albumName ($p)" else albumName }
            }
            val byWork = tracks.groupBy { t -> val c = composerName(t); c to Classical.workKey(c, workTitle[t.id] ?: t.title) }
            val works = byWork.map { (key, ts) ->
                val (composer, wk) = key
                val title = workTitle[ts.first().id] ?: ts.first().title
                val recordings = ts.groupBy { it.albumId }.map { (albumId, list) ->
                    val sorted = list.sortedWith(compareBy({ it.discNumber ?: 1 }, { it.trackNumber ?: 0 }))
                    Recording(albumId, sorted.first().albumTitle, performers(sorted.first(), composer), sorted.mapNotNull { it.year }.minOrNull(), sorted.first().coverArt, sorted)
                }.sortedByDescending { it.tracks.size }
                Work("$composer|$wk", title, composer, Classical.formOf(title, recordings.first().performers), recordings)
            }.sortedBy { it.title.lowercase() }
            val composers = works.groupBy { it.composer }.map { (name, ws) -> Composer(name, Classical.composer(name), ws) }
                .sortedWith(compareBy({ it.name == UNKNOWN }, { (it.known?.short ?: it.name).substringAfterLast(' ').lowercase() }))
            val performers = HashMap<String, MutableList<Work>>()
            works.forEach { w -> w.recordings.flatMap { r -> r.performers.split(Regex("\\s*[,;/]\\s*|\\s+&\\s+")) }.map { it.trim() }.filter { it.length > 2 }.distinct()
                .forEach { p -> performers.getOrPut(p) { ArrayList() } += w } }
            return ClassicalLibrary(composers, works, performers.toSortedMap(compareBy { it.lowercase() }), albums.sortedBy { it.name.lowercase() }, tracks.size)
        }
    }
}

class ClassicalViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as MyMusicApp).container

    val library: StateFlow<ClassicalLibrary?> = combine(c.db.albums().albumsByName(), c.world.classicalAlbums) { albums, set ->
        val tracks = c.db.library().presentTracks().filter { it.albumId in set }
        ClassicalLibrary.build(tracks, albums.filter { it.id in set })
    }.flowOn(Dispatchers.Default).safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(10_000), null)

    /** The works you listened to last (whole works, not movements). */
    val recent: StateFlow<List<Work>> = combine(c.db.user().recentlyPlayed(80), library) { played, lib ->
        if (lib == null) emptyList() else played.mapNotNull { t -> lib.works.firstOrNull { w -> w.recordings.any { r -> r.tracks.any { it.id == t.id } } } }.distinct().take(12)
    }.flowOn(Dispatchers.Default).safeFlow().stateIn(viewModelScope, SharingStarted.WhileSubscribed(10_000), emptyList())

    val query = MutableStateFlow("")

    /** Shuffle the classical way: whole works in random order, movements in order. */
    fun shuffledWorks(works: List<Work>): List<TrackEntity> = works.shuffled().flatMap { it.tracks }

    fun pickWork(): Work? = library.value?.works?.filter { it.recordings.first().tracks.size >= 2 }?.randomOrNull()

    fun moveToMusic(albumId: String) = viewModelScope.launch { c.world.sort(albumId, false) }

    /** One album in "Einordnung prüfen": where it is, why, and whether you decided it yourself. */
    data class ReviewItem(val album: AlbumEntity, val classical: Boolean, val verdict: Classical.Verdict, val yours: Boolean)

    /** Every album that is classical — and those that nearly are — with the reasons. */
    suspend fun review(): List<ReviewItem> = kotlinx.coroutines.withContext(Dispatchers.Default) {
        val albums = c.db.library().presentAlbums().associateBy { it.id }
        val ov = c.world.overrides.value
        val set = c.world.classicalAlbums.value
        c.db.library().presentTracks().groupBy { it.albumId }.mapNotNull { (id, ts) ->
            val a = albums[id ?: return@mapNotNull null] ?: return@mapNotNull null
            val v = Classical.judge(ts.map { t ->
                Classical.Song(t.title, t.albumTitle, t.artistCredit, t.albumArtistCredit, t.composer,
                    t.genresJson?.let { runCatching { org.json.JSONArray(it) }.getOrNull() }?.let { j -> (0 until j.length()).map { j.optString(it) } }.orEmpty())
            })
            val inClassical = a.id in set
            if (!inClassical && v.share < 0.2 && v.reasons.isEmpty()) null else ReviewItem(a, inClassical, v, ov.containsKey(a.id))
        }.sortedWith(compareBy({ !it.classical }, { -it.verdict.share }, { it.album.name.lowercase() }))
    }

    suspend fun sort(albumId: String, classical: Boolean?) = c.world.sort(albumId, classical)

    /** A plain-text report (for sharing): album, artist, decision, reasons. */
    fun reportText(items: List<ReviewItem>): String = buildString {
        appendLine("MyMusic – Klassik-Einordnung (${items.count { it.classical }} in Klassik, ${items.count { !it.classical }} knapp nicht)")
        for (i in items) appendLine(listOf(if (i.classical) "KLASSIK" else "rest", i.album.name, i.album.artistCredit ?: "", "%.0f%%".format(i.verdict.share * 100),
            if (i.yours) "von dir" else "automatisch", i.verdict.reasons.joinToString("; ")).joinToString(" | "))
    }
}

// ------------------------------------------------------------------ home of the classical world

private fun epochColors(e: Epoch?): List<Color> = when (e) {
    Epoch.EARLY -> listOf(Color(0xFF8E6E3C), Color(0xFF5B4422))
    Epoch.BAROQUE -> listOf(Color(0xFFC9A227), Color(0xFF8A5A00))
    Epoch.CLASSICAL -> listOf(Color(0xFF5E8BC7), Color(0xFF2F4F86))
    Epoch.ROMANTIC -> listOf(Color(0xFFB5475E), Color(0xFF6E1E35))
    Epoch.MODERN -> listOf(Color(0xFF4A9C8C), Color(0xFF1F5C52))
    Epoch.CONTEMPORARY -> listOf(Color(0xFF7A5CC7), Color(0xFF3E2A7A))
    null -> listOf(Color(0xFF6B6B70), Color(0xFF3A3A3E))
}

private val quickMixes = listOf(
    "Klassik zum Konzentrieren" to "klassische Musik zum Konzentrieren, ruhig",
    "Zum Einschlafen" to "ruhige klassische Musik zum Einschlafen",
    "Barock am Morgen" to "Barock, fröhlich, zum Aufwachen",
    "Große Gefühle" to "romantische Klassik, dramatisch, Sinfonien und Konzerte",
    "Klavier" to "Klaviermusik, ruhig",
)

/** The "Klassik" tab: a classical collection of its own, like Apple Music Classical. */
@Composable
fun ClassicalHome(smart: SmartViewModel, open: (String) -> Unit, onPlay: PlayTracks, vm: ClassicalViewModel = viewModel()) {
    val lib by vm.library.collectAsStateWithLifecycle()
    val recent by vm.recent.collectAsStateWithLifecycle()
    ClassicalHomeContent(lib, recent, ask = { prompt -> smart.ask(prompt, null, openMix = { open("mix") }, openSearch = {}, openDiscover = {}) }, open, onPlay)
}

/** The page itself (also drawn by the screenshot test). */
@Composable
fun ClassicalHomeContent(lib: ClassicalLibrary?, recent: List<Work>, ask: (String) -> Unit, open: (String) -> Unit, onPlay: PlayTracks) {
    fun shuffled(ws: List<Work>) = ws.shuffled().flatMap { it.tracks }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item { LargeTitle("Klassik") }
        val l = lib
        if (l == null) { item { Text("Lädt …", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }; return@LazyColumn }
        if (l.trackCount == 0) {
            item {
                Text("Hier ist deine klassische Musik – getrennt vom Rest, damit sich nichts mischt. Noch wurde kein Album als Klassik erkannt.\n\n" +
                    "Erkannt wird an Komponist, Werkverzeichnis (op., BWV, KV …), Sätzen und Genre. Ein Album, das hierher gehört: öffnen und „Zu Klassik“ tippen.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
            }
            return@LazyColumn
        }
        item {
            Text("${l.composers.count { it.name != ClassicalLibrary.UNKNOWN }} Komponisten · ${l.works.size} Werke · ${l.albums.size} Alben",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp))
        }
        item {
            // Search pill (composers, works, performers, albums).
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable { open("classical:search") }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Text("Komponisten, Werke, Interpreten", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
            }
        }
        item {
            PlayButtons(onPlay = { l.works.filter { it.tracks.size >= 2 }.randomOrNull()?.let { onPlay(it.tracks, 0, false) } }, onShuffle = { onPlay(shuffled(l.works), 0, false) })
        }
        item {
            // The classical DJ: whole works, never pop in between.
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(quickMixes, key = { it.first }) { (label, prompt) ->
                    SuggestionChip(onClick = { ask(prompt) }, label = { Text(label) },
                        icon = { Icon(AppIcons.Spark, null, Modifier.size(16.dp)) })
                }
            }
        }
        if (recent.isNotEmpty()) {
            item { SectionHeader("Weiterhören") }
            item { WorkRow(recent, open) }
        }
        item { SectionHeader("Komponisten", "Alle") { open("classical:composers") } }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(l.composers.filter { it.name != ClassicalLibrary.UNKNOWN }.sortedByDescending { it.tracks.size }.take(15), key = { it.name }) { c ->
                    ComposerAvatar(c, Modifier.width(84.dp)) { open("classical:composer:${c.name}") }
                }
            }
        }
        if (l.epochs.isNotEmpty()) {
            item { SectionHeader("Epochen") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(l.epochs, key = { it.first.name }) { (e, cs) ->
                        Box(Modifier.width(150.dp).height(84.dp).clip(RoundedCornerShape(12.dp)).background(Brush.linearGradient(epochColors(e)))
                            .clickable { open("classical:epoch:${e.name}") }.padding(12.dp)) {
                            Column(Modifier.align(Alignment.BottomStart)) {
                                Text(e.label, color = Color.White, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                                Text("${cs.size} ${if (cs.size == 1) "Komponist" else "Komponisten"}", color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
        item { SectionHeader("Gattungen") }
        item {
            InsetGroup {
                val forms = l.forms
                forms.forEachIndexed { i, (f, ws) ->
                    NavRow(AppIcons.Note, f.label, value = "${ws.size}", divider = i < forms.lastIndex) { open("classical:form:${f.name}") }
                }
            }
        }
        if (l.performers.isNotEmpty()) {
            item { SectionHeader("Interpreten", "Alle") { open("classical:performers") } }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(l.performers.entries.sortedByDescending { it.value.size }.take(12), key = { it.key }) { (p, ws) ->
                        SuggestionChip(onClick = { open("classical:performer:$p") }, label = { Text("$p · ${ws.size}", maxLines = 1) })
                    }
                }
            }
        }
        item { SectionHeader("Alben", "Alle") { open("classical:albums") } }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(l.albums.take(20), key = { it.id }) { a ->
                    app.mymusic.ui.design.MediaTile(app.mymusic.ui.components.albumCover(a.id, a.coverArt), a.name, a.artistCredit, Modifier.width(130.dp)) { open("album:${a.id}") }
                }
            }
        }
        item {
            InsetGroup {
                NavRow(AppIcons.Check, "Einordnung prüfen", "Was ist Klassik – und warum? Mit einem Tipp verschieben") { open("classical:review") }
            }
        }
        item {
            Text("Klassik hat hier ihre eigene Welt: Start, Bibliothek, Suche und der DJ zeigen sie nicht. Falsch einsortiert? Album öffnen → „Zu Klassik“ bzw. „Gehört nicht zu Klassik“.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun ComposerAvatar(c: Composer, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(Brush.linearGradient(epochColors(c.epoch))), contentAlignment = Alignment.Center) {
            Text((c.known?.short ?: c.name).substringAfterLast(' ').take(2), color = Color.White, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
        }
        Text(c.known?.short ?: c.name, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp).fillMaxWidth())
    }
}

@Composable
private fun WorkRow(works: List<Work>, open: (String) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(works, key = { it.key }) { w ->
            app.mymusic.ui.design.MediaTile(w.cover, w.title, Classical.composer(w.composer)?.short ?: w.composer, Modifier.width(130.dp)) { open("classical:work:${w.key}") }
        }
    }
}

// ------------------------------------------------------------------ detail pages

/** Pages inside the classical world: "composers", "composer:NAME", "work:KEY", "epoch:E", "form:F", "performer:P", "performers", "albums", "search". */
@Composable
fun ClassicalDetail(route: String, onBack: () -> Unit, open: (String) -> Unit, onPlay: PlayTracks, vm: ClassicalViewModel = viewModel()) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    val lib by vm.library.collectAsStateWithLifecycle()
    val l = lib ?: return
    val kind = route.substringBefore(':')
    val arg = route.substringAfter(':', "")
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding()) {
        item { BackBar(null, onBack) }
        when (kind) {
            "composers" -> {
                item { LargeTitle("Komponisten") }
                l.epochs.forEach { (e, cs) ->
                    item(key = "e-${e.name}") { SectionHeader(e.label) }
                    items(cs, key = { "c-${it.name}" }) { c -> ComposerRow(c, open) }
                }
                l.composers.filter { it.known == null }.takeIf { it.isNotEmpty() }?.let { rest ->
                    item { SectionHeader("Weitere") }
                    items(rest, key = { "c-${it.name}" }) { c -> ComposerRow(c, open) }
                }
            }
            "composer" -> l.composer(arg)?.let { c -> composerPage(c, open, onPlay, vm) }
            "work" -> l.work(arg)?.let { w -> workPage(w, open, onPlay) }
            "epoch" -> runCatching { Epoch.valueOf(arg) }.getOrNull()?.let { e ->
                val cs = l.composers.filter { it.epoch == e }
                item { LargeTitle(e.label) }
                item { Text("${e.from.coerceAtLeast(1000)}–${if (e.to > 2100) "heute" else e.to}", Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                item { PlayButtons(onPlay = { onPlay(cs.flatMap { it.works }.flatMap { it.tracks }, 0, false) }, onShuffle = { onPlay(vm.shuffledWorks(cs.flatMap { it.works }), 0, false) }) }
                items(cs, key = { "c-${it.name}" }) { c -> ComposerRow(c, open) }
            }
            "form" -> runCatching { Form.valueOf(arg) }.getOrNull()?.let { f ->
                val ws = l.works.filter { it.form == f }.sortedBy { (Classical.composer(it.composer)?.born ?: 3000) }
                item { LargeTitle(f.label) }
                item { PlayButtons(onPlay = { onPlay(ws.flatMap { it.tracks }, 0, false) }, onShuffle = { onPlay(vm.shuffledWorks(ws), 0, false) }) }
                items(ws, key = { it.key }) { w -> WorkListRow(w, open, showComposer = true) }
            }
            "performers" -> {
                item { LargeTitle("Interpreten") }
                items(l.performers.entries.toList(), key = { it.key }) { (p, ws) ->
                    NavRow(AppIcons.Person, p, value = "${ws.size}") { open("classical:performer:$p") }
                }
            }
            "performer" -> l.performers[arg]?.let { ws ->
                item { LargeTitle(arg) }
                item { PlayButtons(onPlay = { onPlay(ws.flatMap { w -> w.recordings.first { r -> r.performers.contains(arg) }.tracks }, 0, false) }, onShuffle = { onPlay(vm.shuffledWorks(ws), 0, false) }) }
                items(ws, key = { it.key }) { w -> WorkListRow(w, open, showComposer = true) }
            }
            "albums" -> {
                item { LargeTitle("Klassik-Alben") }
                items(l.albums, key = { it.id }) { a ->
                    Row(Modifier.fillMaxWidth().clickable { open("album:${a.id}") }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(app.mymusic.ui.components.albumCover(a.id, a.coverArt), Modifier.size(52.dp), size = 128, shape = RoundedCornerShape(8.dp), title = a.name)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(a.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(a.artistCredit, a.year?.toString()).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            "search" -> searchPage(l, vm, open)
            "review" -> item { ReviewPage(vm) }
        }
        item { Spacer(Modifier.height(40.dp).navigationBarsPadding()) }
    }
}

@Composable
private fun ComposerRow(c: Composer, open: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { open("classical:composer:${c.name}") }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(Brush.linearGradient(epochColors(c.epoch))), contentAlignment = Alignment.Center) {
            Text((c.known?.short ?: c.name).substringAfterLast(' ').take(2), color = Color.White, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(c.dates, "${c.works.size} ${if (c.works.size == 1) "Werk" else "Werke"}").joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun LazyListScope.composerPage(c: Composer, open: (String) -> Unit, onPlay: PlayTracks, vm: ClassicalViewModel) {
    item {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(84.dp).clip(CircleShape).background(Brush.linearGradient(epochColors(c.epoch))), contentAlignment = Alignment.Center) {
                Text((c.known?.short ?: c.name).substringAfterLast(' ').take(2), color = Color.White, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold))
            }
            Column(Modifier.padding(start = 16.dp)) {
                Text(c.name, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 22.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(c.dates, c.epoch?.label).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${c.works.size} ${if (c.works.size == 1) "Werk" else "Werke"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    item { PlayButtons(onPlay = { onPlay(c.works.flatMap { it.tracks }, 0, false) }, onShuffle = { onPlay(vm.shuffledWorks(c.works), 0, false) }) }
    c.works.groupBy { it.form }.toSortedMap().forEach { (f, ws) ->
        item(key = "f-${f.name}") { SectionHeader(f.label) }
        items(ws, key = { it.key }) { w -> WorkListRow(w, open, showComposer = false) }
    }
}

@Composable
private fun WorkListRow(w: Work, open: (String) -> Unit, showComposer: Boolean) {
    Row(Modifier.fillMaxWidth().clickable { open("classical:work:${w.key}") }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(w.cover, Modifier.size(52.dp), size = 128, shape = RoundedCornerShape(8.dp), title = w.title)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(w.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val sub = listOfNotNull(if (showComposer) Classical.composer(w.composer)?.short ?: w.composer else null,
                if (w.recordings.size > 1) "${w.recordings.size} Aufnahmen" else w.recordings.first().performers.ifBlank { null },
                w.tracks.size.takeIf { it > 1 }?.let { "$it Sätze" })
            Text(sub.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun LazyListScope.workPage(w: Work, open: (String) -> Unit, onPlay: PlayTracks) {
    item {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(w.cover, Modifier.size(110.dp), size = 400, shape = RoundedCornerShape(12.dp), title = w.title)
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(w.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 24.sp), maxLines = 4, overflow = TextOverflow.Ellipsis)
                Text(w.composer, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { open("classical:composer:${w.composer}") })
                Text(w.form.label.removeSuffix("n").removeSuffix("e"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    item { PlayButtons(onPlay = { onPlay(w.tracks, 0, false) }, onShuffle = { w.recordings.random().let { onPlay(it.tracks, 0, false) } }) }
    w.recordings.forEachIndexed { i, r ->
        item(key = "r-$i") {
            SectionHeader(if (w.recordings.size > 1) "Aufnahme ${i + 1}" else "Aufnahme")
            Row(Modifier.fillMaxWidth().clickable { onPlay(r.tracks, 0, false) }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(r.cover, Modifier.size(48.dp), size = 128, shape = RoundedCornerShape(8.dp), title = r.album)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(r.performers.ifBlank { r.album ?: "" }, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(r.album.takeIf { r.performers.isNotBlank() }, r.year?.toString(), "${r.durationSec / 60} Min.").joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(AppIcons.Play, "Abspielen", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
            }
        }
        items(r.tracks.size, key = { j -> "m-$i-$j" }) { j ->
            val t = r.tracks[j]
            val p = Classical.parseTitle(t.title)
            Row(Modifier.fillMaxWidth().clickable { onPlay(r.tracks, j, false) }.padding(start = 76.dp, end = 16.dp, top = 7.dp, bottom = 7.dp)) {
                Text(p.movement ?: t.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                t.durationSec?.let { d -> Text("%d:%02d".format(d / 60, d % 60), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        r.albumId?.let { id -> item(key = "a-$i") {
            Text("Album öffnen", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.clickable { open("album:$id") }.padding(start = 76.dp, top = 4.dp, bottom = 8.dp))
        } }
    }
}

private fun LazyListScope.searchPage(l: ClassicalLibrary, vm: ClassicalViewModel, open: (String) -> Unit) {
    item {
        var q by rememberSaveable { mutableStateOf(vm.query.value) }
        LargeTitle("Suche")
        OutlinedTextField(value = q, onValueChange = { q = it; vm.query.value = it }, singleLine = true, placeholder = { Text("Komponist, Werk, Interpret, Album") },
            leadingIcon = { Icon(AppIcons.Search, null) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
    }
    item {
        val q by vm.query.collectAsStateWithLifecycle()
        val key = TextNormalizer.matchKey(q)
        if (key.length < 2) return@item
        val composers = l.composers.filter { TextNormalizer.matchKey(it.name + " " + (it.known?.short ?: "")).contains(key) }.take(6)
        val works = l.works.filter { TextNormalizer.matchKey(it.title + " " + it.composer).contains(key) || it.tracks.any { t -> TextNormalizer.matchKey(t.title).contains(key) } }.take(20)
        val performers = l.performers.keys.filter { TextNormalizer.matchKey(it).contains(key) }.take(8)
        val albums = l.albums.filter { TextNormalizer.matchKey(it.name + " " + (it.artistCredit ?: "")).contains(key) }.take(8)
        Column {
            if (composers.isNotEmpty()) { SectionHeader("Komponisten"); composers.forEach { ComposerRow(it, open) } }
            if (works.isNotEmpty()) { SectionHeader("Werke"); works.forEach { WorkListRow(it, open, showComposer = true) } }
            if (performers.isNotEmpty()) { SectionHeader("Interpreten"); performers.forEach { p -> NavRow(AppIcons.Person, p) { open("classical:performer:$p") } } }
            if (albums.isNotEmpty()) { SectionHeader("Alben"); albums.forEach { a -> NavRow(AppIcons.Album, a.name, a.artistCredit) { open("album:${a.id}") } } }
            if (composers.isEmpty() && works.isEmpty() && performers.isEmpty() && albums.isEmpty())
                Text("Nichts gefunden für „$q“.", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "Einordnung prüfen": what is in Klassik and why, what nearly is — one tap moves an album (on every device). */
@Composable
private fun ReviewPage(vm: ClassicalViewModel) {
    var tick by androidx.compose.runtime.remember { mutableStateOf(0) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val items by androidx.compose.runtime.produceState<List<ClassicalViewModel.ReviewItem>?>(null, tick) { value = vm.review() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column {
        LargeTitle("Einordnung prüfen")
        Text("So hat die App sortiert – und warum. Falsch? Ein Tipp verschiebt das Album, auf allen Geräten.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp))
        val list = items
        if (list == null) { Text("Prüft …", Modifier.padding(20.dp)); return@Column }
        androidx.compose.material3.TextButton(onClick = {
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, vm.reportText(list))
            runCatching { ctx.startActivity(android.content.Intent.createChooser(send, "Bericht teilen")) }
        }, modifier = Modifier.padding(horizontal = 12.dp)) { Text("Bericht teilen") }
        for ((title, part) in listOf("In Klassik (${list.count { it.classical }})" to list.filter { it.classical },
                "Knapp nicht in Klassik (${list.count { !it.classical }})" to list.filter { !it.classical })) {
            if (part.isEmpty()) continue
            SectionHeader(title)
            part.take(400).forEach { i ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(app.mymusic.ui.components.albumCover(i.album.id, i.album.coverArt), Modifier.size(44.dp), size = 128, shape = RoundedCornerShape(6.dp), title = i.album.name)
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(i.album.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(i.album.artistCredit, if (i.yours) "von dir" else null).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(i.verdict.reasons.joinToString(" · ").ifEmpty { "keine Hinweise" }, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    androidx.compose.material3.FilledTonalButton(onClick = { scope.launch { vm.sort(i.album.id, !i.classical); tick++ } },
                        contentPadding = PaddingValues(horizontal = 10.dp)) { Text(if (i.classical) "Raus" else "Zu Klassik", style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
    }
}
