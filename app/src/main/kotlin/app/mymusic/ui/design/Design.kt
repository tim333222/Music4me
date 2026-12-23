package app.mymusic.ui.design

import androidx.compose.foundation.background
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mymusic.ui.components.AppIcons
import app.mymusic.ui.components.Cover

/**
 * MyMusic's design system: a handful of building blocks every screen is made of, so the app feels like one
 * product. Tuned for small screens first (Titan 2 Elite: ~411 × 457 dp) and scaling up to tall phones.
 */
object Ds {
    /** Short screens (Titan 2 Elite and similar): denser layouts, cover beside the title instead of above it. */
    @Composable fun isShort(): Boolean = LocalConfiguration.current.screenHeightDp < 640

    val Gutter = 20.dp
    val Hairline = 0.5.dp

    /** iOS-style badge colours for settings groups. */
    val Blue = Color(0xFF0A84FF); val Green = Color(0xFF30D158); val Orange = Color(0xFFFF9F0A); val Pink = Color(0xFFFF375F)
    val Purple = Color(0xFFBF5AF2); val Indigo = Color(0xFF5E5CE6); val Teal = Color(0xFF40C8E0); val Gray = Color(0xFF8E8E93); val Red = Color(0xFFFF453A)
}

/** A big, bold screen title ("Bibliothek"), with optional actions on the right. */
@Composable
fun LargeTitle(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = Ds.Gutter, end = 8.dp, top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.headlineLarge.copy(fontSize = if (Ds.isShort()) 28.sp else 32.sp, lineHeight = 36.sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}

/** Top bar of a sub-screen: back arrow, title, actions. */
@Composable
fun BackBar(title: String?, onBack: () -> Unit, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(AppIcons.Back, "Zurück", tint = MaterialTheme.colorScheme.primary) }
        Text(title ?: "", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}

/** Title of a section inside a screen ("Zuletzt hinzugefügt"), with an optional "Alle" action. */
@Composable
fun SectionHeader(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = Ds.Gutter, end = 12.dp, top = 22.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, style = MaterialTheme.typography.titleLarge.copy(fontSize = 21.sp), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        action?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable(onClick = onAction).padding(8.dp)) }
    }
}

/**
 * A navigation row: an accent icon (or an iOS-style coloured badge), title, optional subtitle and value, chevron.
 * Used for the library overview and the settings.
 */
@Composable
fun NavRow(
    icon: ImageVector, title: String, subtitle: String? = null, value: String? = null, badge: Color? = null,
    divider: Boolean = true, titleColor: Color = Color.Unspecified, onClick: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        val v = if (Ds.isShort()) 8.dp else 11.dp // denser on the Titan, so more fits above the fold
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = v, bottom = v), verticalAlignment = Alignment.CenterVertically) {
            if (badge != null) Box(Modifier.size(30.dp).background(badge, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(19.dp))
            } else Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp), color = if (titleColor == Color.Unspecified) MaterialTheme.colorScheme.onSurface else titleColor,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            value?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp)) }
            Icon(AppIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), modifier = Modifier.size(22.dp))
        }
        if (divider) HorizontalDivider(Modifier.padding(start = 60.dp), thickness = Ds.Hairline, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** An iOS-style rounded group of rows. */
@Composable
fun InsetGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface, shape = RoundedCornerShape(14.dp),
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) { Column(content = content) }
}

/** A small grey caption above or below a group. */
@Composable
fun GroupCaption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 4.dp, bottom = 4.dp))
}

/** An album/playlist tile: rounded square cover, title, subtitle. */
@Composable
fun MediaTile(coverArt: String?, title: String, subtitle: String?, modifier: Modifier = Modifier, round: Boolean = false, onClick: () -> Unit) {
    Column(modifier.clickable(onClick = onClick)) {
        Cover(coverArt, Modifier.fillMaxWidth().aspectRatio(1f), size = 300, shape = if (round) CircleShape else RoundedCornerShape(10.dp), title = title)
        Spacer(Modifier.height(6.dp))
        Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = if (round) TextAlign.Center else TextAlign.Start, modifier = Modifier.fillMaxWidth())
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = if (round) TextAlign.Center else TextAlign.Start, modifier = Modifier.fillMaxWidth()) }
    }
}

/** Tiles in rows of [columns] inside a LazyColumn (2 on the Titan, 3+ on wider screens). */
fun <T> LazyListScope.tileRows(items: List<T>, columns: Int, key: (T) -> Any, content: @Composable (T, Modifier) -> Unit) {
    items.chunked(columns).forEachIndexed { i, row ->
        item(key = "tiles-${key(row.first())}-$i") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                row.forEach { content(it, Modifier.weight(1f)) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * Header of an album, playlist or artist. Short screens: cover beside title (everything above the fold);
 * tall screens: big centred cover like Apple Music.
 */
@Composable
fun CollectionHeader(coverArt: String?, title: String, subtitle: String?, meta: String?, round: Boolean = false, onSubtitle: (() -> Unit)? = null) {
    val shape = if (round) CircleShape else RoundedCornerShape(12.dp)
    if (Ds.isShort()) {
        Row(Modifier.fillMaxWidth().padding(start = Ds.Gutter, end = Ds.Gutter, top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(coverArt, Modifier.size(124.dp), size = 600, shape = shape, title = title)
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 24.sp),
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp).then(if (onSubtitle != null) Modifier.clickable(onClick = onSubtitle) else Modifier)) }
                meta?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, modifier = Modifier.padding(top = 4.dp)) }
            }
        }
    } else {
        Column(Modifier.fillMaxWidth().padding(horizontal = Ds.Gutter, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Cover(coverArt, Modifier.size(240.dp), size = 600, shape = shape, title = title)
            Spacer(Modifier.height(16.dp))
            Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center, maxLines = 2,
                modifier = if (onSubtitle != null) Modifier.clickable(onClick = onSubtitle) else Modifier) }
            meta?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp)) }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** "Abspielen" and "Zufall" side by side, like Apple Music. */
@Composable
fun PlayButtons(onPlay: () -> Unit, onShuffle: () -> Unit, modifier: Modifier = Modifier) {
    val colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.primary)
    Row(modifier.fillMaxWidth().padding(horizontal = Ds.Gutter, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = onPlay, colors = colors, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f).height(46.dp)) {
            Icon(AppIcons.Play, null, Modifier.size(22.dp)); Spacer(Modifier.width(6.dp)); Text("Abspielen", style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
        Button(onClick = onShuffle, colors = colors, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f).height(46.dp)) {
            Icon(AppIcons.Shuffle, null, Modifier.size(20.dp)); Spacer(Modifier.width(6.dp)); Text("Zufall", style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
    }
}

/** Status of the app at a glance: icon, headline, details, actions. */
@Composable
fun StatusCard(ok: Boolean, title: String, details: List<String>, actions: @Composable RowScope.() -> Unit = {}) {
    InsetGroup {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.size(40.dp).background(if (ok) Ds.Green else Ds.Orange, CircleShape), contentAlignment = Alignment.Center) {
                Icon(if (ok) AppIcons.Check else AppIcons.Warning, null, tint = Color.White, modifier = Modifier.size(24.dp))
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                details.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
            }
        }
    }
}

/** One row of an [ActionSheet]: label left, icon right (like iOS); destructive rows are red. */
data class SheetAction(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector? = null, val destructive: Boolean = false, val onClick: () -> Unit)

/**
 * An iOS-style action sheet: an optional header card (cover, title), then rounded groups of actions with
 * hairlines between them. The sheet slides away first, then the action runs — calm, like Apple Music.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ActionSheet(onDismiss: () -> Unit, groups: List<List<SheetAction>>, header: (@Composable () -> Unit)? = null) {
    val state = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun run(a: SheetAction) { scope.launch { state.hide() }.invokeOnCompletion { onDismiss(); a.onClick() } }
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = state, containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        dragHandle = { Box(Modifier.padding(top = 8.dp, bottom = 6.dp).size(width = 36.dp, height = 5.dp).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), CircleShape)) },
    ) {
        ActionSheetContent(groups, header) { run(it) }
    }
}

/** The inside of an [ActionSheet] (also drawn on its own in screenshot tests). */
@Composable
fun ActionSheetContent(groups: List<List<SheetAction>>, header: (@Composable () -> Unit)?, onAction: (SheetAction) -> Unit) {
    val red = Color(0xFFFF453A)
    Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 12.dp).navigationBarsPadding()) {
        header?.let { h ->
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) { h() }
        }
        groups.filter { it.isNotEmpty() }.forEach { g ->
            Spacer(Modifier.height(10.dp))
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column {
                    g.forEachIndexed { i, a ->
                        Row(Modifier.fillMaxWidth().clickable { onAction(a) }.heightIn(min = 50.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(a.label, style = MaterialTheme.typography.bodyLarge, color = if (a.destructive) red else MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                            a.icon?.let { Icon(it, null, Modifier.size(22.dp), tint = if (a.destructive) red else MaterialTheme.colorScheme.onSurface) }
                        }
                        if (i < g.lastIndex) androidx.compose.material3.HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

/** The header of a song's action sheet: cover, title, artist — and the heart on the right. */
@Composable
fun SongSheetHeader(coverArt: String?, title: String, subtitle: String?, favorite: Boolean?, onFavorite: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(coverArt, Modifier.size(52.dp), size = 128, shape = RoundedCornerShape(8.dp), title = title)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (favorite != null) Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable(onClick = onFavorite),
            contentAlignment = Alignment.Center) {
            Icon(if (favorite) AppIcons.Favorite else AppIcons.FavoriteBorder, if (favorite) "Aus Lieblingssongs entfernen" else "Zu Lieblingssongs",
                Modifier.size(22.dp), tint = if (favorite) Color(0xFFFF375F) else MaterialTheme.colorScheme.onSurface)
        }
    }
}
