package io.concordsurge.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.concordsurge.shared.model.ThemePalette
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteContrastTest {

    @Test
    fun everyPaletteMeetsWcagContrast() {
        for (palette in ThemePalette.entries) {
            for (dark in listOf(false, true)) {
                val mode = if (dark) "dark" else "light"
                val colors = palette.colors(dark)
                val s = colors.scheme
                val e = colors.extras

                assertContrast(palette, mode, "onPrimary/primary", s.onPrimary, s.primary, 4.5)
                assertContrast(palette, mode, "onSurface/background", s.onSurface, s.background, 7.0)
                assertContrast(palette, mode, "onSurface/surfaceContainer", s.onSurface, s.surfaceContainer, 7.0)
                assertContrast(palette, mode, "onSurfaceVariant/background", s.onSurfaceVariant, s.background, 4.5)
                assertContrast(
                    palette,
                    mode,
                    "onSurfaceVariant/surfaceContainer",
                    s.onSurfaceVariant,
                    s.surfaceContainer,
                    4.5,
                )
                assertContrast(
                    palette,
                    mode,
                    "onSurfaceVariant/surfaceContainerHigh",
                    s.onSurfaceVariant,
                    s.surfaceContainerHigh,
                    4.5,
                )
                assertContrast(palette, mode, "secondary/surfaceContainer", s.secondary, s.surfaceContainer, 4.5)
                assertContrast(palette, mode, "tertiary/surfaceContainer", s.tertiary, s.surfaceContainer, 4.5)
                assertContrast(palette, mode, "error/surfaceContainer", s.error, s.surfaceContainer, 4.5)
                assertContrast(palette, mode, "onSea/sea", e.onSea, e.sea, 7.0)
                assertContrast(palette, mode, "onSeaVariant/sea", e.onSeaVariant, e.sea, 4.5)
                assertContrast(palette, mode, "seaCrest/sea", e.seaCrest, e.sea, 3.0)
            }
        }
    }

    @Test
    fun surfaceVariantDiffersFromEverySurfaceContainer() {
        for (palette in ThemePalette.entries) {
            for (dark in listOf(false, true)) {
                val mode = if (dark) "dark" else "light"
                val s = palette.colors(dark).scheme
                val containers = listOf(
                    "surfaceContainerLowest" to s.surfaceContainerLowest,
                    "surfaceContainerLow" to s.surfaceContainerLow,
                    "surfaceContainer" to s.surfaceContainer,
                    "surfaceContainerHigh" to s.surfaceContainerHigh,
                    "surfaceContainerHighest" to s.surfaceContainerHighest,
                )
                for ((name, container) in containers) {
                    assertNotEquals(
                        "${palette.name} ($mode) surfaceVariant must differ from $name",
                        container,
                        s.surfaceVariant,
                    )
                }
            }
        }
    }

    private fun assertContrast(
        palette: ThemePalette,
        mode: String,
        pair: String,
        foreground: Color,
        background: Color,
        minRatio: Double,
    ) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            "${palette.name} ($mode) $pair contrast was %.2f, expected >= %.1f".format(ratio, minRatio),
            ratio >= minRatio,
        )
    }

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val l1 = foreground.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
