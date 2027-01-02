package io.concordsurge.ui.proxies

import io.concordsurge.core.config.NodeProtocols
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/** The protocols with a form. Every other one is edited as YAML. */
internal enum class ProxyProtocol(val wireType: String, val label: String, val defaultPort: Int) {
    SNELL("snell", "Snell", 443),
    VLESS("vless", "VLESS", 443),
    HYSTERIA2("hysteria2", "Hysteria 2", 443),
    TROJAN("trojan", "Trojan", 443),
    ANYTLS("anytls", "AnyTLS", 443),
    SS("ss", "Shadowsocks", 8388),
    VMESS("vmess", "VMess", 443),
    TUIC("tuic", "TUIC", 443),
    WIREGUARD("wireguard", "WireGuard", 51820),
    NAIVE("naive", "NaiveProxy", 443),
    HTTP("http", "HTTP", 8080),
    SOCKS5("socks5", "SOCKS5", 1080),
    ;

    companion object {
        /** Null for a protocol without a form. Guessing one would save the node as something else. */
        fun fromWire(raw: String?): ProxyProtocol? {
            val type = raw?.trim().orEmpty()
            return entries.firstOrNull { it.wireType.equals(type, ignoreCase = true) }
                ?: SS.takeIf { type.equals("shadowsocks", ignoreCase = true) }
        }
    }
}

/**
 * What the node form holds. Values are kept under flat dotted keys such as `reality-opts.short-id`,
 * and [touched] names those the user (or a change of protocol) set. Only they are written to an
 * existing node, so fields the form does not know stay as they are.
 */
internal class NodeForm(
    val fields: MutableMap<String, String>,
    val bools: MutableMap<String, Boolean>,
    val touched: MutableMap<String, Boolean>,
) {
    private var stored: JsonObject? = null

    fun startNew(protocol: ProxyProtocol) {
        clear()
        stored = null
        fields["port"] = protocol.defaultPort.toString()
        applyDefaults(protocol)
    }

    /** Shows a stored node of a protocol that has a form. */
    fun load(node: JsonObject) {
        clear()
        stored = node
        seed(node)
    }

    fun setField(key: String, value: String) {
        fields[key] = value
        touched[key] = true
    }

    fun setBool(key: String, value: Boolean) {
        bools[key] = value
        touched[key] = true
    }

    /**
     * Removes [key] from the form. When editing a stored node that originally carried [key],
     * keeps it marked touched so [patch] emits it in `removedKeys`; otherwise drops it from
     * [touched] so untouched YAML stays clean.
     */
    fun clearKey(key: String) {
        fields.remove(key)
        bools.remove(key)
        if (hasStoredKey(key)) {
            touched[key] = true
        } else {
            touched.remove(key)
        }
    }

    private fun hasStoredKey(path: String): Boolean {
        val root = stored ?: return false
        val parts = path.split('.')
        val parent = parts.dropLast(1).fold(root as JsonObject?) { at, segment ->
            at?.get(segment) as? JsonObject
        } ?: return false
        return parts.last() in parent
    }

    /**
     * Fields the new protocol does not have are dropped, and its defaults become real values: a
     * switch shown as on has to be on in the saved node too.
     */
    fun switchProtocol(from: ProxyProtocol, to: ProxyProtocol) {
        if (from == to) return
        val serverName = fields["servername"] ?: fields["sni"]
        (fields.keys + bools.keys + touched.keys).filterNot { NodeProtocols.carries(to.wireType, it) }.forEach {
            fields.remove(it)
            bools.remove(it)
            touched.remove(it)
        }
        if (fields["port"].isNullOrBlank() || (stored == null && fields["port"] == from.defaultPort.toString())) {
            fields["port"] = to.defaultPort.toString()
        }

        val original = stored
        if (original != null && ProxyProtocol.fromWire(original.str("type")) == to) {
            // Back to what the node was: nothing is converted, so its own values count again.
            val keptFields = fields.filterKeys { it in touched }
            val keptBools = bools.filterKeys { it in touched }
            fields.clear()
            bools.clear()
            seed(original)
            fields.putAll(keptFields)
            bools.putAll(keptBools)
            touched.remove("type")
            return
        }

        val nameKey = listOf("servername", "sni").firstOrNull { NodeProtocols.carries(to.wireType, it) }
        if (!serverName.isNullOrBlank() && nameKey != null && fields[nameKey].isNullOrBlank()) setField(nameKey, serverName)
        touched["type"] = true
        applyDefaults(to)
    }

    private fun applyDefaults(protocol: ProxyProtocol) {
        for ((key, value) in NodeProtocols.defaultsFor(protocol.wireType)) {
            if (value is Boolean) {
                if (key !in bools) setBool(key, value)
            } else if (fields[key].isNullOrBlank()) {
                setField(key, value.toString())
            }
        }
    }

    private fun clear() {
        fields.clear()
        bools.clear()
        touched.clear()
    }

    private fun seed(obj: JsonObject) {
        for (key in TEXT_KEYS) obj.str(key)?.let { fields[key] = it }
        for (key in BOOL_KEYS) (obj[key] as? JsonPrimitive)?.booleanOrNull?.let { bools[key] = it }
        (obj["reserved"] as? JsonArray)?.let { arr ->
            fields["reserved"] = arr.mapNotNull { (it as? JsonPrimitive)?.content }.joinToString(",")
        }
        for (path in NESTED_KEYS) {
            val parts = path.split('.')
            val parent = parts.dropLast(1).fold(obj as JsonObject?) { at, key -> at?.get(key) as? JsonObject }
            parent?.str(parts.last())?.let { fields[path] = it }
        }
    }

    /** The JSON merge patch for the node and the keys to remove from it. */
    fun patch(isEditing: Boolean, protocol: ProxyProtocol): Pair<JsonObject, List<String>> {
        val root = LinkedHashMap<String, Any>()
        val removed = mutableListOf<String>()

        fun putNested(path: String, value: Any) {
            val parts = path.split('.')
            var cur: MutableMap<String, Any> = root
            for (part in parts.dropLast(1)) {
                @Suppress("UNCHECKED_CAST")
                cur = cur.getOrPut(part) { LinkedHashMap<String, Any>() } as MutableMap<String, Any>
            }
            cur[parts.last()] = value
        }

        fun putText(key: String, value: String) {
            when (key) {
                in INT_KEYS -> putNested(key, value.toIntOrNull() ?: value)
                "reserved" -> value.split(",").mapNotNull { it.trim().toIntOrNull() }
                    .takeIf { it.isNotEmpty() }?.let { putNested(key, it) }

                else -> putNested(key, value)
            }
        }

        if (!isEditing) {
            root["type"] = protocol.wireType
            for ((key, raw) in fields) if (raw.isNotBlank()) putText(key, raw.trim())
            for ((key, value) in bools) putNested(key, value)
        } else {
            for (key in touched.keys) {
                val text = fields[key]?.trim().orEmpty()
                when {
                    key == "type" -> root["type"] = protocol.wireType
                    key in bools -> putNested(key, bools[key] == true)
                    text.isEmpty() -> removed += key
                    else -> putText(key, text)
                }
            }
        }
        return toJsonElement(root) as JsonObject to removed
    }

    private companion object {
        val INT_KEYS = setOf(
            "port", "version", "alterId", "mtu",
            "obfs-opts.version", "plugin-opts.version",
            "idle-session-check-interval", "idle-session-timeout", "min-idle-session",
        )
        val BOOL_KEYS = listOf(
            "udp", "tls", "tfo", "reuse", "disable-reuse",
            "skip-cert-verify", "remote-dns-resolve",
        )
        val TEXT_KEYS = listOf(
            "name", "server", "port", "psk", "version", "mode", "userkey",
            "uuid", "servername", "flow", "network", "client-fingerprint",
            "password", "sni", "obfs", "obfs-password", "up", "down", "ports",
            "cipher", "plugin", "alterId", "congestion-controller", "udp-relay-mode",
            "ip", "ipv6", "private-key", "public-key", "mtu", "username",
            "ip-version", "dialer-proxy",
            "idle-session-check-interval", "idle-session-timeout", "min-idle-session", "client-metadata",
        )
        val NESTED_KEYS = listOf(
            "obfs-opts.mode", "obfs-opts.host", "obfs-opts.password", "obfs-opts.version",
            "reality-opts.public-key", "reality-opts.short-id",
            "ws-opts.path", "ws-opts.headers.Host",
            "grpc-opts.grpc-service-name",
            "xhttp-opts.host", "xhttp-opts.path", "xhttp-opts.mode",
            "plugin-opts.mode", "plugin-opts.host", "plugin-opts.password", "plugin-opts.version",
        )
    }
}

internal fun snellVersionOf(versionRaw: String?): Int =
    versionRaw?.trim()?.toIntOrNull() ?: 5

internal fun isSnellReuseSupported(versionRaw: String?): Boolean =
    snellVersionOf(versionRaw) in setOf(2, 4, 5, 6)

internal fun isSnellUdpSupported(versionRaw: String?): Boolean =
    snellVersionOf(versionRaw) in setOf(3, 4, 5, 6)

internal fun supportsTfo(protocol: ProxyProtocol): Boolean = when (protocol) {
    ProxyProtocol.HYSTERIA2,
    ProxyProtocol.TUIC,
    ProxyProtocol.WIREGUARD,
    -> false
    else -> true
}

internal fun tfoSubtitle(dialerProxy: String?): String =
    if (!dialerProxy.isNullOrBlank()) {
        "当前通过跳板代理连接，TFO 仅对直连服务器的 TCP 连接生效"
    } else {
        "在支持的服务器与内核上减少 TCP 建连延迟；若遇网络丢包请关闭"
    }

private fun toJsonElement(v: Any?): JsonElement = when (v) {
    is Boolean -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is List<*> -> JsonArray(v.map(::toJsonElement))
    is Map<*, *> -> JsonObject(v.entries.associate { (key, item) -> key.toString() to toJsonElement(item) })
    else -> JsonPrimitive(v.toString())
}

internal fun JsonObject.str(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()?.takeIf { it != "null" }
