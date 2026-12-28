package io.concordsurge.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val SurgeDarkScheme = darkColorScheme(
    primary = Color(0xFF58A6FF),
    onPrimary = Color(0xFF061626),
    primaryContainer = Color(0xFF153252),
    onPrimaryContainer = Color(0xFFD6E9FF),
    secondary = Color(0xFF3FB950),
    onSecondary = Color(0xFF04210A),
    secondaryContainer = Color(0xFF133A1E),
    onSecondaryContainer = Color(0xFFC5F2CC),
    tertiary = Color(0xFFD29922),
    onTertiary = Color(0xFF241700),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF0D1117),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF161B22),
    onSurfaceVariant = Color(0xFF8B949E),
    surfaceContainerLow = Color(0xFF131820),
    surfaceContainer = Color(0xFF161B22),
    surfaceContainerHigh = Color(0xFF1F2630),
    outline = Color(0xFF30363D),
    error = Color(0xFFF85149),
    onError = Color(0xFF2B0605),
)

private val SurgeLightScheme = lightColorScheme(
    primary = Color(0xFF0969DA),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDF4FF),
    onPrimaryContainer = Color(0xFF052E5B),
    secondary = Color(0xFF1A7F37),
    onSecondary = Color.White,
    background = Color(0xFFF6F8FA),
    onBackground = Color(0xFF1F2328),
    surface = Color(0xFFF6F8FA),
    onSurface = Color(0xFF1F2328),
    surfaceVariant = Color(0xFFFFFFFF),
    onSurfaceVariant = Color(0xFF57606A),
    surfaceContainer = Color(0xFFFFFFFF),
    outline = Color(0xFFD0D7DE),
    error = Color(0xFFCF222E),
)

@Composable
fun ConcordSurgeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> SurgeDarkScheme
        else -> SurgeLightScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
