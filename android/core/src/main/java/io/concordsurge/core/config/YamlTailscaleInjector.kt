package io.concordsurge.core.config

import io.concordsurge.shared.model.ControllerConfig
import io.concordsurge.shared.model.TailscaleConfig
import java.net.URI

/**
 * Validates app-owned [TailscaleConfig] and injects `mesh.tailscale` into the effective YAML
 * passed to Concord's `config.apply` without mutating the user's saved subscription profile.
 */
object YamlTailscaleInjector {

    const val PEERAPI_PORT = 1
    const val BUILTIN_POLICY_NAME = "TAILSCALE"

    fun validate(config: TailscaleConfig) {
        val url = config.controlUrl.trim()
        if (url.isNotEmpty()) {
            val uri = runCatching { URI(url) }.getOrNull()
            val scheme = uri?.scheme?.lowercase()
            require(scheme == "http" || scheme == "https") {
                "控制服务器地址必须以 http:// 或 https:// 开头"
            }
            require(!uri.host.isNullOrBlank()) {
                "控制服务器地址缺少有效的主机名：$url"
            }
        }
        require(!config.dialerProxy.trim().equals(BUILTIN_POLICY_NAME, ignoreCase = true)) {
            "Tailscale 出口代理不能设置为 TAILSCALE 自身"
        }
        config.inboundTcpPorts.forEach { port ->
            require(port in 1..65535) { "TCP 入站端口无效：$port（需在 1–65535 之间）" }
            require(port != PEERAPI_PORT) { "TCP 端口 1 由 Tailscale PeerAPI 保留，不能用于入站转发" }
        }
        config.inboundUdpPorts.forEach { port ->
            require(port in 1..65535) { "UDP 入站端口无效：$port（需在 1–65535 之间）" }
        }
    }

    /**
     * Computes the effective TCP/UDP inbound ports for `ApplySetup.tailscaleInbound`.
     * Automatically includes the MCP/CLI controller TCP port when the controller is listening
     * on `0.0.0.0` and [TailscaleConfig.exposeControllerPort] is enabled.
     */
    fun effectiveInboundPorts(
        tailscale: TailscaleConfig,
        controller: ControllerConfig,
    ): EffectiveInboundPorts {
        if (!tailscale.enable) {
            return EffectiveInboundPorts(emptyList(), emptyList(), controllerExposed = false)
        }
        val exposeController = tailscale.exposeControllerPort &&
            controller.enabled &&
            controller.isLan &&
            controller.port in 2..65535
        val tcp = buildSet {
            addAll(tailscale.inboundTcpPorts.filter { it in 2..65535 })
            if (exposeController) add(controller.port)
        }.sorted()
        val udp = tailscale.inboundUdpPorts.filter { it in 1..65535 }.distinct().sorted()
        return EffectiveInboundPorts(
            tcp = tcp,
            udp = udp,
            controllerExposed = exposeController,
        )
    }

    data class EffectiveInboundPorts(
        val tcp: List<Int>,
        val udp: List<Int>,
        val controllerExposed: Boolean,
    )

    /**
     * Injects `mesh.tailscale` into [yaml] for Concord's effective runtime config.
     * When [config.enable] is false, returns [yaml] unchanged so profiles with manual `mesh:` still work.
     *
     * Fast-path: when no custom `dialerProxy` requires profile validation and [yaml] has no top-level
     * `mesh:` section, appends the `mesh:` block directly without invoking SnakeYAML.
     */
    fun applyOverlay(yaml: String, config: TailscaleConfig): String {
        if (!config.enable) return yaml
        val dialer = config.dialerProxy.trim()
        val needsProfileDialerCheck = dialer.isNotEmpty() && !dialer.equals("DIRECT", ignoreCase = true)
        if (!needsProfileDialerCheck && canAppendTopLevelSectionWithoutParsing(yaml, "mesh")) {
            val block = LosslessYamlNodeEditor.dumpSection(
                "mesh",
                linkedMapOf("tailscale" to buildTailscaleMap(config, dialerProxy = null)),
            )
            return appendTopLevelBlock(yaml, block)
        }
        val root = try {
            LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        } catch (_: YamlParseException) {
            return yaml
        }
        return applyOverlay(yaml, config, root)
    }

    /** Same as [applyOverlay], reusing an already-parsed [parsedRoot] to avoid a redundant YAML parse. */
    fun applyOverlay(yaml: String, config: TailscaleConfig, parsedRoot: Map<String, Any?>): String {
        if (!config.enable) return yaml
        val meshMap = LinkedHashMap<String, Any?>()
        (parsedRoot["mesh"] as? Map<*, *>)?.forEach { (k, v) ->
            if (k != null) meshMap[k.toString()] = v
        }

        val dialer = config.dialerProxy.trim()
        val resolvedDialer = dialer.takeIf {
            it.isNotEmpty() && !it.equals("DIRECT", ignoreCase = true) && isTargetDefinedInProfile(parsedRoot, it)
        }
        meshMap["tailscale"] = buildTailscaleMap(config, dialerProxy = resolvedDialer)
        val blockLines = LosslessYamlNodeEditor.dumpSection("mesh", meshMap).split("\n")
        return replaceTopLevelSectionSafe(yaml, "mesh", blockLines, parsedRoot)
    }

    private fun buildTailscaleMap(config: TailscaleConfig, dialerProxy: String?): LinkedHashMap<String, Any?> {
        val tsMap = LinkedHashMap<String, Any?>()
        tsMap["enable"] = true
        tsMap["state-dir"] = "tailscale"
        config.hostname.trim().takeIf { it.isNotEmpty() }?.let { tsMap["hostname"] = it }
        config.authKey.trim().takeIf { it.isNotEmpty() }?.let { tsMap["auth-key"] = it }
        config.controlUrl.trim().takeIf { it.isNotEmpty() }?.let { tsMap["control-url"] = it }
        if (config.ephemeral) tsMap["ephemeral"] = true
        if (config.acceptRoutes) tsMap["accept-routes"] = true
        config.exitNode.trim().takeIf { it.isNotEmpty() }?.let { tsMap["exit-node"] = it }
        if (config.exitNodeAllowLanAccess) tsMap["exit-node-allow-lan-access"] = true
        if (dialerProxy != null) tsMap["dialer-proxy"] = dialerProxy
        return tsMap
    }

    /** Prevents switching to a profile that lacks the previously selected dialer-proxy from breaking config.apply. */
    private fun isTargetDefinedInProfile(root: Map<String, Any?>, name: String): Boolean {
        val proxies = root["proxies"] as? List<*>
        if (proxies?.any { (it as? Map<*, *>)?.get("name")?.toString() == name } == true) return true
        val groups = root["proxy-groups"] as? List<*>
        if (groups?.any { (it as? Map<*, *>)?.get("name")?.toString() == name } == true) return true
        return false
    }
}
