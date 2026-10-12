package app.mymusic.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// MyMusic identity: warm amber/coral on deep aubergine — "a record shop at night", not system wallpaper colours.
private val Amber = Color(0xFFFFB45C)
private val Coral = Color(0xFFFF7A59)
private val Aubergine = Color(0xFF16121C)
private val AubergineHigh = Color(0xFF221C2B)
private val AubergineHighest = Color(0xFF2E2639)
private val Mist = Color(0xFFEDE6F2)
private val MistDim = Color(0xFFB7AEC2)

private val Dark = darkColorScheme(
    primary = Amber, onPrimary = Color(0xFF2A1700),
    primaryContainer = Color(0xFF5A3A12), onPrimaryContainer = Color(0xFFFFDDB8),
    secondary = Coral, onSecondary = Color(0xFF2D0A00),
    secondaryContainer = Color(0xFF5C2A1C), onSecondaryContainer = Color(0xFFFFDAD1),
    background = Aubergine, onBackground = Mist,
    surface = Aubergine, onSurface = Mist,
    surfaceVariant = AubergineHigh, onSurfaceVariant = MistDim,
    surfaceContainerLowest = Color(0xFF100D15), surfaceContainerLow = Color(0xFF1B1622),
    surfaceContainer = AubergineHigh, surfaceContainerHigh = Color(0xFF282131), surfaceContainerHighest = AubergineHighest,
    outline = Color(0xFF5E546B), outlineVariant = Color(0xFF3B3346),
    error = Color(0xFFFFB4AB),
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

@Composable
fun MyMusicTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}
