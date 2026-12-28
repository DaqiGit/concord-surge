package io.concordsurge.core.config

import io.concordsurge.core.runtime.ProxyRpcParser
import io.concordsurge.shared.model.DnsMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleProtectionTest {

    private val yaml = "mode: rule\nrules:\n  - RULE-SET,ads,REJECT,no-resolve\n  - DOMAIN,a.com,DIRECT\n  - MATCH,PROXY\n"
    private val broken = "rules:\n  - DOMAIN,a.com,DIRECT\nproxies: [\n"

    private fun failure(block: () -> Unit): Throwable = checkNotNull(runCatching(block).exceptionOrNull())

    @Test
    fun aSaveBasedOnTheCurrentListIsAccepted() {
        val rules = YamlRuleEditor.listRules(yaml)
        val updated = YamlRuleEditor.replaceRulesIfUnchanged(yaml, rules.drop(1), YamlRuleEditor.digest(rules))
        assertEquals(rules.drop(1), YamlRuleEditor.listRules(updated))
    }

    @Test
    fun aDraftFromAFailedOrOutdatedLoadCannotReplaceRules() {
        val oneRule = listOf("DOMAIN,new.com,DIRECT")
        for (digest in listOf("", YamlRuleEditor.digest(emptyList()), YamlRuleEditor.digest(oneRule))) {
            val error = failure { YamlRuleEditor.replaceRulesIfUnchanged(yaml, oneRule, digest) }
            assertTrue(error.message!!, error.message!!.contains("3 条"))
        }
    }

    @Test
    fun nothingIsWrittenIntoAnUnreadableProfile() {
        val digest = YamlRuleEditor.digest(emptyList())
        assertTrue(failure { YamlRuleEditor.replaceRulesIfUnchanged(broken, listOf("MATCH,DIRECT"), digest) } is YamlParseException)
        assertTrue(failure { YamlRuleEditor.replaceRules(broken, listOf("MATCH,DIRECT")) } is YamlParseException)
        assertTrue(failure { YamlConfigEditor.prependRuleToYaml(broken, "MATCH,DIRECT") } is YamlParseException)
        assertTrue(failure { YamlConfigEditor.setMixedPort(broken, 7890) } is YamlParseException)
        assertTrue(failure { YamlConfigEditor.setDnsMode(broken, DnsMode.FAKE_IP) } is YamlParseException)
        assertTrue(
            failure { YamlConfigEditor.updateMitmConfigInYaml(broken, true, true, "", emptyList()) } is YamlParseException,
        )
    }

    @Test
    fun overviewsSayThatParsingFailedInsteadOfBeingEmpty() {
        val active = Json.parseToJsonElement("""{"rules":[{"type":"Match","payload":"","target":"DIRECT"}]}""").jsonObject
        val failed = ProxyRpcParser.parseRulesOverview(active, broken)
        assertNotNull(failed.yamlParseError)
        assertEquals("", failed.rulesDigest)
        assertEquals(1, failed.activeRules.size)
        assertNotNull(ProxyRpcParser.parseProxyOverview(null, null, broken).yamlParseError)

        val fine = ProxyRpcParser.parseRulesOverview(active, yaml)
        assertNull(fine.yamlParseError)
        assertEquals(YamlRuleEditor.digest(fine.yamlRules), fine.rulesDigest)
        assertNull(ProxyRpcParser.parseProxyOverview(null, null, yaml).yamlParseError)
    }

    @Test
    fun anEditThatWouldRemoveAnAnchorUsedElsewhereIsRefused() {
        val shared = "rules: &r\n  - DOMAIN,a.com,DIRECT\nsub-rules:\n  other: *r\n"
        val error = failure { YamlRuleEditor.addRule(shared, "MATCH,DIRECT") }
        assertTrue(error.message!!, error.message!!.contains("已取消保存"))
    }

    @Test
    fun aQuotedRulesKeyIsNotDuplicated() {
        val quoted = "\"rules\":\n  - DOMAIN,a.com,DIRECT\n"
        val result = runCatching { YamlRuleEditor.addRule(quoted, "MATCH,DIRECT", atTop = false) }
        result.onSuccess { assertEquals(listOf("DOMAIN,a.com,DIRECT", "MATCH,DIRECT"), YamlRuleEditor.listRules(it)) }
            .onFailure { assertTrue("$it", it is IllegalStateException) }
    }

    @Test
    fun compositeRulesSurviveAnEditOfAnotherRule() {
        val composite = "AND,((DOMAIN,a.com),(NETWORK,udp)),REJECT"
        val updated = YamlRuleEditor.addRule("rules:\n  - $composite\n  - MATCH,DIRECT\n", "DOMAIN,b.com,DIRECT")
        assertEquals(listOf("DOMAIN,b.com,DIRECT", composite, "MATCH,DIRECT"), YamlRuleEditor.listRules(updated))
    }

    @Test
    fun mixedPortIsAddedOrReplaced() {
        assertTrue(YamlConfigEditor.setMixedPort(yaml, 7890).contains("mixed-port: 7890"))
        val replaced = YamlConfigEditor.setMixedPort("mixed-port: 1080 # old\nmode: rule\n", 7891)
        assertEquals(7891, LosslessYamlNodeEditor.parseRootMapStrict(replaced)["mixed-port"])
    }
}
