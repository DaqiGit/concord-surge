package io.concordsurge.core.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI

class SocketAddressParserTest {

    @Test
    fun parsesIpv4SocketAddresses() {
        val cases = listOf(
            "172.19.0.1:54321" to Pair("172.19.0.1", 54321),
            "93.184.216.34:443" to Pair("93.184.216.34", 443),
            "0.0.0.0:0" to Pair("0.0.0.0", 0),
            "255.255.255.255:65535" to Pair("255.255.255.255", 65535),
            "127.0.0.1:80" to Pair("127.0.0.1", 80),
        )
        for ((input, expected) in cases) {
            val parsed = SocketAddressParser.parse(input)
            assertTrue("Expected Inet4Address for $input", parsed.address is Inet4Address)
            assertEquals(expected.first, parsed.address.hostAddress)
            assertEquals(expected.second, parsed.port)
        }
    }

    @Test
    fun parsesIpv6AndMappedAndScopedSocketAddresses() {
        val loopback = SocketAddressParser.parse("[::1]:8080")
        assertTrue(loopback.address is Inet6Address)
        assertEquals(InetAddress.getByName("::1"), loopback.address)
        assertEquals(8080, loopback.port)

        val unspecified = SocketAddressParser.parse("[::]:80")
        assertEquals(InetAddress.getByName("::"), unspecified.address)
        assertEquals(80, unspecified.port)

        val compressed = SocketAddressParser.parse("[2001:db8::1]:443")
        assertEquals(InetAddress.getByName("2001:db8::1"), compressed.address)
        assertEquals(443, compressed.port)

        val trailingCompressed = SocketAddressParser.parse("[fe80::]:53")
        assertEquals(InetAddress.getByName("fe80::"), trailingCompressed.address)
        assertEquals(53, trailingCompressed.port)

        val full = SocketAddressParser.parse("[2001:0db8:85a3:0000:0000:8a2e:0370:7334]:8443")
        assertEquals(InetAddress.getByName("2001:db8:85a3::8a2e:370:7334"), full.address)
        assertEquals(8443, full.port)

        val upperHex = SocketAddressParser.parse("[2001:DB8::ABCD]:9000")
        assertEquals(InetAddress.getByName("2001:db8::abcd"), upperHex.address)
        assertEquals(9000, upperHex.port)

        val mapped = SocketAddressParser.parse("[::ffff:192.0.2.1]:443")
        assertEquals(InetAddress.getByName("::ffff:192.0.2.1"), mapped.address)
        assertEquals(443, mapped.port)

        val longMapped = SocketAddressParser.parse("[0:0:0:0:0:ffff:192.168.1.1]:80")
        assertEquals(InetAddress.getByName("::ffff:192.168.1.1"), longMapped.address)
        assertEquals(80, longMapped.port)

        val embedded = SocketAddressParser.parse("[2001:db8:1:2:3:4:192.0.2.1]:443")
        assertEquals(InetAddress.getByName("2001:db8:1:2:3:4:c000:0201"), embedded.address)
        assertEquals(443, embedded.port)

        val scopedIface = SocketAddressParser.parse("[fe80::1%wlan0]:53")
        assertEquals(InetAddress.getByName("fe80::1"), scopedIface.address)
        assertEquals(53, scopedIface.port)

        val scopedPercentEncoded = SocketAddressParser.parse("[fe80::1%25wlan0]:53")
        assertEquals(InetAddress.getByName("fe80::1"), scopedPercentEncoded.address)
        assertEquals(53, scopedPercentEncoded.port)

        val scopedNumeric = SocketAddressParser.parse("[fe80::1%12]:53")
        assertTrue(scopedNumeric.address is Inet6Address)
        assertEquals(12, (scopedNumeric.address as Inet6Address).scopeId)
        assertEquals(53, scopedNumeric.port)
    }

    @Test
    fun rejectsMalformedSocketAddresses() {
        val invalid = listOf(
            "",
            "1.2.3.4",
            "1.2.3.4:",
            "1.2.3.4:-1",
            "1.2.3.4:65536",
            "1.2.3.4:abc",
            "256.0.0.1:80",
            "01.2.3.4:80",
            "1.2.3:80",
            "1.2.3.4.5:80",
            "1..2.3:80",
            "example.com:443",
            "[::1:80",
            "[::1]80",
            "[::1]:",
            "[::1]:70000",
            "[]:80",
            "[:1]:80",
            "[2001:db8:]:80",
            "[2001::db8::1]:443",
            "[:::1]:80",
            "[2001:::1]:80",
            "[1:2:3:4:5:6:7:8:9]:80",
            "[1:2:3:4:5:6:7:8::]:80",
            "[1:2:3:4:5:6:7::8]:80",
            "[2001:db8]:80",
            "[2001:db800::1]:80",
            "[::ffff:999.1.1.1]:80",
            "[::ffff:1a.2.3.4]:80",
            "[fe80::1%]:53",
        )
        for (bad in invalid) {
            try {
                SocketAddressParser.parse(bad)
                fail("Expected IllegalArgumentException for '$bad'")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun benchmarkNumericParserVsLegacyUriParser() {
        val samples = arrayOf(
            "172.19.0.1:54321",
            "93.184.216.34:443",
            "1.1.1.1:53",
            "10.0.0.2:12345",
            "[::1]:8080",
            "[2001:db8::1]:443",
            "[2001:db8:85a3::8a2e:370:7334]:8443",
            "[::ffff:192.0.2.1]:443",
        )
        val iterations = 50_000

        fun legacyParse(address: String): InetSocketAddress {
            val uri = URI("tcp://$address")
            val host = requireNotNull(uri.host)
            require(uri.port >= 0)
            return InetSocketAddress(InetAddress.getByName(host), uri.port)
        }

        // Verify parity on every sample first.
        for (s in samples) {
            val fast = SocketAddressParser.parse(s)
            val legacy = legacyParse(s)
            assertEquals("Address mismatch for $s", legacy.address, fast.address)
            assertEquals("Port mismatch for $s", legacy.port, fast.port)
        }

        // Warmup JIT
        var sink = 0
        repeat(5_000) { idx ->
            val s = samples[idx % samples.size]
            sink += legacyParse(s).port
            sink += SocketAddressParser.parse(s).port
        }

        val legacyStart = System.nanoTime()
        repeat(iterations) { idx ->
            sink += legacyParse(samples[idx % samples.size]).port
        }
        val legacyNs = System.nanoTime() - legacyStart

        val fastStart = System.nanoTime()
        repeat(iterations) { idx ->
            sink += SocketAddressParser.parse(samples[idx % samples.size]).port
        }
        val fastNs = System.nanoTime() - fastStart

        val speedup = legacyNs.toDouble() / fastNs.coerceAtLeast(1L).toDouble()
        println(
            "=== SOCKET_ADDRESS_PARSER_BENCHMARK ===\n" +
                "iterations=%d legacy_ms=%.2f fast_ms=%.2f speedup=%.2fx sink=%d\n"
                    .format(iterations, legacyNs / 1_000_000.0, fastNs / 1_000_000.0, speedup, sink) +
                "=======================================",
        )
        assertTrue("Expected numeric parser to be faster than URI+getByName (>=2.0x), got %.2fx".format(speedup), speedup >= 2.0)
    }
}
