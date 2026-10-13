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

// MyMusic identity: warm amber/coral accents on a deep, neutral-dark base. High contrast first:
// body text ≥ 13:1, secondary text ≥ 9:1 against the background.
private val Amber = Color(0xFFFFB45C)
private val Coral = Color(0xFFFF8A6B)

private val Dark = darkColorScheme(
    primary = Amber, onPrimary = Color(0xFF2A1700),
    primaryContainer = Color(0xFF6B4511), onPrimaryContainer = Color(0xFFFFE0BF),
    secondary = Coral, onSecondary = Color(0xFF3A0B00),
    secondaryContainer = Color(0xFF6E3020), onSecondaryContainer = Color(0xFFFFDAD1),
    background = Color(0xFF121015), onBackground = Color(0xFFF4F0F7),
    surface = Color(0xFF121015), onSurface = Color(0xFFF4F0F7),
    surfaceVariant = Color(0xFF2A2630), onSurfaceVariant = Color(0xFFD0C8D8),
    surfaceContainerLowest = Color(0xFF0D0B10), surfaceContainerLow = Color(0xFF1A171E),
    surfaceContainer = Color(0xFF201C25), surfaceContainerHigh = Color(0xFF29242F), surfaceContainerHighest = Color(0xFF332D3A),
    outline = Color(0xFF948C9E), outlineVariant = Color(0xFF4A4452),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
)

private val Light = lightColorScheme(
    primary = Color(0xFFA35B00), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDB8), onPrimaryContainer = Color(0xFF2A1700),
    secondary = Color(0xFFB0412A), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDAD1), onSecondaryContainer = Color(0xFF3B0A00),
    background = Color(0xFFFFF8F5), onBackground = Color(0xFF1E1A22),
    surface = Color(0xFFFFF8F5), onSurface = Color(0xFF1E1A22),
    surfaceVariant = Color(0xFFF1E6EF), onSurfaceVariant = Color(0xFF51475C),
    surfaceContainer = Color(0xFFF7EDF2), surfaceContainerHigh = Color(0xFFF1E6EE), surfaceContainerHighest = Color(0xFFEADFE8),
)

private val base = Typography()
private val AppTypography = base.copy(
    headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Black, letterSpacing = (-0.5).sp),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Black, letterSpacing = (-0.5).sp),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(22.dp),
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
