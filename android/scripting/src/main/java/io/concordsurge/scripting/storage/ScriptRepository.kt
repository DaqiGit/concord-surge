package io.concordsurge.scripting.storage

import io.concordsurge.scripting.model.ScriptRecord
import io.concordsurge.scripting.model.ScriptRunStats
import io.concordsurge.scripting.model.ScriptType
import io.concordsurge.scripting.model.TranspileResponse
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

data class CompiledScriptArtifact(
    val compiledJs: String,
    val sourceSha256: String,
    val cacheHit: Boolean,
    val compileMs: Double,
)

/**
 * Manages persisted user & built-in scripts under `<rootDir>/scripts/<id>/`
 * along with content-addressed SHA-256 transpilation caching (`cache/<sha256>.js`).
 *
 * Imported URL scripts are pinned on disk once and NEVER auto-updated in the background.
 */
class ScriptRepository(
    val scriptingRootDir: File,
) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val scriptsDir: File = File(scriptingRootDir, "scripts").apply { mkdirs() }
    val storageStore: ScriptStorageStore = ScriptStorageStore(File(scriptingRootDir, "storage"))

    fun ensureBuiltInsInstalled() {
        val now = System.currentTimeMillis()
        for (tpl in BuiltInScripts.all) {
            val dir = scriptDir(tpl.id)
            val metaFile = File(dir, META_FILE)
            if (!metaFile.exists()) {
                val record = ScriptRecord(
                    id = tpl.id,
                    name = tpl.name,
                    description = tpl.description,
                    type = tpl.type,
                    enabled = true,
                    builtIn = true,
                    defaultParameter = tpl.defaultParameter,
                    createdAtMs = now,
                    updatedAtMs = now,
                )
                saveScript(record, tpl.source)
            }
        }
    }

    fun scriptDir(scriptId: String): File = File(scriptsDir, ScriptStorageStore.sanitizeId(scriptId))

    fun scriptDataDir(scriptId: String): File = File(scriptDir(scriptId), "data").apply { mkdirs() }

    fun fileSandbox(scriptId: String): ScriptFileSandbox = ScriptFileSandbox(scriptDataDir(scriptId))

    fun listScripts(): List<ScriptRecord> {
        val dirs = scriptsDir.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            val meta = File(dir, META_FILE)
            if (!meta.exists()) return@mapNotNull null
            runCatching { json.decodeFromString<ScriptRecord>(meta.readText(Charsets.UTF_8)) }.getOrNull()
        }.sortedWith(compareByDescending<ScriptRecord> { it.builtIn }.thenBy { it.name.lowercase() })
    }

    fun getScript(scriptId: String): ScriptRecord? {
        val meta = File(scriptDir(scriptId), META_FILE)
        if (!meta.exists()) return null
        return runCatching { json.decodeFromString<ScriptRecord>(meta.readText(Charsets.UTF_8)) }.getOrNull()
    }

    fun readSource(scriptId: String): String {
        val record = getScript(scriptId)
        val dir = scriptDir(scriptId)
        val preferred = if (record?.type == ScriptType.EGERN_JS) "source.js" else "source.tsx"
        val file = File(dir, preferred).takeIf { it.exists() }
            ?: File(dir, "source.tsx").takeIf { it.exists() }
            ?: File(dir, "source.js").takeIf { it.exists() }
            ?: return ""
        return file.readText(Charsets.UTF_8)
    }

    fun saveScript(record: ScriptRecord, source: String): ScriptRecord {
        val sanitizedId = ScriptStorageStore.sanitizeId(record.id)
        val dir = scriptDir(sanitizedId).apply { mkdirs() }
        val now = System.currentTimeMillis()
        val updated = record.copy(
            id = sanitizedId,
            createdAtMs = if (record.createdAtMs > 0L) record.createdAtMs else now,
            updatedAtMs = now,
        )
        val sourceFileName = if (updated.type == ScriptType.EGERN_JS) "source.js" else "source.tsx"
        // Clean alternate source extension if user switched type
        val altFile = File(dir, if (sourceFileName == "source.js") "source.tsx" else "source.js")
        if (altFile.exists()) altFile.delete()

        File(dir, sourceFileName).writeText(source, Charsets.UTF_8)
        File(dir, META_FILE).writeText(json.encodeToString(updated), Charsets.UTF_8)
        return updated
    }

    fun createScript(
        name: String,
        type: ScriptType,
        source: String,
        description: String = "",
        sourceUrl: String? = null,
        defaultParameter: String = "",
        envSchema: List<io.concordsurge.scripting.model.ScriptEnvField> = emptyList(),
        envValues: Map<String, String> = emptyMap(),
    ): ScriptRecord {
        val baseId = name.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifBlank { "script" }
        var candidate = baseId
        var suffix = 2
        while (File(scriptDir(candidate), META_FILE).exists()) {
            candidate = "$baseId-$suffix"
            suffix++
        }
        val record = ScriptRecord(
            id = candidate,
            name = name.trim().ifBlank { candidate },
            description = description.trim(),
            type = type,
            enabled = true,
            builtIn = false,
            sourceUrl = sourceUrl,
            defaultParameter = defaultParameter,
            envSchema = envSchema,
            envValues = envValues,
        )
        return saveScript(record, source)
    }

    fun duplicateScript(scriptId: String): ScriptRecord? {
        val existing = getScript(scriptId) ?: return null
        val source = readSource(scriptId)
        return createScript(
            name = "${existing.name} Copy",
            type = existing.type,
            source = source,
            description = existing.description,
            defaultParameter = existing.defaultParameter,
            envSchema = existing.envSchema,
            envValues = existing.envValues,
        )
    }

    fun setEnabled(scriptId: String, enabled: Boolean): ScriptRecord? {
        val existing = getScript(scriptId) ?: return null
        val updated = existing.copy(enabled = enabled, updatedAtMs = System.currentTimeMillis())
        File(scriptDir(scriptId), META_FILE).writeText(json.encodeToString(updated), Charsets.UTF_8)
        return updated
    }

    fun updateRunStats(scriptId: String, stats: ScriptRunStats) {
        val existing = getScript(scriptId) ?: return
        val updated = existing.copy(stats = stats)
        File(scriptDir(scriptId), META_FILE).writeText(json.encodeToString(updated), Charsets.UTF_8)
    }

    fun deleteScript(scriptId: String): Boolean {
        val dir = scriptDir(scriptId)
        storageStore.clear(scriptId)
        return dir.exists() && dir.deleteRecursively()
    }

    /**
     * Returns cached compiled ES2020 JS for `(source, isTsx)` keyed by SHA-256 content hash.
     * On cache miss, invokes [transpileFn] and persists the compiled output atomically.
     */
    fun getOrCompile(
        scriptId: String,
        source: String,
        isTsx: Boolean,
        transpileFn: (String, Boolean) -> TranspileResponse,
    ): Result<CompiledScriptArtifact> {
        val hash = sha256Hex("${if (isTsx) "tsx" else "js"}:$source")
        val cacheDir = File(scriptDir(scriptId), "cache").apply { mkdirs() }
        val cacheFile = File(cacheDir, "$hash.js")

        if (cacheFile.exists() && cacheFile.isFile) {
            val cachedCode = cacheFile.readText(Charsets.UTF_8)
            return Result.success(
                CompiledScriptArtifact(
                    compiledJs = cachedCode,
                    sourceSha256 = hash,
                    cacheHit = true,
                    compileMs = 0.0,
                ),
            )
        }

        val resp = transpileFn(source, isTsx)
        if (!resp.ok || resp.code == null) {
            return Result.failure(
                TranspileException(
                    message = resp.error ?: "Transpilation failed",
                    line = resp.errorLine,
                    column = resp.errorColumn,
                    compileMs = resp.compileMs,
                ),
            )
        }

        // Prune stale cache files for this script so disk stays clean
        cacheDir.listFiles()?.forEach { old ->
            if (old.name != "$hash.js") old.delete()
        }
        val tmp = File(cacheDir, "$hash.js.tmp")
        tmp.writeText(resp.code, Charsets.UTF_8)
        if (!tmp.renameTo(cacheFile)) {
            cacheFile.writeText(resp.code, Charsets.UTF_8)
            tmp.delete()
        }

        return Result.success(
            CompiledScriptArtifact(
                compiledJs = resp.code,
                sourceSha256 = hash,
                cacheHit = false,
                compileMs = resp.compileMs,
            ),
        )
    }

    companion object {
        private const val META_FILE = "meta.json"

        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}

class TranspileException(
    override val message: String,
    val line: Int?,
    val column: Int?,
    val compileMs: Double,
) : Exception(message)
