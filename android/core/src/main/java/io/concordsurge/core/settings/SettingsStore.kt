package io.concordsurge.core.settings

import io.concordsurge.core.config.writeAtomically
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.SharedJson
import kotlinx.serialization.encodeToString
import java.io.File

/** Persists [CoreSettings] as one JSON file; an unreadable file falls back to the defaults. */
class SettingsStore(private val file: File) {
    private val lock = Any()

    @Volatile
    private var cached: CoreSettings? = null

    fun get(): CoreSettings = cached ?: synchronized(lock) {
        cached ?: load().also { cached = it }
    }

    /** Clears the in-memory cache so settings restored from disk take effect immediately. */
    fun reloadFromDisk(): CoreSettings = synchronized(lock) {
        cached = null
        load().also { cached = it }
    }

    fun update(transform: (CoreSettings) -> CoreSettings): CoreSettings = synchronized(lock) {
        val current = get()
        val next = sanitize(transform(current))
        if (next != current) {
            file.parentFile?.mkdirs()
            file.writeAtomically(SharedJson.codec.encodeToString(next).toByteArray())
            cached = next
        }
        next
    }

    private fun load(): CoreSettings = runCatching {
        sanitize(SharedJson.codec.decodeFromString<CoreSettings>(file.readText()))
    }.getOrDefault(CoreSettings())

    private fun sanitize(raw: CoreSettings): CoreSettings = raw.copy(
        maxRequests = raw.maxRequests.coerceIn(MIN_HISTORY, MAX_HISTORY),
        maxDns = raw.maxDns.coerceIn(MIN_HISTORY, MAX_HISTORY),
        perApp = raw.perApp.copy(
            packages = raw.perApp.packages.map(String::trim).filter(String::isNotEmpty).distinct().sorted(),
        ),
        tailscale = raw.tailscale.copy(
            hostname = raw.tailscale.hostname.trim(),
            authKey = raw.tailscale.authKey.trim(),
            controlUrl = raw.tailscale.controlUrl.trim(),
            exitNode = raw.tailscale.exitNode.trim(),
            dialerProxy = raw.tailscale.dialerProxy.trim(),
            inboundTcpPorts = raw.tailscale.inboundTcpPorts.filter { it in 2..65535 }.distinct().sorted(),
            inboundUdpPorts = raw.tailscale.inboundUdpPorts.filter { it in 1..65535 }.distinct().sorted(),
        ),
    )

    companion object {
        private const val MIN_HISTORY = 100
        private const val MAX_HISTORY = 5000

        /** Written by `:core` only. The UI process reads it once, to start in the right theme. */
        fun fileIn(filesDir: File) = File(filesDir, "concord/settings.json")
    }
}
