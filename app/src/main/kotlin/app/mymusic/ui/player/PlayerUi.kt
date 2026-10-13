package app.mymusic.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import app.mymusic.core.lyrics.LyricsTimeline
import kotlinx.coroutines.delay
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover

private fun time(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

@Composable
fun MiniPlayer(vm: PlayerViewModel, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val s by vm.state.collectAsStateWithLifecycle()
    if (!s.hasMedia) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier.fillMaxWidth()) {
        Column {
            LinearProgressIndicator(
                progress = { if (s.durationMs > 0) (s.positionMs.toFloat() / s.durationMs).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(s.coverArt, Modifier.size(46.dp), size = 128)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(s.title ?: "", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        s.error ?: s.artist ?: "", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (s.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = vm::togglePlay) { Icon(if (s.isPlaying) AppIcons.Pause else AppIcons.Play, if (s.isPlaying) "Pause" else "Abspielen") }
                IconButton(onClick = vm::next) { Icon(AppIcons.Next, "Nächster Titel") }
            }
        }
    }
}

@Composable
fun NowPlayingScreen(vm: PlayerViewModel, onClose: () -> Unit, onRadio: (String) -> Unit) {
    BackHandler(onBack = onClose)
    val s by vm.state.collectAsStateWithLifecycle()
    var panel by rememberSaveable { mutableStateOf("") } // "" | "queue" | "lyrics"
    val showQueue = panel == "queue"
    val showLyrics = panel == "lyrics"
    val starred by vm.currentStarred.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    LaunchedEffect(showLyrics) { vm.setLyricsVisible(showLyrics) }
    LaunchedEffect(message) { if (message != null) { delay(2500); vm.message.value = null } }
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f), MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.background))
        )
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            val wide = maxWidth > 720.dp && maxWidth > maxHeight
            val avail = maxHeight - 56.dp
            // Big stacked cover only when it still leaves room for info + progress + controls (~250 dp).
            val stackedCover = minOf(maxWidth - 40.dp, avail - 260.dp, 460.dp)
            val sideCover = minOf(maxWidth * 0.40f, avail - 200.dp).coerceAtLeast(84.dp)
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(AppIcons.Collapse, "Schließen") }
                    Column(Modifier.weight(1f)) {
                        Text("Läuft gerade", style = MaterialTheme.typography.titleMedium)
                        if (s.queueSize > 1) Text("${s.queueIndex + 1} von ${s.queueSize}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (s.mediaId != null) IconButton(onClick = { vm.toggleFavorite() }) {
                        Icon(if (starred) AppIcons.Favorite else AppIcons.FavoriteBorder, if (starred) "Favorit entfernen" else "Als Favorit markieren",
                            tint = if (starred) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface)
                    }
                    s.mediaId?.let { id -> IconButton(onClick = { onRadio(id) }) { Icon(AppIcons.Spark, "Radio ab diesem Titel", tint = MaterialTheme.colorScheme.primary) } }
                    IconButton(onClick = { panel = if (showLyrics) "" else "lyrics" }) {
                        Icon(AppIcons.Lyrics, "Songtext", tint = if (showLyrics) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                    if (!wide) IconButton(onClick = { panel = if (showQueue) "" else "queue" }) {
                        Icon(AppIcons.Queue, "Warteschlange", tint = if (showQueue) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                }
                when {
                    wide -> Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                        Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.Center) {
                            Cover(s.coverArt, Modifier.size(minOf(avail - 250.dp, 360.dp).coerceAtLeast(120.dp)), size = 600, shape = MaterialTheme.shapes.large)
                            Spacer(Modifier.height(12.dp))
                            TrackInfo(s); Progress(s, vm); Controls(s, vm)
                        }
                        if (showLyrics) Box(Modifier.weight(1f).fillMaxSize()) { LyricsPanel(vm, s) }
                        else LazyColumn(Modifier.weight(1f).fillMaxSize()) { upNext(s, vm) }
                    }
                    showLyrics -> Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).padding(horizontal = 20.dp)) { LyricsPanel(vm, s) }
                        Column(Modifier.padding(horizontal = 20.dp)) { Progress(s, vm); Controls(s, vm) }
                    }
                    showQueue -> Column(Modifier.fillMaxSize()) {
                        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) { upNext(s, vm) }
                        Column(Modifier.padding(horizontal = 20.dp)) { Progress(s, vm); Controls(s, vm) }
                    }
                    stackedCover >= 200.dp -> Column(
                        Modifier.fillMaxSize().padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        Cover(s.coverArt, Modifier.size(stackedCover), size = 600, shape = MaterialTheme.shapes.large)
                        Column { TrackInfo(s); Progress(s, vm); Controls(s, vm) }
                    }
                    else -> Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.SpaceEvenly) {
                        // Compact/square screens (e.g. Titan 2 Elite): cover beside the title, everything visible without scrolling.
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Cover(s.coverArt, Modifier.size(sideCover), size = 600, shape = MaterialTheme.shapes.medium)
                            Spacer(Modifier.width(14.dp))
                            Box(Modifier.weight(1f)) { TrackInfo(s) }
                        }
                        Column { Progress(s, vm); Controls(s, vm) }
                    }
                }
            }
        }
        // Drawn last so it sits on top of the player.
        message?.let {
            Surface(color = MaterialTheme.colorScheme.inverseSurface, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 120.dp, start = 24.dp, end = 24.dp)) {
                Text(it, color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
    }
}

@Composable
private fun TrackInfo(s: NowPlaying) {
    Column(Modifier.fillMaxWidth()) {
        Text(s.title ?: "Nichts wird abgespielt", style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(s.artist ?: "", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        s.album?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun Progress(s: NowPlaying, vm: PlayerViewModel) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val dur = s.durationMs.coerceAtLeast(1)
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Slider(
            value = dragging ?: (s.positionMs.toFloat() / dur).coerceIn(0f, 1f),
            onValueChange = { dragging = it },
            onValueChangeFinished = { dragging?.let { vm.seekTo((it * dur).toLong()) }; dragging = null },
            enabled = s.durationMs > 0,
        )
        Row(Modifier.fillMaxWidth()) {
            Text(time(dragging?.let { (it * dur).toLong() } ?: s.positionMs), style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            Text(if (s.durationMs > 0) time(s.durationMs) else "", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun Controls(s: NowPlaying, vm: PlayerViewModel) {
    val active = MaterialTheme.colorScheme.primary
    val idle = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = vm::toggleShuffle) { Icon(AppIcons.Shuffle, "Zufall", tint = if (s.shuffle) active else idle) }
        IconButton(onClick = vm::previous, modifier = Modifier.size(56.dp)) { Icon(AppIcons.Previous, "Vorheriger Titel", Modifier.size(34.dp)) }
        FilledIconButton(onClick = vm::togglePlay, modifier = Modifier.size(76.dp)) {
            Icon(if (s.isPlaying) AppIcons.Pause else AppIcons.Play, if (s.isPlaying) "Pause" else "Abspielen", Modifier.size(42.dp))
        }
        IconButton(onClick = vm::next, modifier = Modifier.size(56.dp)) { Icon(AppIcons.Next, "Nächster Titel", Modifier.size(34.dp)) }
        IconButton(onClick = vm::cycleRepeat) {
            Icon(if (s.repeatMode == Player.REPEAT_MODE_ONE) AppIcons.RepeatOne else AppIcons.Repeat, "Wiederholen",
                tint = if (s.repeatMode != Player.REPEAT_MODE_OFF) active else idle)
        }
    }
}

private fun LazyListScope.upNext(s: NowPlaying, vm: PlayerViewModel) {
    if (s.upNext.isEmpty()) return
    item {
        Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Queue, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("Als Nächstes", style = MaterialTheme.typography.titleMedium)
        }
    }
    itemsIndexed(s.upNext, key = { _, q -> "q-${q.index}" }) { pos, q ->
        Row(
            Modifier.fillMaxWidth().clickable { vm.jumpTo(q.index) }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(q.coverArt, Modifier.size(44.dp), size = 128)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(q.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                q.artist?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (pos > 0) IconButton(onClick = { vm.moveUpNext(q.index) }) { Icon(AppIcons.ArrowUp, "Als Nächstes spielen", Modifier.size(20.dp)) }
            IconButton(onClick = { vm.removeFromQueue(q.index) }) { Icon(AppIcons.Close, "Aus Warteschlange entfernen", Modifier.size(20.dp)) }
        }
    }
    item { Spacer(Modifier.height(24.dp)) }
}

// ------------------------------------------------------------------ lyrics

@Composable
private fun LyricsPanel(vm: PlayerViewModel, s: NowPlaying) {
    val ui by vm.lyrics.collectAsStateWithLifecycle()
    val offset by vm.lyricsOffsetMs.collectAsStateWithLifecycle()
    val large = app.mymusic.ui.theme.LocalAppPrefs.current.lyricsLarge
    when (val l = ui) {
        LyricsUi.Hidden, LyricsUi.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        LyricsUi.None -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                if (app.mymusic.ui.theme.LocalAppPrefs.current.onlineLyrics) "Für diesen Titel wurde weder auf deinem Server noch bei LRCLIB ein Songtext gefunden."
                else "Dein Server hat keinen Songtext. Tipp: In den Einstellungen „Songtexte aus dem Internet“ einschalten.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
        }
        LyricsUi.Instrumental -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("♪ Instrumental ♪", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        is LyricsUi.Failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(l.message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
        is LyricsUi.Ready -> {
            val lyrics = l.lyrics
            val timeline = remember(lyrics) { LyricsTimeline(lyrics) }
            val active = if (lyrics.synced) timeline.activeIndex(s.positionMs, offset) else -1
            val listState = rememberLazyListState()
            var userScrolledAt by remember { mutableStateOf(0L) }
            LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress) userScrolledAt = System.currentTimeMillis() }
            LaunchedEffect(active) {
                // Follow the song, unless the user is reading around (pause for 4 s after manual scrolling).
                if (active >= 0 && System.currentTimeMillis() - userScrolledAt > 4000) {
                    listState.animateScrollToItem((active - 2).coerceAtLeast(0))
                }
            }
            Column(Modifier.fillMaxSize()) {
                LazyColumn(state = listState, modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item { Spacer(Modifier.height(12.dp)) }
                    itemsIndexed(lyrics.lines) { i, line ->
                        val color = when {
                            !lyrics.synced -> MaterialTheme.colorScheme.onSurface
                            i == active -> MaterialTheme.colorScheme.primary
                            i < active -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(
                            line.text.ifBlank { "♪" },
                            style = if (lyrics.synced) (if (large) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall)
                                else (if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium),
                            fontWeight = if (i == active) FontWeight.ExtraBold else FontWeight.SemiBold,
                            color = color,
                            modifier = Modifier.fillMaxWidth().clickable(enabled = lyrics.synced && line.startMs != null) {
                                line.startMs?.let { vm.seekTo((it - lyrics.offsetMs - offset).coerceAtLeast(0)) }
                            },
                        )
                    }
                    item { Spacer(Modifier.height(80.dp)) }
                }
                if (lyrics.synced) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Timing", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.shiftLyrics(-500) }) { Text("−0,5 s") }
                    Text("%+.1f s".format(offset / 1000.0), style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = { vm.shiftLyrics(500) }) { Text("+0,5 s") }
                } else Text("Nicht synchronisiert", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (lyrics.source == app.mymusic.core.lyrics.LyricsSourceKind.USER_PROVIDER) {
                    Text("Songtext: LRCLIB (lrclib.net)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
