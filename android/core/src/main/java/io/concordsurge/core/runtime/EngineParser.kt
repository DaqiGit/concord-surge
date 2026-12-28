package io.concordsurge.core.runtime

import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.EngineFault
import io.concordsurge.shared.model.EngineInfo
import io.concordsurge.shared.model.EngineListener
import io.concordsurge.shared.model.ProviderItem
import io.concordsurge.shared.model.ProviderType
import io.concordsurge.shared.model.SubscriptionUsage
import io.concordsurge.shared.model.WarningLevel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Parsers for `engine.state`, `config.general`, `config.apply` warnings and `provider.list`. */
object EngineParser {

    /** Services that other apps can use as a proxy; `dns` alone is not one. */
    private val PROXY_SERVICES = setOf("mixed", "http", "socks", "listener")

    /**
     * [configured] is what the profile asks for. Concord does not report the addresses in service,
     * so they are these without the faulted ones, and none unless the engine runs.
     */
    fun parseEngine(status: JsonObject, configured: List<EngineListener>): EngineInfo {
        val state = status.text("state")
        val faults = (status["faults"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
            EngineFault(
                service = it.text("service"),
                name = it.text("name"),
                address = it.text("address"),
                reason = it.text("reason").ifBlank { "other" },
                message = it.text("message"),
            )
        }
        val inService = if (state != "running") {
            emptyList()
        } else {
            configured.filterNot { l -> faults.any { it.service == l.service && it.name == l.name } }
        }
        return EngineInfo(state = state, failure = status.text("kind"), listeners = inService, faults = faults)
    }

    /** What the configuration in force listens on. [root] is null when the profile text is unreadable. */
    fun configuredListeners(general: JsonObject?, root: Map<String, Any?>?): List<EngineListener> {
        val host = when {
            (general?.get("allowLan") as? JsonPrimitive)?.booleanOrNull != true -> "127.0.0.1"
            else -> general.text("bindAddress").let { if (it.isBlank() || it == "*") "0.0.0.0" else it }
        }
        val out = mutableListOf<EngineListener>()
        for ((key, service) in PORTS) {
            val port = (general?.get(key) as? JsonPrimitive)?.intOrNull ?: 0
            if (port > 0) out += EngineListener(service, joinHostPort(host, port.toString()))
        }
        val dns = root?.get("dns") as? Map<*, *>
        val dnsListen = dns?.get("listen")?.toString().orEmpty()
        if (dnsListen.isNotBlank() && dns?.get("enable") == true) out += EngineListener("dns", dnsListen)
        for (item in root?.get("listeners") as? List<*> ?: emptyList<Any?>()) {
            val listener = item as? Map<*, *> ?: continue
            val port = listener["port"]?.toString() ?: continue
            out += EngineListener(
                service = "listener",
                address = joinHostPort(listener["listen"]?.toString() ?: "0.0.0.0", port),
                name = listener["name"]?.toString().orEmpty(),
            )
        }
        return out
    }

    fun proxyListeners(listeners: List<EngineListener>): List<EngineListener> =
        listeners.filter { it.service in PROXY_SERVICES }

    /** All warnings, the most severe first and otherwise in the core's order. */
    fun parseWarnings(array: JsonArray?): List<CoreWarning> =
        array.orEmpty().mapNotNull { it as? JsonObject }.map { obj ->
            CoreWarning(
                code = obj.text("code"),
                message = obj.text("message"),
                path = obj.text("path"),
                level = WarningLevel.fromWire(obj.text("level")),
                subject = (obj["subject"] as? JsonObject)?.text("name").orEmpty(),
            )
        }.sortedBy { it.level }

    /**
     * Concord's default, `strict`, looks for the app behind a connection only when a rule asks for
     * it, which leaves the request list without a single name. What the profile says itself stands.
     */
    fun processModeOverride(root: Map<String, Any?>?): String? =
        if (root?.get("find-process-mode") == null) "always" else null

    fun parseProviders(reply: JsonObject): List<ProviderItem> =
        (reply["providers"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { obj ->
            ProviderItem(
                name = obj.text("name"),
                type = if (obj.text("type").equals("rule", ignoreCase = true)) ProviderType.RULE else ProviderType.PROXY,
                vehicleType = obj.text("vehicleType"),
                count = obj.long("count")?.toInt() ?: 0,
                path = obj.text("path"),
                updatedAtMs = obj.long("updatedAt"),
                subscription = (obj["subscriptionInfo"] as? JsonObject)?.let {
                    SubscriptionUsage(
                        upload = it.long("upload"),
                        download = it.long("download"),
                        total = it.long("total"),
                        expireAtSec = it.long("expire")?.takeIf { at -> at > 0 },
                    )
                },
                testUrl = obj.text("testUrl"),
                behavior = obj.text("behavior"),
                format = obj.text("format"),
            )
        }

    private val PORTS = listOf(
        "mixedPort" to "mixed",
        "port" to "http",
        "socksPort" to "socks",
        "redirPort" to "redir",
        "tproxyPort" to "tproxy",
    )

    private fun joinHostPort(host: String, port: String): String =
        if (':' in host && !host.startsWith("[")) "[$host]:$port" else "$host:$port"

    private fun JsonObject?.text(key: String): String =
        (this?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.long(key: String): Long? =
        (get(key) as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
}
