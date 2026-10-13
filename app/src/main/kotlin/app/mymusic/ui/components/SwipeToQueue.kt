package app.mymusic.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.matchParentSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.mymusic.data.db.TrackEntity
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Swipe a track like in Spotify: → adds it to the queue, ← plays it next.
 * Uses the app-wide [LocalTrackActions]; without them the row is shown unchanged.
 */
@Composable
fun SwipeToQueue(track: TrackEntity, content: @Composable () -> Unit) {
    val actions = LocalTrackActions.current
    if (actions == null) { content(); return }
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val threshold = with(density) { 88.dp.toPx() }
    val maxDrag = with(density) { 140.dp.toPx() }
    val armed = remember { booleanArrayOf(false) }

    Box(Modifier.fillMaxWidth()) {
        val right = offset.value > 0
        val reached = abs(offset.value) >= threshold
        Box(
            Modifier.matchParentSize().background(
                if (reached) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer
            ),
            contentAlignment = if (right) Alignment.CenterStart else Alignment.CenterEnd,
        ) {
            if (offset.value != 0f) Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                val tint = if (reached) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer
                Icon(if (right) AppIcons.Queue else AppIcons.Next, null, tint = tint)
                Spacer(Modifier.width(8.dp))
                Text(if (right) "Zur Warteschlange" else "Als Nächstes", color = tint, style = MaterialTheme.typography.labelLarge)
            }
        }
        Box(
            Modifier
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .background(MaterialTheme.colorScheme.background)
                .pointerInput(track.id) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            val v = offset.value
                            scope.launch {
                                if (abs(v) >= threshold) { if (v > 0) actions.enqueue(track) else actions.playNext(track) }
                                armed[0] = false
                                offset.animateTo(0f, spring())
                            }
                        },
                        onDragCancel = { scope.launch { armed[0] = false; offset.animateTo(0f, spring()) } },
                    ) { change, dragAmount ->
                        change.consume()
                        scope.launch {
                            val next = (offset.value + dragAmount).coerceIn(-maxDrag, maxDrag)
                            offset.snapTo(next)
                            val nowArmed = abs(next) >= threshold
                            if (nowArmed && !armed[0]) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            armed[0] = nowArmed
                        }
                    }
                }
        ) { content() }
    }
}
