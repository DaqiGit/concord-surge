package io.concordsurge.core.runtime

import io.concordsurge.shared.model.EngineListener
import io.concordsurge.shared.model.ProviderType
import io.concordsurge.shared.model.WarningLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineParserTest {

    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    private val configured = EngineParser.configuredListeners(
        obj("""{"mixedPort":7890,"port":0,"socksPort":7891,"allowLan":false,"bindAddress":"*"}"""),
        mapOf(
            "dns" to mapOf("enable" to true, "listen" to "0.0.0.0:1053"),
            "listeners" to listOf(mapOf("name" to "in", "type" to "mixed", "port" to 9000, "listen" to "::1")),
        ),
    )

    @Test
    fun appsAreLookedUpUnlessTheProfileDecides() {
        assertEquals("always", EngineParser.processModeOverride(emptyMap()))
        assertEquals("always", EngineParser.processModeOverride(null))
        assertNull(EngineParser.processModeOverride(mapOf("find-process-mode" to "off")))
    }

    @Test
    fun listenAddressesComeFromTheConfiguration() {
        assertEquals(
            listOf(
                EngineListener("mixed", "127.0.0.1:7890"),
                EngineListener("socks", "127.0.0.1:7891"),
                EngineListener("dns", "0.0.0.0:1053"),
                EngineListener("listener", "[::1]:9000", "in"),
            ),
            configured,
        )
        val lan = EngineParser.configuredListeners(obj("""{"mixedPort":1,"allowLan":true,"bindAddress":"*"}"""), null)
        assertEquals("0.0.0.0:1", lan.single().address)
    }

    @Test
    fun aDnsListenerAloneIsNoProxyPort() {
        val dnsOnly = EngineParser.configuredListeners(
            obj("""{"mixedPort":0}"""),
            mapOf("dns" to mapOf("enable" to true, "listen" to ":1053")),
        )
        assertEquals(1, dnsOnly.size)
        assertTrue(EngineParser.proxyListeners(dnsOnly).isEmpty())
    }

    @Test
    fun faultedServicesAreReportedAndNotListedAsListening() {
        val engine = EngineParser.parseEngine(
            obj(
                """{"state":"running","faults":[{"service":"dns","address":"0.0.0.0:1053",
                    "reason":"address_in_use","message":"bind failed"}]}""",
            ),
            configured,
        )
        assertTrue(engine.running)
        assertEquals(listOf("mixed", "socks", "listener"), engine.listeners.map { it.service })
        val fault = engine.faults.single()
        assertEquals("DNS 监听 0.0.0.0:1053", fault.title)
        assertEquals("端口已被其他应用占用", fault.reasonText)
    }

    @Test
    fun aStoppedEngineListensNowhere() {
        val engine = EngineParser.parseEngine(obj("""{"state":"configured"}"""), configured)
        assertFalse(engine.running)
        assertTrue(engine.listeners.isEmpty())
        assertEquals("oops", EngineParser.parseEngine(obj("""{"state":"failed","kind":"oops"}"""), configured).failure)
    }

    @Test
    fun warningsKeepLevelAndPathAndComeMostSevereFirst() {
        val warnings = EngineParser.parseWarnings(
            Json.parseToJsonElement(
                """[{"level":"info","code":"host_owned_key","path":"external-controller","message":"owned by the host"},
                    {"level":"warning","code":"proxy_quarantined","path":"proxies[3]","message":"bad key",
                     "subject":{"kind":"node","name":"hk"}},
                    {"level":"info","code":"brand_new","path":"x","message":"something else"}]""",
            ) as JsonArray,
        )
        assertEquals(listOf(WarningLevel.WARN, WarningLevel.INFO, WarningLevel.INFO), warnings.map { it.level })
        assertEquals("节点无法加载，已单独停用（bad key）", warnings[0].explanation)
        assertEquals("hk", warnings[0].subject)
        assertEquals(listOf("proxies[3]", "external-controller", "x"), warnings.map { it.location })
        assertEquals("由客户端接管，已忽略配置中的值", warnings[1].explanation)
        assertEquals("something else", warnings[2].explanation)
    }

    @Test
    fun providersAreParsedForBothKinds() {
        val providers = EngineParser.parseProviders(
            obj(
                """{"providers":[
                    {"name":"sub","type":"proxy","vehicleType":"HTTP","count":12,"path":"p","updatedAt":1700000000000,
                     "subscriptionInfo":{"upload":1,"download":2,"total":10,"expire":0},"testUrl":"u"},
                    {"name":"ads","type":"rule","vehicleType":"HTTP","count":5,"path":"r","behavior":"domain","updatedAt":null}]}""",
            ),
        )
        assertEquals(listOf(ProviderType.PROXY, ProviderType.RULE), providers.map { it.type })
        assertEquals(1700000000000, providers[0].updatedAtMs)
        assertEquals(3L, providers[0].subscription!!.used)
        assertNull(providers[0].subscription!!.expireAtSec)
        assertNull(providers[1].updatedAtMs)
        assertEquals("domain", providers[1].behavior)
    }
}
