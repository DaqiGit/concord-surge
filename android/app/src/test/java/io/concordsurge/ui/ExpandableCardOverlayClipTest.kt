package io.concordsurge.ui

import io.concordsurge.ui.theme.SurgeCardBounds
import io.concordsurge.ui.theme.SurgeMotion
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpandableCardOverlayClipTest {

    @Test
    fun collapsedOverlayStrictlyClipsToScrollViewportAndOpensSmoothly() {
        val gridClip = SurgeCardBounds(left = 0f, top = 320f, width = 1080f, height = 1680f)
        val viewportH = 2200f

        // At p = 0, clip matches the grid viewport so partially scrolled top-row cards never cover the segmented bar.
        val atZero = computeExpandableOverlayVerticalClip(gridClip, viewportH, progress = 0f)
        assertNotNull(atZero)
        assertEquals(320f, atZero!!.first, 0.01f)
        assertEquals(2000f, atZero.second, 0.01f)

        // Halfway through the clip-open window (p = 0.175): smoothly halfway between gridClip and full viewport.
        val atMid = computeExpandableOverlayVerticalClip(gridClip, viewportH, progress = 0.175f)
        assertNotNull(atMid)
        assertEquals(160f, atMid!!.first, 0.01f)
        assertEquals(2100f, atMid.second, 0.01f)

        // At p >= 0.35 and p = 1.0: clip is completely open to the full overlay viewport.
        val atExpanded = computeExpandableOverlayVerticalClip(gridClip, viewportH, progress = 0.35f)
        assertNotNull(atExpanded)
        assertEquals(0f, atExpanded!!.first, 0.01f)
        assertEquals(viewportH, atExpanded.second, 0.01f)

        val atFull = computeExpandableOverlayVerticalClip(gridClip, viewportH, progress = 1f)
        assertEquals(0f, atFull!!.first, 0.01f)
        assertEquals(viewportH, atFull.second, 0.01f)

        // Null originClipBounds preserves backward-compatible unclipped behavior.
        assertNull(computeExpandableOverlayVerticalClip(null, viewportH, progress = 0f))
    }

    @Test
    fun sanitizeOriginBoundsKeepsPartiallyVisibleAndRejectsCompletelyOffscreen() {
        val gridClip = SurgeCardBounds(left = 0f, top = 320f, width = 1080f, height = 1680f)

        // Partially scrolled above gridTop (top = 240, bottom = 520 > 320): kept so morph aligns with visible portion.
        val partialTop = SurgeCardBounds(left = 48f, top = 240f, width = 460f, height = 280f)
        assertEquals(partialTop, sanitizeOriginBounds(partialTop, gridClip))

        // Completely above gridTop (bottom == 320): rejected so overlay uses safe fallback bounds.
        val offTop = SurgeCardBounds(left = 48f, top = 40f, width = 460f, height = 280f)
        assertNull(sanitizeOriginBounds(offTop, gridClip))

        // Completely below gridBottom (top >= 2000): rejected.
        val offBottom = SurgeCardBounds(left = 48f, top = 2000f, width = 460f, height = 280f)
        assertNull(sanitizeOriginBounds(offBottom, gridClip))

        // Zero-size bounds: rejected.
        assertNull(sanitizeOriginBounds(SurgeCardBounds(0f, 400f, 0f, 280f), gridClip))
    }

    @Test
    fun rubberbandIsMonotonicSymmetricAndStrictlyBoundedBelowDimension() {
        val dim = 300f
        assertEquals(0f, SurgeMotion.rubberband(0f, dim), 0.0001f)
        assertEquals(0f, SurgeMotion.rubberband(100f, 0f), 0.0001f)

        val small = SurgeMotion.rubberband(50f, dim)
        val medium = SurgeMotion.rubberband(300f, dim)
        val huge = SurgeMotion.rubberband(10_000f, dim)

        assertTrue("small overshoot should be damped", small in 0f..50f)
        assertTrue("curve must increase monotonically", small < medium && medium < huge)
        assertTrue("asymptote must stay strictly below dimension", huge < dim)

        // Odd symmetry for upward (negative) drag.
        assertEquals(-medium, SurgeMotion.rubberband(-300f, dim), 0.0001f)
        assertTrue("negative drag stays strictly above -dim", abs(SurgeMotion.rubberband(-10_000f, dim)) < dim)
    }

    @Test
    fun normalizedDismissVelocityHandsOffDownwardFlickAndClampsExtremes() {
        assertEquals(0f, SurgeMotion.normalizedDismissVelocity(0f, 400f), 0.0001f)
        assertEquals(0f, SurgeMotion.normalizedDismissVelocity(-500f, 400f), 0.0001f)
        assertEquals(0f, SurgeMotion.normalizedDismissVelocity(800f, 0f), 0.0001f)

        val gentle = SurgeMotion.normalizedDismissVelocity(600f, 300f)
        assertEquals(-2f, gentle, 0.001f)

        val extreme = SurgeMotion.normalizedDismissVelocity(20_000f, 300f, maxAbsVelocity = 6f)
        assertEquals(-6f, extreme, 0.001f)
    }
}
