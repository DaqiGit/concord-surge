package io.concordsurge.scripting.storage

import io.concordsurge.scripting.model.WidgetInstanceConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Persists per-instance home screen widget bindings (`appWidgetId -> WidgetInstanceConfig`)
 * under `<rootDir>/widgets/instances.json`.
 */
class WidgetInstanceStore(
    scriptingRootDir: File,
) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val storeFile: File = File(File(scriptingRootDir, "widgets").apply { mkdirs() }, "instances.json")
    private val lock = Any()

    private fun readAllLocked(): MutableMap<Int, WidgetInstanceConfig> {
        if (!storeFile.exists()) return linkedMapOf()
        return runCatching {
            val list = json.decodeFromString<List<WidgetInstanceConfig>>(storeFile.readText(Charsets.UTF_8))
            list.associateBy { it.appWidgetId }.toMutableMap()
        }.getOrElse { linkedMapOf() }
    }

    private fun writeAllLocked(map: Map<Int, WidgetInstanceConfig>) {
        storeFile.parentFile?.mkdirs()
        val tmp = File(storeFile.parentFile, "${storeFile.name}.tmp")
        tmp.writeText(json.encodeToString(map.values.sortedBy { it.appWidgetId }), Charsets.UTF_8)
        if (!tmp.renameTo(storeFile)) {
            storeFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun get(appWidgetId: Int): WidgetInstanceConfig? = synchronized(lock) {
        readAllLocked()[appWidgetId]
    }

    fun listAll(): List<WidgetInstanceConfig> = synchronized(lock) {
        readAllLocked().values.sortedBy { it.appWidgetId }
    }

    fun listForScript(scriptId: String): List<WidgetInstanceConfig> = synchronized(lock) {
        readAllLocked().values.filter { it.scriptId == scriptId }.sortedBy { it.appWidgetId }
    }

    fun countForScript(scriptId: String): Int = synchronized(lock) {
        readAllLocked().values.count { it.scriptId == scriptId }
    }

    fun put(config: WidgetInstanceConfig) = synchronized(lock) {
        val map = readAllLocked()
        map[config.appWidgetId] = config.copy(updatedAtMs = System.currentTimeMillis())
        writeAllLocked(map)
    }

    fun updateLastRendered(appWidgetId: Int, renderedJson: String) = synchronized(lock) {
        val map = readAllLocked()
        val existing = map[appWidgetId] ?: return
        map[appWidgetId] = existing.copy(
            lastRenderedJson = renderedJson,
            updatedAtMs = System.currentTimeMillis(),
        )
        writeAllLocked(map)
    }

    fun remove(appWidgetId: Int): Boolean = synchronized(lock) {
        val map = readAllLocked()
        val removed = map.remove(appWidgetId) != null
        if (removed) writeAllLocked(map)
        removed
    }
}
