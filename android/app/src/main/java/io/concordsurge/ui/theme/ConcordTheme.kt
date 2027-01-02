package io.concordsurge.ui.theme

import android.provider.Settings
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
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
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
 * Tide 2.0 ("Luminous Precision") design tokens (DESIGN.md §1) + 4 upgraded Morandi palettes.
 *
 * - Default Tide 2.0 dark uses deep Obsidian (`#070B10`) with anodized stepped surfaces
 *   (`#10161E` / `#17202B`) lifted by top-lit directional specular rims and subtle surface sheen.
 * - Default Tide 2.0 light uses crisp Porcelain Alabaster (`#EFF3F7`) with pure porcelain cards
 *   (`#FFFFFF`), inner specular bevels, and cool ocean-tinted shadows.
 * - Semantic telemetry colors (healthy / caution / critical / flow / encrypted / dns / direct)
 *   and code syntax colors are harmonized across every theme and WCAG AA verified on both
 *   `surfaceContainer` and `surfaceContainerHigh`.
 */

/** Disciplined semantic telemetry palette (WCAG AA verified across all 10 theme variants). */
@Immutable
data class TelemetryColors(
    /** Fast (<150 ms), HTTP 2xx, connected, listening. */
    val healthy: Color,
    /** Slow (150–400 ms), HTTP 4xx, PUT/PATCH, caution. */
    val caution: Color,
    /** Critical (>400 ms), HTTP 5xx, REJECT, DELETE, error. */
    val critical: Color,
    /** Active proxy flow, download trace, GET. */
    val flow: Color,
    /** Encrypted / MITM / TLS / QUIC / upload reflection / POST. */
    val encrypted: Color,
    /** DNS resolution, HTTP 3xx redirect, lookup stage. */
    val dns: Color,
    /** Direct / neutral traffic. */
    val direct: Color,
)

/** Syntax highlighting tokens for HTTP / JSON / YAML inspection. */
@Immutable
data class SyntaxColors(
    val key: Color,
    val string: Color,
    val number: Color,
    val bool: Color,
    val punct: Color,
)

internal val DarkTelemetryColors = TelemetryColors(
    healthy = Color(0xFF34D8A4),
    caution = Color(0xFFF5BA55),
    critical = Color(0xFFF87670),
    flow = Color(0xFF45DFD4),
    encrypted = Color(0xFFAC9CFF),
    dns = Color(0xFF66BEFA),
    direct = Color(0xFF96A5B5),
)

internal val LightTelemetryColors = TelemetryColors(
    healthy = Color(0xFF086E4D),
    caution = Color(0xFF8A5000),
    critical = Color(0xFFB42722),
    flow = Color(0xFF006964),
    encrypted = Color(0xFF523BBD),
    dns = Color(0xFF145CA6),
    direct = Color(0xFF52606E),
)

internal val DarkSyntaxColors = SyntaxColors(
    key = Color(0xFF63C7F8),
    string = Color(0xFF4CD9A4),
    number = Color(0xFFF5BE62),
    bool = Color(0xFFB8A6FF),
    punct = Color(0xFF9BA8B8),
)

internal val LightSyntaxColors = SyntaxColors(
    key = Color(0xFF145CA6),
    string = Color(0xFF086E4D),
    number = Color(0xFF8A5000),
    bool = Color(0xFF5B3FC4),
    punct = Color(0xFF52606E),
)

private val DeepWater = darkColorScheme(
    primary = Color(0xFFEDF3F8),
    onPrimary = Color(0xFF070B10),
    primaryContainer = Color(0xFF222E3C),
    onPrimaryContainer = Color(0xFFEDF3F8),
    secondary = Color(0xFF45DFD4),
    onSecondary = Color(0xFF070B10),
    secondaryContainer = Color(0xFF06292E),
    onSecondaryContainer = Color(0xFFF0FAF9),
    tertiary = Color(0xFFF5BA55),
    onTertiary = Color(0xFF070B10),
    tertiaryContainer = Color(0xFF332410),
    onTertiaryContainer = Color(0xFFFFE4B5),
    background = Color(0xFF070B10),
    onBackground = Color(0xFFEDF3F8),
    surface = Color(0xFF070B10),
    onSurface = Color(0xFFEDF3F8),
    // Must differ from every surfaceContainer: Material looks content colours up by value, and an
    // equal surfaceVariant would turn all text on cards into the dimmed onSurfaceVariant.
    surfaceVariant = Color(0xFF1D2733),
    onSurfaceVariant = Color(0xFF9AA9B9),
    surfaceTint = Color(0xFFEDF3F8),
    surfaceContainerLowest = Color(0xFF05080C),
    surfaceContainerLow = Color(0xFF0C1219),
    surfaceContainer = Color(0xFF10161E),
    surfaceContainerHigh = Color(0xFF17202B),
    surfaceContainerHighest = Color(0xFF222E3C),
    inverseSurface = Color(0xFFEDF3F8),
    inverseOnSurface = Color(0xFF070B10),
    inversePrimary = Color(0xFF0E1822),
    outline = Color(0xFF6B7B8C),
    outlineVariant = Color(0x1CEDF3F8),
    error = Color(0xFFF87670),
    onError = Color(0xFF070B10),
    errorContainer = Color(0xFF3B1817),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val ShallowWater = lightColorScheme(
    primary = Color(0xFF0E1822),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD5DFEA),
    onPrimaryContainer = Color(0xFF0E1822),
    secondary = Color(0xFF006E68),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFF073A40),
    onSecondaryContainer = Color(0xFFF2FAF9),
    tertiary = Color(0xFF8C5200),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFBEDD6),
    onTertiaryContainer = Color(0xFF472A00),
    background = Color(0xFFEFF3F7),
    onBackground = Color(0xFF0E1822),
    surface = Color(0xFFEFF3F7),
    onSurface = Color(0xFF0E1822),
    surfaceVariant = Color(0xFFDFE7F0),
    onSurfaceVariant = Color(0xFF4C5C6C),
    surfaceTint = Color(0xFF0E1822),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEAF0F5),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFE8EEF4),
    surfaceContainerHighest = Color(0xFFD5DFEA),
    inverseSurface = Color(0xFF0E1822),
    inverseOnSurface = Color(0xFFFFFFFF),
    inversePrimary = Color(0xFFEDF3F8),
    outline = Color(0xFF6E7E8E),
    outlineVariant = Color(0x1A0E1822),
    error = Color(0xFFBA2A24),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFCE2E0),
    onErrorContainer = Color(0xFF5F1412),
)

/** Colours Material has no role for, including Tide 2.0 specular/glass/telemetry/syntax tokens. */
@Immutable
data class ExtraColors(
    /** Direct traffic neutral token (dot, bar, pill). */
    val direct: Color,
    /**
     * The atmospheric field of the home hero while the VPN runs: deep luminous teal in Tide 2.0
     * and dark Morandi themes, soft tinted mineral field in light Morandi themes.
     */
    val sea: Color,
    val onSea: Color,
    val onSeaVariant: Color,
    /** Bodies of water inside [sea], layered in the signal canvas. */
    val seaWater: Color,
    /** The glowing line where water meets air: the live download trace. */
    val seaCrest: Color,
    val switchOn: Color,
    val switchThumbOn: Color,
    val switchOff: Color,
    val switchThumbOff: Color,
    /** Hairline for inputs and small outlined elements. */
    val cardBorder: Color,
    /** Backdrop of modal sheets, one step below the cards on them. */
    val sheetBackground: Color,
    /** Hairline divider between rows of a card. */
    val separator: Color,
    /** Solid tonal surface of floating chrome (menus, reduced-transparency dock fallback). */
    val dock: Color,
    val dockEdge: Color,
    /** Tint of the soft shadow under floating cards. */
    val cardShadow: Color,
    /** Atmospheric radial aura tint inside TideHero & top ambient wash. */
    val seaAura: Color,
    /** Subtle top-to-bottom vertical luminance sheen across cards. */
    val cardSheenTop: Color,
    val cardSheenBottom: Color,
    /** Directional top-lit 1px specular rim gradient on cards & floating chrome. */
    val specularTop: Color,
    val specularBottom: Color,
    /** Translucent frosted glass fill for floating capsule dock & pill toasts. */
    val glassFill: Color,
    /** Modal/overlay backdrop scrim alpha (avoids `isDark` checks outside `ui/theme/`). */
    val scrimAlpha: Float,
    /** Disciplined semantic telemetry palette. */
    val telemetry: TelemetryColors,
    /** Syntax highlighting tokens for JSON/HTTP/YAML inspection. */
    val syntax: SyntaxColors,
)

/** Paired Material [ColorScheme] and [ExtraColors] for one theme palette and brightness mode. */
@Immutable
data class PaletteColors(
    val scheme: ColorScheme,
    val extras: ExtraColors,
)

private val DarkExtras = ExtraColors(
    direct = DarkTelemetryColors.direct,
    sea = Color(0xFF06292E),
    onSea = Color(0xFFF0FAF9),
    onSeaVariant = Color(0xFF9ECAC8),
    seaWater = Color(0xFF38D9CE),
    seaCrest = Color(0xFF7FF3EA),
    switchOn = Color(0xFF34D8A4),
    switchThumbOn = Color(0xFF070B10),
    switchOff = Color(0xFF222E3C),
    switchThumbOff = Color(0xFF9AA9B9),
    cardBorder = Color(0x1CEDF3F8),
    sheetBackground = Color(0xFF0C1219),
    separator = Color(0x18EDF3F8),
    dock = Color(0xFF141C26),
    dockEdge = Color(0x24FFFFFF),
    cardShadow = Color(0xFF000000),
    seaAura = Color(0xFF136870),
    cardSheenTop = Color(0xFF161F2A),
    cardSheenBottom = Color(0xFF0E141C),
    specularTop = Color(0x26FFFFFF),
    specularBottom = Color(0x0AFFFFFF),
    glassFill = Color(0xE0141C26),
    scrimAlpha = 0.58f,
    telemetry = DarkTelemetryColors,
    syntax = DarkSyntaxColors,
)

private val LightExtras = ExtraColors(
    direct = LightTelemetryColors.direct,
    sea = Color(0xFF073A40),
    onSea = Color(0xFFF2FAF9),
    onSeaVariant = Color(0xFFAAD4D1),
    seaWater = Color(0xFF46CFC5),
    seaCrest = Color(0xFF8FF6EE),
    switchOn = Color(0xFF086E4D),
    switchThumbOn = Color(0xFFFFFFFF),
    switchOff = Color(0xFFD5DFEA),
    switchThumbOff = Color(0xFFFFFFFF),
    cardBorder = Color(0x160E1822),
    sheetBackground = Color(0xFFEAF0F5),
    separator = Color(0x160E1822),
    dock = Color(0xFFFFFFFF),
    dockEdge = Color(0x180E1822),
    cardShadow = Color(0xFF153344),
    seaAura = Color(0xFF187C82),
    cardSheenTop = Color(0xFFFFFFFF),
    cardSheenBottom = Color(0xFFF8FBFD),
    specularTop = Color(0xE6FFFFFF),
    specularBottom = Color(0x140E1822),
    glassFill = Color(0xE8FFFFFF),
    scrimAlpha = 0.34f,
    telemetry = LightTelemetryColors,
    syntax = LightSyntaxColors,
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

/** True when system animations are disabled (`ANIMATOR_DURATION_SCALE == 0f`). */
val LocalReducedMotion = staticCompositionLocalOf { false }

val MaterialTheme.extraColors: ExtraColors
    @Composable @ReadOnlyComposable get() = LocalExtraColors.current

val MaterialTheme.telemetryColors: TelemetryColors
    @Composable @ReadOnlyComposable get() = LocalExtraColors.current.telemetry

val MaterialTheme.syntaxColors: SyntaxColors
    @Composable @ReadOnlyComposable get() = LocalExtraColors.current.syntax

/**
 * The opacity ladder (DESIGN.md §1). Content alphas come from here; floating chrome scrims and
 * specular rims come from [ExtraColors].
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

/** The canonical corner scale (DESIGN.md §1): 6 / 10 / 12 / 16 / 20 / 24 / pill. */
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
    val context = LocalContext.current
    val inspecting = LocalInspectionMode.current
    val reducedMotion = remember(context, inspecting) {
        if (inspecting) {
            false
        } else {
            runCatching {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                ) == 0f
            }.getOrDefault(false)
        }
    }
    CompositionLocalProvider(
        LocalExtraColors provides colors.extras,
        LocalReducedMotion provides reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colors.scheme,
            shapes = MaterialShapes,
            typography = SurgeTypography,
            content = content,
        )
    }
}
