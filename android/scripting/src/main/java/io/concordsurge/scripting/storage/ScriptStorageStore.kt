package io.concordsurge.scripting.storage

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-script isolated persistent key-value store backed by JSON files under
 * `<rootDir>/storage/<safeScriptId>.json`.
 */
class ScriptStorageStore(
    private val storageRootDir: File,
) {
    private val json = Json { prettyPrint = false; ignoreUnknownKeys = true }
    private val locks = ConcurrentHashMap<String, Any>()

    private fun lockFor(scriptId: String): Any = locks.computeIfAbsent(sanitizeId(scriptId)) { Any() }

    private fun fileFor(scriptId: String): File {
        val dir = storageRootDir.apply { mkdirs() }
        return File(dir, "${sanitizeId(scriptId)}.json")
    }

    private fun readMapLocked(scriptId: String): MutableMap<String, String> {
        val file = fileFor(scriptId)
        if (!file.exists()) return linkedMapOf()
        return runCatching {
            json.decodeFromString<Map<String, String>>(file.readText(Charsets.UTF_8)).toMutableMap()
        }.getOrElse { linkedMapOf() }
    }

    private fun writeMapLocked(scriptId: String, map: Map<String, String>) {
        val file = fileFor(scriptId)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(map), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun get(scriptId: String, key: String): String? = synchronized(lockFor(scriptId)) {
        readMapLocked(scriptId)[key]
    }

    fun set(scriptId: String, key: String, value: String) = synchronized(lockFor(scriptId)) {
        val map = readMapLocked(scriptId)
        map[key] = value
        writeMapLocked(scriptId, map)
    }

    fun remove(scriptId: String, key: String): Boolean = synchronized(lockFor(scriptId)) {
        val map = readMapLocked(scriptId)
        val removed = map.remove(key) != null
        if (removed) writeMapLocked(scriptId, map)
        removed
    }

    fun contains(scriptId: String, key: String): Boolean = synchronized(lockFor(scriptId)) {
        readMapLocked(scriptId).containsKey(key)
    }

    fun keys(scriptId: String): List<String> = synchronized(lockFor(scriptId)) {
        readMapLocked(scriptId).keys.toList()
    }

    fun clear(scriptId: String) = synchronized(lockFor(scriptId)) {
        val file = fileFor(scriptId)
        if (file.exists()) file.delete()
    }

    companion object {
        internal fun sanitizeId(raw: String): String =
            raw.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
    }
}
