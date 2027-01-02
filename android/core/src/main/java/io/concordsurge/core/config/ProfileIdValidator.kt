package io.concordsurge.core.config

import java.io.File

/**
 * Unified strict identifier validator and canonical directory-containment guard for profile IDs
 * and version IDs across [ProfileStore], [ProfileHistoryStore], [SubscriptionBaseStore], and
 * [io.concordsurge.core.backup.BackupManager].
 *
 * Explicitly rejects empty strings, `.`, `..`, embedded `..`, path separators (`/`, `\`),
 * NUL bytes, whitespace, and any character outside `[A-Za-z0-9._-]`.
 */
object ProfileIdValidator {
    private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,128}$")

    fun isValidId(raw: String?): Boolean {
        if (raw == null) return false
        if (raw.isEmpty() || raw != raw.trim()) return false
        if (raw == "." || raw == "..") return false
        if (raw.contains("..")) return false
        if (raw.contains('/') || raw.contains('\\') || raw.contains('\u0000')) return false
        return SAFE_ID_REGEX.matches(raw)
    }

    fun requireValidId(raw: String, label: String = "配置 ID"): String {
        val clean = raw.trim()
        require(isValidId(clean)) { "非法的$label: $raw" }
        return clean
    }

    /**
     * Resolves a direct child of [expectedRoot] and verifies that its canonical parent equals
     * [expectedRoot]'s canonical file, preventing path traversal and symlink escapes.
     */
    fun resolveDirectChild(expectedRoot: File, id: String, label: String = "配置 ID"): File {
        val clean = requireValidId(id, label)
        val target = File(expectedRoot, clean)
        assertDirectChildOf(target, expectedRoot, label)
        return target
    }

    /**
     * Verifies `target.canonicalFile.parentFile == expectedRoot.canonicalFile` before any
     * destructive filesystem operation (`delete` / `deleteRecursively`).
     */
    fun assertDirectChildOf(target: File, expectedRoot: File, label: String = "路径") {
        val canonicalRoot = expectedRoot.canonicalFile
        val canonicalTarget = target.canonicalFile
        if (canonicalTarget.parentFile != canonicalRoot) {
            throw SecurityException("检测到非法${label}越界访问：${target.path}")
        }
    }
}
