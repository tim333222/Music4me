package app.mymusic.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// MyMusic identity, Apple-style: true black / pure white, the neutral greys of iOS for surfaces and secondary text,
// and ONE accent colour. Selected chips and containers stay neutral grey — colour only where it means something.
private val Accent = Color(0xFFFF375F)       // dark mode accent (pink-red)
private val AccentLight = Color(0xFFE0143E)  // light mode: darker, so small accent text stays readable on white

private val Dark = darkColorScheme(
    primary = Accent, onPrimary = Color.White,
    primaryContainer = Color(0xFF3A1520), onPrimaryContainer = Color(0xFFFFD9DF),
    secondary = Color(0xFFFF6482), onSecondary = Color.White,
    secondaryContainer = Color(0xFF2C2C2E), onSecondaryContainer = Color.White,
    tertiary = Color(0xFF64D2FF), onTertiary = Color.Black,
    tertiaryContainer = Color(0xFF1C2E38), onTertiaryContainer = Color(0xFFD6F2FF),
    background = Color.Black, onBackground = Color.White,
    surface = Color.Black, onSurface = Color.White,
    surfaceVariant = Color(0xFF1C1C1E), onSurfaceVariant = Color(0xFFA1A1A6),
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0E0E0F),
    surfaceContainer = Color(0xFF1C1C1E), surfaceContainerHigh = Color(0xFF242426), surfaceContainerHighest = Color(0xFF3A3A3C),
    surfaceTint = Color.Transparent, // no coloured tint on raised surfaces
    outline = Color(0xFF48484A), outlineVariant = Color(0xFF2C2C2E),
    error = Color(0xFFFF453A), onError = Color.White,
)

private val Light = lightColorScheme(
    primary = AccentLight, onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE3E8), onPrimaryContainer = Color(0xFF5C0016),
    secondary = Color(0xFFD12B4F), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE5E5EA), onSecondaryContainer = Color.Black,
    tertiary = Color(0xFF0071A4), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDDF3FF), onTertiaryContainer = Color(0xFF00344D),
    background = Color.White, onBackground = Color.Black,
    surface = Color.White, onSurface = Color.Black,
    surfaceVariant = Color(0xFFF2F2F7), onSurfaceVariant = Color(0xFF6C6C70),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF7F7FA),
    surfaceContainer = Color(0xFFF2F2F7), surfaceContainerHigh = Color(0xFFEBEBF0), surfaceContainerHighest = Color(0xFFD1D1D6),
    surfaceTint = Color.Transparent,
    outline = Color(0xFFC6C6C8), outlineVariant = Color(0xFFE5E5EA),
    error = Color(0xFFD70015), onError = Color.White,
)

private val base = Typography()
private val AppTypography = base.copy(
    headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(18.dp), extraLarge = RoundedCornerShape(26.dp),
)

/** User settings available everywhere in the UI (lyrics size, mix reasons, …). */
val LocalAppPrefs = compositionLocalOf { app.mymusic.data.settings.AppPrefs() }

@Composable
fun MyMusicTheme(mode: String = "system", dynamic: Boolean = false, content: @Composable () -> Unit) {
    val dark = when (mode) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scheme = when {
        dynamic && android.os.Build.VERSION.SDK_INT >= 31 ->
            if (dark) androidx.compose.material3.dynamicDarkColorScheme(context) else androidx.compose.material3.dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}
