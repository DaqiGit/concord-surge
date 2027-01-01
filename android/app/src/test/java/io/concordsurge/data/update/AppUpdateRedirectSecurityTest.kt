package io.concordsurge.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class AppUpdateRedirectSecurityTest {

    @Test
    fun bearerTokenStrippedOnSchemeDowngradeCrossHostAndCrossPort() {
        val origin = URL("https://releases.example.com/latest.json")
        // Exact same origin (default 443 == explicit 443) keeps token.
        assertTrue(AppUpdateManager.shouldAttachBearerToken(origin, URL("https://releases.example.com/v2/latest.json")))
        assertTrue(AppUpdateManager.shouldAttachBearerToken(origin, URL("https://RELEASES.EXAMPLE.COM:443/v2/latest.json")))

        // Same host but downgraded to HTTP MUST NOT carry Bearer token.
        assertFalse(AppUpdateManager.shouldAttachBearerToken(origin, URL("http://releases.example.com/latest.json")))
        assertFalse(AppUpdateManager.shouldAttachBearerToken(origin, URL("http://releases.example.com:80/latest.json")))

        // Same host but different port MUST NOT carry Bearer token.
        assertFalse(AppUpdateManager.shouldAttachBearerToken(origin, URL("https://releases.example.com:8443/latest.json")))

        // Different host MUST NOT carry Bearer token.
        assertFalse(AppUpdateManager.shouldAttachBearerToken(origin, URL("https://objects.githubusercontent.com/file.apk")))
    }

    @Test
    fun validateRedirectHopRejectsHttpsToHttpDowngradeAndUnsupportedSchemes() {
        val httpsOrigin = URL("https://releases.example.com/app.apk")

        // Same-host HTTPS -> HTTP downgrade must fail.
        try {
            AppUpdateManager.validateRedirectHop(httpsOrigin, URL("http://releases.example.com/app.apk"))
            fail("Expected IOException on same-host HTTPS -> HTTP downgrade")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("HTTPS"))
        }

        // Cross-host HTTPS -> HTTP downgrade must fail.
        try {
            AppUpdateManager.validateRedirectHop(httpsOrigin, URL("http://cdn.example.net/app.apk"))
            fail("Expected IOException on cross-host HTTPS -> HTTP downgrade")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("HTTPS"))
        }

        // HTTPS -> HTTPS (same or cross host) is permitted.
        AppUpdateManager.validateRedirectHop(httpsOrigin, URL("https://objects.githubusercontent.com/app.apk"))

        // HTTP -> HTTPS upgrade is permitted.
        AppUpdateManager.validateRedirectHop(URL("http://127.0.0.1:8080/latest.json"), URL("https://releases.example.com/latest.json"))

        // Non-http(s) scheme rejected.
        try {
            AppUpdateManager.validateRedirectHop(httpsOrigin, URL("file:///etc/passwd"))
            fail("Expected IOException on non-http(s) scheme")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun endToEndRedirectStripsBearerAcrossPortChangeAndPreservesOnSameOrigin() {
        val authHeadersServer1 = CopyOnWriteArrayList<String?>()
        val authHeadersServer2 = CopyOnWriteArrayList<String?>()
        val hitsServer2 = AtomicInteger(0)

        val server2 = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val server1 = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))

        fun startHttpServer(
            srv: ServerSocket,
            recordedAuth: CopyOnWriteArrayList<String?>,
            handler: (path: String) -> Pair<Int, Pair<String, String>>,
        ): Thread = Thread {
            while (!srv.isClosed) {
                val sock = runCatching { srv.accept() }.getOrNull() ?: break
                sock.use { conn ->
                    conn.soTimeout = 3_000
                    val reader = conn.getInputStream().bufferedReader(Charsets.UTF_8)
                    val requestLine = reader.readLine() ?: return@use
                    val path = requestLine.split(' ').getOrNull(1) ?: "/"
                    var authHeader: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Authorization:", ignoreCase = true)) {
                            authHeader = line.substringAfter(':').trim()
                        }
                    }
                    recordedAuth.add(authHeader)
                    val (code, pair) = handler(path)
                    val (extraHeader, body) = pair
                    val bodyBytes = body.toByteArray(Charsets.UTF_8)
                    val resp = buildString {
                        append("HTTP/1.1 $code OK\r\n")
                        if (extraHeader.isNotEmpty()) append(extraHeader).append("\r\n")
                        append("Content-Length: ${bodyBytes.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }.toByteArray(Charsets.US_ASCII)
                    conn.getOutputStream().apply {
                        write(resp)
                        write(bodyBytes)
                        flush()
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        val t2 = startHttpServer(server2, authHeadersServer2) {
            hitsServer2.incrementAndGet()
            200 to ("" to "downloaded-from-server2")
        }
        val t1 = startHttpServer(server1, authHeadersServer1) { path ->
            when (path) {
                "/same-origin-redirect" -> 302 to ("Location: http://127.0.0.1:${server1.localPort}/same-origin-target" to "")
                "/same-origin-target" -> 200 to ("" to "same-origin-ok")
                "/cross-port-redirect" -> 302 to ("Location: http://127.0.0.1:${server2.localPort}/asset.apk" to "")
                else -> 404 to ("" to "not found")
            }
        }

        try {
            // 1. Same-origin redirect keeps Bearer token.
            val conn1 = AppUpdateManager.openFollowingRedirectsInternal(
                initialUrl = "http://127.0.0.1:${server1.localPort}/same-origin-redirect",
                accept = "*/*",
                bearerToken = "secret-gh-token",
                proxy = null,
                userAgent = "test-agent",
            )
            val body1 = conn1.inputStream.bufferedReader().use { it.readText() }
            conn1.disconnect()
            assertEquals("same-origin-ok", body1)
            assertEquals(listOf("Bearer secret-gh-token", "Bearer secret-gh-token"), authHeadersServer1)

            // 2. Same-host but different-port redirect strips Bearer token!
            authHeadersServer1.clear()
            val conn2 = AppUpdateManager.openFollowingRedirectsInternal(
                initialUrl = "http://127.0.0.1:${server1.localPort}/cross-port-redirect",
                accept = "*/*",
                bearerToken = "secret-gh-token",
                proxy = null,
                userAgent = "test-agent",
            )
            val body2 = conn2.inputStream.bufferedReader().use { it.readText() }
            conn2.disconnect()
            assertEquals("downloaded-from-server2", body2)
            assertEquals(1, hitsServer2.get())
            assertEquals(listOf("Bearer secret-gh-token"), authHeadersServer1)
            assertNull("Bearer token must NOT be forwarded across port change", authHeadersServer2.single())
        } finally {
            runCatching { server1.close() }
            runCatching { server2.close() }
            t1.join(1_000L)
            t2.join(1_000L)
        }
    }
}
