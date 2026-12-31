package io.concordsurge.scripting.storage

import java.io.File
import java.io.IOException

/**
 * Strictly confined per-script filesystem sandbox.
 *
 * Every path is canonicalized and verified to remain inside `sandboxRoot`,
 * rejecting `..` traversal, symlink escapes, and absolute paths outside the root.
 */
class ScriptFileSandbox(
    rootDir: File,
    private val maxFileBytes: Long = 2L * 1024L * 1024L,
) {
    val sandboxRoot: File = rootDir.apply { mkdirs() }.canonicalFile

    fun resolveSafe(relativeOrScopedPath: String): File {
        val normalizedInput = relativeOrScopedPath.trim()
        if (normalizedInput.contains('\u0000')) {
            throw SecurityException("Null byte in path is not allowed")
        }
        val candidate = if (normalizedInput.isEmpty() || normalizedInput == ".") {
            sandboxRoot
        } else if (File(normalizedInput).isAbsolute) {
            File(normalizedInput)
        } else {
            File(sandboxRoot, normalizedInput)
        }

        val canonical = candidate.canonicalFile
        val rootPath = sandboxRoot.path
        val targetPath = canonical.path
        val inside = targetPath == rootPath || targetPath.startsWith("$rootPath${File.separator}")
        if (!inside) {
            throw SecurityException("Path escapes script sandbox: $relativeOrScopedPath")
        }
        return canonical
    }

    fun readAsString(path: String): String {
        val target = resolveSafe(path)
        if (!target.exists() || !target.isFile) {
            throw IOException("File not found: $path")
        }
        if (target.length() > maxFileBytes) {
            throw IOException("File exceeds maximum allowed size ($maxFileBytes bytes)")
        }
        return target.readText(Charsets.UTF_8)
    }

    fun writeAsString(path: String, content: String) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size.toLong() > maxFileBytes) {
            throw IOException("Content exceeds maximum allowed file size ($maxFileBytes bytes)")
        }
        val target = resolveSafe(path)
        if (target == sandboxRoot) {
            throw SecurityException("Cannot overwrite sandbox root directory")
        }
        target.parentFile?.mkdirs()
        // Re-verify after parent creation in case of symlink manipulation
        val verified = resolveSafe(path)
        verified.writeBytes(bytes)
    }

    fun exists(path: String): Boolean {
        return runCatching { resolveSafe(path).exists() }.getOrDefault(false)
    }

    fun listDirectory(path: String = ""): List<String> {
        val dir = resolveSafe(path)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.list()?.sorted() ?: emptyList()
    }

    fun createDirectory(path: String): Boolean {
        val dir = resolveSafe(path)
        return dir.exists() || dir.mkdirs()
    }

    fun remove(path: String): Boolean {
        val target = resolveSafe(path)
        if (target == sandboxRoot) {
            throw SecurityException("Cannot delete sandbox root directory")
        }
        if (!target.exists()) return false
        return target.deleteRecursively()
    }
}
