package io.concordsurge.ui

import io.concordsurge.ui.theme.SurgeCardBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
