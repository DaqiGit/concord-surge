package io.concordsurge.core.mitm

import java.io.File

/**
 * Resolves MITM module file paths strictly inside `<mitmDir>/modules/` using canonical paths
 * (modeled after `ScriptFileSandbox`), preventing `..` traversal, absolute path escapes, and
 * symlink escapes across read, write, delete, and sidecar (`.url` / `.customname`) operations.
 */
internal object MitmModulePathResolver {

    data class ResolvedModuleFiles(
        val moduleFile: File,
        val urlSidecar: File,
        val customNameSidecar: File,
    )

    /**
     * Resolves [rawPath] (relative to [mitmDir], e.g. `modules/adblock.sgmodule` or
     * `modules/sub/中文 模块.sgmodule`) to canonical paths strictly inside `<mitmDir>/modules/`.
     *
     * Throws [SecurityException] if the path is blank, absolute, contains NUL bytes or backslashes,
     * points to the `modules` directory itself, or escapes `<mitmDir>/modules/` (including via
     * symlinks on the target, parent directories, or `.url`/`.customname` sidecars).
     */
    fun resolveModuleFiles(mitmDir: File, rawPath: String): ResolvedModuleFiles {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) {
            throw SecurityException("模块路径不能为空")
        }
        if (trimmed.contains('\u0000')) {
            throw SecurityException("模块路径包含非法空字符")
        }
        if (trimmed.contains('\\') || File(trimmed).isAbsolute || trimmed.startsWith("/")) {
            throw SecurityException("非法模块路径（禁止绝对路径或反斜杠）: $rawPath")
        }

        val modulesRoot = File(mitmDir, "modules").apply { mkdirs() }.canonicalFile
        val rootPrefix = modulesRoot.path + File.separator

        val canonicalModule = File(mitmDir, trimmed).canonicalFile
        if (!canonicalModule.path.startsWith(rootPrefix)) {
            throw SecurityException("非法模块路径（越出 modules 目录）: $rawPath")
        }

        val urlSidecar = File("${canonicalModule.path}.url").canonicalFile
        val customNameSidecar = File("${canonicalModule.path}.customname").canonicalFile
        if (!urlSidecar.path.startsWith(rootPrefix) || !customNameSidecar.path.startsWith(rootPrefix)) {
            throw SecurityException("非法模块旁文件路径（越出 modules 目录）: $rawPath")
        }

        return ResolvedModuleFiles(
            moduleFile = canonicalModule,
            urlSidecar = urlSidecar,
            customNameSidecar = customNameSidecar,
        )
    }

    /** Non-throwing variant for read-only enumeration paths that skip invalid YAML entries safely. */
    fun resolveModuleFilesOrNull(mitmDir: File, rawPath: String): ResolvedModuleFiles? =
        runCatching { resolveModuleFiles(mitmDir, rawPath) }.getOrNull()
}
