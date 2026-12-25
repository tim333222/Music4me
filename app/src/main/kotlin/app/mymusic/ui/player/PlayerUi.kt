package app.mymusic.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import app.mymusic.core.lyrics.LyricsTimeline
import app.mymusic.playback.SleepTimer
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private fun time(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

private val White = Color.White
private val Accent = Color(0xFFFF375F)

@Composable
fun MiniPlayer(vm: PlayerViewModel, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = LocalHapticFeedback.current
    val s by vm.state.collectAsStateWithLifecycle()
    if (!s.hasMedia) return
    val sleepMode by vm.sleepMode.collectAsStateWithLifecycle()
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(16.dp),
        shadowElevation = 10.dp, modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
        Column {
            var drag by remember { mutableStateOf(0f) }
            var lift by remember { mutableStateOf(0f) }
            Row(
                Modifier.fillMaxWidth()
                    .pointerInput(Unit) {
                        // Swipe the mini player: ← next title, → previous title (like Spotify).
                        detectHorizontalDragGestures(
                            onDragEnd = { if (drag < -120f) vm.next() else if (drag > 120f) vm.previous(); drag = 0f },
                            onDragCancel = { drag = 0f },
                        ) { change, amount -> change.consume(); drag += amount }
                    }
                    .pointerInput(Unit) {
                        // Push it up to open the player (like Apple Music).
                        detectVerticalDragGestures(
                            onDragEnd = { if (lift < -60f) onOpen(); lift = 0f },
                            onDragCancel = { lift = 0f },
                        ) { change, amount -> change.consume(); lift += amount }
                    }
                    .offset { IntOffset((drag * 0.4f).roundToInt(), (lift * 0.25f).roundToInt().coerceAtMost(0)) }
                    .clickable(onClick = onOpen).padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(s.coverArt, Modifier.size(44.dp), size = 128, shape = RoundedCornerShape(8.dp), title = s.album ?: s.title)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(s.title ?: "", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (sleepMode != SleepTimer.Mode.OFF) Icon(AppIcons.Sleep, "Schlaftimer an", Modifier.size(12.dp).padding(end = 3.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(
                            s.error ?: s.artist ?: "", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (s.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = { haptics.performHapticFeedback(HapticFeedbackType.ContextClick); vm.togglePlay() }) { Icon(if (s.isPlaying) AppIcons.Pause else AppIcons.Play, if (s.isPlaying) "Pause" else "Abspielen") }
                IconButton(onClick = vm::next) { Icon(AppIcons.Next, "Nächster Titel") }
            }
            // a hair-thin progress line along the bottom edge
            LinearProgressIndicator(
                progress = { if (s.durationMs > 0) (s.positionMs.toFloat() / s.durationMs).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(2.dp).clip(CircleShape),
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
    val scheme = darkColorScheme().copy(
        primary = White, onPrimary = Color.Black, secondary = Accent, onSurface = White, onBackground = White,
        onSurfaceVariant = White.copy(alpha = 0.62f), primaryContainer = White.copy(alpha = 0.16f), onPrimaryContainer = White,
        secondaryContainer = White.copy(alpha = 0.16f), onSecondaryContainer = White, background = Color.Black,
        surfaceContainerLow = Color(0xFF1C1C1E), surfaceContainer = Color(0xFF1C1C1E), surfaceContainerHigh = Color(0xFF2C2C2E),
    )
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        CompositionLocalProvider(LocalContentColor provides White) {
            NowPlayingBody(vm, onClose, onEditInfo, onTrackAction, onRadio, onSaveFromTrack)
        }
    }
}

/** What the lower part of the player shows: the song (cover), its lyrics, or what comes next. */
private enum class Panel { NONE, LYRICS, QUEUE }

@Composable
private fun NowPlayingBody(vm: PlayerViewModel, onClose: () -> Unit, onEditInfo: (String) -> Unit, onTrackAction: (String, String) -> Unit,
                           onRadio: (String) -> Unit, onSaveFromTrack: (String, String) -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    var panel by rememberSaveable { mutableStateOf(Panel.NONE) }
    // Back first closes lyrics or the queue, then the player.
    BackHandler { if (panel != Panel.NONE) panel = Panel.NONE else onClose() }
    val message by vm.message.collectAsStateWithLifecycle()
    LaunchedEffect(panel) { vm.setLyricsVisible(panel == Panel.LYRICS) }
    LaunchedEffect(Unit) { vm.setPlayerVisible(true) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { vm.setPlayerVisible(false) } }
    LaunchedEffect(message) { if (message != null) { delay(2500); vm.message.value = null } }
    val suggestion by vm.suggestPlaylist.collectAsStateWithLifecycle()
    val ratingQuestion by vm.ratingQuestion.collectAsStateWithLifecycle()
    LaunchedEffect(ratingQuestion) { if (ratingQuestion != null) { delay(12_000); vm.ratingQuestion.value = null } }
    LaunchedEffect(suggestion) { if (suggestion != null) { delay(8000); vm.suggestPlaylist.value = null } }
    var sleepSheet by remember { mutableStateOf(false) }
    val isEpisode = s.mediaId?.startsWith("ep:") == true
    val menu = TrackMenu(s, vm, isEpisode, onEditInfo, onTrackAction, onRadio, onSaveFromTrack, onSleep = { sleepSheet = true })

    // Background tinted by the cover; darkened so white type always stays readable.
    val context = LocalContext.current
    var accent by remember { mutableStateOf<Color?>(null) }
    LaunchedEffect(s.coverArt) { accent = s.coverArt?.let { runCatching { app.mymusic.ui.components.CoverColors.accent(context, it) }.getOrNull() } }
    val tint = accent?.let { lerp(it, Color.Black, 0.5f) } ?: Color(0xFF2C2C2E)
    val animatedTint by androidx.compose.animation.animateColorAsState(tint, label = "coverTint")
    if (sleepSheet) SleepSheet(vm, onDismiss = { sleepSheet = false })

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // The cover, enlarged and softly blurred, fills the background (Android 12+; older devices get the colour gradient).
        Cover(s.coverArt, Modifier.fillMaxSize().graphicsLayer { alpha = 0.8f; scaleX = 1.4f; scaleY = 1.4f }.blur(100.dp),
            size = 128, shape = RectangleShape, title = s.album ?: s.title)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            animatedTint.copy(alpha = 0.6f), Color.Black.copy(alpha = 0.5f), Color.Black.copy(alpha = 0.82f)))))
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            val wide = maxWidth > 720.dp && maxWidth > maxHeight
            val avail = maxHeight - 40.dp
            // Big stacked cover only when it leaves room for title, progress, controls and the bottom bar (~300 dp).
            val stackedCover = minOf(maxWidth - 48.dp, avail - 300.dp, 440.dp)
            val sideCover = minOf(maxWidth * 0.42f, avail - 236.dp).coerceAtLeast(84.dp)
            Column(Modifier.fillMaxSize()) {
                Grabber(onClose)
                when {
                    wide -> Row(Modifier.weight(1f).padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                        Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.Center) {
                            Artwork(s, Modifier.size(minOf(avail - 260.dp, 360.dp).coerceAtLeast(120.dp)), vm, onClose, onLyrics = { panel = Panel.LYRICS })
                            Spacer(Modifier.height(12.dp))
                            TitleRow(s, vm, menu); Progress(s, vm); Controls(s, vm)
                        }
                        Box(Modifier.weight(1f).fillMaxSize()) {
                            if (panel == Panel.LYRICS) LyricsPanel(vm, s) else QueuePanel(s, vm)
                        }
                    }
                    else -> AnimatedContent(panel, Modifier.weight(1f), label = "panel",
                        transitionSpec = { fadeIn(androidx.compose.animation.core.tween(220)) togetherWith fadeOut(androidx.compose.animation.core.tween(160)) }) { p ->
                        when (p) {
                            Panel.LYRICS -> Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                                CompactHeader(s, vm, menu)
                                Box(Modifier.weight(1f)) { LyricsPanel(vm, s) }
                                Progress(s, vm, compact = true); Controls(s, vm, compact = true)
                            }
                            Panel.QUEUE -> Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                                CompactHeader(s, vm, menu)
                                Box(Modifier.weight(1f)) { QueuePanel(s, vm) }
                                Progress(s, vm, compact = true); Controls(s, vm, compact = true)
                            }
                            Panel.NONE -> if (stackedCover >= 200.dp) Column(
                                Modifier.fillMaxSize().padding(horizontal = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly,
                            ) {
                                Artwork(s, Modifier.size(stackedCover), vm, onClose, onLyrics = { panel = Panel.LYRICS })
                                Column { TitleRow(s, vm, menu); Progress(s, vm); Controls(s, vm); if (avail > 640.dp) VolumeBar() }
                            } else Column(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.SpaceEvenly) {
                                // Compact/square screens (Titan 2 Elite): cover beside the title, everything visible without scrolling.
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Artwork(s, Modifier.size(sideCover), vm, onClose, onLyrics = { panel = Panel.LYRICS }, corner = 10.dp)
                                    Spacer(Modifier.width(14.dp))
                                    Box(Modifier.weight(1f)) { TitleBlock(s, vm, menu, stacked = true) }
                                }
                                Column { Progress(s, vm); Controls(s, vm) }
                            }
                        }
                    }
                }
                BottomBar(s, vm, isEpisode, panel, onPanel = { panel = if (panel == it) Panel.NONE else it }, onSleep = { sleepSheet = true })
            }
        }
        // After a ♥: "Gefällt dir? Playlist daraus machen" — drawn on top of the player.
        // Now and then in DJ mixes: "Passt der Song zu „Fokus“?"
        ratingQuestion?.let { theme ->
            Surface(color = Color(0xFF2C2C2E), shape = MaterialTheme.shapes.large,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 110.dp, start = 16.dp, end = 16.dp)) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Passt der Song zu „$theme“?", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.rate(1) }) { Text("😊", style = MaterialTheme.typography.titleLarge) }
                    TextButton(onClick = { vm.rate(-1) }) { Text("🙁", style = MaterialTheme.typography.titleLarge) }
                }
            }
        }
        suggestion?.let { (id, title) ->
            Surface(color = Color(0xFF2C2C2E), shape = MaterialTheme.shapes.large,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 110.dp, start = 16.dp, end = 16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("♥ Gefällt dir? Mach eine Playlist daraus", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                        androidx.compose.material3.Button(onClick = { vm.suggestPlaylist.value = null; onSaveFromTrack(id, title) },
                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Accent, contentColor = White)) { Text("Als Playlist speichern") }
                        TextButton(onClick = { vm.suggestPlaylist.value = null; onRadio(id) }) { Text("Erst ansehen") }
                    }
                }
            }
        }
        // Drawn last so it sits on top of the player.
        message?.let {
            Surface(color = Color(0xFFF2F2F7), shape = MaterialTheme.shapes.medium,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 110.dp, start = 24.dp, end = 24.dp)) {
                Text(it, color = Color.Black, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
    }
}

/** The pill at the top: tap or pull down to close. */
@Composable
private fun Grabber(onClose: () -> Unit) {
    var pull by remember { mutableStateOf(0f) }
    Box(
        Modifier.fillMaxWidth().height(28.dp)
            .pointerInput(Unit) {
                detectVerticalDragGestures(onDragEnd = { if (pull > 80f) onClose(); pull = 0f }, onDragCancel = { pull = 0f }) { c, d -> c.consume(); pull += d }
            }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = "Player schließen", onClick = onClose),
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(width = 40.dp, height = 5.dp).background(White.copy(alpha = 0.4f), CircleShape)) }
}

/** Everything the ··· menu offers for the song that's playing. */
private class TrackMenu(
    val s: NowPlaying, val vm: PlayerViewModel, val isEpisode: Boolean, val onEditInfo: (String) -> Unit, val onTrackAction: (String, String) -> Unit,
    val onRadio: (String) -> Unit, val onSaveFromTrack: (String, String) -> Unit, val onSleep: () -> Unit,
)

@Composable
private fun MoreButton(m: TrackMenu) {
    var open by remember { mutableStateOf(false) }
    RoundIcon(AppIcons.More, "Mehr", onClick = { open = true })
    if (open) PlayerActionSheet(m) { open = false }
}

/** The ··· sheet of the player, like Apple Music: the song on top, then calm groups of actions. */
@Composable
private fun PlayerActionSheet(m: TrackMenu, onDismiss: () -> Unit) {
    val inMix by m.vm.inDjMix.collectAsStateWithLifecycle()
    val starred by m.vm.currentStarred.collectAsStateWithLifecycle()
    val id = m.s.mediaId.orEmpty()
    val song = id.isNotEmpty() && !m.isEpisode
    val local = song && !id.startsWith("ext:")
    val groups = buildList {
        if (local) add(listOf(
            app.mymusic.ui.design.SheetAction("Zu Playlist hinzufügen", AppIcons.PlaylistAdd) { m.onTrackAction("playlist", id) },
            app.mymusic.ui.design.SheetAction("Zum Album", AppIcons.Album) { m.onTrackAction("album", id) },
        ))
        if (song) add(listOf(
            app.mymusic.ui.design.SheetAction("Mix aus diesem Titel", AppIcons.Spark) { m.onRadio(id) },
            app.mymusic.ui.design.SheetAction("Als Playlist speichern", AppIcons.Playlist) { m.onSaveFromTrack(id, m.s.title ?: "") },
        ))
        if (song && inMix) add(listOf(
            app.mymusic.ui.design.SheetAction("Passt zum Mix  😊") { m.vm.rate(1) },
            app.mymusic.ui.design.SheetAction("Passt nicht – weiter  🙁") { m.vm.rate(-1) },
        ))
        add(listOf(app.mymusic.ui.design.SheetAction("Schlaftimer", AppIcons.Sleep) { m.onSleep() }))
        if (local) add(listOf(
            app.mymusic.ui.design.SheetAction("Angaben bearbeiten", AppIcons.Settings) { m.onEditInfo(id) },
            app.mymusic.ui.design.SheetAction("Song löschen", AppIcons.Close, destructive = true) { m.onTrackAction("delete", id) },
        ))
    }
    app.mymusic.ui.design.ActionSheet(onDismiss, groups) {
        app.mymusic.ui.design.SongSheetHeader(m.s.coverArt, m.s.title ?: "", listOfNotNull(m.s.artist, m.s.album).joinToString(" · ").ifBlank { null },
            favorite = if (song) starred else null) { m.vm.toggleFavorite() }
    }
}

/** A small round glass button, like the ··· and ★ next to the title in Apple Music. */
@Composable
private fun RoundIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: Color = White, size: Dp = 32.dp, onClick: () -> Unit) {
    Box(Modifier.size(40.dp).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClickLabel = label, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(size).background(White.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(size * 0.6f), tint = tint)
        }
    }
}

@Composable
private fun HeartButton(vm: PlayerViewModel) {
    val haptics = LocalHapticFeedback.current
    val starred by vm.currentStarred.collectAsStateWithLifecycle()
    var pop by remember { mutableStateOf(false) }
    LaunchedEffect(starred) { if (starred) { pop = true; delay(160); pop = false } }
    val scale by animateFloatAsState(if (pop) 1.35f else 1f, spring(dampingRatio = 0.35f, stiffness = 600f), label = "heart")
    Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) {
        RoundIcon(if (starred) AppIcons.Favorite else AppIcons.FavoriteBorder, if (starred) "Aus Lieblingssongs entfernen" else "Zu Lieblingssongs",
            tint = if (starred) Accent else White) {
            haptics.performHapticFeedback(if (starred) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn); vm.toggleFavorite()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TitleBlock(s: NowPlaying, vm: PlayerViewModel, menu: TrackMenu, stacked: Boolean) {
    val isEpisode = s.mediaId?.startsWith("ep:") == true
    val (work, title) = classicalSplit(s.title)
    Column(Modifier.fillMaxWidth()) {
        work?.let { WorkLine(it) }
        Text(title ?: "Nichts wird abgespielt", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
            maxLines = if (stacked) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = if (stacked) Modifier else Modifier.basicMarquee(initialDelayMillis = 2500))
        Text(s.artist ?: "", style = MaterialTheme.typography.titleMedium, color = White.copy(alpha = 0.66f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (stacked) s.album?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = White.copy(alpha = 0.45f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        s.error?.let { Text(it, color = Color(0xFFFF453A), style = MaterialTheme.typography.bodySmall) }
        if (stacked) Row(Modifier.padding(top = 6.dp).offset(x = (-4).dp)) {
            if (s.mediaId != null && !isEpisode) HeartButton(vm)
            MoreButton(menu)
        }
    }
}

/** Classical: "Symphony No. 5, Op. 67: I. Allegro con brio" → work above, the movement as the title (like Apple Music Classical). */
private fun classicalSplit(title: String?): Pair<String?, String?> {
    if (title == null) return null to null
    val p = app.mymusic.core.classical.Classical.parseTitle(title)
    val mov = p.movement
    return if (mov != null && p.work != title && p.work.length >= 4) p.work to mov else null to title
}

@Composable
private fun WorkLine(work: String) {
    Text(work, style = MaterialTheme.typography.labelLarge, color = White.copy(alpha = 0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Title and artist on the left, ★ and ··· on the right — as under the cover in Apple Music. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TitleRow(s: NowPlaying, vm: PlayerViewModel, menu: TrackMenu) {
    val isEpisode = s.mediaId?.startsWith("ep:") == true
    val (work, title) = classicalSplit(s.title)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            work?.let { WorkLine(it) }
            Text(title ?: "Nichts wird abgespielt", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
                maxLines = 1, modifier = Modifier.basicMarquee(initialDelayMillis = 2500))
            Text(s.artist ?: "", style = MaterialTheme.typography.titleMedium, color = White.copy(alpha = 0.66f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            s.error?.let { Text(it, color = Color(0xFFFF453A), style = MaterialTheme.typography.bodySmall) }
        }
        if (s.mediaId != null && !isEpisode) HeartButton(vm)
        MoreButton(menu)
    }
}

/** In lyrics and queue view: small cover, title, ★ and ··· in one row (like Apple Music). */
@Composable
private fun CompactHeader(s: NowPlaying, vm: PlayerViewModel, menu: TrackMenu) {
    val isEpisode = s.mediaId?.startsWith("ep:") == true
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(s.coverArt, Modifier.size(48.dp), size = 128, shape = RoundedCornerShape(8.dp), title = s.album ?: s.title)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(s.title ?: "", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(s.artist ?: "", style = MaterialTheme.typography.bodySmall, color = White.copy(alpha = 0.66f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (s.mediaId != null && !isEpisode) HeartButton(vm)
        MoreButton(menu)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Progress(s: NowPlaying, vm: PlayerViewModel, compact: Boolean = false) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val dur = s.durationMs.coerceAtLeast(1)
    // Like Apple Music: a thin line that grows a little while you hold it.
    val thick by androidx.compose.animation.core.animateDpAsState(if (dragging != null) 10.dp else 5.dp, label = "bar")
    Column(Modifier.fillMaxWidth().padding(top = if (compact) 2.dp else 10.dp)) {
        Slider(
            value = dragging ?: (s.positionMs.toFloat() / dur).coerceIn(0f, 1f),
            onValueChange = { dragging = it },
            onValueChangeFinished = { dragging?.let { vm.seekTo((it * dur).toLong()) }; dragging = null },
            enabled = s.durationMs > 0,
            modifier = Modifier.height(24.dp),
            thumb = { Spacer(Modifier.size(0.dp)) },
            track = { st ->
                Box(Modifier.fillMaxWidth().height(thick).clip(CircleShape).background(White.copy(alpha = 0.22f))) {
                    Box(Modifier.fillMaxWidth(st.value.coerceIn(0f, 1f)).height(thick).background(White.copy(alpha = if (dragging != null) 1f else 0.85f)))
                }
            },
            colors = SliderDefaults.colors(thumbColor = Color.Transparent),
        )
        Row(Modifier.fillMaxWidth()) {
            val pos = dragging?.let { (it * dur).toLong() } ?: s.positionMs
            Text(time(pos), style = MaterialTheme.typography.labelSmall, color = White.copy(alpha = 0.6f), modifier = Modifier.weight(1f))
            Text(if (s.durationMs > 0) "−" + time((s.durationMs - pos).coerceAtLeast(0)) else "", style = MaterialTheme.typography.labelSmall, color = White.copy(alpha = 0.6f))
        }
    }
}

@Composable
private fun Controls(s: NowPlaying, vm: PlayerViewModel, compact: Boolean = false) {
    val haptics = LocalHapticFeedback.current
    val isEpisode = s.mediaId?.startsWith("ep:") == true
    val big = if (compact) 56.dp else 76.dp
    val side = if (compact) 34.dp else 42.dp
    Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 0.dp else 4.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        if (isEpisode) PressGlyph({ vm.skipBy(-15_000) }, "15 Sekunden zurück", big * 0.8f) { Icon(AppIcons.Replay, null, Modifier.size(side * 0.8f)) }
        PressGlyph({ haptics.performHapticFeedback(HapticFeedbackType.ContextClick); vm.previous() }, "Vorheriger Titel", big) {
            Icon(AppIcons.Previous, null, Modifier.size(side))
        }
        PressGlyph({ haptics.performHapticFeedback(HapticFeedbackType.ContextClick); vm.togglePlay() }, if (s.isPlaying) "Pause" else "Abspielen", big * 1.1f) {
            androidx.compose.animation.Crossfade(s.isPlaying, label = "playPause") { playing -> Icon(if (playing) AppIcons.Pause else AppIcons.Play, null, Modifier.size(side * 1.4f)) }
        }
        PressGlyph({ haptics.performHapticFeedback(HapticFeedbackType.ContextClick); vm.next() }, "Nächster Titel", big) {
            Icon(AppIcons.Next, null, Modifier.size(side))
        }
        if (isEpisode) PressGlyph({ vm.skipBy(30_000) }, "30 Sekunden vor", big * 0.8f) { Icon(AppIcons.Forward, null, Modifier.size(side * 0.8f)) }
    }
}

/** The phone's media volume, like the slider under the controls in Apple Music (tall screens only). */
@Composable
private fun VolumeBar() {
    val context = LocalContext.current
    val audio = remember { context.getSystemService(android.media.AudioManager::class.java) }
    val max = remember { audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var level by remember { mutableStateOf(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat() / max) }
    var dragging by remember { mutableStateOf(false) }
    // The hardware buttons change it too: follow them.
    LaunchedEffect(Unit) { while (true) { if (!dragging) level = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat() / max; delay(700) } }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(AppIcons.Speaker, "Leiser", Modifier.size(16.dp), tint = White.copy(alpha = 0.6f))
        Box(Modifier.weight(1f).padding(horizontal = 10.dp).height(24.dp).pointerInput(Unit) {
            fun set(x: Float) {
                level = (x / size.width).coerceIn(0f, 1f)
                audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, (level * max).roundToInt(), 0)
            }
            detectHorizontalDragGestures(onDragStart = { dragging = true; set(it.x) }, onDragEnd = { dragging = false }, onDragCancel = { dragging = false }) { c, _ -> c.consume(); set(c.position.x) }
        }, contentAlignment = Alignment.CenterStart) {
            val h by androidx.compose.animation.core.animateDpAsState(if (dragging) 10.dp else 5.dp, label = "vol")
            Box(Modifier.fillMaxWidth().height(h).clip(CircleShape).background(White.copy(alpha = 0.22f))) {
                Box(Modifier.fillMaxWidth(level).height(h).background(White.copy(alpha = 0.85f)))
            }
        }
        Icon(AppIcons.Speaker, "Lauter", Modifier.size(22.dp), tint = White.copy(alpha = 0.6f))
    }
}

/** Lyrics · sleep timer · queue — always one tap away, like the row at the bottom of Apple Music's player. */
@Composable
private fun BottomBar(s: NowPlaying, vm: PlayerViewModel, isEpisode: Boolean, panel: Panel, onPanel: (Panel) -> Unit, onSleep: () -> Unit) {
    val sleepMode by vm.sleepMode.collectAsStateWithLifecycle()
    val sleepAt by vm.sleepEndsAt.collectAsStateWithLifecycle()
    val armed by vm.sleepArmed.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(sleepAt) { while (sleepAt != null) { now = System.currentTimeMillis(); delay(1000) } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 4.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (isEpisode) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            TextButton(onClick = vm::cycleSpeed) { Text("${"%.2f".format(s.speed).trimEnd('0').trimEnd('.', ',')}×", style = MaterialTheme.typography.titleSmall, color = White) }
        } else Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            BarButton(AppIcons.LyricsBubble, "Songtext", panel == Panel.LYRICS) { onPanel(Panel.LYRICS) }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            val on = sleepMode != SleepTimer.Mode.OFF || armed != null
            val label = when {
                sleepMode == SleepTimer.Mode.MINUTES && sleepAt != null -> time((sleepAt!! - now).coerceAtLeast(0))
                sleepMode == SleepTimer.Mode.TRACK -> "Titelende"
                sleepMode == SleepTimer.Mode.ALBUM -> "Albumende"
                armed != null -> "$armed Min"
                else -> null
            }
            Row(Modifier.clip(CircleShape).background(if (on) White.copy(alpha = 0.16f) else Color.Transparent).clickable(onClickLabel = "Schlaftimer", onClick = onSleep)
                .padding(horizontal = 12.dp, vertical = 8.dp).semantics { contentDescription = "Schlaftimer" + (label?.let { ": $it" } ?: "") },
                verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Sleep, null, Modifier.size(20.dp), tint = if (on) White else White.copy(alpha = 0.62f))
                label?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = White, modifier = Modifier.padding(start = 6.dp)) }
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            BarButton(AppIcons.Queue, "Als Nächstes", panel == Panel.QUEUE) { onPanel(Panel.QUEUE) }
        }
    }
}

@Composable
private fun BarButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(if (active) White else Color.Transparent)
        .clickable(onClickLabel = label, role = Role.Button, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(24.dp), tint = if (active) Color.Black else White.copy(alpha = 0.75f))
    }
}

/** The artwork like Apple Music: rounded, with a deep soft shadow, and it shrinks gently while paused. */
@Composable
private fun Artwork(s: NowPlaying, modifier: Modifier, vm: PlayerViewModel, onClose: () -> Unit, onLyrics: () -> Unit, corner: Dp = 14.dp) {
    val shape = RoundedCornerShape(corner)
    val scale by animateFloatAsState(if (s.isPlaying || !s.hasMedia) 1f else 0.84f, spring(dampingRatio = 0.62f, stiffness = 240f), label = "artScale")
    val lift by androidx.compose.animation.core.animateDpAsState(if (s.isPlaying) 28.dp else 10.dp, label = "artShadow")
    Box(modifier.graphicsLayer { scaleX = scale; scaleY = scale }.shadow(lift, shape, ambientColor = Color.Black, spotColor = Color.Black)) {
        Cover(s.coverArt, Modifier.fillMaxSize().coverGestures(vm, onClose, onLyrics), size = 600, shape = shape, title = s.album ?: s.title)
    }
}

/** A control without a circle or ripple that gives way under the finger — like the controls in Apple Music. */
@Composable
private fun PressGlyph(onClick: () -> Unit, label: String, size: Dp, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.8f else 1f, spring(dampingRatio = 0.5f, stiffness = 900f), label = "press")
    Box(Modifier.size(size).graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = label, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) { content() }
}

/** What comes next — with shuffle and repeat at the top, as in Apple Music's queue. */
@Composable
private fun QueuePanel(s: NowPlaying, vm: PlayerViewModel) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Als Nächstes", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                    if (s.queueSize > 1) Text("Titel ${s.queueIndex + 1} von ${s.queueSize}", style = MaterialTheme.typography.bodySmall, color = White.copy(alpha = 0.6f))
                }
                Toggle(AppIcons.Shuffle, "Zufall", s.shuffle, vm::toggleShuffle)
                Spacer(Modifier.width(8.dp))
                Toggle(if (s.repeatMode == Player.REPEAT_MODE_ONE) AppIcons.RepeatOne else AppIcons.Repeat,
                    when (s.repeatMode) { Player.REPEAT_MODE_ONE -> "Diesen Titel wiederholen"; Player.REPEAT_MODE_ALL -> "Alles wiederholen"; else -> "Wiederholen aus" },
                    s.repeatMode != Player.REPEAT_MODE_OFF, vm::cycleRepeat)
            }
        }
        if (s.upNext.isEmpty()) item {
            Text("Danach ist Schluss. Tipp in einer Liste lange auf einen Song, um ihn hier anzuhängen.", style = MaterialTheme.typography.bodyMedium,
                color = White.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 16.dp))
        }
        upNext(s, vm)
    }
}

@Composable
private fun Toggle(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(width = 52.dp, height = 36.dp).clip(RoundedCornerShape(10.dp)).background(if (on) White else White.copy(alpha = 0.14f))
        .clickable(onClickLabel = label, role = Role.Switch, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(20.dp), tint = if (on) Color.Black else White)
    }
}

private fun LazyListScope.upNext(s: NowPlaying, vm: PlayerViewModel) {
    itemsIndexed(s.upNext, key = { _, q -> "q-${q.index}" }) { pos, q ->
        Row(Modifier.fillMaxWidth().clickable { vm.jumpTo(q.index) }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(q.coverArt, Modifier.size(44.dp), size = 128, shape = RoundedCornerShape(6.dp), title = q.title)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(q.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                q.artist?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (pos > 0) IconButton(onClick = { vm.moveUpNext(q.index) }) { Icon(AppIcons.ArrowUp, "Als Nächstes spielen", Modifier.size(20.dp), tint = White.copy(alpha = 0.7f)) }
            IconButton(onClick = { vm.removeFromQueue(q.index) }) { Icon(AppIcons.Close, "Aus Warteschlange entfernen", Modifier.size(20.dp), tint = White.copy(alpha = 0.7f)) }
        }
    }
    item { Spacer(Modifier.height(16.dp)) }
}

/** The sleep timer as a sheet: quick choices, the end of the song or album, and — while running — more time or off. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SleepSheet(vm: PlayerViewModel, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val mode by vm.sleepMode.collectAsStateWithLifecycle()
    val endsAt by vm.sleepEndsAt.collectAsStateWithLifecycle()
    val armed by vm.sleepArmed.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(endsAt) { while (endsAt != null) { now = System.currentTimeMillis(); delay(1000) } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = Color(0xFF1C1C1E), contentColor = White) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Sleep, null, Modifier.size(22.dp), tint = Accent)
                Text("Schlaftimer", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), modifier = Modifier.padding(start = 10.dp))
            }
            val running = mode != SleepTimer.Mode.OFF || armed != null
            if (running) {
                Surface(color = White.copy(alpha = 0.08f), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
                    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(when {
                            mode == SleepTimer.Mode.MINUTES && endsAt != null -> time((endsAt!! - now).coerceAtLeast(0))
                            mode == SleepTimer.Mode.TRACK -> "Am Ende des Titels"
                            mode == SleepTimer.Mode.ALBUM -> "Am Ende des Albums"
                            else -> "$armed Minuten ab dem Abspielen"
                        }, style = if (mode == SleepTimer.Mode.MINUTES) MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.Light) else MaterialTheme.typography.titleLarge)
                        Text("Die Musik wird sanft leiser und hält dann an.", style = MaterialTheme.typography.bodySmall, color = White.copy(alpha = 0.6f), textAlign = TextAlign.Center)
                        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (mode == SleepTimer.Mode.MINUTES) {
                                Pill("+5 Min") { vm.extendSleep(5) }
                                Pill("+15 Min") { vm.extendSleep(15) }
                            }
                            Pill("Ausschalten", Accent) { vm.cancelSleep(); onDismiss() }
                        }
                    }
                }
            }
            Text(if (running) "Neu stellen" else "Musik anhalten nach …", style = MaterialTheme.typography.labelLarge, color = White.copy(alpha = 0.6f),
                modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(5, 10, 15, 20, 30, 45, 60, 90, 120).forEach { m ->
                    Pill(if (m < 60) "$m Min" else if (m % 60 == 0) "${m / 60} Std" else "1,5 Std") { vm.sleepIn(m); onDismiss() }
                }
            }
            Spacer(Modifier.height(10.dp))
            SheetRow("Am Ende dieses Titels") { vm.sleepAtEndOfTrack(); onDismiss() }
            SheetRow("Am Ende des Albums") { vm.sleepAtEndOfAlbum(); onDismiss() }
        }
    }
}

@Composable
private fun Pill(text: String, color: Color = White.copy(alpha = 0.14f), onClick: () -> Unit) {
    Box(Modifier.clip(CircleShape).background(color).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = White)
    }
}

@Composable
private fun SheetRow(text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 14.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Icon(AppIcons.ChevronRight, null, Modifier.size(18.dp), tint = White.copy(alpha = 0.4f))
    }
}

/** Like Spotify and Apple Music: swipe the cover ← next / → previous, pull it down to close, push it up for the lyrics. */
private fun Modifier.coverGestures(vm: PlayerViewModel, onClose: () -> Unit, onLyrics: () -> Unit): Modifier = pointerInput(Unit) {
    var dx = 0f
    var dy = 0f
    detectDragGestures(
        onDragStart = { dx = 0f; dy = 0f },
        onDragEnd = {
            when {
                dy > 200f && dy > abs(dx) -> onClose()
                dy < -160f && -dy > abs(dx) -> onLyrics()
                dx < -160f -> vm.next()
                dx > 160f -> vm.previous()
            }
        },
    ) { change, drag -> change.consume(); dx += drag.x; dy += drag.y }
}

// ------------------------------------------------------------------ lyrics

@Composable
private fun LyricsPanel(vm: PlayerViewModel, s: NowPlaying) {
    val ui by vm.lyrics.collectAsStateWithLifecycle()
    val offset by vm.lyricsOffsetMs.collectAsStateWithLifecycle()
    val large = app.mymusic.ui.theme.LocalAppPrefs.current.lyricsLarge
    val short = app.mymusic.ui.design.Ds.isShort()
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
                        // Like Apple Music: the line being sung is bright, the rest stays softly in the background.
                        val color = when {
                            !lyrics.synced -> White.copy(alpha = 0.9f)
                            i == active -> White
                            i < active -> White.copy(alpha = 0.28f)
                            else -> White.copy(alpha = 0.42f)
                        }
                        Text(
                            line.text.ifBlank { "♪" },
                            style = when {
                                lyrics.synced && short -> if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge
                                lyrics.synced -> if (large) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall
                                else -> if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium
                            },
                            fontWeight = FontWeight.ExtraBold,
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


