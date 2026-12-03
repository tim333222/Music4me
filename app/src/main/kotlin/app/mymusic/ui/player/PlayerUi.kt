package app.mymusic.ui.player

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.basicMarquee
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import app.mymusic.core.lyrics.LyricsTimeline
import kotlinx.coroutines.delay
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover

private fun time(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

@Composable
fun MiniPlayer(vm: PlayerViewModel, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val s by vm.state.collectAsStateWithLifecycle()
    if (!s.hasMedia) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        shadowElevation = 10.dp, modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
        Column {
            var drag by remember { mutableStateOf(0f) }
            Row(
                Modifier.fillMaxWidth()
                    .pointerInput(Unit) {
                        // Swipe the mini player: ← next title, → previous title.
                        detectHorizontalDragGestures(
                            onDragEnd = { if (drag < -120f) vm.next() else if (drag > 120f) vm.previous(); drag = 0f },
                            onDragCancel = { drag = 0f },
                        ) { change, amount -> change.consume(); drag += amount }
                    }
                    .offset { IntOffset((drag * 0.4f).roundToInt(), 0) }
                    .clickable(onClick = onOpen).padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(s.coverArt, Modifier.size(44.dp), size = 128, shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp), title = s.album ?: s.title)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(s.title ?: "", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        s.error ?: s.artist ?: "", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (s.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); vm.togglePlay() }) { Icon(if (s.isPlaying) AppIcons.Pause else AppIcons.Play, if (s.isPlaying) "Pause" else "Abspielen") }
                IconButton(onClick = vm::next) { Icon(AppIcons.Next, "Nächster Titel") }
            }
            // a hair-thin progress line along the bottom edge
            LinearProgressIndicator(
                progress = { if (s.durationMs > 0) (s.positionMs.toFloat() / s.durationMs).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(2.dp).clip(androidx.compose.foundation.shape.CircleShape),
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {},
            )
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
fun NowPlayingScreen(vm: PlayerViewModel, onClose: () -> Unit, onEditInfo: (String) -> Unit = {}, onTrackAction: (String, String) -> Unit = { _, _ -> },
                     onRadio: (String) -> Unit, onSaveFromTrack: (String, String) -> Unit) {
    // Like Apple Music: the player is always dark, with white type — the colour comes from the cover.
    val scheme = androidx.compose.material3.darkColorScheme().copy(
        primary = androidx.compose.ui.graphics.Color.White, onPrimary = androidx.compose.ui.graphics.Color.Black, secondary = androidx.compose.ui.graphics.Color(0xFFFF375F), onSurface = androidx.compose.ui.graphics.Color.White, onBackground = androidx.compose.ui.graphics.Color.White,
        onSurfaceVariant = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.62f), primaryContainer = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.16f), onPrimaryContainer = androidx.compose.ui.graphics.Color.White,
        secondaryContainer = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.16f), onSecondaryContainer = androidx.compose.ui.graphics.Color.White, background = androidx.compose.ui.graphics.Color.Black,
    )
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides androidx.compose.ui.graphics.Color.White) {
            NowPlayingBody(vm, onClose, onEditInfo, onTrackAction, onRadio, onSaveFromTrack)
        }
    }
}

@Composable
private fun NowPlayingBody(vm: PlayerViewModel, onClose: () -> Unit, onEditInfo: (String) -> Unit, onTrackAction: (String, String) -> Unit,
                           onRadio: (String) -> Unit, onSaveFromTrack: (String, String) -> Unit) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    BackHandler(onBack = onClose)
    val s by vm.state.collectAsStateWithLifecycle()
    var panel by rememberSaveable { mutableStateOf("") } // "" | "queue" | "lyrics"
    val showQueue = panel == "queue"
    val showLyrics = panel == "lyrics"
    val starred by vm.currentStarred.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    LaunchedEffect(showLyrics) { vm.setLyricsVisible(showLyrics) }
    LaunchedEffect(message) { if (message != null) { delay(2500); vm.message.value = null } }
    val suggestion by vm.suggestPlaylist.collectAsStateWithLifecycle()
    val ratingQuestion by vm.ratingQuestion.collectAsStateWithLifecycle()
    LaunchedEffect(ratingQuestion) { if (ratingQuestion != null) { delay(12_000); vm.ratingQuestion.value = null } }
    LaunchedEffect(suggestion) { if (suggestion != null) { delay(8000); vm.suggestPlaylist.value = null } }
    val sleepAt by vm.sleepEndsAt.collectAsStateWithLifecycle()
    val isEpisode = s.mediaId?.startsWith("ep:") == true
    val sleepEnd by vm.sleepEndOfTrack.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var sleepDialog by remember { mutableStateOf(false) }
    // Background tinted by the cover; darkened (or lightened) so text always stays readable.
    val context = androidx.compose.ui.platform.LocalContext.current
    var accent by remember { mutableStateOf<androidx.compose.ui.graphics.Color?>(null) }
    LaunchedEffect(s.coverArt) { accent = s.coverArt?.let { runCatching { app.mymusic.ui.components.CoverColors.accent(context, it) }.getOrNull() } }
    val bg = MaterialTheme.colorScheme.background
    val isDark = bg.luminance() < 0.5f
    val tint = accent?.let { if (isDark) androidx.compose.ui.graphics.lerp(it, androidx.compose.ui.graphics.Color.Black, 0.55f) else androidx.compose.ui.graphics.lerp(it, androidx.compose.ui.graphics.Color.White, 0.6f) }
        ?: MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    val animatedTint by androidx.compose.animation.animateColorAsState(tint, label = "coverTint")
    if (sleepDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { sleepDialog = false },
            title = { Text("Schlaftimer") },
            text = {
                Column {
                    listOf(15, 30, 45, 60, 90).forEach { m ->
                        Text("$m Minuten", style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.fillMaxWidth().clickable { vm.sleepIn(m); sleepDialog = false }.padding(vertical = 10.dp))
                    }
                    Text("Am Ende dieses Titels", style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clickable { vm.sleepAtEndOfTrack(); sleepDialog = false }.padding(vertical = 10.dp))
                    if (sleepAt != null || sleepEnd) Text("Timer ausschalten", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clickable { vm.cancelSleep(); sleepDialog = false }.padding(vertical = 10.dp))
                }
            },
            confirmButton = { TextButton(onClick = { sleepDialog = false }) { Text("Schließen") } },
        )
    }
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
        // The cover, enlarged and softly blurred, fills the background (Android 12+; older devices get the colour gradient).
        Cover(s.coverArt, Modifier.fillMaxSize().graphicsLayer { alpha = 0.85f; scaleX = 1.3f; scaleY = 1.3f }.blur(90.dp),
            size = 128, shape = androidx.compose.ui.graphics.RectangleShape, title = s.album ?: s.title)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            animatedTint.copy(alpha = 0.55f), androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f), androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.78f)))))
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            val wide = maxWidth > 720.dp && maxWidth > maxHeight
            val avail = maxHeight - 56.dp
            // Big stacked cover only when it still leaves room for info + progress + controls (~250 dp).
            val stackedCover = minOf(maxWidth - 40.dp, avail - 260.dp, 460.dp)
            val sideCover = minOf(maxWidth * 0.40f, avail - 200.dp).coerceAtLeast(84.dp)
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(width = 38.dp, height = 5.dp).background(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.35f), androidx.compose.foundation.shape.CircleShape))
                }
                Row(Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(AppIcons.Collapse, "Schließen") }
                    Column(Modifier.weight(1f)) {
                        Text(if (isEpisode) "Podcast" else "Läuft gerade", style = MaterialTheme.typography.titleMedium)
                        val sub = listOfNotNull(
                            if (s.queueSize > 1) "${s.queueIndex + 1} von ${s.queueSize}" else null,
                            sleepAt?.let { "⏾ ${((it - System.currentTimeMillis()) / 60_000 + 1).coerceAtLeast(1)} min" },
                            if (sleepEnd) "⏾ nach diesem Titel" else null,
                        ).joinToString(" · ")
                        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (s.mediaId != null && !isEpisode) IconButton(onClick = {
                        haptics.performHapticFeedback(if (starred) androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff else androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn); vm.toggleFavorite()
                    }) {
                        // the heart pops briefly when you like a song
                        var pop by remember { mutableStateOf(false) }
                        LaunchedEffect(starred) { if (starred) { pop = true; delay(160); pop = false } }
                        val scale by androidx.compose.animation.core.animateFloatAsState(if (pop) 1.35f else 1f,
                            androidx.compose.animation.core.spring(dampingRatio = 0.35f, stiffness = 600f), label = "heart")
                        Icon(if (starred) AppIcons.Favorite else AppIcons.FavoriteBorder, if (starred) "Favorit entfernen" else "Als Favorit markieren",
                            modifier = Modifier.graphicsLayer { scaleX = scale; scaleY = scale },
                            tint = if (starred) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface)
                    }
                    if (!isEpisode) IconButton(onClick = { panel = if (showLyrics) "" else "lyrics" }) {
                        Icon(AppIcons.Lyrics, "Songtext", tint = if (showLyrics) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                    if (!wide) IconButton(onClick = { panel = if (showQueue) "" else "queue" }) {
                        Icon(AppIcons.Queue, "Warteschlange", tint = if (showQueue) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(AppIcons.More, "Mehr") }
                        androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            s.mediaId?.takeIf { !isEpisode }?.let { id ->
                                androidx.compose.material3.DropdownMenuItem(text = { Text("Mix aus diesem Titel") }, leadingIcon = { Icon(AppIcons.Spark, null) },
                                    onClick = { menu = false; onRadio(id) })
                                androidx.compose.material3.DropdownMenuItem(text = { Text("Als Playlist speichern") }, leadingIcon = { Icon(AppIcons.PlaylistAdd, null) },
                                    onClick = { menu = false; onSaveFromTrack(id, s.title ?: "") })
                            }
                            s.mediaId?.takeIf { !isEpisode && !it.startsWith("ext:") }?.let { id ->
                                androidx.compose.material3.DropdownMenuItem(text = { Text("Zu Playlist hinzufügen") }, leadingIcon = { Icon(AppIcons.Add, null) },
                                    onClick = { menu = false; onTrackAction("playlist", id) })
                                androidx.compose.material3.DropdownMenuItem(text = { Text("Zum Album") }, leadingIcon = { Icon(AppIcons.Album, null) },
                                    onClick = { menu = false; onTrackAction("album", id) })
                                androidx.compose.material3.DropdownMenuItem(text = { Text("Angaben korrigieren") }, leadingIcon = { Icon(AppIcons.Settings, null) },
                                    onClick = { menu = false; onEditInfo(id) })
                                androidx.compose.material3.DropdownMenuItem(text = { Text("Song löschen", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = { Icon(AppIcons.Close, null, tint = MaterialTheme.colorScheme.error) },
                                    onClick = { menu = false; onTrackAction("delete", id) })
                            }
                            androidx.compose.material3.DropdownMenuItem(text = { Text(if (sleepAt != null || sleepEnd) "Schlaftimer ändern" else "Schlaftimer") },
                                leadingIcon = { Icon(AppIcons.Sleep, null) }, onClick = { menu = false; sleepDialog = true })
                        }
                    }
                }
                when {
                    wide -> Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                        Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.Center) {
                            Artwork(s, Modifier.size(minOf(avail - 250.dp, 360.dp).coerceAtLeast(120.dp)), vm, onClose)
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
                        Artwork(s, Modifier.size(stackedCover), vm, onClose)
                        Column { TrackInfo(s); Progress(s, vm); Controls(s, vm) }
                    }
                    else -> Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.SpaceEvenly) {
                        // Compact/square screens (e.g. Titan 2 Elite): cover beside the title, everything visible without scrolling.
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Artwork(s, Modifier.size(sideCover), vm, onClose, corner = 10.dp)
                            Spacer(Modifier.width(14.dp))
                            Box(Modifier.weight(1f)) { TrackInfo(s) }
                        }
                        Column { Progress(s, vm); Controls(s, vm) }
                    }
                }
            }
        }
        // After a ♥: "Gefällt dir? Playlist daraus machen" — drawn on top of the player.
        // Now and then in DJ mixes: "Passt der Song zu „Fokus“?"
        ratingQuestion?.let { theme ->
            Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.large,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 120.dp, start = 16.dp, end = 16.dp)) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Passt der Song zu „$theme“?", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.rate(1) }) { Text("😊", style = MaterialTheme.typography.titleLarge) }
                    TextButton(onClick = { vm.rate(-1) }) { Text("🙁", style = MaterialTheme.typography.titleLarge) }
                }
            }
        }
        suggestion?.let { (id, title) ->
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 120.dp, start = 16.dp, end = 16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("♥ Gefällt dir? Mach eine Playlist daraus", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                        androidx.compose.material3.Button(onClick = { vm.suggestPlaylist.value = null; onSaveFromTrack(id, title) }) { Text("Als Playlist speichern") }
                        TextButton(onClick = { vm.suggestPlaylist.value = null; onRadio(id) }) { Text("Erst ansehen") }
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

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TrackInfo(s: NowPlaying) {
    Column(Modifier.fillMaxWidth()) {
        Text(s.title ?: "Nichts wird abgespielt", style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
            maxLines = 1, modifier = Modifier.basicMarquee(initialDelayMillis = 2500))
        Text(s.artist ?: "", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        s.album?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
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
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = androidx.compose.ui.graphics.Color.White, activeTrackColor = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.9f), inactiveTrackColor = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.22f),
                activeTickColor = androidx.compose.ui.graphics.Color.Transparent, inactiveTickColor = androidx.compose.ui.graphics.Color.Transparent),
        )
        Row(Modifier.fillMaxWidth()) {
            Text(time(dragging?.let { (it * dur).toLong() } ?: s.positionMs), style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            Text(if (s.durationMs > 0) time(s.durationMs) else "", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun Controls(s: NowPlaying, vm: PlayerViewModel) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val active = MaterialTheme.colorScheme.primary
    val idle = MaterialTheme.colorScheme.onSurfaceVariant
    val isEpisode = s.mediaId?.startsWith("ep:") == true
    val rating by vm.rating.collectAsStateWithLifecycle()
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
    // Teach the DJ: does this song fit? (learned per mix theme)
    if (!isEpisode && s.mediaId?.startsWith("ext:") != true) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.FilterChip(selected = rating < 0, onClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm); vm.rate(-1) }, label = { Text("🙁 passt nicht") })
        androidx.compose.material3.FilterChip(selected = rating > 0, onClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm); vm.rate(1) }, label = { Text("😊 passt") })
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        if (isEpisode) IconButton(onClick = { vm.skipBy(-15_000) }) { Icon(AppIcons.Replay, "15 Sekunden zurück", tint = idle) }
        else IconButton(onClick = vm::toggleShuffle) { Icon(AppIcons.Shuffle, "Zufall", tint = if (s.shuffle) active else idle) }
        PressGlyph({ haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); vm.previous() }, "Vorheriger Titel", 64.dp) {
            Icon(AppIcons.Previous, null, Modifier.size(44.dp))
        }
        PressGlyph({ haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); vm.togglePlay() }, if (s.isPlaying) "Pause" else "Abspielen", 84.dp) {
            androidx.compose.animation.Crossfade(s.isPlaying, label = "playPause") { playing -> Icon(if (playing) AppIcons.Pause else AppIcons.Play, null, Modifier.size(64.dp)) }
        }
        PressGlyph({ haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); vm.next() }, "Nächster Titel", 64.dp) {
            Icon(AppIcons.Next, null, Modifier.size(44.dp))
        }
        if (isEpisode) IconButton(onClick = { vm.skipBy(30_000) }) { Icon(AppIcons.Forward, "30 Sekunden vor", tint = idle) }
        else IconButton(onClick = vm::cycleRepeat) {
            Icon(if (s.repeatMode == Player.REPEAT_MODE_ONE) AppIcons.RepeatOne else AppIcons.Repeat, "Wiederholen",
                tint = if (s.repeatMode != Player.REPEAT_MODE_OFF) active else idle)
        }
    }
    if (isEpisode || s.speed != 1f) {
        TextButton(onClick = vm::cycleSpeed) {
            Text("Tempo ${"%.2f".format(s.speed).trimEnd('0').trimEnd('.', ',')}×", style = MaterialTheme.typography.labelLarge)
        }
    }
    }
}

/** The artwork like Apple Music: rounded, with a deep soft shadow, and it shrinks gently while paused. */
@Composable
private fun Artwork(s: NowPlaying, modifier: Modifier, vm: PlayerViewModel, onClose: () -> Unit, corner: androidx.compose.ui.unit.Dp = 14.dp) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(corner)
    val scale by androidx.compose.animation.core.animateFloatAsState(if (s.isPlaying || !s.hasMedia) 1f else 0.84f,
        androidx.compose.animation.core.spring(dampingRatio = 0.62f, stiffness = 240f), label = "artScale")
    val lift by androidx.compose.animation.core.animateDpAsState(if (s.isPlaying) 28.dp else 10.dp, label = "artShadow")
    Box(modifier.graphicsLayer { scaleX = scale; scaleY = scale }
        .shadow(lift, shape, ambientColor = androidx.compose.ui.graphics.Color.Black, spotColor = androidx.compose.ui.graphics.Color.Black)) {
        Cover(s.coverArt, Modifier.fillMaxSize().coverGestures(vm, onClose), size = 600, shape = shape, title = s.album ?: s.title)
    }
}

/** A control without a circle or ripple that gives way under the finger — like the controls in Apple Music. */
@Composable
private fun PressGlyph(onClick: () -> Unit, label: String, size: androidx.compose.ui.unit.Dp, content: @Composable () -> Unit) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(if (pressed) 0.8f else 1f,
        androidx.compose.animation.core.spring(dampingRatio = 0.5f, stiffness = 900f), label = "press")
    Box(Modifier.size(size).graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interactionSource = source, indication = null, role = androidx.compose.ui.semantics.Role.Button, onClickLabel = label, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) { content() }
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
    LyricsSearchDialog(vm)
    when (val l = ui) {
        LyricsUi.Hidden, LyricsUi.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text("Songtext wird gesucht …", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
            }
        }
        is LyricsUi.None -> LyricsProblem("Kein Songtext gefunden.", l.trace, vm)
        is LyricsUi.Failed -> LyricsProblem(l.message, l.trace, vm)
        is LyricsUi.Instrumental -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("♪ Instrumental ♪", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = vm::openLyricsSearch) { Text("Doch einen Songtext suchen …") }
            }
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
                if (active >= 0 && System.currentTimeMillis() - userScrolledAt > 4000) listState.animateScrollToItem((active - 2).coerceAtLeast(0))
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (lyrics.synced) {
                        TextButton(onClick = { vm.shiftLyrics(-500) }) { Text("−0,5 s") }
                        Text("%+.1f s".format(offset / 1000.0), style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = { vm.shiftLyrics(500) }) { Text("+0,5 s") }
                    } else Text("Nicht synchronisiert", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = vm::openLyricsSearch) { Text("Anderer Text …") }
                }
                if (lyrics.source == app.mymusic.core.lyrics.LyricsSourceKind.USER_PROVIDER) {
                    Text("Songtext: LRCLIB (lrclib.net)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun LyricsProblem(message: String, trace: List<String>, vm: PlayerViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(message, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.OutlinedButton(onClick = vm::retryLyrics) { Text("Erneut suchen") }
            androidx.compose.material3.Button(onClick = vm::openLyricsSearch) { Text("Songtext suchen …") }
        }
        if (trace.isNotEmpty()) {
            Text("Was versucht wurde:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            trace.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
        }
    }
}

@Composable
private fun LyricsSearchDialog(vm: PlayerViewModel) {
    val st by vm.lyricsSearch.collectAsStateWithLifecycle()
    if (!st.open) return
    var query by remember(st.open) { mutableStateOf(st.query) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = vm::closeLyricsSearch,
        title = { Text("Songtext suchen") },
        text = {
            Column {
                androidx.compose.material3.OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true, label = { Text("Künstler und Titel") },
                    trailingIcon = { IconButton(onClick = { vm.searchLyrics(query) }) { Icon(AppIcons.Search, "Suchen") } },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { vm.searchLyrics(query) }),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (st.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                st.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                    TextButton(onClick = { vm.searchLyrics(query) }) { Text("Erneut versuchen") }
                }
                if (!st.busy && st.error == null && st.results.isEmpty()) Text("Keine Ergebnisse. Versuch es mit weniger Wörtern.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                LazyColumn(Modifier.heightIn(max = 360.dp).padding(top = 8.dp)) {
                    items(st.results, key = { it.id }) { c ->
                        Column(Modifier.fillMaxWidth().clickable { vm.chooseLyrics(c) }.padding(vertical = 8.dp)) {
                            Text("${c.artist} – ${c.title}", style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val d = c.durationSec?.toInt()?.let { "%d:%02d".format(it / 60, it % 60) }
                            Text(listOfNotNull(c.album, d, when { !c.synced.isNullOrBlank() -> "synchron"; c.instrumental -> "instrumental"; else -> "nur Text" }).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = if (!c.synced.isNullOrBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = vm::closeLyricsSearch) { Text("Schließen") } },
    )
}


/** Like Spotify: swipe the cover ← next / → previous, pull it down to close the player. */
private fun Modifier.coverGestures(vm: PlayerViewModel, onClose: () -> Unit): Modifier = pointerInput(Unit) {
    var dx = 0f
    var dy = 0f
    detectDragGestures(
        onDragStart = { dx = 0f; dy = 0f },
        onDragEnd = {
            when {
                dy > 220f && dy > kotlin.math.abs(dx) -> onClose()
                dx < -160f -> vm.next()
                dx > 160f -> vm.previous()
            }
        },
    ) { change, drag -> change.consume(); dx += drag.x; dy += drag.y }
}
