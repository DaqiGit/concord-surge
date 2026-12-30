package io.concordsurge.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.shared.model.ThemeMode

/*
 * Roles in both schemes: background is the canvas, surfaceContainer a card on it, surfaceContainerHigh
 * whatever lies on a card and surfaceContainerHighest a highlight on that. secondary is green
 * (running, direct, OK), tertiary amber (warning) and error red. Cards have no outline: they stand
 * out by their colour alone.
 */

private val OledDark = darkColorScheme(
    primary = Color(0xFF3B88F0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF142B47),
    onPrimaryContainer = Color(0xFFD6E8FF),
    secondary = Color(0xFF48BE83),
    onSecondary = Color(0xFF002112),
    // Selection colour of tonal buttons; green stays reserved for "running/OK".
    secondaryContainer = Color(0xFF172C44),
    onSecondaryContainer = Color(0xFFD6E8FF),
    tertiary = Color(0xFFDDA75A),
    onTertiary = Color(0xFF261900),
    tertiaryContainer = Color(0xFF352814),
    onTertiaryContainer = Color(0xFFFFE5BC),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFFFFFFF),
    // Must differ from every surfaceContainer: Material looks content colours up by value, and an
    // equal surfaceVariant would turn all text on cards into the dimmed onSurfaceVariant.
    surfaceVariant = Color(0xFF2C2C2F),
    onSurfaceVariant = Color(0xFF8E8E93),
    surfaceTint = Color(0xFF3B88F0),
    surfaceContainerLowest = Color(0xFF000001),
    surfaceContainerLow = Color(0xFF101012),
    surfaceContainer = Color(0xFF171719),
    surfaceContainerHigh = Color(0xFF262629),
    surfaceContainerHighest = Color(0xFF343438),
    inverseSurface = Color(0xFF3A3A3D),
    inverseOnSurface = Color(0xFFFFFFFF),
    inversePrimary = Color(0xFF6DB6FF),
    outline = Color(0xFF636366),
    outlineVariant = Color(0x14FFFFFF),
    error = Color(0xFFF07171),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF3B1A1A),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val CanvasLight = lightColorScheme(
    primary = Color(0xFF1463CC),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDDEAFF),
    onPrimaryContainer = Color(0xFF0B3A7A),
    // Darker than the green of switches, because it is mostly used for text.
    secondary = Color(0xFF217A50),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0ECFC),
    onSecondaryContainer = Color(0xFF0F4085),
    tertiary = Color(0xFF905C14),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFAEFDC),
    onTertiaryContainer = Color(0xFF4A2F07),
    background = Color(0xFFF2F2F7),
    onBackground = Color(0xFF000000),
    surface = Color(0xFFF2F2F7),
    onSurface = Color(0xFF000000),
    surfaceVariant = Color(0xFFE5E5EB),
    onSurfaceVariant = Color(0xFF6C6C70),
    surfaceTint = Color(0xFF1463CC),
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
    error = Color(0xFFBF3434),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFCE3E3),
    onErrorContainer = Color(0xFF631717),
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
    val segmentTrack: Color,
    val switchOn: Color,
    val switchOff: Color,
    /** Subtle top specular border for inset cards & glass controls. */
    val cardBorder: Color,
    /** Dedicated modal sheet backdrop, one step below surfaceContainer cards. */
    val sheetBackground: Color,
    /** Row separator inside grouped cards, independent of cardBorder and outlineVariant. */
    val separator: Color,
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
    violet = Color(0xFF9898DC),
    slow = Color(0xFFE08B5A),
    segmentThumb = Color(0xFF3A3A3F),
    segmentTrack = Color(0xFF1C1C1F),
    switchOn = Color(0xFF3DAE73),
    switchOff = Color(0xFF39393D),
    cardBorder = Color(0x14FFFFFF),
    sheetBackground = Color(0xFF101012),
    separator = Color(0x24FFFFFF),
    glassTop = Color(0xCC2C2D33),
    glassBottom = Color(0xD618191D),
    glassEdgeTop = Color(0x66FFFFFF),
    glassEdgeBottom = Color(0x1AFFFFFF),
    glassSelection = Color(0x2EFFFFFF),
)

private val LightExtras = ExtraColors(
    violet = Color(0xFF5959A5),
    slow = Color(0xFFA84C1C),
    segmentThumb = Color(0xFFFFFFFF),
    segmentTrack = Color(0x1F767680),
    switchOn = Color(0xFF2E9A61),
    switchOff = Color(0xFFD6D6DB),
    cardBorder = Color(0x0D000000),
    sheetBackground = Color(0xFFF2F2F7),
    separator = Color(0x293C3C43),
    glassTop = Color(0xE8FFFFFF),
    glassBottom = Color(0xE0F4F4F8),
    glassEdgeTop = Color(0xFFFFFFFF),
    glassEdgeBottom = Color(0x24000000),
    glassSelection = Color(0x16000000),
)

private val LocalExtraColors = staticCompositionLocalOf { DarkExtras }

val MaterialTheme.extraColors: ExtraColors
    @Composable get() = LocalExtraColors.current

/**
 * Strictly restrained 5-hue semantic palette + neutral gray (see `DESIGN.md` §1 Color Restraint).
 * Neon/candy decorative accents (`magenta`, `berry`, `coral`, pink gradients) are intentionally absent.
 */
object SurgePalette {
    val blue = Color(0xFF3B88F0)
    val green = Color(0xFF48BE83)
    val amber = Color(0xFFDDA75A)
    val red = Color(0xFFF07171)
    val indigo = Color(0xFF9898DC)
    val gray = Color(0xFF7C7C82)
}

/** The only corner sizes in the app — aligned to iOS 26 Surge inset-grouped surfaces. */
object ConcordShapes {
    val hero: Shape = RoundedCornerShape(26.dp)
    val card: Shape = RoundedCornerShape(26.dp)
    /** Anything that lies on a card, and banners. */
    val tile: Shape = RoundedCornerShape(14.dp)
    /** The glossy coloured squircle behind an icon (iOS 26 Settings / Surge style). */
    val icon: Shape = RoundedCornerShape(10.dp)
    val chip: Shape = CircleShape
    val tag: Shape = RoundedCornerShape(6.dp)
}

private val MaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Crisp iOS-proportioned typography with tighter tracking and tabular numerals for live metrics. */
private val SurgeTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 34.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp,
    ),
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.25).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.15).sp,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.15).sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.1).sp,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp,
        fontFeatureSettings = "tnum",
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp,
        fontFeatureSettings = "tnum",
    ),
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
            typography = SurgeTypography,
            content = content,
        )
    }
}
