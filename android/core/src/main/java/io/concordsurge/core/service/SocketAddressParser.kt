package io.concordsurge.core.service

import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * Zero-URI, zero-DNS numeric `"host:port"` parser for Concord's `resolve_uid` hot path.
 *
 * Accepts IPv4 (`172.19.0.1:54321`) and bracketed IPv6 (`[::1]:8080`, `[2001:db8::1]:443`,
 * `[::ffff:192.0.2.1]:443`, `[fe80::1%wlan0]:53`, `[fe80::1%12]:53`), constructing numeric
 * [InetAddress] instances via [InetAddress.getByAddress] so `InetAddress.getByName` and
 * `java.net.URI` are never invoked on the packet/connection path.
 */
internal object SocketAddressParser {

    fun parse(address: String): InetSocketAddress {
        val len = address.length
        if (len < 3) throw IllegalArgumentException("Invalid socket address: $address")
        return if (address[0] == '[') {
            parseBracketedIpv6(address, len)
        } else {
            parseIpv4(address, len)
        }
    }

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

        val port = parsePort(trimmed, portStart, trimmed.length)
        return host to port
    }

    fun parse(
        address: String,
        addressResolver: (String) -> InetAddress,
    ): InetSocketAddress {
        val (host, port) = parseHostPort(address)
        return InetSocketAddress(addressResolver(host), port)
    }

    private fun parseIpv4(address: String, len: Int): InetSocketAddress {
        val bytes = ByteArray(4)
        var i = 0
        for (octetIdx in 0 until 4) {
            if (i >= len) throw IllegalArgumentException("Truncated IPv4 address: $address")
            val first = address[i]
            if (first !in '0'..'9') throw IllegalArgumentException("Invalid IPv4 digit in: $address")
            var value = first.code - '0'.code
            i++
            var digits = 1
            while (i < len) {
                val c = address[i]
                if (c !in '0'..'9') break
                if (first == '0') throw IllegalArgumentException("Leading zero in IPv4 octet: $address")
                digits++
                if (digits > 3) throw IllegalArgumentException("IPv4 octet too long: $address")
                value = value * 10 + (c.code - '0'.code)
                if (value > 255) throw IllegalArgumentException("IPv4 octet out of range: $address")
                i++
            }
            bytes[octetIdx] = value.toByte()
            val expectedSep = if (octetIdx < 3) '.' else ':'
            if (i >= len || address[i] != expectedSep) {
                throw IllegalArgumentException("Expected '$expectedSep' in IPv4 socket address: $address")
            }
            i++
        }
        val port = parsePort(address, i, len)
        return InetSocketAddress(InetAddress.getByAddress(null, bytes), port)
    }

    private fun parseBracketedIpv6(address: String, len: Int): InetSocketAddress {
        val closeIdx = address.indexOf(']', startIndex = 1)
        if (closeIdx <= 1 || closeIdx + 2 > len || address[closeIdx + 1] != ':') {
            throw IllegalArgumentException("Invalid bracketed IPv6 socket address: $address")
        }
        val port = parsePort(address, closeIdx + 2, len)

        var zoneIdx = -1
        for (k in 1 until closeIdx) {
            if (address[k] == '%') {
                zoneIdx = k
                break
            }
        }
        val ipEnd = if (zoneIdx >= 0) zoneIdx else closeIdx
        if (ipEnd <= 1) throw IllegalArgumentException("Empty IPv6 host: $address")

        val bytes = parseIpv6Bytes(address, 1, ipEnd)
        val numericScopeId = if (zoneIdx >= 0) parseOptionalNumericScopeId(address, zoneIdx + 1, closeIdx) else null
        val inet = if (numericScopeId != null) {
            Inet6Address.getByAddress(null, bytes, numericScopeId)
        } else {
            InetAddress.getByAddress(null, bytes)
        }
        return InetSocketAddress(inet, port)
    }

    private fun parseIpv6Bytes(address: String, start: Int, end: Int): ByteArray {
        val bytes = ByteArray(16)
        var pos = 0
        var compressPos = -1
        var i = start

        // Handle leading "::"
        if (address[i] == ':') {
            if (i + 1 >= end || address[i + 1] != ':') {
                throw IllegalArgumentException("Invalid leading colon in IPv6 address: $address")
            }
            compressPos = 0
            i += 2
            if (i == end) return bytes // "::"
        }

        while (i < end) {
            val groupStart = i
            var value = 0
            var digits = 0
            while (i < end) {
                val digit = hexDigit(address[i])
                if (digit < 0) break
                digits++
                if (digits > 4) throw IllegalArgumentException("IPv6 hextet too long: $address")
                value = (value shl 4) or digit
                i++
            }

            // Dotted IPv4 tail (e.g. ::ffff:192.0.2.1)
            if (i < end && address[i] == '.') {
                if (pos > 12) throw IllegalArgumentException("IPv6 with IPv4 tail exceeds 16 bytes: $address")
                parseIpv4TailInto(address, groupStart, end, bytes, pos)
                pos += 4
                i = end
                break
            }

            if (digits == 0) throw IllegalArgumentException("Empty IPv6 hextet: $address")
            if (pos + 2 > 16) throw IllegalArgumentException("Too many IPv6 groups: $address")
            bytes[pos++] = (value ushr 8).toByte()
            bytes[pos++] = (value and 0xFF).toByte()

            if (i == end) break
            if (address[i] != ':') throw IllegalArgumentException("Unexpected char in IPv6 address: $address")
            i++
            if (i == end) throw IllegalArgumentException("Trailing single colon in IPv6 address: $address")
            if (address[i] == ':') {
                if (compressPos >= 0) throw IllegalArgumentException("Multiple '::' in IPv6 address: $address")
                compressPos = pos
                i++
                if (i == end) break
            }
        }

        if (compressPos >= 0) {
            // RFC 4291: "::" must compress at least one 16-bit group (16 bytes already filled is invalid).
            if (pos >= 16) throw IllegalArgumentException("Too many groups with '::' in IPv6 address: $address")
            val suffixLen = pos - compressPos
            val shift = 16 - pos
            for (k in suffixLen - 1 downTo 0) {
                bytes[compressPos + shift + k] = bytes[compressPos + k]
            }
            for (k in compressPos until compressPos + shift) {
                bytes[k] = 0
            }
        } else if (pos != 16) {
            throw IllegalArgumentException("Incomplete IPv6 address: $address")
        }

        return bytes
    }

    private fun parseIpv4TailInto(address: String, start: Int, end: Int, dst: ByteArray, dstOffset: Int) {
        var i = start
        for (octetIdx in 0 until 4) {
            if (i >= end) throw IllegalArgumentException("Truncated IPv4 tail in IPv6 address: $address")
            val first = address[i]
            if (first !in '0'..'9') throw IllegalArgumentException("Invalid IPv4 tail digit in IPv6: $address")
            var value = first.code - '0'.code
            i++
            var digits = 1
            while (i < end) {
                val c = address[i]
                if (c !in '0'..'9') break
                if (first == '0') throw IllegalArgumentException("Leading zero in IPv4 tail: $address")
                digits++
                if (digits > 3) throw IllegalArgumentException("IPv4 tail octet too long: $address")
                value = value * 10 + (c.code - '0'.code)
                if (value > 255) throw IllegalArgumentException("IPv4 tail octet out of range: $address")
                i++
            }
            dst[dstOffset + octetIdx] = value.toByte()
            if (octetIdx < 3) {
                if (i >= end || address[i] != '.') {
                    throw IllegalArgumentException("Expected '.' in IPv4 tail: $address")
                }
                i++
            } else if (i != end) {
                throw IllegalArgumentException("Trailing chars after IPv4 tail: $address")
            }
        }
    }

    private fun parseOptionalNumericScopeId(address: String, start: Int, end: Int): Int? {
        if (start >= end) throw IllegalArgumentException("Empty IPv6 zone id: $address")
        var value = 0L
        for (i in start until end) {
            val c = address[i]
            if (c !in '0'..'9') return null
            value = value * 10L + (c.code - '0'.code)
            if (value > Int.MAX_VALUE) return null
        }
        return value.toInt()
    }

    private fun parsePort(address: String, start: Int, end: Int): Int {
        if (start >= end || end - start > 5) {
            throw IllegalArgumentException("Invalid port in socket address: $address")
        }
        var port = 0
        for (i in start until end) {
            val c = address[i]
            if (c !in '0'..'9') throw IllegalArgumentException("Non-numeric port in socket address: $address")
            port = port * 10 + (c.code - '0'.code)
        }
        if (port !in 0..65535) throw IllegalArgumentException("Port out of range in socket address: $address")
        return port
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c.code - '0'.code
        in 'a'..'f' -> c.code - 'a'.code + 10
        in 'A'..'F' -> c.code - 'A'.code + 10
        else -> -1
    }
}
