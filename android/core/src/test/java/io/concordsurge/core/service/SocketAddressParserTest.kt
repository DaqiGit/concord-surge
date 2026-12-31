package io.concordsurge.core.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.URI

class SocketAddressParserTest {

    @Test
    fun parsesIpv4AndIpv6NumericEndpoints() {
        assertEquals("127.0.0.1" to 8080, SocketAddressParser.parseHostPort("127.0.0.1:8080"))
        assertEquals("172.19.0.1" to 0, SocketAddressParser.parseHostPort("172.19.0.1:0"))
        assertEquals("93.184.216.34" to 65535, SocketAddressParser.parseHostPort("93.184.216.34:65535"))
        assertEquals("::1" to 443, SocketAddressParser.parseHostPort("[::1]:443"))
        assertEquals("2001:db8::1" to 8443, SocketAddressParser.parseHostPort("[2001:db8::1]:8443"))
        assertEquals("fe80::1%wlan0" to 53, SocketAddressParser.parseHostPort("[fe80::1%wlan0]:53"))

        val sock4 = SocketAddressParser.parse("127.0.0.1:443") { InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) }
        assertEquals(443, sock4.port)
        assertEquals("127.0.0.1", sock4.address.hostAddress)

        val sock6 = SocketAddressParser.parse("[::1]:8443") {
            InetAddress.getByAddress(ByteArray(16).apply { this[15] = 1 })
        }
        assertEquals(8443, sock6.port)
    }

    @Test
    fun rejectsMalformedAddresses() {
        val invalid = listOf(
            "",
            "   ",
            "1.2.3.4",
            "1.2.3.4:",
            "1.2.3.4:-1",
            "1.2.3.4:65536",
            "1.2.3.4:abc",
            ":443",
            "[::1]",
            "[::1]443",
            "[]:443",
            "2001:db8::1:443",
        )
        for (input in invalid) {
            val failed = runCatching { SocketAddressParser.parseHostPort(input) }.isFailure
            assertTrue("Expected failure for '$input'", failed)
        }
    }

    @Test
    fun benchmarkLightweightParserVsUri() {
        val samples = listOf("172.19.0.1:54321", "93.184.216.34:443", "[2001:db8::1]:8443", "[::1]:53")
        repeat(2_000) { idx ->
            val s = samples[idx and 3]
            SocketAddressParser.parseHostPort(s)
            URI("tcp://$s")
        }

        val uriStart = System.nanoTime()
        var uriPorts = 0
        repeat(50_000) { idx ->
            val u = URI("tcp://${samples[idx and 3]}")
            uriPorts += u.port
        }
        val uriMs = (System.nanoTime() - uriStart) / 1_000_000.0

        val fastStart = System.nanoTime()
        var fastPorts = 0
        repeat(50_000) { idx ->
            fastPorts += SocketAddressParser.parseHostPort(samples[idx and 3]).second
        }
        val fastMs = (System.nanoTime() - fastStart) / 1_000_000.0

        println("=== SOCKET_PARSER_BENCHMARK ===")
        println("uri_50k_ms=%.2f fast_50k_ms=%.2f".format(uriMs, fastMs))
        println("===============================")

        assertEquals(uriPorts, fastPorts)
        assertTrue("Lightweight parser (${fastMs}ms) should be faster than URI (${uriMs}ms)", fastMs < uriMs)
    }
}
