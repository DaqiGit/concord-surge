package io.concordsurge.core.config

import io.concordsurge.shared.model.DiffLineKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LineDiffTest {

    @Test
    fun identicalTextsProduceEmptyDiff() {
        val yaml = "mode: rule\nipv6: true\n"
        val res = LineDiff.diff(yaml, yaml)
        assertEquals(0, res.addedLines)
        assertEquals(0, res.removedLines)
        assertTrue(res.hunks.isEmpty())
        assertFalse(res.truncated)
        assertFalse(res.fallbackUsed)

        val empty = LineDiff.diff("", "")
        assertEquals(0, empty.addedLines)
        assertEquals(0, empty.removedLines)
        assertTrue(empty.hunks.isEmpty())
    }

    @Test
    fun singleLineAddDeleteAndModify() {
        val oldYaml = "a\nb\nc\n"
        val modifiedYaml = "a\nb-edited\nc\nd\n"

        val diff = LineDiff.diff(oldYaml, modifiedYaml, contextLines = 1)
        assertEquals(2, diff.addedLines)
        assertEquals(1, diff.removedLines)
        assertFalse(diff.fallbackUsed)
        assertEquals(1, diff.hunks.size)

        val kinds = diff.hunks.single().lines.map { it.kind to it.text }
        assertTrue((DiffLineKind.CONTEXT to "a") in kinds)
        assertTrue((DiffLineKind.REMOVE to "b") in kinds)
        assertTrue((DiffLineKind.ADD to "b-edited") in kinds)
        assertTrue((DiffLineKind.CONTEXT to "c") in kinds)
        assertTrue((DiffLineKind.ADD to "d") in kinds)

        val summary = LineDiff.summarize(oldYaml, modifiedYaml)
        assertEquals(2, summary.addedLines)
        assertEquals(1, summary.removedLines)
    }

    @Test
    fun foldsUnchangedLinesIntoSeparateContextHunks() {
        val oldLines = (1..30).map { "line-$it" }
        val newLines = oldLines.toMutableList().apply {
            this[4] = "line-5-changed"
            this[24] = "line-25-changed"
        }

        val diff = LineDiff.diff(
            oldText = oldLines.joinToString("\n"),
            newText = newLines.joinToString("\n"),
            contextLines = 3,
        )
        assertEquals(2, diff.addedLines)
        assertEquals(2, diff.removedLines)
        assertEquals(2, diff.hunks.size)

        // First hunk covers lines 2..8 (3 context before line 5, 3 context after line 5) -> 1 line omitted before.
        val first = diff.hunks[0]
        assertEquals(1, first.omittedBefore)
        assertEquals(2, first.oldStart)
        assertTrue(first.lines.any { it.kind == DiffLineKind.REMOVE && it.text == "line-5" })
        assertTrue(first.lines.any { it.kind == DiffLineKind.ADD && it.text == "line-5-changed" })

        // Second hunk covers lines 22..28 -> lines 9..21 (13 lines) omitted between hunks.
        val second = diff.hunks[1]
        assertEquals(13, second.omittedBefore)
        assertEquals(22, second.oldStart)
        assertTrue(second.lines.any { it.kind == DiffLineKind.REMOVE && it.text == "line-25" })
        assertTrue(second.lines.any { it.kind == DiffLineKind.ADD && it.text == "line-25-changed" })
    }

    @Test
    fun largeFileWithSmallChangeUsesPrefixSuffixTrimmingWithoutFallback() {
        val lines = ArrayList<String>(25_000)
        for (i in 1..25_000) {
            lines.add("  - DOMAIN-SUFFIX,example-$i.com,PROXY")
        }
        val oldText = lines.joinToString("\n")
        lines[12_345] = "  - DOMAIN-SUFFIX,example-12346.com,DIRECT"
        val newText = lines.joinToString("\n")

        val diff = LineDiff.diff(oldText, newText, contextLines = 3)
        assertFalse("Prefix/suffix trimming should handle single-line edit in 25k-line file without fallback", diff.fallbackUsed)
        assertFalse(diff.truncated)
        assertEquals(1, diff.addedLines)
        assertEquals(1, diff.removedLines)
        assertEquals(1, diff.hunks.size)
        assertEquals(12_342, diff.hunks.single().omittedBefore)
    }

    @Test
    fun hugeDivergentFilesTriggerFallbackAndOutputBoundsWithoutOom() {
        val oldText = (1..30_000).joinToString("\n") { "old-rule-$it" }
        val newText = (1..30_000).joinToString("\n") { "new-rule-$it" }

        val diff = LineDiff.diff(
            oldText = oldText,
            newText = newText,
            contextLines = 3,
            maxOutputLines = 200,
            maxOutputChars = 32 * 1024,
        )
        assertTrue("Completely divergent 60k-line diff must engage fallback protection", diff.fallbackUsed)
        assertTrue("Output must be truncated to stay Binder/UI safe", diff.truncated)
        assertEquals(30_000, diff.addedLines)
        assertEquals(30_000, diff.removedLines)
        val totalEmitted = diff.hunks.sumOf { it.lines.size }
        assertTrue("Emitted lines ($totalEmitted) must not exceed bound 200", totalEmitted <= 200)
    }
}
