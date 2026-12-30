package io.concordsurge.core.config

import io.concordsurge.shared.model.SubscriptionUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import kotlin.concurrent.thread

class SubscriptionFetcherTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun aLongHeaderDoesNotHideTheProfile() {
        val yaml = "# note\n".repeat(80) + "dns:\n" + "  # hosts\n".repeat(200) + "proxies:\n  - {name: a}\n"
        assertTrue(SubscriptionFetcher.looksLikeFullClashYaml(yaml))
        assertTrue(SubscriptionFetcher.looksLikeFullClashYaml("\uFEFF\"proxy-groups\": []\r\n"))
        assertTrue(SubscriptionFetcher.looksLikeFullClashYaml("mode: rule\r\nrules:\r\n- MATCH,DIRECT\r\n"))
    }

    @Test
    fun linksAndNestedKeysAreNoProfile() {
        assertFalse(SubscriptionFetcher.looksLikeFullClashYaml("dmxlc3M6Ly9hYmM=\n"))
        assertFalse(SubscriptionFetcher.looksLikeFullClashYaml("vless://u@h:1#rules:\nss://abc\n"))
        assertFalse(SubscriptionFetcher.looksLikeFullClashYaml("x:\n  proxies: []\n"))
    }

    @Test
    fun userInfoHeaderIsParsedLeniently() {
        assertEquals(
            SubscriptionUsage(1, 2, 107374182400, 1798761600),
            SubscriptionFetcher.parseUserInfo("upload=1; download=2; total=107374182400; expire=1798761600"),
        )
        assertEquals(
            SubscriptionUsage(download = 1500),
            SubscriptionFetcher.parseUserInfo("Download=1.5E3;total=;expire=0"),
        )
        assertNull(SubscriptionFetcher.parseUserInfo(null))
        assertNull(SubscriptionFetcher.parseUserInfo("nonsense"))
    }

    @Test
    fun downloadSendsTheClientNameAndReadsTheUsage() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            var request = ""
            val worker = thread {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    request = generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }.joinToString("\n")
                    val body = "proxies: []\n"
                    socket.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\nsubscription-userinfo: upload=1; total=9\r\n" +
                            "Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray(),
                    )
                }
            }
            val url = "http://${server.inetAddress.hostAddress}:${server.localPort}/sub?token=t"
            val result = SubscriptionFetcher.download(url, SubscriptionFetcher.userAgent("0.4.0"))
            worker.join()
            assertEquals("proxies: []\n", result.body)
            assertEquals(SubscriptionUsage(upload = 1, total = 9), result.usage)
            assertTrue(request, request.contains("User-Agent: ConcordSurge/0.4.0 clash-verge/v2"))
        }
    }

    @Test
    fun usageAndParseErrorsArePersistedWithTheProfile() {
        val dir = folder.newFolder("profiles")
        val url = "https://user:pw@sub.example.com/api?token=secret"
        val usage = SubscriptionUsage(1, 2, 3, 4)
        val created = ProfileStore(dir).createProfile("s", "proxies: []\n", url, true, usage)

        ProfileStore(dir).updateProfileYaml(created.id, "proxies: [\n")
        val broken = ProfileStore(dir).activeProfile()
        assertEquals("an edit keeps the usage", usage, broken.subscription)
        assertTrue(broken.yamlParseError!!.isNotBlank())
        assertEquals("https://sub.example.com", broken.maskedSourceUrl)

        ProfileStore(dir).updateProfileYaml(created.id, "proxies: []\n", subscription = SubscriptionUsage(total = 7))
        val updated = ProfileStore(dir).activeProfile()
        assertNull(updated.yamlParseError)
        assertEquals(SubscriptionUsage(total = 7), updated.subscription)
    }

    @Test
    fun downloadRoutesExternalUrlsThroughProxyAndFollowsRedirects() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { proxyServer ->
            val requestLines = mutableListOf<String>()
            val worker = thread {
                repeat(2) { step ->
                    proxyServer.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        val firstLine = reader.readLine().orEmpty()
                        requestLines += firstLine
                        while (!reader.readLine().isNullOrEmpty()) { /* drain headers */ }
                        if (step == 0) {
                            socket.getOutputStream().write(
                                ("HTTP/1.1 302 Found\r\n" +
                                    "Location: http://raw.example.invalid/final.sgmodule\r\n" +
                                    "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(),
                            )
                        } else {
                            val body = "#!name=Demo\n"
                            socket.getOutputStream().write(
                                ("HTTP/1.1 200 OK\r\n" +
                                    "Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray(),
                            )
                        }
                    }
                }
            }
            val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyServer.localPort))
            val result = SubscriptionFetcher.download(
                urlString = "http://github.example.invalid/start.sgmodule",
                userAgent = "Surge/5",
                proxies = listOf(proxy),
            )
            worker.join()
            assertEquals("#!name=Demo\n", result.body)
            assertEquals(2, requestLines.size)
            assertTrue(requestLines[0].startsWith("GET http://github.example.invalid/start.sgmodule "))
            assertTrue(requestLines[1].startsWith("GET http://raw.example.invalid/final.sgmodule "))
        }
    }

    @Test
    fun downloadFallsBackToDirectWhenProxyIsUnreachable() {
        val deadPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { origin ->
            val worker = thread {
                origin.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) { /* drain */ }
                    val body = "#!name=Direct\n"
                    socket.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray(),
                    )
                }
            }
            val deadProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", deadPort))
            // Loopback URLs also bypass proxy cleanly without failing on a dead proxy.
            val result = SubscriptionFetcher.download(
                urlString = "http://127.0.0.1:${origin.localPort}/mod.sgmodule",
                userAgent = "Surge/5",
                proxies = listOf(deadProxy),
            )
            worker.join()
            assertEquals("#!name=Direct\n", result.body)
        }
    }
}
