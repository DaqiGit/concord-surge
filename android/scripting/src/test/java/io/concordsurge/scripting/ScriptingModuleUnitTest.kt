package io.concordsurge.scripting

import io.concordsurge.scripting.host.ConcordPolicyGroupInfo
import io.concordsurge.scripting.host.ConcordScriptingHost
import io.concordsurge.scripting.host.ConcordSnapshot
import io.concordsurge.scripting.jni.ScriptHostDispatcher
import io.concordsurge.scripting.model.EgernWidgetAdapter
import io.concordsurge.scripting.model.ScriptType
import io.concordsurge.scripting.model.SfSymbolMapper
import io.concordsurge.scripting.model.TranspileResponse
import io.concordsurge.scripting.model.WidgetColor
import io.concordsurge.scripting.model.WidgetFamily
import io.concordsurge.scripting.model.WidgetInstanceConfig
import io.concordsurge.scripting.model.WidgetNode
import io.concordsurge.scripting.storage.BuiltInScripts
import io.concordsurge.scripting.storage.ScriptFileSandbox
import io.concordsurge.scripting.storage.ScriptRepository
import io.concordsurge.scripting.storage.ScriptStorageStore
import io.concordsurge.scripting.storage.WidgetInstanceStore
import io.concordsurge.scripting.widget.ScriptScheduleManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class ScriptingModuleUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun widgetNodeDeserializesAndResolvesAdaptiveAndSemanticColors() {
        val raw = """
            {
              "type": "vstack",
              "alignment": "leading",
              "spacing": 8,
              "padding": { "top": 12, "bottom": 12, "leading": 14, "trailing": 14 },
              "widgetBackground": { "light": "#FCFEFE", "dark": "#16201F" },
              "children": [
                {
                  "type": "text",
                  "text": "Concord Tide",
                  "font": { "style": "headline" },
                  "fontWeight": "semibold",
                  "foregroundColor": "systemTeal",
                  "lineLimit": 1
                },
                {
                  "type": "text",
                  "text": "Alpha Hex",
                  "foregroundColor": "#80FF0000"
                },
                {
                  "type": "progress",
                  "value": 45,
                  "total": 100,
                  "foregroundColor": "systemOrange"
                }
              ]
            }
        """.trimIndent()

        val node = json.decodeFromString<WidgetNode>(raw)
        assertEquals("vstack", node.type)
        assertEquals(3, node.children.size)
        assertEquals(0xFFFCFEFE.toInt(), node.widgetBackground?.resolveArgb(isDark = false))
        assertEquals(0xFF16201F.toInt(), node.widgetBackground?.resolveArgb(isDark = true))

        assertEquals(0xFF00736C.toInt(), node.children[0].foregroundColor?.resolveArgb(isDark = false))
        assertEquals(0xFF63D4C6.toInt(), node.children[0].foregroundColor?.resolveArgb(isDark = true))
        assertEquals(16f, node.children[0].font?.resolveSp())

        assertEquals(0x80FF0000.toInt(), node.children[1].foregroundColor?.resolveArgb(isDark = false))
        assertEquals(0x00000000, WidgetColor(value = "clear").resolveArgb(isDark = false))
        assertNotNull(WidgetColor(value = "label").resolveArgb(isDark = true))
        assertNotNull(WidgetColor(value = "secondaryLabel").resolveArgb(isDark = false))
        assertNotNull(WidgetColor(value = "systemBlue").resolveArgb(isDark = false))
        assertNotNull(WidgetColor(value = "systemGreen").resolveArgb(isDark = false))
        assertNotNull(WidgetColor(value = "systemRed").resolveArgb(isDark = false))

        assertEquals(WidgetFamily.SMALL, WidgetFamily.fromWidgetDp(150, 150))
        assertEquals(WidgetFamily.MEDIUM, WidgetFamily.fromWidgetDp(320, 150))
        assertEquals(WidgetFamily.LARGE, WidgetFamily.fromWidgetDp(320, 300))
    }

    @Test
    fun sfSymbolMapperCoversAtLeastFortyCommonSymbolsAndDegradesGracefully() {
        assertTrue(
            "Expected >= 40 SF Symbols mapped, got ${SfSymbolMapper.supportedSymbolCount()}",
            SfSymbolMapper.supportedSymbolCount() >= 40,
        )
        val wifi = SfSymbolMapper.resolve("wifi")
        val bolt = SfSymbolMapper.resolve("bolt.fill")
        val battery = SfSymbolMapper.resolve("battery.100")
        val clock = SfSymbolMapper.resolve("clock")
        val unknown = SfSymbolMapper.resolve("nonexistent.symbol.xyz")

        assertNotEquals(wifi.icon, bolt.icon)
        assertNotEquals(battery.icon, clock.icon)
        assertTrue(wifi.glyph.isNotBlank())
        assertTrue(unknown.glyph.isNotBlank())

        // Suffix fallback: `clock.circle` -> `clock`
        assertEquals(clock.icon, SfSymbolMapper.resolve("clock.circle").icon)
    }

    @Test
    fun scriptRepositoryProvisionsBuiltInsAndHitsSha256CompileCache() {
        val repo = ScriptRepository(tempFolder.newFolder("scripting"))
        repo.ensureBuiltInsInstalled()

        val scripts = repo.listScripts()
        assertEquals(BuiltInScripts.all.size, scripts.size)
        assertTrue(scripts.any { it.id == "concord-status" && it.type == ScriptType.SCRIPTING_TSX })
        assertTrue(scripts.any { it.id == "subscription-card" && it.type == ScriptType.SCRIPTING_TSX })
        assertTrue(scripts.any { it.id == "egern-compat-demo" && it.type == ScriptType.EGERN_JS })

        val transpileInvocations = AtomicInteger(0)
        val source = repo.readSource("concord-status")
        assertTrue(source.contains("Widget.present"))

        val fakeTranspiler: (String, Boolean) -> TranspileResponse = { src, _ ->
            transpileInvocations.incrementAndGet()
            TranspileResponse(ok = true, code = "// compiled\n$src", compileMs = 3.2)
        }

        // First call: cold cache miss
        val cold = repo.getOrCompile("concord-status", source, true, fakeTranspiler).getOrThrow()
        assertFalse(cold.cacheHit)
        assertEquals(1, transpileInvocations.get())
        assertEquals(3.2, cold.compileMs, 0.001)

        // Second call with identical content: warm SHA-256 cache hit (0ms compile, transpiler not called)
        val warmStartNs = System.nanoTime()
        val warm = repo.getOrCompile("concord-status", source, true, fakeTranspiler).getOrThrow()
        val warmElapsedMs = (System.nanoTime() - warmStartNs) / 1_000_000.0
        assertTrue(warm.cacheHit)
        assertEquals(1, transpileInvocations.get())
        assertEquals(0.0, warm.compileMs, 0.0001)
        assertEquals(cold.compiledJs, warm.compiledJs)
        assertEquals(cold.sourceSha256, warm.sourceSha256)
        println("[ANDROID-BENCH] SHA-256 compile cache hit read took %.3f ms".format(warmElapsedMs))

        // Modified source invalidates SHA-256 cache cleanly
        val modified = repo.getOrCompile("concord-status", "$source\n// v2", true, fakeTranspiler).getOrThrow()
        assertFalse(modified.cacheHit)
        assertEquals(2, transpileInvocations.get())
        assertNotEquals(cold.sourceSha256, modified.sourceSha256)
    }

    @Test
    fun widgetInstanceStorePersistsAndCountsMultipleWidgetInstances() {
        val store = WidgetInstanceStore(tempFolder.newFolder("widgets_root"))

        store.put(WidgetInstanceConfig(appWidgetId = 101, scriptId = "concord-status", parameter = "", refreshIntervalMinutes = 15))
        store.put(WidgetInstanceConfig(appWidgetId = 102, scriptId = "concord-status", parameter = "compact", refreshIntervalMinutes = 30))
        store.put(WidgetInstanceConfig(appWidgetId = 103, scriptId = "subscription-card", parameter = "https://sub.example/a", refreshIntervalMinutes = 60))

        assertEquals(3, store.listAll().size)
        assertEquals(2, store.countForScript("concord-status"))
        assertEquals(1, store.countForScript("subscription-card"))
        assertEquals("https://sub.example/a", store.get(103)?.parameter)

        store.updateLastRendered(101, """{"type":"text","text":"OK"}""")
        assertEquals("""{"type":"text","text":"OK"}""", store.get(101)?.lastRenderedJson)

        assertTrue(store.remove(102))
        assertEquals(1, store.countForScript("concord-status"))
        assertNull(store.get(102))
    }

    @Test
    fun scriptScheduleManagerEnforcesMinimumFifteenMinuteInterval() {
        assertEquals(15L, ScriptScheduleManager.MIN_REFRESH_INTERVAL_MINUTES)
        assertEquals(15L, ScriptScheduleManager.normalizeIntervalMinutes(1L))
        assertEquals(15L, ScriptScheduleManager.normalizeIntervalMinutes(5L))
        assertEquals(15L, ScriptScheduleManager.normalizeIntervalMinutes(14L))
        assertEquals(15L, ScriptScheduleManager.normalizeIntervalMinutes(15L))
        assertEquals(30L, ScriptScheduleManager.normalizeIntervalMinutes(30L))
        assertEquals(0L, ScriptScheduleManager.normalizeIntervalMinutes(0L))
        assertEquals(0L, ScriptScheduleManager.normalizeIntervalMinutes(-10L))

        assertTrue(ScriptScheduleManager.scriptRequiresNetwork("await fetch('https://example.com')"))
        assertTrue(ScriptScheduleManager.scriptRequiresNetwork("\$httpClient.get('https://example.com')"))
        assertFalse(ScriptScheduleManager.scriptRequiresNetwork("Concord.getStatus()"))
    }

    @Test
    fun fileSandboxBlocksPathTraversalAndAbsoluteEscapes() {
        val outer = tempFolder.newFolder("outer")
        val secret = File(outer, "secret.txt").apply { writeText("TOP_SECRET") }
        val sandboxDir = File(outer, "script_data")
        val sandbox = ScriptFileSandbox(sandboxDir)

        // Legitimate operations inside sandbox succeed
        sandbox.writeAsString("notes/hello.txt", "hello world")
        assertTrue(sandbox.exists("notes/hello.txt"))
        assertEquals("hello world", sandbox.readAsString("notes/hello.txt"))
        assertEquals(listOf("hello.txt"), sandbox.listDirectory("notes"))

        // Traversal attempts MUST throw SecurityException
        val attacks = listOf(
            "../secret.txt",
            "notes/../../secret.txt",
            secret.absolutePath,
            "/etc/passwd",
            "notes/foo\u0000bar",
        )
        for (attack in attacks) {
            var blocked = false
            try {
                sandbox.readAsString(attack)
            } catch (_: SecurityException) {
                blocked = true
            }
            assertTrue("Expected SecurityException for path: $attack", blocked)
            assertFalse("exists() must return false for escaped path: $attack", sandbox.exists(attack))
        }
    }

    @Test
    fun scriptStorageIsolatesDataByScriptId() {
        val store = ScriptStorageStore(tempFolder.newFolder("kv_store"))
        store.set("script-a", "token", "alpha")
        store.set("script-b", "token", "beta")

        assertEquals("alpha", store.get("script-a", "token"))
        assertEquals("beta", store.get("script-b", "token"))
        assertTrue(store.contains("script-a", "token"))
        assertEquals(listOf("token"), store.keys("script-a"))

        // Clearing script-a must not affect script-b
        store.clear("script-a")
        assertNull(store.get("script-a", "token"))
        assertEquals("beta", store.get("script-b", "token"))
    }

    @Test
    fun egernWidgetAdapterConvertsDoneObjectsStringsAndNodes() {
        val doneObj = buildJsonObject {
            put("title", "Exit IP")
            put("subtitle", "HTTP 200")
            put("content", "203.0.113.42")
            put("icon", "globe")
            put("backgroundColor", "#003634")
            put("refreshAfter", 1800)
            put("url", "https://example.com")
        }

        val (node, policy) = EgernWidgetAdapter.fromDoneJson(doneObj)
        assertNotNull(node)
        assertEquals("vstack", node!!.type)
        assertEquals(0xFF003634.toInt(), node.widgetBackground?.resolveArgb(false))
        assertEquals("https://example.com", node.widgetUrl)
        assertEquals("after", policy?.policy)
        assertEquals("1800", policy?.date)

        // Plain string $done("Hello")
        val (textCard, _) = EgernWidgetAdapter.fromDoneJson(json.parseToJsonElement("\"Hello Egern\""))
        assertNotNull(textCard)
        assertEquals("Hello Egern", textCard!!.children.first().text)
    }

    @Test
    fun hostDispatcherHandlesConcordStatusStorageAndRejectsTraversal() {
        val root = tempFolder.newFolder("dispatcher_root")
        val storage = ScriptStorageStore(File(root, "storage"))
        val sandbox = ScriptFileSandbox(File(root, "data"))
        val fakeHost = object : ConcordScriptingHost {
            override fun getSnapshot() = ConcordSnapshot(
                isRunning = true,
                activeProfileName = "JP-Node",
                outboundMode = "rule",
                uploadBytes = 1024L,
                downloadBytes = 4096L,
                policyGroups = listOf(ConcordPolicyGroupInfo("Proxy", "JP-01")),
                httpProxyHost = "127.0.0.1",
                httpProxyPort = 6152,
            )
        }

        val dispatcher = ScriptHostDispatcher(
            context = null,
            scriptId = "test-script",
            storageStore = storage,
            fileSandbox = sandbox,
            concordHost = fakeHost,
        )

        val statusResp = json.parseToJsonElement(dispatcher.invoke("concord.status", "{}")).jsonObject
        assertTrue(statusResp["ok"]!!.jsonPrimitive.boolean)
        val data = statusResp["data"]!!.jsonObject
        assertEquals("JP-Node", data["activeProfileName"]!!.jsonPrimitive.content)
        assertEquals("true", data["isRunning"]!!.jsonPrimitive.content)

        // Traversal via fs.read returns ok=false cleanly without crashing
        val traversalResp = json.parseToJsonElement(
            dispatcher.invoke("fs.read", """{"path":"../../etc/passwd"}"""),
        ).jsonObject
        assertFalse(traversalResp["ok"]!!.jsonPrimitive.boolean)
    }
}
