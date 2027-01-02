package io.concordsurge.core.config

import java.net.InetAddress
import java.net.ServerSocket

/**
 * Injects a loopback-only, unauthenticated internal HTTP proxy listener into the effective
 * runtime YAML passed to Concord's `config.apply`, without modifying the user's saved profile.
 *
 * Because [io.concordsurge.core.service.ConcordVpnService] excludes its own package from the
 * Android VPN TUN to avoid routing loops, in-process downloads (MITM modules, subscriptions,
 * app updates) would otherwise bypass the VPN and hit direct ISP resets on blocked hosts such
 * as GitHub. Routing those requests through this loopback listener sends them through Concord's
 * rule & proxy engine even when the user's profile defines no `mixed-port` / `port` / `socks-port`.
 */
object YamlInternalProxyInjector {

    const val INTERNAL_HTTP_LISTENER_NAME = "__concord_internal_http"

    /** Picks an available ephemeral TCP port bound on 127.0.0.1. */
    fun pickFreeLoopbackPort(): Int =
        runCatching {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        }.getOrDefault(0)

    /**
     * Overlays [INTERNAL_HTTP_LISTENER_NAME] into `listeners:` in [yaml].
     * Leaves the YAML untouched if [port] is invalid or [yaml] fails to parse.
     *
     * Fast-path: when [yaml] is a plain block mapping with no top-level `listeners:` section,
     * appends the internal listener block directly without invoking SnakeYAML.
     */
    fun applyOverlay(yaml: String, port: Int): String {
        if (port !in 1..65535) return yaml
        if (canAppendTopLevelSectionWithoutParsing(yaml, "listeners")) {
            return appendTopLevelBlock(yaml, internalListenerBlock(port))
        }
        val root = try {
            LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        } catch (_: YamlParseException) {
            return yaml
        }
        return applyOverlay(yaml, port, root)
    }

    /** Same as [applyOverlay], reusing an already-parsed [parsedRoot] to avoid a redundant YAML parse. */
    fun applyOverlay(yaml: String, port: Int, parsedRoot: Map<String, Any?>): String {
        if (port !in 1..65535) return yaml
        val existing = when (val raw = parsedRoot["listeners"]) {
            null -> emptyList<Any?>()
            is List<*> -> raw
            else -> return yaml
        }

        val merged = mutableListOf<Any?>()
        for (item in existing) {
            val map = item as? Map<*, *>
            if (map?.get("name")?.toString() == INTERNAL_HTTP_LISTENER_NAME) continue
            merged += item
        }
        merged += linkedMapOf<String, Any?>(
            "name" to INTERNAL_HTTP_LISTENER_NAME,
            "type" to "http",
            "listen" to "127.0.0.1",
            "port" to port,
            "users" to emptyList<Any>(),
        )

        val blockLines = LosslessYamlNodeEditor.dumpSection("listeners", merged).split("\n")
        return replaceTopLevelSectionSafe(yaml, "listeners", blockLines, parsedRoot)
    }

    private fun internalListenerBlock(port: Int): String =
        "listeners:\n" +
            "  - name: $INTERNAL_HTTP_LISTENER_NAME\n" +
            "    type: http\n" +
            "    listen: 127.0.0.1\n" +
            "    port: $port\n" +
            "    users: []"
}
