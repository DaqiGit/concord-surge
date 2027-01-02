package io.concordsurge.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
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
                val t = e.telemetry
                val syn = e.syntax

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

                // Tide 2.0 frosted glass chrome composited over canvas
                val compositedGlass = e.glassFill.compositeOver(s.background)
                assertContrast(palette, mode, "onSurface/glassFill", s.onSurface, compositedGlass, 7.0)
                assertContrast(palette, mode, "onSurfaceVariant/glassFill", s.onSurfaceVariant, compositedGlass, 4.5)

                // Tide 2.0 TelemetryColors on both elevated cards and inset tiles
                val telemetryPairs = listOf(
                    "telemetry.healthy" to t.healthy,
                    "telemetry.caution" to t.caution,
                    "telemetry.critical" to t.critical,
                    "telemetry.flow" to t.flow,
                    "telemetry.encrypted" to t.encrypted,
                    "telemetry.dns" to t.dns,
                )
                for ((name, color) in telemetryPairs) {
                    assertContrast(palette, mode, "$name/surfaceContainer", color, s.surfaceContainer, 4.5)
                    assertContrast(palette, mode, "$name/surfaceContainerHigh", color, s.surfaceContainerHigh, 4.5)
                }
                assertContrast(palette, mode, "telemetry.direct/surfaceContainer", t.direct, s.surfaceContainer, 3.0)
                assertContrast(palette, mode, "telemetry.direct/surfaceContainerHigh", t.direct, s.surfaceContainerHigh, 3.0)

                // Tide 2.0 SyntaxColors on both card and inset code surfaces
                val syntaxPairs = listOf(
                    "syntax.key" to syn.key,
                    "syntax.string" to syn.string,
                    "syntax.number" to syn.number,
                    "syntax.bool" to syn.bool,
                    "syntax.punct" to syn.punct,
                )
                for ((name, color) in syntaxPairs) {
                    assertContrast(palette, mode, "$name/surfaceContainer", color, s.surfaceContainer, 4.5)
                    assertContrast(palette, mode, "$name/surfaceContainerHigh", color, s.surfaceContainerHigh, 4.5)
                }
            }
        }
    }

    @Test
    fun specularGlassAndScrimTokensAreWellBounded() {
        for (palette in ThemePalette.entries) {
            for (dark in listOf(false, true)) {
                val mode = if (dark) "dark" else "light"
                val e = palette.colors(dark).extras

                assertTrue(
                    "${palette.name} ($mode) scrimAlpha=${e.scrimAlpha} should be in [0.20, 0.70]",
                    e.scrimAlpha in 0.20f..0.70f,
                )
                assertTrue(
                    "${palette.name} ($mode) specularTop alpha (${e.specularTop.alpha}) must exceed specularBottom (${e.specularBottom.alpha})",
                    e.specularTop.alpha > e.specularBottom.alpha,
                )
                assertTrue(
                    "${palette.name} ($mode) glassFill alpha=${e.glassFill.alpha} should stay legible in [0.72, 0.96]",
                    e.glassFill.alpha in 0.72f..0.96f,
                )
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
