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
 * Roles in both schemes (see DESIGN.md §1): background is the canvas, surfaceContainerLow the sheet,
 * surfaceContainer a card on it, surfaceContainerHigh whatever lies on a card and
 * surfaceContainerHighest a highlight or track on that. Five semantic hues only: primary blue
 * (action, selection, download), secondary green (running, DIRECT, switch on), tertiary amber
 * (warning, 150–400 ms, upload), error red (failure, REJECT, > 400 ms) and extraColors.indigo
 * (proxy exit, MITM). Cards carry a top-lit hairline rim (extraColors.cardBorderTop → Bottom).
 * Dark accents sit at OKLCH L 0.68–0.80; light accents at L ≈ 0.52 (≥ 4.5:1 on white).
 */

private val OledDark = darkColorScheme(
    // Foreground blue: text, glyphs, waveform, selection strokes. Solid fills use extraColors.primaryFill.
    primary = Color(0xFF4D9AF5),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF14294A),
    onPrimaryContainer = Color(0xFFD6E6FF),
    secondary = Color(0xFF56C57E),
    onSecondary = Color(0xFF00210F),
    secondaryContainer = Color(0xFF15301F),
    onSecondaryContainer = Color(0xFFC8EFD5),
    tertiary = Color(0xFFEFB14E),
    onTertiary = Color(0xFF261900),
    tertiaryContainer = Color(0xFF362812),
    onTertiaryContainer = Color(0xFFFFE3B8),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFFFFFFF),
    // Must differ from every surfaceContainer: Material looks content colours up by value, and an
    // equal surfaceVariant would turn all text on cards into the dimmed onSurfaceVariant.
    surfaceVariant = Color(0xFF2C2C30),
    onSurfaceVariant = Color(0xFF8E8E93),
    surfaceTint = Color(0xFF4D9AF5),
    surfaceContainerLowest = Color(0xFF000001),
    surfaceContainerLow = Color(0xFF0C0C0F),
    surfaceContainer = Color(0xFF19191C),
    surfaceContainerHigh = Color(0xFF28282C),
    surfaceContainerHighest = Color(0xFF39393C),
    inverseSurface = Color(0xFF3A3A3D),
    inverseOnSurface = Color(0xFFFFFFFF),
    inversePrimary = Color(0xFF1463CC),
    outline = Color(0xFF636366),
    outlineVariant = Color(0x14FFFFFF),
    error = Color(0xFFF16860),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF3B1917),
    onErrorContainer = Color(0xFFFFDAD5),
)

private val CanvasLight = lightColorScheme(
    primary = Color(0xFF1463CC),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDDEAFF),
    onPrimaryContainer = Color(0xFF0B3A7A),
    secondary = Color(0xFF1F7C4B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCF0E3),
    onSecondaryContainer = Color(0xFF0B3D22),
    tertiary = Color(0xFF945F0E),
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
    inversePrimary = Color(0xFF4D9AF5),
    outline = Color(0xFF8E8E93),
    outlineVariant = Color(0x293C3C43),
    error = Color(0xFFBE2F2E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFCE3E2),
    onErrorContainer = Color(0xFF631716),
)

/** Colours Material has no role for. */
@Immutable
data class ExtraColors(
    /** Proxy exit indicator, policy chains, MITM and AAAA tags — the fifth semantic hue. */
    val indigo: Color,
    /** Solid fill of primary buttons and other filled blue surfaces; always carries white content. */
    val primaryFill: Color,
    /** The selected part of a segmented control. */
    val segmentThumb: Color,
    val segmentTrack: Color,
    val switchOn: Color,
    val switchOff: Color,
    /** Flat hairline for small surfaces on a card (tiles, chips, inputs). */
    val cardBorder: Color,
    /** Top-lit card rim, top to bottom: the same light source as the glass edge. */
    val cardBorderTop: Color,
    val cardBorderBottom: Color,
    /** Dedicated modal sheet backdrop, one step below surfaceContainer cards. */
    val sheetBackground: Color,
    /** Row separator inside grouped cards, independent of cardBorder and outlineVariant. */
    val separator: Color,
    /** The floating tab bar and round buttons, top to bottom. */
    val glassTop: Color,
    val glassBottom: Color,
    /** The hairline around glass, top to bottom. */
    val glassEdgeTop: Color,
    val glassEdgeBottom: Color,
    /** Behind the selected tab. */
    val glassSelection: Color,
)

private val DarkExtras = ExtraColors(
    indigo = Color(0xFF958AE4),
    primaryFill = Color(0xFF2A74DB),
    segmentThumb = Color(0xFF3A3A3F),
    segmentTrack = Color(0xFF1C1C1F),
    switchOn = Color(0xFF56C57E),
    switchOff = Color(0xFF39393D),
    cardBorder = Color(0x14FFFFFF),
    cardBorderTop = Color(0x1AFFFFFF),
    cardBorderBottom = Color(0x08FFFFFF),
    sheetBackground = Color(0xFF0C0C0F),
    separator = Color(0x24FFFFFF),
    glassTop = Color(0xCC2D2D31),
    glassBottom = Color(0xD619191C),
    glassEdgeTop = Color(0x38FFFFFF),
    glassEdgeBottom = Color(0x0FFFFFFF),
    glassSelection = Color(0x2EFFFFFF),
)

private val LightExtras = ExtraColors(
    indigo = Color(0xFF5D54AC),
    primaryFill = Color(0xFF1463CC),
    segmentThumb = Color(0xFFFFFFFF),
    segmentTrack = Color(0x1F767680),
    switchOn = Color(0xFF1F7C4B),
    switchOff = Color(0xFFD6D6DB),
    cardBorder = Color(0x0D000000),
    cardBorderTop = Color(0x08000000),
    cardBorderBottom = Color(0x14000000),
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
 * The opacity ladder (DESIGN.md §1). Content alphas come from here only; glass/scrim materials
 * (≥ 0.85) are surface recipes, not content alphas.
 */
object SurgeAlpha {
    const val Full = 1f
    /** Secondary glyphs, de-emphasised values. */
    const val Secondary = 0.72f
    /** Disabled content, chevrons. */
    const val Disabled = 0.48f
    /** Tracks, inactive data, idle chart marks. */
    const val Track = 0.24f
    /** Semantic tinted fills (tags, alert wash). */
    const val Tint = 0.12f
    /** Subtle fills, pressed overlays. */
    const val Subtle = 0.08f
}

/** The only corner sizes in the app (DESIGN.md §1): 6 / 10 / 14 / 20 / 26 / 28 / pill. */
object ConcordShapes {
    val hero: Shape = RoundedCornerShape(26.dp)
    val card: Shape = RoundedCornerShape(26.dp)
    /** Compact grid cards, menus and popovers. */
    val compact: Shape = RoundedCornerShape(20.dp)
    /** Anything that lies on a card, and banners. */
    val tile: Shape = RoundedCornerShape(14.dp)
    /** The neutral container behind an entity icon. */
    val icon: Shape = RoundedCornerShape(10.dp)
    val chip: Shape = CircleShape
    val tag: Shape = RoundedCornerShape(6.dp)
    val sheet: Shape = RoundedCornerShape(28.dp)
}

private val MaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * The 7-step type ramp (DESIGN.md §1): 34 / 28 / 22 / 17 / 15 / 13 / 11 sp. Bold belongs to page
 * titles and hero numerals only; card titles are SemiBold; labels Regular or Medium. Every label
 * style carries tabular numerals for live metrics.
 */
private val SurgeTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 34.sp,
        lineHeight = 41.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp,
    ),
    headlineMedium = TextStyle(
        fontSize = 28.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum",
    ),
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    titleSmall = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp,
    ),
    bodyLarge = TextStyle(
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.2).sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.1).sp,
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (0).sp,
    ),
    labelLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp,
        fontFeatureSettings = "tnum",
    ),
    labelMedium = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (0).sp,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (0.1).sp,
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
