package io.concordsurge.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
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
 * Roles in both schemes: background is the canvas, surfaceContainer a card on it, and
 * surfaceContainerHigh whatever lies on a card. secondary is green (running, direct, OK), tertiary
 * amber (warning) and error red.
 */

private val SlateDark = darkColorScheme(
    primary = Color(0xFF62A3FF),
    onPrimary = Color(0xFF06182D),
    primaryContainer = Color(0xFF1B3657),
    onPrimaryContainer = Color(0xFFD5E6FF),
    secondary = Color(0xFF45BE6A),
    onSecondary = Color(0xFF04210E),
    // Selection colour of tabs and tonal buttons; green stays reserved for "running/OK".
    secondaryContainer = Color(0xFF223449),
    onSecondaryContainer = Color(0xFFD5E6FF),
    tertiary = Color(0xFFE0A83A),
    onTertiary = Color(0xFF261900),
    tertiaryContainer = Color(0xFF3D2E0F),
    onTertiaryContainer = Color(0xFFFFE3AE),
    background = Color(0xFF0F1216),
    onBackground = Color(0xFFE6EAF0),
    surface = Color(0xFF0F1216),
    onSurface = Color(0xFFE6EAF0),
    // Must differ from surfaceContainer: Material looks content colours up by value, and an equal
    // surfaceVariant would turn all text on cards into the dimmed onSurfaceVariant.
    surfaceVariant = Color(0xFF20262E),
    onSurfaceVariant = Color(0xFF99A3B0),
    surfaceTint = Color(0xFF62A3FF),
    surfaceContainerLowest = Color(0xFF0B0E11),
    surfaceContainerLow = Color(0xFF14181D),
    surfaceContainer = Color(0xFF181D23),
    surfaceContainerHigh = Color(0xFF222932),
    surfaceContainerHighest = Color(0xFF2D3540),
    inverseSurface = Color(0xFF323B47),
    inverseOnSurface = Color(0xFFF1F4F8),
    inversePrimary = Color(0xFF8FBFFF),
    outline = Color(0xFF6D7785),
    outlineVariant = Color(0xFF2A313B),
    error = Color(0xFFF4645F),
    onError = Color(0xFF2B0605),
    errorContainer = Color(0xFF4A1917),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val SlateLight = lightColorScheme(
    primary = Color(0xFF0B63CE),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE9FB),
    onPrimaryContainer = Color(0xFF07376F),
    secondary = Color(0xFF17803D),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDDE9F8),
    onSecondaryContainer = Color(0xFF0A3A73),
    tertiary = Color(0xFF946200),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFCEFD0),
    onTertiaryContainer = Color(0xFF4D3300),
    background = Color(0xFFF2F4F7),
    onBackground = Color(0xFF171C22),
    surface = Color(0xFFF2F4F7),
    onSurface = Color(0xFF171C22),
    surfaceVariant = Color(0xFFE8ECF1),
    onSurfaceVariant = Color(0xFF566170),
    surfaceTint = Color(0xFF0B63CE),
    surfaceContainerLowest = Color(0xFFFFFFFE),
    surfaceContainerLow = Color(0xFFFCFDFE),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFEFF2F6),
    surfaceContainerHighest = Color(0xFFE2E7ED),
    inverseSurface = Color(0xFF2A313A),
    inverseOnSurface = Color(0xFFF4F6F9),
    inversePrimary = Color(0xFF93C0FF),
    outline = Color(0xFF7D8896),
    outlineVariant = Color(0xFFDCE1E8),
    error = Color(0xFFC62828),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFBE3E1),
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
)

private val DarkExtras = ExtraColors(
    violet = Color(0xFFBC94FF),
    slow = Color(0xFFF08A4B),
    segmentThumb = Color(0xFF35404D),
)

private val LightExtras = ExtraColors(
    violet = Color(0xFF7440C4),
    slow = Color(0xFFB84A0E),
    segmentThumb = Color(0xFFFFFFFF),
)

private val LocalExtraColors = staticCompositionLocalOf { DarkExtras }

val MaterialTheme.extraColors: ExtraColors
    @Composable get() = LocalExtraColors.current

/** The only corner sizes in the app. */
object ConcordShapes {
    val card: Shape = RoundedCornerShape(14.dp)
    /** Anything that lies on a card, and banners. */
    val tile: Shape = RoundedCornerShape(10.dp)
    val chip: Shape = ConcordShapes.tile
    val tag: Shape = RoundedCornerShape(4.dp)
}

private val MaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp),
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
            colorScheme = if (dark) SlateDark else SlateLight,
            shapes = MaterialShapes,
            content = content,
        )
    }
}
