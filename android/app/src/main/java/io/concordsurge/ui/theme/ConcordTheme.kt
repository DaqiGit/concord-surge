package io.concordsurge.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.ThemeMode

/*
 * Roles in both schemes: background is the canvas, surfaceContainer a card on it, surfaceContainerHigh
 * whatever lies on a card and surfaceContainerHighest a highlight on that. secondary is green
 * (running, direct, OK), tertiary amber (warning) and error red. Cards have no outline: they stand
 * out by their colour alone.
 */

private val OledDark = darkColorScheme(
    primary = Color(0xFF0A84FF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF0D2F54),
    onPrimaryContainer = Color(0xFFD3E7FF),
    secondary = Color(0xFF30D158),
    onSecondary = Color(0xFF00210A),
    // Selection colour of tonal buttons; green stays reserved for "running/OK".
    secondaryContainer = Color(0xFF17324F),
    onSecondaryContainer = Color(0xFFD3E7FF),
    tertiary = Color(0xFFFFB340),
    onTertiary = Color(0xFF261900),
    tertiaryContainer = Color(0xFF3D2A08),
    onTertiaryContainer = Color(0xFFFFE3AE),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFFFFFFF),
    // Must differ from every surfaceContainer: Material looks content colours up by value, and an
    // equal surfaceVariant would turn all text on cards into the dimmed onSurfaceVariant.
    surfaceVariant = Color(0xFF2C2C2F),
    onSurfaceVariant = Color(0xFF8E8E93),
    surfaceTint = Color(0xFF0A84FF),
    surfaceContainerLowest = Color(0xFF000001),
    surfaceContainerLow = Color(0xFF121214),
    surfaceContainer = Color(0xFF1C1C1E),
    surfaceContainerHigh = Color(0xFF2C2C2E),
    surfaceContainerHighest = Color(0xFF3A3A3C),
    inverseSurface = Color(0xFF3A3A3D),
    inverseOnSurface = Color(0xFFFFFFFF),
    inversePrimary = Color(0xFF6DB6FF),
    outline = Color(0xFF636366),
    outlineVariant = Color(0x1AFFFFFF),
    error = Color(0xFFFF453A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF4A1613),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val CanvasLight = lightColorScheme(
    primary = Color(0xFF007AFF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD9EAFF),
    onPrimaryContainer = Color(0xFF003E82),
    // Darker than the green of switches, because it is mostly used for text.
    secondary = Color(0xFF1B8038),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCEBFE),
    onSecondaryContainer = Color(0xFF00458F),
    tertiary = Color(0xFF946200),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFCEFD0),
    onTertiaryContainer = Color(0xFF4D3300),
    background = Color(0xFFF2F2F7),
    onBackground = Color(0xFF000000),
    surface = Color(0xFFF2F2F7),
    onSurface = Color(0xFF000000),
    surfaceVariant = Color(0xFFE5E5EB),
    onSurfaceVariant = Color(0xFF6C6C70),
    surfaceTint = Color(0xFF007AFF),
    surfaceContainerLowest = Color(0xFFFFFFFE),
    surfaceContainerLow = Color(0xFFFAFAFC),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFE5E5EA),
    surfaceContainerHighest = Color(0xFFD9D9DE),
    inverseSurface = Color(0xFF2C2C2E),
    inverseOnSurface = Color(0xFFFFFFFF),
    inversePrimary = Color(0xFF6DB6FF),
    outline = Color(0xFF8E8E93),
    outlineVariant = Color(0x293C3C43),
    error = Color(0xFFD70015),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFE2E0),
    onErrorContainer = Color(0xFF68110F),
)

/** Colours Material has no role for. */
@Immutable
data class ExtraColors(
    /** MITM and AAAA records. */
    val violet: Color,
    /** A slow but working node, between amber and red. */
    val slow: Color,
    /** The selected part of a segmented control. */
    val segmentThumb: Color,
    val switchOn: Color,
    val switchOff: Color,
    /** The floating tab bar and round buttons, top to bottom. */
    val glassTop: Color,
    val glassBottom: Color,
    /** The bright hairline around glass, top to bottom. */
    val glassEdgeTop: Color,
    val glassEdgeBottom: Color,
    /** Behind the selected tab. */
    val glassSelection: Color,
)

private val DarkExtras = ExtraColors(
    violet = Color(0xFFBF7AFF),
    slow = Color(0xFFFF8A4C),
    segmentThumb = Color(0xFF5B5B60),
    switchOn = Color(0xFF34C759),
    switchOff = Color(0xFF4A4A4E),
    glassTop = Color(0xF02E2E31),
    glassBottom = Color(0xF21B1B1D),
    glassEdgeTop = Color(0x4DFFFFFF),
    glassEdgeBottom = Color(0x1FFFFFFF),
    glassSelection = Color(0x80000000),
)

private val LightExtras = ExtraColors(
    violet = Color(0xFF7F3FC9),
    slow = Color(0xFFB84A0E),
    segmentThumb = Color(0xFFFFFFFF),
    switchOn = Color(0xFF34C759),
    switchOff = Color(0xFFD6D6DB),
    glassTop = Color(0xF5FFFFFF),
    glassBottom = Color(0xF2F7F7FA),
    glassEdgeTop = Color(0xFFFFFFFF),
    glassEdgeBottom = Color(0x1F000000),
    glassSelection = Color(0x14000000),
)

private val LocalExtraColors = staticCompositionLocalOf { DarkExtras }

val MaterialTheme.extraColors: ExtraColors
    @Composable get() = LocalExtraColors.current

/** Fixed colours, the same in both themes: whatever lies on them is white. */
object SurgePalette {
    val amber = Color(0xFFF5A623)
    val blue = Color(0xFF0A84FF)
    val coral = Color(0xFFFF6B4A)
    val berry = Color(0xFFE63B7A)
    val green = Color(0xFF30D158)
    val magenta = Color(0xFFD946EF)
    val purple = Color(0xFFAF52DE)
    val indigo = Color(0xFF5E5CE6)
    val sky = Color(0xFF32ADE6)
    val gray = Color(0xFF7C7C82)

    /** Cards of the policy groups that lead through a proxy. */
    val groupStart = Color(0xFF5B47C7)
    val groupEnd = Color(0xFF3A2C8A)

    val mitmStart = Color(0xFFE24C9A)
    val mitmEnd = Color(0xFFA838A8)
}

/** The only corner sizes in the app. */
object ConcordShapes {
    val hero: Shape = RoundedCornerShape(24.dp)
    val card: Shape = RoundedCornerShape(20.dp)
    /** Anything that lies on a card, and banners. */
    val tile: Shape = RoundedCornerShape(14.dp)
    /** The coloured square behind an icon. */
    val icon: Shape = RoundedCornerShape(8.dp)
    val chip: Shape = CircleShape
    val tag: Shape = RoundedCornerShape(6.dp)
}

private val MaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun ThemeMode.isDark(): Boolean = when (this) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
}

@Composable
fun ConcordSurgeTheme(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalExtraColors provides if (dark) DarkExtras else LightExtras) {
        MaterialTheme(
            colorScheme = if (dark) OledDark else CanvasLight,
            shapes = MaterialShapes,
            content = content,
        )
    }
}
