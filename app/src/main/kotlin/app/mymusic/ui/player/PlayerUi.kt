package app.mymusic.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player

private fun time(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

@Composable
fun MiniPlayer(vm: PlayerViewModel, onOpen: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    if (!s.hasMedia) return
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.navigationBarsPadding()) {
            if (s.durationMs > 0) {
                // Thin progress line instead of a full slider: compact screens stay uncluttered.
                Slider(value = (s.positionMs.toFloat() / s.durationMs).coerceIn(0f, 1f), onValueChange = {}, enabled = false,
                    modifier = Modifier.fillMaxWidth().height(12.dp))
            }
            Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.title ?: "", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.error ?: s.artist ?: "", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (s.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = vm::togglePlay) { Text(if (s.isPlaying) "⏸" else "▶", fontSize = 22.sp) }
                TextButton(onClick = vm::next) { Text("⏭", fontSize = 22.sp) }
            }
        }
    }
}

@Composable
fun NowPlayingScreen(vm: PlayerViewModel, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val s by vm.state.collectAsStateWithLifecycle()
    var dragging by remember { mutableStateOf<Float?>(null) }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth()) { TextButton(onClick = onClose) { Text("⌄ Schließen") } }
            Spacer(Modifier.weight(1f))
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(s.title ?: "Nichts wird abgespielt", style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(s.artist ?: "", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                s.album?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (s.queueSize > 1) Text("Titel ${s.queueIndex + 1} von ${s.queueSize}", style = MaterialTheme.typography.bodySmall)
                s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                Spacer(Modifier.height(12.dp))
                val dur = s.durationMs.coerceAtLeast(1)
                Slider(
                    value = dragging ?: (s.positionMs.toFloat() / dur).coerceIn(0f, 1f),
                    onValueChange = { dragging = it },
                    onValueChangeFinished = { dragging?.let { vm.seekTo((it * dur).toLong()) }; dragging = null },
                    enabled = s.durationMs > 0,
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(time(dragging?.let { (it * dur).toLong() } ?: s.positionMs), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text(if (s.durationMs > 0) time(s.durationMs) else "", style = MaterialTheme.typography.bodySmall)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = vm::toggleShuffle) {
                        Text("🔀", fontSize = 22.sp, color = if (s.shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = vm::previous) { Text("⏮", fontSize = 30.sp) }
                    TextButton(onClick = vm::togglePlay) { Text(if (s.isPlaying) "⏸" else "▶", fontSize = 40.sp) }
                    TextButton(onClick = vm::next) { Text("⏭", fontSize = 30.sp) }
                    TextButton(onClick = vm::cycleRepeat) {
                        Text(if (s.repeatMode == Player.REPEAT_MODE_ONE) "🔂" else "🔁", fontSize = 22.sp,
                            color = if (s.repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.weight(1f))
        }
    }
}
