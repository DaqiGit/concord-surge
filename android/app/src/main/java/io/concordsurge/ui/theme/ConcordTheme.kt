package io.concordsurge.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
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
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import io.concordsurge.R
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.ThemePalette

/*
 * The "Tide" palette (DESIGN.md §1) and the four Morandi themes (MorandiPalettes.kt). Three rules
 * decide every colour:
 *
 *  - Controls stay quiet. In Tide, `primary` is ink (the text colour itself) so buttons, selection,
 *    links and focus carry no hue; in the Morandi themes `primary` is the theme hue at its deepest
 *    (light) or palest (dark) instead of pure ink. A filled control is `primary` with `onPrimary`.
 *  - What is alive is the theme accent. `secondary` carries running, switched on, traffic, proxied.
 *  - Trouble is warm. `tertiary` (amber) is slow or in need of attention, `error` (vermilion) is
 *    broken or rejected.
 *
 * Tide neutrals share the hue of the sea (OKLCH H 195) at very low chroma. Elevation is stepped in
 * tone: background < surfaceContainerLow (sheet) < surfaceContainer (card) < High (on a card) <
 * Highest (track, highlight). Cards have no border and float on a soft shadow tinted with
 * `cardShadow`.
 */

private val DeepWater = darkColorScheme(
    primary = Color(0xFFECF1F1),
    onPrimary = Color(0xFF091111),
    primaryContainer = Color(0xFF313D3D),
    onPrimaryContainer = Color(0xFFECF1F1),
    secondary = Color(0xFF63D4C6),
    onSecondary = Color(0xFF091111),
    secondaryContainer = Color(0xFF003634),
    onSecondaryContainer = Color(0xFFECF1F1),
    tertiary = Color(0xFFF0B758),
    onTertiary = Color(0xFF091111),
    tertiaryContainer = Color(0xFF362812),
    onTertiaryContainer = Color(0xFFFFE3B8),
    background = Color(0xFF091111),
    onBackground = Color(0xFFECF1F1),
    surface = Color(0xFF091111),
    onSurface = Color(0xFFECF1F1),
    // Must differ from every surfaceContainer: Material looks content colours up by value, and an
    // equal surfaceVariant would turn all text on cards into the dimmed onSurfaceVariant.
    surfaceVariant = Color(0xFF263030),
    onSurfaceVariant = Color(0xFFA0ACAB),
    surfaceTint = Color(0xFFECF1F1),
    surfaceContainerLowest = Color(0xFF091112),
    surfaceContainerLow = Color(0xFF101919),
    surfaceContainer = Color(0xFF16201F),
    surfaceContainerHigh = Color(0xFF222D2C),
    surfaceContainerHighest = Color(0xFF313D3D),
    inverseSurface = Color(0xFFECF1F1),
    inverseOnSurface = Color(0xFF091111),
    inversePrimary = Color(0xFF0F1C1D),
    outline = Color(0xFF7C8989),
    outlineVariant = Color(0x1AECF1F1),
    error = Color(0xFFF67A6E),
    onError = Color(0xFF091111),
    errorContainer = Color(0xFF3B1917),
    onErrorContainer = Color(0xFFFFDAD5),
)

private val ShallowWater = lightColorScheme(
    primary = Color(0xFF0F1C1D),
    onPrimary = Color(0xFFFCFEFE),
    primaryContainer = Color(0xFFD2DBDA),
    onPrimaryContainer = Color(0xFF0F1C1D),
    secondary = Color(0xFF00736C),
    onSecondary = Color(0xFFFCFEFE),
    secondaryContainer = Color(0xFF004746),
    onSecondaryContainer = Color(0xFFF1F9F8),
    tertiary = Color(0xFF955B0E),
    onTertiary = Color(0xFFFCFEFE),
    tertiaryContainer = Color(0xFFFAEFDC),
    onTertiaryContainer = Color(0xFF4A2F07),
    background = Color(0xFFECF1F1),
    onBackground = Color(0xFF0F1C1D),
    surface = Color(0xFFECF1F1),
    onSurface = Color(0xFF0F1C1D),
    surfaceVariant = Color(0xFFDFE7E6),
    onSurfaceVariant = Color(0xFF556262),
    surfaceTint = Color(0xFF0F1C1D),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFECF1F2),
    surfaceContainer = Color(0xFFFCFEFE),
    surfaceContainerHigh = Color(0xFFE4EBEB),
    surfaceContainerHighest = Color(0xFFD2DBDA),
    inverseSurface = Color(0xFF0F1C1D),
    inverseOnSurface = Color(0xFFFCFEFE),
    inversePrimary = Color(0xFFECF1F1),
    outline = Color(0xFF748483),
    outlineVariant = Color(0x1A0F1C1D),
    error = Color(0xFFBA312A),
    onError = Color(0xFFFCFEFE),
    errorContainer = Color(0xFFFCE3E2),
    onErrorContainer = Color(0xFF631716),
)

/** Colours Material has no role for. */
@Immutable
data class ExtraColors(
    /** 直连: traffic that takes no detour is a plain neutral, next to tide (代理) and vermilion (拒绝). */
    val direct: Color,
    /**
     * The field of the home hero while the VPN runs. The only large coloured surface in the app:
     * deep with light text in Tide and dark themes, pale with dark text in the light Morandi themes.
     */
    val sea: Color,
    val onSea: Color,
    val onSeaVariant: Color,
    /** Bodies of water inside [sea], laid over each other at low alpha. */
    val seaWater: Color,
    /** The line where water meets air: the live download trace. */
    val seaCrest: Color,
    val switchOn: Color,
    val switchThumbOn: Color,
    val switchOff: Color,
    val switchThumbOff: Color,
    /** Hairline for inputs and other small outlined things; cards have none. */
    val cardBorder: Color,
    /** Backdrop of modal sheets, one step below the cards on them. */
    val sheetBackground: Color,
    /** Between the rows of a card. */
    val separator: Color,
    /** The floating navigation dock: solid, one step above every card that scrolls below it. */
    val dock: Color,
    val dockEdge: Color,
    /** Tint of the soft shadow under every floating card. */
    val cardShadow: Color,
)

/** Paired Material [ColorScheme] and [ExtraColors] for one theme palette and brightness mode. */
@Immutable
data class PaletteColors(
    val scheme: ColorScheme,
    val extras: ExtraColors,
)

private val DarkExtras = ExtraColors(
    direct = Color(0xFF7C8989),
    sea = Color(0xFF003634),
    onSea = Color(0xFFECF1F1),
    onSeaVariant = Color(0xFFA5C5C3),
    seaWater = Color(0xFF53C7BD),
    seaCrest = Color(0xFF8FEBE0),
    switchOn = Color(0xFF63D4C6),
    switchThumbOn = Color(0xFF091111),
    switchOff = Color(0xFF313D3D),
    switchThumbOff = Color(0xFFA0ACAB),
    cardBorder = Color(0x14ECF1F1),
    sheetBackground = Color(0xFF101919),
    separator = Color(0x1AECF1F1),
    dock = Color(0xFF222D2C),
    dockEdge = Color(0x14ECF1F1),
    cardShadow = Color(0xFF000000),
)

private val LightExtras = ExtraColors(
    direct = Color(0xFF748483),
    sea = Color(0xFF004746),
    onSea = Color(0xFFF1F9F8),
    onSeaVariant = Color(0xFFB1D3D0),
    seaWater = Color(0xFF61CCC3),
    seaCrest = Color(0xFF9FF0E6),
    switchOn = Color(0xFF00736C),
    switchThumbOn = Color(0xFFFFFFFF),
    switchOff = Color(0xFFD2DBDA),
    switchThumbOff = Color(0xFFFFFFFF),
    cardBorder = Color(0x140F1C1D),
    sheetBackground = Color(0xFFECF1F1),
    separator = Color(0x1A0F1C1D),
    dock = Color(0xFFFFFFFF),
    dockEdge = Color(0x0F0F1C1D),
    cardShadow = Color(0xFF12403F),
)

private val TideDark = PaletteColors(scheme = DeepWater, extras = DarkExtras)
private val TideLight = PaletteColors(scheme = ShallowWater, extras = LightExtras)

fun ThemePalette.colors(dark: Boolean): PaletteColors = when (this) {
    ThemePalette.TIDE -> if (dark) TideDark else TideLight
    ThemePalette.DOUSHA -> if (dark) DoushaDark else DoushaLight
    ThemePalette.MOSS -> if (dark) MossDark else MossLight
    ThemePalette.MIST -> if (dark) MistDark else MistLight
    ThemePalette.LOTUS -> if (dark) LotusDark else LotusLight
}

private val LocalExtraColors = staticCompositionLocalOf { DarkExtras }

val MaterialTheme.extraColors: ExtraColors
    @Composable get() = LocalExtraColors.current

/**
 * The opacity ladder (DESIGN.md §1). Content alphas come from here only; the scrims below
 * headers (≥ 0.85) are not content.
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

/** The only corner sizes in the app (DESIGN.md §1): 6 / 10 / 12 / 16 / 20 / 24 / pill. */
object ConcordShapes {
    val card: Shape = RoundedCornerShape(SurgeRadius.card)
    /** Grid cards, menus and popovers. */
    val compact: Shape = RoundedCornerShape(SurgeRadius.compact)
    /** Anything that lies on a card, and banners. */
    val tile: Shape = RoundedCornerShape(SurgeRadius.inset)
    /** The neutral container behind an entity icon. */
    val icon: Shape = RoundedCornerShape(SurgeRadius.icon)
    val chip: Shape = CircleShape
    val tag: Shape = RoundedCornerShape(SurgeRadius.tag)
    val sheet: Shape = RoundedCornerShape(SurgeRadius.sheet)
}

private val MaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(SurgeRadius.icon),
    small = RoundedCornerShape(SurgeRadius.inset),
    medium = RoundedCornerShape(SurgeRadius.compact),
    large = RoundedCornerShape(SurgeRadius.card),
    extraLarge = RoundedCornerShape(SurgeRadius.sheet),
)

/**
 * Sofia Sans (SIL OFL 1.1, see assets/licenses): narrow and even, with a footed `1` that cannot be
 * taken for an `l` in an address. Holds Latin and figures only; Chinese falls back to the system.
 */
val SurgeSans = FontFamily(
    Font(R.font.sofia_sans_regular, FontWeight.Normal),
    // One step heavier than named: next to the strokes of a system Chinese face it reads as even.
    Font(R.font.sofia_sans_semibold, FontWeight.Medium),
    Font(R.font.sofia_sans_bold, FontWeight.SemiBold),
)

private fun type(size: Int, line: Int, weight: FontWeight, tracking: Float = 0f) = TextStyle(
    fontFamily = SurgeSans,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    letterSpacing = tracking.sp,
    // Figures line up everywhere; nothing jumps when a value changes.
    fontFeatureSettings = "tnum",
    // Every line is exactly [line] high, whether its glyphs come from this face or from the fallback.
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

/**
 * The type ramp (DESIGN.md §1): 48 / 28 / 22 / 17 / 15 / 13 / 12 sp. 48 belongs to the one live
 * figure of the home hero. Weight stops at SemiBold: size and space make the hierarchy.
 */
private val SurgeTypography = Typography(
    displayMedium = type(48, 50, FontWeight.SemiBold, -1.2f),
    displaySmall = type(28, 34, FontWeight.SemiBold, -0.4f),
    headlineMedium = type(28, 34, FontWeight.SemiBold, -0.4f),
    headlineSmall = type(22, 28, FontWeight.SemiBold, -0.2f),
    titleLarge = type(22, 28, FontWeight.SemiBold, -0.2f),
    titleMedium = type(17, 22, FontWeight.SemiBold),
    titleSmall = type(15, 20, FontWeight.SemiBold),
    bodyLarge = type(17, 23, FontWeight.Normal),
    bodyMedium = type(15, 21, FontWeight.Normal),
    bodySmall = type(13, 18, FontWeight.Normal),
    labelLarge = type(15, 20, FontWeight.Medium),
    labelMedium = type(13, 18, FontWeight.Medium),
    labelSmall = type(12, 16, FontWeight.Medium),
)

@Composable
fun ThemeMode.isDark(): Boolean = when (this) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
}

@Composable
fun ConcordSurgeTheme(
    dark: Boolean,
    palette: ThemePalette = ThemePalette.TIDE,
    content: @Composable () -> Unit,
) {
    val colors = palette.colors(dark)
    CompositionLocalProvider(LocalExtraColors provides colors.extras) {
        MaterialTheme(
            colorScheme = colors.scheme,
            shapes = MaterialShapes,
            typography = SurgeTypography,
            content = content,
        )
    }
}
