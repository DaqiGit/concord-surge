package io.concordsurge.core.config

/** What the fields of a node mean per protocol, as far as switching between protocols needs it. */
object NodeProtocols {

    private val COMMON = setOf(
        "name", "type", "server", "port", "udp", "tfo", "mptcp",
        "interface-name", "routing-mark", "ip-version", "dialer-proxy",
    )
    private val TLS = setOf(
        "alpn", "skip-cert-verify", "fingerprint", "name-cert-verify", "client-fingerprint", "ech-opts",
    )
    private val STREAM_TLS = TLS + setOf("reality-opts", "shadow-tls-opts", "jls-opts")
    private val TRANSPORT = setOf(
        "network", "ws-opts", "grpc-opts", "h2-opts", "http-opts", "xhttp-opts", "smux",
    )
    private val PACKETS = setOf("packet-addr", "xudp", "packet-encoding")

    /**
     * The fields worth keeping when a node becomes one of [type]. Names that mean something else
     * per protocol (`version`, `cipher`, `private-key`, `ip`, `obfs`, `mode`) are left out on
     * purpose: a Snell version or a WireGuard key must not reach a VLESS node.
     */
    private val CARRIED: Map<String, Set<String>> = mapOf(
        "snell" to setOf("psk", "client-fingerprint", "reuse"),
        "vless" to STREAM_TLS + TRANSPORT + PACKETS + setOf("uuid", "tls", "servername"),
        "vmess" to STREAM_TLS + TRANSPORT + PACKETS + setOf("uuid", "tls", "servername"),
        "trojan" to STREAM_TLS + TRANSPORT + setOf("password", "sni"),
        "anytls" to TLS + setOf(
            "password", "sni", "jls-opts", "shadow-tls-opts", "client-metadata",
            "idle-session-check-interval", "idle-session-timeout", "min-idle-session", "disable-reuse",
        ),
        "hysteria2" to TLS + setOf("password", "sni", "up", "down", "ports", "hop-interval"),
        "tuic" to TLS + setOf("uuid", "password", "sni"),
        "ss" to setOf("password", "client-fingerprint", "smux"),
        "wireguard" to setOf("mtu"),
        "naive" to TLS - "alpn" + setOf("username", "password", "sni"),
        "http" to TLS + setOf("username", "password", "sni", "tls", "headers"),
        "socks5" to TLS + setOf("username", "password", "tls"),
    ).mapValues { (_, own) -> own + COMMON }

    /** Written out as soon as the protocol is chosen, so that a switch shown as on is on. */
    private val DEFAULTS: Map<String, Map<String, Any>> = mapOf(
        "snell" to mapOf("version" to 5, "udp" to true),
        "vless" to mapOf("tls" to true, "udp" to true, "network" to "tcp"),
        "vmess" to mapOf("alterId" to 0, "cipher" to "auto", "tls" to false, "udp" to true, "network" to "tcp"),
        "trojan" to mapOf("udp" to true, "network" to "tcp"),
        "anytls" to mapOf("udp" to true),
        "hysteria2" to mapOf("skip-cert-verify" to false),
        "tuic" to mapOf("congestion-controller" to "bbr", "udp-relay-mode" to "native"),
        "ss" to mapOf("cipher" to "2022-blake3-aes-128-gcm", "udp" to true),
        "wireguard" to mapOf("udp" to true, "remote-dns-resolve" to true),
        "naive" to emptyMap(),
        "http" to mapOf("tls" to false),
        "socks5" to mapOf("tls" to false, "udp" to true),
    )

    fun defaultsFor(type: String): Map<String, Any> = DEFAULTS[canonical(type)].orEmpty()

    /** Whether [key], possibly dotted, survives a switch to [type]. Unknown types keep everything. */
    fun carries(type: String, key: String): Boolean {
        val allowed = CARRIED[canonical(type)] ?: return true
        return canonical(key.substringBefore('.')) in allowed
    }

    /** Drops what [newType] has no use for. The server name goes along under its new key. */
    fun switchType(node: MutableMap<String, Any?>, newType: String) {
        val serverName = node["servername"] ?: node["sni"]
        node.keys.filterNot { carries(newType, it) }.forEach(node::remove)
        val nameKey = listOf("servername", "sni").firstOrNull { it in CARRIED[canonical(newType)].orEmpty() }
        if (serverName != null && nameKey != null) node.putIfAbsent(nameKey, serverName)
        node["type"] = newType
        for ((key, value) in defaultsFor(newType)) node.putIfAbsent(key, value)
    }

    private fun canonical(key: String): String = key.trim().lowercase().replace('_', '-')
}
