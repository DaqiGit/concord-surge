package io.concordsurge.core.mitm

import io.concordsurge.core.config.YamlConfigEditor
import io.concordsurge.shared.model.OperationResult
import java.io.File
import java.nio.file.Files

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

        val canonicalMitmDir = mitmDir.canonicalFile
        val expectedModulesDir = File(canonicalMitmDir, "modules")
        if (Files.isSymbolicLink(expectedModulesDir.toPath())) {
            throw SecurityException("非法模块根目录（modules 不能为符号链接）")
        }
        if (!expectedModulesDir.exists()) {
            expectedModulesDir.mkdirs()
        }
        val modulesRoot = expectedModulesDir.canonicalFile
        val mitmPrefix = canonicalMitmDir.path + File.separator
        if (modulesRoot != expectedModulesDir || !modulesRoot.path.startsWith(mitmPrefix)) {
            throw SecurityException("非法模块根目录（越出 mitm 目录）")
        }
        val rootPrefix = modulesRoot.path + File.separator

        val canonicalModule = File(canonicalMitmDir, trimmed).canonicalFile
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

    /**
     * Removes [name] from `mitm.modules` in profile YAML even when [existingPath] is invalid.
     * On-disk module/sidecar files are deleted ONLY when [existingPath] resolves strictly inside
     * `<mitmDir>/modules/`; for invalid paths, no file is touched and the result message states so.
     */
    suspend fun executeModuleDeletion(
        mitmDir: File,
        name: String,
        label: String,
        existingPath: String,
        editProfileYaml: suspend ((String) -> String) -> Unit,
    ): OperationResult {
        val hasPath = existingPath.isNotBlank()
        val resolvedToDelete = if (hasPath) {
            resolveModuleFilesOrNull(mitmDir, existingPath)
        } else {
            null
        }
        val invalidPath = hasPath && resolvedToDelete == null

        editProfileYaml { yaml ->
            val current = YamlConfigEditor.parseMitmModules(yaml)
            val updated = current.filterNot { it.name == name }
            YamlConfigEditor.updateMitmModulesInYaml(yaml, updated)
        }

        if (resolvedToDelete != null) {
            runCatching { resolvedToDelete.moduleFile.delete() }
            runCatching { resolvedToDelete.urlSidecar.delete() }
            runCatching { resolvedToDelete.customNameSidecar.delete() }
        }

        val message = if (invalidPath) {
            "已从配置移除模块「$label」（路径非法，未删除任何文件）"
        } else {
            "已删除模块「$label」"
        }
        return OperationResult(ok = true, message = message)
    }
}
