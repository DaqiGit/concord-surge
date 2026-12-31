package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

/** What caused a profile overwrite that archived the previous snapshot. */
@Serializable
enum class ProfileHistorySource(val label: String) {
    MANUAL("手动"),
    SUBSCRIPTION("订阅"),
    REMOTE("远程控制"),
}

/**
 * Lightweight metadata for one archived profile snapshot (stored in `index.json`).
 * Deliberately excludes the YAML body so history lists stay small and zero-cost in RAM.
 */
@Serializable
data class ProfileHistoryEntry(
    val id: String,
    val profileId: String,
    val timestampMs: Long,
    val source: ProfileHistorySource = ProfileHistorySource.MANUAL,
    val sha256: String,
    /** Line additions introduced when this version was overwritten. */
    val addedLines: Int = 0,
    /** Line removals introduced when this version was overwritten. */
    val removedLines: Int = 0,
    /** Uncompressed UTF-8 byte size of the archived snapshot. */
    val byteSize: Long = 0L,
)

@Serializable
data class ProfileHistoryListResult(
    val profileId: String = "",
    val entries: List<ProfileHistoryEntry> = emptyList(),
    val error: String? = null,
)

@Serializable
enum class DiffLineKind {
    CONTEXT,
    ADD,
    REMOVE,
}

@Serializable
data class DiffLine(
    val kind: DiffLineKind,
    val oldLineNumber: Int? = null,
    val newLineNumber: Int? = null,
    val text: String = "",
)

@Serializable
data class DiffHunk(
    val oldStart: Int,
    val oldCount: Int,
    val newStart: Int,
    val newCount: Int,
    /** Unchanged lines collapsed immediately before this hunk. */
    val omittedBefore: Int = 0,
    val lines: List<DiffLine> = emptyList(),
)

/**
 * On-demand rollback preview diff comparing the current profile (`old`) against a target
 * archived snapshot (`new`), so `+` shows lines restored and `-` shows lines removed on rollback.
 */
@Serializable
data class ProfileHistoryDiff(
    val entry: ProfileHistoryEntry? = null,
    val addedLines: Int = 0,
    val removedLines: Int = 0,
    val hunks: List<DiffHunk> = emptyList(),
    val truncated: Boolean = false,
    val fallbackUsed: Boolean = false,
    val error: String? = null,
)
