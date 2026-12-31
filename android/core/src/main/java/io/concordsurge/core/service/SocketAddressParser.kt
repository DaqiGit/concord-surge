package io.concordsurge.core.service

import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * Lightweight parser for numeric `host:port` and `[ipv6]:port` socket endpoints without `URI`
 * allocation or DNS resolution.
 */
internal object SocketAddressParser {

    fun parseHostPort(address: String): Pair<String, Int> {
        val trimmed = address.trim()
        require(trimmed.isNotEmpty()) { "Missing host in $address" }

        val host: String
        val portStart: Int
        if (trimmed[0] == '[') {
            val closeBracket = trimmed.indexOf(']')
            require(closeBracket > 1) { "Invalid IPv6 host in $address" }
            require(closeBracket + 1 < trimmed.length && trimmed[closeBracket + 1] == ':') {
                "Missing port in $address"
            }
            host = trimmed.substring(1, closeBracket)
            portStart = closeBracket + 2
        } else {
            val colon = trimmed.lastIndexOf(':')
            require(colon > 0) { "Missing host or port in $address" }
            // Unbracketed IPv6 has multiple colons and is ambiguous.
            require(trimmed.indexOf(':') == colon) { "Unbracketed IPv6 address in $address" }
            host = trimmed.substring(0, colon)
            portStart = colon + 1
        }

        val port = parsePort(trimmed, portStart, address)
        return host to port
    }

    fun parse(
        address: String,
        addressResolver: (String) -> InetAddress,
    ): InetSocketAddress {
        val (host, port) = parseHostPort(address)
        return InetSocketAddress(addressResolver(host), port)
    }

    private fun parsePort(source: String, start: Int, original: String): Int {
        val len = source.length
        require(start < len && len - start <= 5) { "Invalid port in $original" }
        var port = 0
        for (i in start until len) {
            val c = source[i]
            if (c !in '0'..'9') {
                throw IllegalArgumentException("Invalid port in $original")
            }
            port = port * 10 + (c.code - '0'.code)
        }
        require(port in 0..65535) { "Port out of range in $original" }
        return port
    }
}
