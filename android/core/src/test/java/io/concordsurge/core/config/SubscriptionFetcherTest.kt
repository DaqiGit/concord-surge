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

    @Test
    fun encodeUrlIfNeededEscapesSpacesAndNonAsciiWithoutDoubleEncoding() {
        assertEquals(
            "https://raw.githubusercontent.com/Koolson/Qure/master/IconSet/Color/Apple%20Music.png",
            SubscriptionFetcher.encodeUrlIfNeeded("https://raw.githubusercontent.com/Koolson/Qure/master/IconSet/Color/Apple Music.png"),
        )
        assertEquals(
            "https://example.com/icons/%E5%BE%AE%E5%8D%9A.png?v=1&a=b%20c",
            SubscriptionFetcher.encodeUrlIfNeeded("https://example.com/icons/微博.png?v=1&a=b%20c"),
        )
        assertEquals(
            "https://example.com/%E5%BE%AE%E5%8D%9A.png",
            SubscriptionFetcher.encodeUrlIfNeeded("https://example.com/%E5%BE%AE%E5%8D%9A.png"),
        )
    }

    @Test
    fun downloadBytesPreservesRawBinaryImageBytes() {
        val binaryPayload = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0xFF.toByte(), 0x00, 0xFE.toByte(), 0x01,
        )
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { origin ->
            var requestLine = ""
            val worker = thread {
                origin.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    requestLine = reader.readLine().orEmpty()
                    while (!reader.readLine().isNullOrEmpty()) { /* drain */ }
                    val out = socket.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n" +
                            "Content-Length: ${binaryPayload.size}\r\nConnection: close\r\n\r\n").toByteArray(),
                    )
                    out.write(binaryPayload)
                }
            }
            val result = SubscriptionFetcher.downloadBytes(
                urlString = "http://127.0.0.1:${origin.localPort}/Apple Music.png",
                userAgent = "Surge/5",
            )
            worker.join()
            assertEquals(binaryPayload.toList(), result.bytes.toList())
            assertTrue(requestLine, requestLine.startsWith("GET /Apple%20Music.png "))
        }
    }

    @Test
    fun parsesUpdateIntervalAndWebPageHeadersAndPersistsInProfileMeta() {
        assertEquals(12, SubscriptionFetcher.parseUpdateIntervalHours("12"))
        assertEquals(24, SubscriptionFetcher.parseUpdateIntervalHours(" 24.0 "))
        assertNull(SubscriptionFetcher.parseUpdateIntervalHours("0"))
        assertNull(SubscriptionFetcher.parseUpdateIntervalHours("-5"))
        assertNull(SubscriptionFetcher.parseUpdateIntervalHours("abc"))

        assertEquals("https://portal.example.com/user", SubscriptionFetcher.parseWebPageUrl("https://portal.example.com/user"))
        assertNull(SubscriptionFetcher.parseWebPageUrl("javascript:alert(1)"))
        assertNull(SubscriptionFetcher.parseWebPageUrl("file:///etc/passwd"))
        assertNull(SubscriptionFetcher.parseWebPageUrl("not-a-url"))

        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val worker = thread {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) { /* drain */ }
                    val body = "proxies: []\n"
                    socket.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\n" +
                            "profile-update-interval: 6\r\n" +
                            "profile-web-page-url: https://portal.example.com/dashboard\r\n" +
                            "Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray(),
                    )
                }
            }
            val url = "http://${server.inetAddress.hostAddress}:${server.localPort}/sub"
            val dl = SubscriptionFetcher.download(url, SubscriptionFetcher.userAgent("1.0"))
            worker.join()
            assertEquals(6, dl.updateIntervalHours)
            assertEquals("https://portal.example.com/dashboard", dl.webPageUrl)

            val dir = folder.newFolder("profiles_headers")
            val store = ProfileStore(dir)
            store.createProfile(
                name = "sub.yaml",
                yamlContent = dl.body,
                sourceUrl = url,
                activate = true,
                subscription = dl.usage,
                updateIntervalHours = dl.updateIntervalHours,
                webPageUrl = dl.webPageUrl,
            )
            val meta = store.activeProfileMeta()
            assertEquals(6, meta.updateIntervalHours)
            assertEquals("https://portal.example.com/dashboard", meta.webPageUrl)
            val item = ProfileStore(dir).activeProfile()
            assertEquals(6, item.updateIntervalHours)
            assertEquals("https://portal.example.com/dashboard", item.webPageUrl)
        }
    }
}
