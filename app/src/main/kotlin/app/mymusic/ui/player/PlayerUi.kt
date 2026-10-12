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
fun NowPlayingScreen(vm: PlayerViewModel, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val s by vm.state.collectAsStateWithLifecycle()
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.background))
        )
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            val wide = maxWidth > 720.dp && maxWidth > maxHeight
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(AppIcons.Collapse, "Schließen") }
                    Text("Läuft gerade", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    if (s.queueSize > 1) Text("${s.queueIndex + 1} / ${s.queueSize}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 12.dp))
                }
                if (wide) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                        Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.Center) {
                            Cover(s.coverArt, Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(1f), size = 600, shape = MaterialTheme.shapes.large)
                            Spacer(Modifier.height(16.dp))
                            TrackInfo(s); Progress(s, vm); Controls(s, vm)
                        }
                        LazyColumn(Modifier.weight(1f).fillMaxSize()) { upNext(s, vm) }
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        item {
                            Cover(s.coverArt, Modifier.padding(top = 8.dp).widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1f), size = 600, shape = MaterialTheme.shapes.large)
                            Spacer(Modifier.height(20.dp))
                        }
                        item { TrackInfo(s) }
                        item { Progress(s, vm) }
                        item { Controls(s, vm) }
                        upNext(s, vm)
                    }
                }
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
    items(s.upNext, key = { "q-${it.index}" }) { q ->
        Row(
            Modifier.fillMaxWidth().clickable { vm.jumpTo(q.index) }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(q.coverArt, Modifier.size(44.dp), size = 128)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(q.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                q.artist?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
    item { Spacer(Modifier.height(24.dp)) }
}
