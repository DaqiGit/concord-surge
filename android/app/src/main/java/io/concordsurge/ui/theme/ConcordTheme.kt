package io.concordsurge.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val SurgeDarkScheme = darkColorScheme(
    primary = Color(0xFF58A6FF),
    onPrimary = Color(0xFF061626),
    primaryContainer = Color(0xFF153252),
    onPrimaryContainer = Color(0xFFD6E9FF),
    secondary = Color(0xFF3FB950),
    onSecondary = Color(0xFF04210A),
    // Selection colour of tabs, chips and tonal buttons; green stays reserved for "running/OK".
    secondaryContainer = Color(0xFF1C3650),
    onSecondaryContainer = Color(0xFFD6E9FF),
    tertiary = Color(0xFFD29922),
    onTertiary = Color(0xFF241700),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF0D1117),
    onSurface = Color(0xFFE6EDF3),
    // Must differ from surfaceContainer: Material looks content colours up by value, and an equal
    // surfaceVariant would turn all text on cards into the dimmed onSurfaceVariant.
    surfaceVariant = Color(0xFF1C222B),
    onSurfaceVariant = Color(0xFF8B949E),
    surfaceContainerLow = Color(0xFF131820),
    surfaceContainer = Color(0xFF161B22),
    surfaceContainerHigh = Color(0xFF1F2630),
    surfaceContainerHighest = Color(0xFF272E38),
    inverseSurface = Color(0xFF2D3540),
    inverseOnSurface = Color(0xFFF0F6FC),
    inversePrimary = Color(0xFF79C0FF),
    outline = Color(0xFF6E7681),
    outlineVariant = Color(0xFF30363D),
    error = Color(0xFFF85149),
    onError = Color(0xFF2B0605),
    errorContainer = Color(0xFF4A1512),
    onErrorContainer = Color(0xFFFFDAD6),
)

/** The app is dark only, like the traffic tools it is modelled on. */
@Composable
fun ConcordSurgeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = SurgeDarkScheme, content = content)
}
