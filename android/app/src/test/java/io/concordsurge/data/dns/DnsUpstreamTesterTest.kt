package io.concordsurge.data.dns

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsUpstreamTesterTest {

    @Test
    fun udpProbeSendsRealWireQueryAndParsesAnswer() = runBlocking {
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { server ->
            val hits = AtomicInteger(0)
            val serverThread = thread(isDaemon = true) {
                val buf = ByteArray(512)
                val req = DatagramPacket(buf, buf.size)
                server.receive(req)
                hits.incrementAndGet()
                val queryBytes = req.data.copyOf(req.length)
                // Send a mismatched TXID packet first, then the valid answer to verify TXID filtering.
                val wrong = DnsWireCodecTest.buildMockAResponse(
                    queryBytes,
                    rcode = 0,
                    ipv4 = byteArrayOf(1, 1, 1, 1),
                    overrideTxId = 0x9999,
                )
                server.send(DatagramPacket(wrong, wrong.size, req.address, req.port))
                val right = DnsWireCodecTest.buildMockAResponse(
                    queryBytes,
                    rcode = 0,
                    ipv4 = byteArrayOf(93, 184.toByte(), 216.toByte(), 34),
                )
                server.send(DatagramPacket(right, right.size, req.address, req.port))
            }

            val tester = DefaultDnsUpstreamTester(
                systemDnsResolver = { emptyList() },
                proxyDohProber = null,
                txIdGenerator = { 0x1234 },
            )
            val result = tester.test("udp://127.0.0.1:${server.localPort}", timeoutMs = 2_000L)
            serverThread.join(2_000L)

            assertEquals(1, hits.get())
            assertTrue("Expected Success, got $result", result is DnsUpstreamTestState.Success)
            val ok = result as DnsUpstreamTestState.Success
            assertTrue(ok.latencyMs >= 0L)
            assertTrue(ok.detail.contains("93.184.216.34"))
        }
    }

    @Test
    fun udpProbeReportsServfailAndTimeout() = runBlocking {
        // 1. SERVFAIL response
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { server ->
            val t = thread(isDaemon = true) {
                val buf = ByteArray(512)
                val req = DatagramPacket(buf, buf.size)
                server.receive(req)
                val resp = DnsWireCodecTest.buildMockAResponse(req.data.copyOf(req.length), rcode = 2, ipv4 = null)
                server.send(DatagramPacket(resp, resp.size, req.address, req.port))
            }
            val tester = DefaultDnsUpstreamTester(systemDnsResolver = { emptyList() }, proxyDohProber = null)
            val result = tester.test("127.0.0.1:${server.localPort}", timeoutMs = 1_500L)
            t.join(1_500L)
            assertTrue("Expected Failed, got $result", result is DnsUpstreamTestState.Failed)
            assertTrue((result as DnsUpstreamTestState.Failed).message.contains("SERVFAIL"))
        }

        // 2. Silent UDP server -> Timeout
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { silent ->
            val tester = DefaultDnsUpstreamTester(systemDnsResolver = { emptyList() }, proxyDohProber = null)
            val result = tester.test("udp://127.0.0.1:${silent.localPort}", timeoutMs = 500L)
            assertTrue("Expected Timeout, got $result", result is DnsUpstreamTestState.Timeout)
        }
    }

    @Test
    fun tcpAndDotProbesUseLengthPrefixedWireFraming() = runBlocking {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            val served = AtomicInteger(0)
            val serverThread = thread(isDaemon = true) {
                repeat(2) {
                    server.accept().use { client ->
                        val input = DataInputStream(client.getInputStream())
                        val len = input.readUnsignedShort()
                        val query = ByteArray(len)
                        input.readFully(query)
                        served.incrementAndGet()
                        val resp = DnsWireCodecTest.buildMockAResponse(
                            query,
                            rcode = 0,
                            ipv4 = byteArrayOf(8, 8, 8, 8),
                        )
                        val framed = ByteArray(2 + resp.size)
                        framed[0] = ((resp.size ushr 8) and 0xFF).toByte()
                        framed[1] = (resp.size and 0xFF).toByte()
                        System.arraycopy(resp, 0, framed, 2, resp.size)
                        client.getOutputStream().write(framed)
                        client.getOutputStream().flush()
                    }
                }
            }

            val tester = DefaultDnsUpstreamTester(
                systemDnsResolver = { emptyList() },
                proxyDohProber = null,
                dotSocketOpener = { host, port, timeoutMs, onCreated ->
                    Socket().also { s ->
                        onCreated(s)
                        s.connect(InetSocketAddress(host, port), timeoutMs)
                        s.soTimeout = timeoutMs
                    }
                },
            )
            val tcpRes = tester.test("tcp://127.0.0.1:${server.localPort}", timeoutMs = 2_000L)
            val dotRes = tester.test("tls://127.0.0.1:${server.localPort}", timeoutMs = 2_000L)
            serverThread.join(2_000L)

            assertEquals(2, served.get())
            assertTrue("Expected TCP Success, got $tcpRes", tcpRes is DnsUpstreamTestState.Success)
            assertTrue("Expected DoT Success, got $dotRes", dotRes is DnsUpstreamTestState.Success)
        }
    }

    @Test
    fun directDohPostsDnsMessageAndValidatesWireResponse() = runBlocking {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            var capturedMethod: String? = null
            var capturedContentType: String? = null
            var capturedAccept: String? = null
            val serverThread = thread(isDaemon = true) {
                repeat(3) {
                    server.accept().use { client ->
                        val input = BufferedInputStream(client.getInputStream())
                        val requestLine = readHttpLine(input)
                        val parts = requestLine.split(' ')
                        val method = parts.getOrNull(0).orEmpty()
                        val path = parts.getOrNull(1).orEmpty()
                        val headers = HashMap<String, String>()
                        while (true) {
                            val line = readHttpLine(input)
                            if (line.isEmpty()) break
                            val colon = line.indexOf(':')
                            if (colon > 0) {
                                headers[line.substring(0, colon).trim().lowercase()] =
                                    line.substring(colon + 1).trim()
                            }
                        }
                        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                        val reqBody = ByteArray(contentLength)
                        var offset = 0
                        while (offset < contentLength) {
                            val read = input.read(reqBody, offset, contentLength - offset)
                            if (read < 0) break
                            offset += read
                        }

                        val (statusLine, contentType, respBody) = when (path) {
                            "/dns-query" -> {
                                capturedMethod = method
                                capturedContentType = headers["content-type"]
                                capturedAccept = headers["accept"]
                                Triple(
                                    "HTTP/1.1 200 OK",
                                    "application/dns-message",
                                    DnsWireCodecTest.buildMockAResponse(
                                        reqBody,
                                        rcode = 0,
                                        ipv4 = byteArrayOf(1, 1, 1, 1),
                                    ),
                                )
                            }
                            "/bad-html" -> Triple(
                                "HTTP/1.1 200 OK",
                                "text/html",
                                "<html>not doh</html>".toByteArray(),
                            )
                            else -> Triple(
                                "HTTP/1.1 403 Forbidden",
                                "text/plain",
                                "forbidden".toByteArray(),
                            )
                        }
                        val headerBytes = (
                            "$statusLine\r\n" +
                                "Content-Type: $contentType\r\n" +
                                "Content-Length: ${respBody.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.US_ASCII)
                        val out = client.getOutputStream()
                        out.write(headerBytes)
                        out.write(respBody)
                        out.flush()
                    }
                }
            }

            val port = server.localPort
            val tester = DefaultDnsUpstreamTester(
                systemDnsResolver = { emptyList() },
                proxyDohProber = null,
                dohConnectionOpener = { httpsUrl ->
                    // Map https:// loopback URL to the local HTTP test server to exercise full HttpURLConnection POST flow.
                    val localHttp = URL("http", httpsUrl.host, httpsUrl.port, httpsUrl.file)
                    localHttp.openConnection(Proxy.NO_PROXY) as HttpURLConnection
                },
            )
            val ok = tester.test("https://127.0.0.1:$port/dns-query", timeoutMs = 2_000L)
            assertTrue("Expected DoH Success, got $ok", ok is DnsUpstreamTestState.Success)
            assertEquals("POST", capturedMethod)
            assertEquals("application/dns-message", capturedContentType)
            assertEquals("application/dns-message", capturedAccept)
            assertTrue((ok as DnsUpstreamTestState.Success).detail.contains("1.1.1.1"))

            val bad = tester.test("https://127.0.0.1:$port/bad-html", timeoutMs = 2_000L)
            assertTrue("Expected Failed on HTML response, got $bad", bad is DnsUpstreamTestState.Failed)
            assertTrue((bad as DnsUpstreamTestState.Failed).message.contains("非 DoH"))

            val forbidden = tester.test("https://127.0.0.1:$port/forbidden", timeoutMs = 2_000L)
            assertTrue("Expected Failed on HTTP 403, got $forbidden", forbidden is DnsUpstreamTestState.Failed)
            assertEquals("HTTP 403", (forbidden as DnsUpstreamTestState.Failed).message)

            serverThread.join(2_000L)
        }
    }

    private fun readHttpLine(input: BufferedInputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString(Charsets.US_ASCII.name())
    }

    @Test
    fun proxiedDohRoutesStrictlyThroughProxyProberAndNeverDirect() = runBlocking {
        val directCalled = AtomicBoolean(false)
        var probedUrl: String? = null
        var probedProxy: String? = null

        val tester = DefaultDnsUpstreamTester(
            systemDnsResolver = { emptyList() },
            proxyDohProber = { url, proxyName, _ ->
                probedUrl = url
                probedProxy = proxyName
                ProxyDohProbeResponse(
                    rpcOk = true,
                    status = 200,
                    delayMs = 88L,
                    contentType = "application/dns-message",
                    bodyNotEmpty = true,
                    chains = listOf("HK-01", proxyName),
                )
            },
            dohConnectionOpener = {
                directCalled.set(true)
                error("Direct connection must never be invoked for proxied DoH")
            },
        )

        val ok = tester.test("https://dns.google/dns-query#ProxyGroup", timeoutMs = 2_000L)
        assertFalse(directCalled.get())
        assertEquals("ProxyGroup", probedProxy)
        assertTrue(probedUrl!!.startsWith("https://dns.google/dns-query?dns="))
        // Verify base64url dns param decodes to a valid DNS wire query.
        val dnsParam = probedUrl!!.substringAfter("dns=")
        val decodedQuery = Base64.getUrlDecoder().decode(dnsParam)
        assertEquals(29, decodedQuery.size)

        assertTrue("Expected Success, got $ok", ok is DnsUpstreamTestState.Success)
        assertEquals(88L, (ok as DnsUpstreamTestState.Success).latencyMs)
        assertTrue(ok.detail.contains("HK-01"))
    }

    @Test
    fun proxiedDohReportsUnknownProxyAndTimeoutWithoutBypassing() = runBlocking {
        val directCalled = AtomicBoolean(false)
        val unknownProxyTester = DefaultDnsUpstreamTester(
            systemDnsResolver = { emptyList() },
            proxyDohProber = { _, _, _ ->
                ProxyDohProbeResponse(
                    rpcOk = false,
                    rpcErrorKind = "invalid",
                    rpcErrorMessage = "proxy \"NoSuchProxy\" is not part of the applied config",
                )
            },
            dohConnectionOpener = {
                directCalled.set(true)
                error("Must not bypass proxy")
            },
        )
        val unknown = unknownProxyTester.test("https://1.1.1.1/dns-query#NoSuchProxy")
        assertFalse(directCalled.get())
        assertTrue(unknown is DnsUpstreamTestState.Failed)
        assertTrue((unknown as DnsUpstreamTestState.Failed).message.contains("不在当前配置中"))

        val timeoutTester = DefaultDnsUpstreamTester(
            systemDnsResolver = { emptyList() },
            proxyDohProber = { _, _, _ ->
                ProxyDohProbeResponse(rpcOk = true, errorKind = "timeout", error = "timed out")
            },
        )
        val timedOut = timeoutTester.test("https://1.1.1.1/dns-query#Proxy")
        assertTrue(timedOut is DnsUpstreamTestState.Timeout)
    }

    @Test
    fun nonDohWithSpecifiedProxyReturnsUnsupportedWithoutBypassingSocket() = runBlocking {
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { udpServer ->
            val udpTouched = AtomicBoolean(false)
            val watcher = thread(isDaemon = true) {
                udpServer.soTimeout = 400
                runCatching {
                    val buf = ByteArray(128)
                    udpServer.receive(DatagramPacket(buf, buf.size))
                    udpTouched.set(true)
                }
            }
            val tester = DefaultDnsUpstreamTester(systemDnsResolver = { emptyList() }, proxyDohProber = null)

            val udpRes = tester.test("udp://127.0.0.1:${udpServer.localPort}#Proxy")
            val bareRes = tester.test("127.0.0.1:${udpServer.localPort}#Proxy")
            val tcpRes = tester.test("tcp://127.0.0.1:${udpServer.localPort}#Proxy")
            val dotRes = tester.test("tls://127.0.0.1:${udpServer.localPort}#Proxy")
            watcher.join(600)

            assertFalse("Proxy-pinned UDP upstream must never bypass proxy via direct socket", udpTouched.get())
            assertTrue(udpRes is DnsUpstreamTestState.Unsupported)
            assertTrue(bareRes is DnsUpstreamTestState.Unsupported)
            assertTrue(tcpRes is DnsUpstreamTestState.Unsupported)
            assertTrue(dotRes is DnsUpstreamTestState.Unsupported)
        }
    }

    @Test
    fun systemDnsRacesMultipleServersAndSucceedsWhenSecondAnswers() = runBlocking {
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { deadServer ->
            DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { liveServer ->
                val t = thread(isDaemon = true) {
                    val buf = ByteArray(512)
                    val req = DatagramPacket(buf, buf.size)
                    liveServer.receive(req)
                    val resp = DnsWireCodecTest.buildMockAResponse(
                        req.data.copyOf(req.length),
                        rcode = 0,
                        ipv4 = byteArrayOf(223.toByte(), 5, 5, 5),
                    )
                    liveServer.send(DatagramPacket(resp, resp.size, req.address, req.port))
                }
                val tester = DefaultDnsUpstreamTester(
                    systemDnsResolver = {
                        listOf(
                            InetSocketAddress("127.0.0.1", deadServer.localPort),
                            InetSocketAddress("127.0.0.1", liveServer.localPort),
                        )
                    },
                    proxyDohProber = null,
                )
                val started = System.nanoTime()
                val result = tester.test("system", timeoutMs = 4_000L)
                val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                t.join(2_000L)

                assertTrue("Expected system DNS Success, got $result", result is DnsUpstreamTestState.Success)
                assertTrue((result as DnsUpstreamTestState.Success).detail.contains("系统"))
                assertTrue("Losing silent server should be cancelled promptly, took ${elapsedMs}ms", elapsedMs < 1_000L)
            }
        }
    }

    @Test
    fun cancellingInFlightUdpProbeUnblocksPromptlyAndPropagatesCancellation() = runBlocking {
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { silent ->
            val packetReceived = CountDownLatch(1)
            val listener = thread(isDaemon = true) {
                silent.soTimeout = 2_000
                runCatching {
                    val buf = ByteArray(512)
                    silent.receive(DatagramPacket(buf, buf.size))
                    packetReceived.countDown()
                }
            }
            val tester = DefaultDnsUpstreamTester(
                systemDnsResolver = { emptyList() },
                proxyDohProber = null,
                ioDispatcher = Dispatchers.IO,
            )
            val job = async(Dispatchers.Default) {
                tester.test("udp://127.0.0.1:${silent.localPort}", timeoutMs = 10_000L)
            }
            assertTrue("Probe should send UDP packet", packetReceived.await(2, TimeUnit.SECONDS))

            val cancelStarted = System.nanoTime()
            job.cancel()
            val cancelled = try {
                job.await()
                false
            } catch (_: CancellationException) {
                true
            }
            val cancelElapsedMs = (System.nanoTime() - cancelStarted) / 1_000_000L
            listener.join(1_000)

            assertTrue(cancelled)
            assertTrue("Cancellation should close socket immediately, took ${cancelElapsedMs}ms", cancelElapsedMs < 1_000L)
        }
    }

    @Test
    fun quicAndH3PresetsReportExplicitUnsupported() = runBlocking {
        val tester = DefaultDnsUpstreamTester(systemDnsResolver = { emptyList() }, proxyDohProber = null)
        val doq = tester.test("quic://223.5.5.5")
        val doh3 = tester.test("h3://dns.google/dns-query")
        val h3Flag = tester.test("https://dns.google/dns-query#h3=true")

        assertTrue(doq is DnsUpstreamTestState.Unsupported)
        assertTrue((doq as DnsUpstreamTestState.Unsupported).message.contains("QUIC"))
        assertTrue(doh3 is DnsUpstreamTestState.Unsupported)
        assertTrue((doh3 as DnsUpstreamTestState.Unsupported).message.contains("HTTP/3"))
        assertTrue(h3Flag is DnsUpstreamTestState.Unsupported)
    }

    @Test
    fun systemDnsReturnsFailedWhenNoPhysicalDnsConfigured() = runBlocking {
        val tester = DefaultDnsUpstreamTester(systemDnsResolver = { emptyList() }, proxyDohProber = null)
        val res = tester.test("system")
        assertTrue(res is DnsUpstreamTestState.Failed)
    }
}
