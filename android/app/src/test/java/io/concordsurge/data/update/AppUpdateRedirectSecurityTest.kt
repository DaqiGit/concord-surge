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

    @Test
    fun customSourceBindsTokenToManifestOriginRejectsHttpsToHttpApkAndPreservesHttpLanAndGithub() {
        val baseRelease = UpdateReleaseInfo(
            versionName = "1.2.3",
            versionCode = 102039,
            tagName = "v1.2.3",
            title = "v1.2.3",
            releaseNotes = "",
            publishedAt = "",
            apkUrl = "https://cdn.b.example/app.apk",
            apkAssetApiUrl = null,
            apkFileName = "app.apk",
            apkSizeBytes = 1024L,
            sha256 = null,
            isPrerelease = false,
            sourceLabel = "自定义更新源",
        )

        // 1. Custom HTTPS manifest at origin A, APK at origin B -> customToken MUST NOT be sent on hop 0!
        val crossOriginPolicy = AppUpdateManager.resolveDownloadRequest(
            release = baseRelease,
            config = UpdateConfig(
                sourceType = UpdateSourceType.CUSTOM_URL,
                customManifestUrl = "https://updates.a.example/latest.json",
                customToken = "secret-origin-a",
            ),
        )
        assertNull("customToken must not be sent when APK is on origin B", crossOriginPolicy.bearerToken)
        assertEquals("https://updates.a.example/latest.json", crossOriginPolicy.credentialOriginUrl)

        // 2. Custom HTTPS manifest at origin A, APK on SAME origin A (including explicit :443) -> token kept!
        val sameOriginPolicy = AppUpdateManager.resolveDownloadRequest(
            release = baseRelease.copy(apkUrl = "https://UPDATES.A.EXAMPLE:443/downloads/app.apk"),
            config = UpdateConfig(
                sourceType = UpdateSourceType.CUSTOM_URL,
                customManifestUrl = "https://updates.a.example/latest.json",
                customToken = "secret-origin-a",
            ),
        )
        assertEquals("secret-origin-a", sameOriginPolicy.bearerToken)

        // 3. Custom HTTPS manifest + HTTP APK -> MUST reject downgrade!
        for (httpApk in listOf("http://updates.a.example/app.apk", "http://cdn.b.example/app.apk")) {
            try {
                AppUpdateManager.resolveDownloadRequest(
                    release = baseRelease.copy(apkUrl = httpApk),
                    config = UpdateConfig(
                        sourceType = UpdateSourceType.CUSTOM_URL,
                        customManifestUrl = "https://updates.a.example/latest.json",
                        customToken = "secret-origin-a",
                    ),
                )
                fail("Expected IOException rejecting HTTP APK from HTTPS manifest: $httpApk")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains("HTTP"))
            }
        }

        // 4. End-to-end HTTP LAN scenario (scripts/serve-local-update.sh):
        //    - HTTP manifest on server1 + HTTP APK on server1 -> succeeds and keeps token.
        //    - HTTP manifest on server1 + HTTP APK on server2 -> succeeds and strips token on hop 0!
        val authServer1 = CopyOnWriteArrayList<String?>()
        val authServer2 = CopyOnWriteArrayList<String?>()
        val srv1 = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val srv2 = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))

        fun serveOneShotLoop(srv: ServerSocket, authLog: CopyOnWriteArrayList<String?>, payload: String): Thread =
            Thread {
                while (!srv.isClosed) {
                    val sock = runCatching { srv.accept() }.getOrNull() ?: break
                    sock.use { conn ->
                        conn.soTimeout = 3_000
                        val reader = conn.getInputStream().bufferedReader(Charsets.UTF_8)
                        reader.readLine() ?: return@use
                        var auth: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Authorization:", ignoreCase = true)) {
                                auth = line.substringAfter(':').trim()
                            }
                        }
                        authLog.add(auth)
                        val body = payload.toByteArray(Charsets.UTF_8)
                        val headers = "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                            .toByteArray(Charsets.US_ASCII)
                        conn.getOutputStream().apply {
                            write(headers)
                            write(body)
                            flush()
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }

        val t1 = serveOneShotLoop(srv1, authServer1, "apk-from-lan-origin-a")
        val t2 = serveOneShotLoop(srv2, authServer2, "apk-from-origin-b")
        try {
            val manifestA = "http://127.0.0.1:${srv1.localPort}/latest.json"
            val lanSamePolicy = AppUpdateManager.resolveDownloadRequest(
                release = baseRelease.copy(apkUrl = "http://127.0.0.1:${srv1.localPort}/app-release.apk"),
                config = UpdateConfig(
                    sourceType = UpdateSourceType.CUSTOM_URL,
                    customManifestUrl = manifestA,
                    customToken = "lan-token",
                ),
            )
            assertEquals("lan-token", lanSamePolicy.bearerToken)
            val c1 = AppUpdateManager.openFollowingRedirectsInternal(
                initialUrl = lanSamePolicy.url,
                accept = lanSamePolicy.accept,
                bearerToken = lanSamePolicy.bearerToken,
                proxy = null,
                userAgent = "test-agent",
                credentialOriginUrl = lanSamePolicy.credentialOriginUrl,
            )
            assertEquals("apk-from-lan-origin-a", c1.inputStream.bufferedReader().use { it.readText() })
            c1.disconnect()
            assertEquals(listOf("Bearer lan-token"), authServer1)

            val lanCrossPolicy = AppUpdateManager.resolveDownloadRequest(
                release = baseRelease.copy(apkUrl = "http://127.0.0.1:${srv2.localPort}/app-release.apk"),
                config = UpdateConfig(
                    sourceType = UpdateSourceType.CUSTOM_URL,
                    customManifestUrl = manifestA,
                    customToken = "lan-token",
                ),
            )
            assertNull(lanCrossPolicy.bearerToken)
            val c2 = AppUpdateManager.openFollowingRedirectsInternal(
                initialUrl = lanCrossPolicy.url,
                accept = lanCrossPolicy.accept,
                bearerToken = lanCrossPolicy.bearerToken,
                proxy = null,
                userAgent = "test-agent",
                credentialOriginUrl = lanCrossPolicy.credentialOriginUrl,
            )
            assertEquals("apk-from-origin-b", c2.inputStream.bufferedReader().use { it.readText() })
            c2.disconnect()
            assertEquals(listOf<String?>(null), authServer2)
        } finally {
            runCatching { srv1.close() }
            runCatching { srv2.close() }
            t1.join(1_000L)
            t2.join(1_000L)
        }

        // 5. GitHub release behavior unchanged: uses apkAssetApiUrl + application/octet-stream when githubToken present.
        val ghPolicy = AppUpdateManager.resolveDownloadRequest(
            release = baseRelease.copy(
                apkUrl = "https://github.com/owner/repo/releases/download/v1.2.3/app.apk",
                apkAssetApiUrl = "https://api.github.com/repos/owner/repo/releases/assets/12345",
            ),
            config = UpdateConfig(
                sourceType = UpdateSourceType.GITHUB_RELEASE,
                githubToken = "ghp_readonly",
            ),
        )
        assertEquals("https://api.github.com/repos/owner/repo/releases/assets/12345", ghPolicy.url)
        assertEquals("application/octet-stream", ghPolicy.accept)
        assertEquals("ghp_readonly", ghPolicy.bearerToken)
        assertEquals("https://api.github.com/repos/owner/repo/releases/assets/12345", ghPolicy.credentialOriginUrl)
    }
}
