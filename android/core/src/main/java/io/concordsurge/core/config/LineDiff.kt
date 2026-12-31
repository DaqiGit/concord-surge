package io.concordsurge.core.config

import io.concordsurge.shared.model.DiffHunk
import io.concordsurge.shared.model.DiffLine
import io.concordsurge.shared.model.DiffLineKind

/**
 * Lightweight pure-Kotlin line-level diff engine (Myers shortest edit script with common
 * prefix/suffix trimming, context hunk folding, and O(N+M) fallback protection for huge configs).
 */
object LineDiff {
    const val DEFAULT_CONTEXT_LINES = 3
    const val DEFAULT_MAX_OUTPUT_LINES = 1_500
    const val DEFAULT_MAX_OUTPUT_CHARS = 256 * 1024
    const val DEFAULT_MAX_LINE_CHARS = 2_000

    /** Maximum Myers edit distance before falling back to bounded linear-time diff. */
    internal const val MAX_MYERS_D = 500

    /** Maximum combined trimmed middle-slice length eligible for Myers trace. */
    internal const val MAX_MYERS_TOTAL_LINES = 20_000

    /** Maximum combined trimmed middle-slice length eligible for sliding-window lookahead. */
    internal const val MAX_WINDOW_TOTAL_LINES = 50_000

    private const val LOOKAHEAD_WINDOW = 32

    data class LineSummary(
        val addedLines: Int,
        val removedLines: Int,
        val fallbackUsed: Boolean = false,
    )

    data class DiffResult(
        val addedLines: Int,
        val removedLines: Int,
        val hunks: List<DiffHunk>,
        val truncated: Boolean,
        val fallbackUsed: Boolean,
    )

    private enum class OpKind { EQUAL, DELETE, INSERT }

    private data class Op(
        val kind: OpKind,
        val oldIndex: Int, // 0-based when EQUAL/DELETE, -1 otherwise
        val newIndex: Int, // 0-based when EQUAL/INSERT, -1 otherwise
    )

    internal fun splitLines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val parts = normalized.split('\n')
        return if (parts.isNotEmpty() && parts.last().isEmpty()) parts.dropLast(1) else parts
    }

    /** Fast line-change counts without building context hunks. */
    fun summarize(oldText: String, newText: String): LineSummary {
        if (oldText == newText) return LineSummary(0, 0, fallbackUsed = false)
        val oldLines = splitLines(oldText)
        val newLines = splitLines(newText)
        val (ops, fallbackUsed) = computeOps(oldLines, newLines)
        var added = 0
        var removed = 0
        for (op in ops) {
            when (op.kind) {
                OpKind.INSERT -> added++
                OpKind.DELETE -> removed++
                OpKind.EQUAL -> Unit
            }
        }
        return LineSummary(addedLines = added, removedLines = removed, fallbackUsed = fallbackUsed)
    }

    /**
     * Computes context-folded hunks transforming [oldText] into [newText], bounded by
     * [maxOutputLines] and [maxOutputChars] to stay fast and safe over IPC/UI.
     */
    fun diff(
        oldText: String,
        newText: String,
        contextLines: Int = DEFAULT_CONTEXT_LINES,
        maxOutputLines: Int = DEFAULT_MAX_OUTPUT_LINES,
        maxOutputChars: Int = DEFAULT_MAX_OUTPUT_CHARS,
        maxLineChars: Int = DEFAULT_MAX_LINE_CHARS,
    ): DiffResult {
        if (oldText == newText) {
            return DiffResult(
                addedLines = 0,
                removedLines = 0,
                hunks = emptyList(),
                truncated = false,
                fallbackUsed = false,
            )
        }
        val oldLines = splitLines(oldText)
        val newLines = splitLines(newText)
        val (ops, fallbackUsed) = computeOps(oldLines, newLines)

        var totalAdded = 0
        var totalRemoved = 0
        for (op in ops) {
            when (op.kind) {
                OpKind.INSERT -> totalAdded++
                OpKind.DELETE -> totalRemoved++
                OpKind.EQUAL -> Unit
            }
        }
        if (totalAdded == 0 && totalRemoved == 0) {
            return DiffResult(
                addedLines = 0,
                removedLines = 0,
                hunks = emptyList(),
                truncated = false,
                fallbackUsed = fallbackUsed,
            )
        }

        val ctx = contextLines.coerceAtLeast(0)
        val hunks = mutableListOf<DiffHunk>()
        var emittedLines = 0
        var emittedChars = 0
        var truncated = false

        // Find contiguous change ranges in `ops`, merging ranges separated by <= 2 * ctx equal ops.
        val changeRanges = mutableListOf<IntRange>()
        var idx = 0
        while (idx < ops.size) {
            if (ops[idx].kind != OpKind.EQUAL) {
                val start = idx
                while (idx < ops.size && ops[idx].kind != OpKind.EQUAL) idx++
                val end = idx - 1
                if (changeRanges.isNotEmpty() && start - changeRanges.last().last - 1 <= ctx * 2) {
                    val prev = changeRanges.removeAt(changeRanges.lastIndex)
                    changeRanges.add(prev.first..end)
                } else {
                    changeRanges.add(start..end)
                }
            } else {
                idx++
            }
        }

        var prevHunkEnd = -1
        for (range in changeRanges) {
            val hunkStart = (range.first - ctx).coerceAtLeast(0)
            val hunkEnd = (range.last + ctx).coerceAtMost(ops.size - 1)
            val omittedBefore = (hunkStart - (prevHunkEnd + 1)).coerceAtLeast(0)
            prevHunkEnd = hunkEnd

            val lines = mutableListOf<DiffLine>()
            var firstOld = -1
            var firstNew = -1
            var oldCount = 0
            var newCount = 0

            for (i in hunkStart..hunkEnd) {
                val op = ops[i]
                val rawText = when (op.kind) {
                    OpKind.EQUAL, OpKind.DELETE -> oldLines[op.oldIndex]
                    OpKind.INSERT -> newLines[op.newIndex]
                }
                val safeText = if (rawText.length > maxLineChars) {
                    rawText.take(maxLineChars) + "…"
                } else {
                    rawText
                }
                if (emittedLines + 1 > maxOutputLines || emittedChars + safeText.length + 16 > maxOutputChars) {
                    truncated = true
                    break
                }
                emittedLines++
                emittedChars += safeText.length + 16

                when (op.kind) {
                    OpKind.EQUAL -> {
                        val oldNo = op.oldIndex + 1
                        val newNo = op.newIndex + 1
                        if (firstOld < 0) firstOld = oldNo
                        if (firstNew < 0) firstNew = newNo
                        oldCount++
                        newCount++
                        lines.add(DiffLine(DiffLineKind.CONTEXT, oldNo, newNo, safeText))
                    }
                    OpKind.DELETE -> {
                        val oldNo = op.oldIndex + 1
                        if (firstOld < 0) firstOld = oldNo
                        oldCount++
                        lines.add(DiffLine(DiffLineKind.REMOVE, oldNo, null, safeText))
                    }
                    OpKind.INSERT -> {
                        val newNo = op.newIndex + 1
                        if (firstNew < 0) firstNew = newNo
                        newCount++
                        lines.add(DiffLine(DiffLineKind.ADD, null, newNo, safeText))
                    }
                }
            }

            if (lines.isNotEmpty()) {
                hunks.add(
                    DiffHunk(
                        oldStart = if (firstOld > 0) firstOld else 0,
                        oldCount = oldCount,
                        newStart = if (firstNew > 0) firstNew else 0,
                        newCount = newCount,
                        omittedBefore = omittedBefore,
                        lines = lines,
                    ),
                )
            }
            if (truncated) break
        }

        return DiffResult(
            addedLines = totalAdded,
            removedLines = totalRemoved,
            hunks = hunks,
            truncated = truncated,
            fallbackUsed = fallbackUsed,
        )
    }

    private fun computeOps(oldLines: List<String>, newLines: List<String>): Pair<List<Op>, Boolean> {
        val oldSize = oldLines.size
        val newSize = newLines.size

        // 1. Trim identical prefix and suffix in O(N).
        var prefix = 0
        val minLen = minOf(oldSize, newSize)
        while (prefix < minLen && oldLines[prefix] == newLines[prefix]) {
            prefix++
        }

        var suffix = 0
        val maxSuffix = minLen - prefix
        while (suffix < maxSuffix && oldLines[oldSize - 1 - suffix] == newLines[newSize - 1 - suffix]) {
            suffix++
        }

        val midOldLen = oldSize - prefix - suffix
        val midNewLen = newSize - prefix - suffix

        val result = ArrayList<Op>(oldSize + newSize - prefix - suffix)
        for (i in 0 until prefix) {
            result.add(Op(OpKind.EQUAL, i, i))
        }

        var fallbackUsed = false
        if (midOldLen == 0) {
            for (j in 0 until midNewLen) {
                result.add(Op(OpKind.INSERT, -1, prefix + j))
            }
        } else if (midNewLen == 0) {
            for (i in 0 until midOldLen) {
                result.add(Op(OpKind.DELETE, prefix + i, -1))
            }
        } else {
            val midOps = if (midOldLen + midNewLen <= MAX_MYERS_TOTAL_LINES) {
                myersDiff(oldLines, newLines, prefix, midOldLen, midNewLen)
            } else {
                null
            }
            if (midOps != null) {
                result.addAll(midOps)
            } else {
                fallbackUsed = true
                if (midOldLen + midNewLen <= MAX_WINDOW_TOTAL_LINES) {
                    result.addAll(windowFallbackDiff(oldLines, newLines, prefix, midOldLen, midNewLen))
                } else {
                    result.addAll(blockFallbackDiff(prefix, midOldLen, midNewLen))
                }
            }
        }

        val oldSuffixStart = oldSize - suffix
        val newSuffixStart = newSize - suffix
        for (k in 0 until suffix) {
            result.add(Op(OpKind.EQUAL, oldSuffixStart + k, newSuffixStart + k))
        }

        return result to fallbackUsed
    }

    /**
     * Exact Myers O((N+M)D) shortest edit script on the middle slice.
     * Stores only the compact `[-d..d]` window per step so trace memory stays <= ~1 MB at D = 500.
     * Returns null if edit distance exceeds [MAX_MYERS_D].
     */
    private fun myersDiff(
        oldLines: List<String>,
        newLines: List<String>,
        offset: Int,
        n: Int,
        m: Int,
    ): List<Op>? {
        val maxD = minOf(n + m, MAX_MYERS_D)
        val vOffset = maxD
        val v = IntArray(2 * maxD + 1)
        val trace = ArrayList<IntArray>(minOf(maxD + 1, 64))

        var foundD = -1
        outer@ for (d in 0..maxD) {
            // Snapshot only the active slice `[-d..d]` for backtracking.
            val snapshot = IntArray(2 * d + 1)
            for (k in -d..d) {
                snapshot[k + d] = v[vOffset + k]
            }
            trace.add(snapshot)

            var k = -d
            while (k <= d) {
                var x = if (k == -d || (k != d && v[vOffset + k - 1] < v[vOffset + k + 1])) {
                    v[vOffset + k + 1]
                } else {
                    v[vOffset + k - 1] + 1
                }
                var y = x - k
                while (x < n && y < m && oldLines[offset + x] == newLines[offset + y]) {
                    x++
                    y++
                }
                v[vOffset + k] = x
                if (x >= n && y >= m) {
                    foundD = d
                    break@outer
                }
                k += 2
            }
        }
        if (foundD < 0) return null

        // Backtrack from (n, m) down to (0, 0).
        val reversed = ArrayList<Op>(n + m)
        var x = n
        var y = m
        for (d in foundD downTo 1) {
            val prevV = trace[d]
            val k = x - y
            val prevK = if (k == -d || (k != d && prevV[k - 1 + d] < prevV[k + 1 + d])) {
                k + 1
            } else {
                k - 1
            }
            val prevX = prevV[prevK + d]
            val prevY = prevX - prevK

            while (x > prevX && y > prevY) {
                x--
                y--
                reversed.add(Op(OpKind.EQUAL, offset + x, offset + y))
            }
            if (x == prevX) {
                y--
                reversed.add(Op(OpKind.INSERT, -1, offset + y))
            } else {
                x--
                reversed.add(Op(OpKind.DELETE, offset + x, -1))
            }
        }
        while (x > 0 && y > 0) {
            x--
            y--
            reversed.add(Op(OpKind.EQUAL, offset + x, offset + y))
        }
        reversed.reverse()
        return reversed
    }

    /**
     * Bounded lookahead fallback: scans linearly in O((N+M) * LOOKAHEAD_WINDOW) with zero trace RAM.
     */
    private fun windowFallbackDiff(
        oldLines: List<String>,
        newLines: List<String>,
        offset: Int,
        n: Int,
        m: Int,
    ): List<Op> {
        val ops = ArrayList<Op>(n + m)
        var i = 0
        var j = 0
        while (i < n && j < m) {
            if (oldLines[offset + i] == newLines[offset + j]) {
                ops.add(Op(OpKind.EQUAL, offset + i, offset + j))
                i++
                j++
                continue
            }
            var bestDi = -1
            var bestDj = -1
            var bestCost = Int.MAX_VALUE
            val maxI = minOf(n, i + LOOKAHEAD_WINDOW)
            val maxJ = minOf(m, j + LOOKAHEAD_WINDOW)
            for (ci in i until maxI) {
                val oldLine = oldLines[offset + ci]
                for (cj in j until maxJ) {
                    val cost = (ci - i) + (cj - j)
                    if (cost >= bestCost) break
                    if (oldLine == newLines[offset + cj]) {
                        bestCost = cost
                        bestDi = ci - i
                        bestDj = cj - j
                        break
                    }
                }
            }
            if (bestDi >= 0) {
                repeat(bestDi) {
                    ops.add(Op(OpKind.DELETE, offset + i, -1))
                    i++
                }
                repeat(bestDj) {
                    ops.add(Op(OpKind.INSERT, -1, offset + j))
                    j++
                }
            } else {
                ops.add(Op(OpKind.DELETE, offset + i, -1))
                ops.add(Op(OpKind.INSERT, -1, offset + j))
                i++
                j++
            }
        }
        while (i < n) {
            ops.add(Op(OpKind.DELETE, offset + i, -1))
            i++
        }
        while (j < m) {
            ops.add(Op(OpKind.INSERT, -1, offset + j))
            j++
        }
        return ops
    }

    private fun blockFallbackDiff(offset: Int, n: Int, m: Int): List<Op> {
        val ops = ArrayList<Op>(n + m)
        for (i in 0 until n) ops.add(Op(OpKind.DELETE, offset + i, -1))
        for (j in 0 until m) ops.add(Op(OpKind.INSERT, -1, offset + j))
        return ops
    }
}
