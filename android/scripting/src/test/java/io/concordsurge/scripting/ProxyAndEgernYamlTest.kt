package io.concordsurge.scripting

import io.concordsurge.scripting.host.ConcordScriptingHost
import io.concordsurge.scripting.host.ConcordSnapshot
import io.concordsurge.scripting.model.ScriptType
import io.concordsurge.scripting.model.WidgetColor
import io.concordsurge.scripting.model.WidgetFont
import io.concordsurge.scripting.net.ScriptingHttpClient
import io.concordsurge.scripting.storage.EgernModuleImporter
import io.concordsurge.scripting.storage.EgernWidgetYamlParser
import io.concordsurge.scripting.storage.ScriptRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class ProxyAndEgernYamlTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun normalizesGithubBlobUrlsAndEncodesSpacesAndUnicode() {
        assertEquals(
            "https://raw.githubusercontent.com/Aswoth/Egern--Widget/main/yaml/china-mobile-hark-merged-glass.yaml",
            ScriptingHttpClient.normalizeUrl(
                "https://github.com/Aswoth/Egern--Widget/blob/main/yaml/china-mobile-hark-merged-glass.yaml",
            ),
        )
        assertEquals(
            "https://raw.githubusercontent.com/org/repo/main/My%20Widget.yaml",
            ScriptingHttpClient.normalizeUrl("https://github.com/org/repo/blob/main/My Widget.yaml"),
        )
    }

    @Test
    fun routesThroughLocalConcordProxyWhenActiveAndFallsBackToDirectOnProxyFailure() {
        // 1. Verify proxy-first selection for non-loopback targets
        val proxyHit = AtomicBoolean(false)
        val proxyTargetLine = AtomicReference("")
        val proxyServer = ServerSocket(0)
        val proxyThread = thread(isDaemon = true) {
            try {
                proxyServer.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    val reqLine = reader.readLine().orEmpty()
                    proxyTargetLine.set(reqLine)
                    proxyHit.set(true)
                    while (true) {
                        val h = reader.readLine() ?: break
                        if (h.isEmpty()) break
                    }
                    val body = "proxied-ok"
                    val resp = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    socket.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                }
            } catch (_: Throwable) {
            }
        }

        try {
            val runningHost = object : ConcordScriptingHost {
                override fun getSnapshot() = ConcordSnapshot(
                    isRunning = true,
                    httpProxyHost = "127.0.0.1",
                    httpProxyPort = proxyServer.localPort,
                )
            }
            val resp = ScriptingHttpClient.downloadText(
                url = "http://example.invalid/widget.yaml",
                host = runningHost,
                timeoutMs = 3000,
            )
            assertTrue("Expected request to hit local Concord HTTP proxy", proxyHit.get())
            assertTrue(resp.usedProxy)
            assertEquals("proxied-ok", resp.bodyText)
            assertTrue(proxyTargetLine.get().contains("http://example.invalid/widget.yaml"))
        } finally {
            proxyServer.close()
            proxyThread.join(1000)
        }

        // 2. Verify manual 307 redirect following against local loopback server
        val redirectServer = ServerSocket(0)
        val redirectThread = thread(isDaemon = true) {
            try {
                repeat(2) { idx ->
                    redirectServer.accept().use { socket ->
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                        val line = reader.readLine().orEmpty()
                        while (true) {
                            val h = reader.readLine() ?: break
                            if (h.isEmpty()) break
                        }
                        val response = if (idx == 0 && line.contains("/step1")) {
                            "HTTP/1.1 307 Temporary Redirect\r\nLocation: /step2\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        } else {
                            val body = "redirect-final-ok"
                            "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                        }
                        socket.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                    }
                }
            } catch (_: Throwable) {
            }
        }

        try {
            val deadProxyHost = object : ConcordScriptingHost {
                override fun getSnapshot() = ConcordSnapshot(
                    isRunning = true,
                    httpProxyHost = "127.0.0.1",
                    httpProxyPort = 1, // unreachable proxy; loopback bypasses or falls back cleanly
                )
            }
            val resp = ScriptingHttpClient.downloadText(
                url = "http://127.0.0.1:${redirectServer.localPort}/step1",
                host = deadProxyHost,
                timeoutMs = 3000,
            )
            assertEquals(200, resp.status)
            assertEquals("redirect-final-ok", resp.bodyText)
            assertTrue(resp.finalUrl.endsWith("/step2"))
        } finally {
            redirectServer.close()
            redirectThread.join(1000)
        }

        // 3. Verify proxy candidate list (proxy-first + direct fallback) & VPN hint when proxy is inactive
        val stoppedHost = object : ConcordScriptingHost {
            override fun getSnapshot() = ConcordSnapshot(isRunning = false)
        }
        val (stoppedCandidates, proxyAvailable) = ScriptingHttpClient.resolveProxyCandidates(
            proxySpec = "auto",
            host = stoppedHost,
            targetHost = "raw.githubusercontent.com",
        )
        assertFalse(proxyAvailable)
        assertEquals(listOf(null), stoppedCandidates)

        val activeHost = object : ConcordScriptingHost {
            override fun getSnapshot() = ConcordSnapshot(
                isRunning = true,
                httpProxyHost = "127.0.0.1",
                httpProxyPort = 16152,
            )
        }
        val (activeCandidates, activeAvailable) = ScriptingHttpClient.resolveProxyCandidates(
            proxySpec = "auto",
            host = activeHost,
            targetHost = "raw.githubusercontent.com",
        )
        assertTrue(activeAvailable)
        assertEquals(2, activeCandidates.size)
        assertTrue(activeCandidates[0] != null)
        assertEquals(null, activeCandidates[1]) // direct fallback

        val wrapped = ScriptingHttpClient.wrapNoProxyHintIfNeeded(
            root = IOException("Connection reset"),
            proxyAvailable = false,
            proxySpec = "auto",
            targetHost = "raw.githubusercontent.com",
        )
        assertTrue(
            "Expected helpful VPN hint in error: ${wrapped.message}",
            wrapped.message.orEmpty().contains("Connection reset") &&
                wrapped.message.orEmpty().contains("请先开启 VPN"),
        )
    }

    @Test
    fun parsesAndImportsEgernYamlModuleWithScriptingsEnvSchemaAndWidgets() {
        val sampleYaml = """
            name: "中国移动（Hark 融合版·透明版）"
            description: "桌面小组件：剩余话费与流量"
            icon: https://raw.githubusercontent.com/Aswoth/Egern--Widget/main/icon/China-Mobile-Merged-Icon.png
            author: "Hark"

            env_schema:
              CM_PHONENUMBER:
                name: "手机号（选填）"
                description: "11 位移动手机号"
              CM_WIDGET_STYLE:
                name: "小组件样式"
                description: "glass 透明 / classic 原版渐变"
                default_value: "glass"
                options: ["glass", "classic"]
              CM_LAYOUT:
                name: "版式"
                default_value: "dash"
                options: ["dash", "ios"]

            scriptings:
              - generic:
                  name: "china-mobile-hark-merged-glass"
                  script_url: "https://raw.githubusercontent.com/Aswoth/Egern--Widget/main/js/china-mobile-hark-merged-glass.js"
                  timeout: 20
                  env:
                    CM_PHONENUMBER: ""
              - schedule:
                  name: "中国移动保活"
                  cron: "*/20 * * * *"
                  script_url: "https://raw.githubusercontent.com/Aswoth/Egern--Widget/main/js/china-mobile-hark-merged-glass.js"
                  env:
                    CM_KEEPALIVE: "true"

            widgets:
              - name: "中国移动"
                script_name: "china-mobile-hark-merged-glass"
        """.trimIndent()

        assertTrue(EgernWidgetYamlParser.looksLikeEgernYaml(sampleYaml))
        val parsed = EgernWidgetYamlParser.parse(sampleYaml)
        assertEquals("中国移动（Hark 融合版·透明版）", parsed.moduleName)
        assertEquals(1, parsed.widgets.size)

        val w = parsed.widgets.single()
        assertEquals("中国移动（Hark 融合版·透明版）", w.name)
        assertEquals(
            "https://raw.githubusercontent.com/Aswoth/Egern--Widget/main/js/china-mobile-hark-merged-glass.js",
            w.scriptUrl,
        )
        assertEquals("glass", w.envValues["CM_WIDGET_STYLE"])
        assertEquals("dash", w.envValues["CM_LAYOUT"])
        assertEquals("", w.envValues["CM_PHONENUMBER"])
        assertEquals(listOf("glass", "classic"), w.envSchema.first { it.key == "CM_WIDGET_STYLE" }.options)

        // End-to-end import with mocked downloader pins JS + envSchema + envValues in repository
        val repo = ScriptRepository(tempFolder.newFolder("egern_repo"))
        val downloadedUrls = mutableListOf<String>()
        val imported = EgernModuleImporter.importContent(
            repository = repo,
            rawContent = sampleYaml,
            sourceUrl = "https://raw.githubusercontent.com/Aswoth/Egern--Widget/main/yaml/china-mobile-hark-merged-glass.yaml",
            downloader = { url ->
                downloadedUrls += url
                "export default async function(ctx) { return { type: 'widget', children: [{ type: 'text', text: ctx.env.CM_WIDGET_STYLE }] }; }"
            },
        ).getOrThrow()

        assertEquals(1, imported.size)
        assertEquals(
            listOf("https://raw.githubusercontent.com/Aswoth/Egern--Widget/main/js/china-mobile-hark-merged-glass.js"),
            downloadedUrls,
        )
        val record = imported.single()
        assertEquals(ScriptType.EGERN_JS, record.type)
        assertEquals("glass", record.envValues["CM_WIDGET_STYLE"])
        assertEquals(3, record.envSchema.size)
        assertTrue(repo.readSource(record.id).contains("export default async function"))
    }

    @Test
    fun parsesCssRgbaColorsAndEgernFontAliases() {
        assertEquals(0x23FFFFFF, WidgetColor(value = "rgba(255, 255, 255, 0.14)").resolveArgb(false))
        assertEquals(0xFF003634.toInt(), WidgetColor(value = "rgb(0, 54, 52)").resolveArgb(true))
        assertEquals(12f, WidgetFont(style = "caption1").resolveSp())
        assertEquals(22f, WidgetFont(style = "title1").resolveSp())
    }
}
