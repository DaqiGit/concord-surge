package io.concordsurge.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeCardLayoutTest {

    @Test
    fun defaultLayoutHasAllSixCardsVisibleInExpectedOrder() {
        val layout = HomeCardLayout.Default
        assertTrue(layout.isDefault)
        assertEquals(
            listOf(
                HomeCardItem(HomeCardId.TOTALS, true),
                HomeCardItem(HomeCardId.OUTBOUND, true),
                HomeCardItem(HomeCardId.MEMORY, true),
                HomeCardItem(HomeCardId.DNS, true),
                HomeCardItem(HomeCardId.TAILSCALE, true),
                HomeCardItem(HomeCardId.POLICY_STATS, true),
            ),
            layout.items,
        )
        assertEquals(
            listOf(
                HomeCardRow.Full(HomeCardId.TOTALS),
                HomeCardRow.Full(HomeCardId.OUTBOUND),
                HomeCardRow.Pair(HomeCardId.MEMORY, HomeCardId.DNS),
                HomeCardRow.Full(HomeCardId.TAILSCALE),
                HomeCardRow.Full(HomeCardId.POLICY_STATS),
            ),
            buildHomeCardRows(layout),
        )
    }

    @Test
    fun encodeAndDecodeRoundTripPreservesOrderVisibilityAndUsesStableStringIds() {
        val custom = HomeCardLayout.Default
            .moveUp(HomeCardId.POLICY_STATS)
            .moveDown(HomeCardId.TOTALS)
            .setVisible(HomeCardId.DNS, false)
            .setVisible(HomeCardId.TAILSCALE, false)

        assertFalse(custom.isDefault)
        val encoded = HomeCardLayoutCodec.encode(custom)
        assertTrue(encoded.contains("\"totals\""))
        assertTrue(encoded.contains("\"outbound\""))
        assertTrue(encoded.contains("\"memory\""))
        assertTrue(encoded.contains("\"dns\""))
        assertTrue(encoded.contains("\"tailscale\""))
        assertTrue(encoded.contains("\"policy_stats\""))
        assertEquals(custom, HomeCardLayoutCodec.decode(encoded))
    }

    @Test
    fun decodeHandlesUnknownDuplicateMissingAndCorruptedData() {
        // Unknown IDs are ignored and duplicates keep the first occurrence.
        val withUnknownAndDup = """
            [
              {"id":"future_widget","visible":false},
              {"id":"policy_stats","visible":false},
              {"id":"totals","visible":true},
              {"id":"policy_stats","visible":true},
              {"id":"outbound","visible":false},
              {"id":"memory","visible":true},
              {"id":"dns","visible":true},
              {"id":"tailscale","visible":true}
            ]
        """.trimIndent()
        assertEquals(
            listOf(
                HomeCardItem(HomeCardId.POLICY_STATS, false),
                HomeCardItem(HomeCardId.TOTALS, true),
                HomeCardItem(HomeCardId.OUTBOUND, false),
                HomeCardItem(HomeCardId.MEMORY, true),
                HomeCardItem(HomeCardId.DNS, true),
                HomeCardItem(HomeCardId.TAILSCALE, true),
            ),
            HomeCardLayoutCodec.decode(withUnknownAndDup).items,
        )

        // Missing new cards are inserted at their default positions and visible by default.
        val missingCards = """
            [
              {"id":"outbound","visible":false},
              {"id":"memory","visible":true},
              {"id":"tailscale","visible":true},
              {"id":"policy_stats","visible":false}
            ]
        """.trimIndent()
        assertEquals(
            listOf(
                HomeCardItem(HomeCardId.TOTALS, true),
                HomeCardItem(HomeCardId.OUTBOUND, false),
                HomeCardItem(HomeCardId.MEMORY, true),
                HomeCardItem(HomeCardId.DNS, true),
                HomeCardItem(HomeCardId.TAILSCALE, true),
                HomeCardItem(HomeCardId.POLICY_STATS, false),
            ),
            HomeCardLayoutCodec.decode(missingCards).items,
        )

        // Missing visible field defaults to true.
        val omittedVisible = """[{"id":"totals"}]"""
        assertEquals(HomeCardLayout.Default, HomeCardLayoutCodec.decode(omittedVisible))

        // Corrupted / empty / wrong-type payloads fall back to default.
        val corruptedInputs = listOf(
            null,
            "",
            "   ",
            "not-json",
            "{}",
            "[]",
            "[1,2,3]",
            """[{"id":0,"visible":true}]""",
            """[{"visible":true}]""",
            """[{"id":"totals","visible":"true"}]""",
            """[{"id":"totals","visible":1}]""",
            """[{"id":"totals","visible":{}}]""",
        )
        corruptedInputs.forEach { raw ->
            assertEquals("Expected default for input: $raw", HomeCardLayout.Default, HomeCardLayoutCodec.decode(raw))
        }
    }

    @Test
    fun moveUpAndMoveDownRespectBoundaries() {
        val initial = HomeCardLayout.Default
        // Boundary no-ops
        assertEquals(initial, initial.moveUp(HomeCardId.TOTALS))
        assertEquals(initial, initial.moveDown(HomeCardId.POLICY_STATS))

        val moved = initial
            .moveUp(HomeCardId.DNS)
            .moveDown(HomeCardId.TOTALS)
        assertEquals(
            listOf(
                HomeCardId.OUTBOUND,
                HomeCardId.TOTALS,
                HomeCardId.DNS,
                HomeCardId.MEMORY,
                HomeCardId.TAILSCALE,
                HomeCardId.POLICY_STATS,
            ),
            moved.items.map { it.card },
        )
    }

    @Test
    fun hideAndRestoreAllCards() {
        val allHidden = HomeCardId.entries.fold(HomeCardLayout.Default) { acc, id ->
            acc.setVisible(id, false)
        }
        assertFalse(allHidden.isDefault)
        assertTrue(buildHomeCardRows(allHidden).isEmpty())
        assertEquals(allHidden, HomeCardLayoutCodec.decode(HomeCardLayoutCodec.encode(allHidden)))

        val restoredOne = allHidden.setVisible(HomeCardId.TAILSCALE, true)
        assertEquals(listOf(HomeCardRow.Full(HomeCardId.TAILSCALE)), buildHomeCardRows(restoredOne))
    }

    @Test
    fun halfWidthCardsPairOnlyWhenAdjacentAndVisibleOtherwiseSpanFullWidth() {
        // Reversed adjacent half-width cards pair in their current order (DNS left, Memory right).
        val swappedHalf = HomeCardLayout.Default.moveUp(HomeCardId.DNS)
        assertEquals(
            listOf(
                HomeCardRow.Full(HomeCardId.TOTALS),
                HomeCardRow.Full(HomeCardId.OUTBOUND),
                HomeCardRow.Pair(HomeCardId.DNS, HomeCardId.MEMORY),
                HomeCardRow.Full(HomeCardId.TAILSCALE),
                HomeCardRow.Full(HomeCardId.POLICY_STATS),
            ),
            buildHomeCardRows(swappedHalf),
        )

        // One hidden half-width card leaves the other spanning full width.
        val dnsHidden = HomeCardLayout.Default.setVisible(HomeCardId.DNS, false)
        assertEquals(
            listOf(
                HomeCardRow.Full(HomeCardId.TOTALS),
                HomeCardRow.Full(HomeCardId.OUTBOUND),
                HomeCardRow.Full(HomeCardId.MEMORY),
                HomeCardRow.Full(HomeCardId.TAILSCALE),
                HomeCardRow.Full(HomeCardId.POLICY_STATS),
            ),
            buildHomeCardRows(dnsHidden),
        )

        val memoryHidden = HomeCardLayout.Default.setVisible(HomeCardId.MEMORY, false)
        assertEquals(
            listOf(
                HomeCardRow.Full(HomeCardId.TOTALS),
                HomeCardRow.Full(HomeCardId.OUTBOUND),
                HomeCardRow.Full(HomeCardId.DNS),
                HomeCardRow.Full(HomeCardId.TAILSCALE),
                HomeCardRow.Full(HomeCardId.POLICY_STATS),
            ),
            buildHomeCardRows(memoryHidden),
        )

        // Separated by a visible full-width card: each half-width card spans full width.
        val separated = HomeCardLayout.Default.moveDown(HomeCardId.DNS)
        assertEquals(
            listOf(
                HomeCardRow.Full(HomeCardId.TOTALS),
                HomeCardRow.Full(HomeCardId.OUTBOUND),
                HomeCardRow.Full(HomeCardId.MEMORY),
                HomeCardRow.Full(HomeCardId.TAILSCALE),
                HomeCardRow.Full(HomeCardId.DNS),
                HomeCardRow.Full(HomeCardId.POLICY_STATS),
            ),
            buildHomeCardRows(separated),
        )

        // If the intervening full-width card is hidden, the two half-width cards become adjacent and pair again.
        val interveningHidden = separated.setVisible(HomeCardId.TAILSCALE, false)
        assertEquals(
            listOf(
                HomeCardRow.Full(HomeCardId.TOTALS),
                HomeCardRow.Full(HomeCardId.OUTBOUND),
                HomeCardRow.Pair(HomeCardId.MEMORY, HomeCardId.DNS),
                HomeCardRow.Full(HomeCardId.POLICY_STATS),
            ),
            buildHomeCardRows(interveningHidden),
        )
    }
}
