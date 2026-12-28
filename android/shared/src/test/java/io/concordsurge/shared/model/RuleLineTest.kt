package io.concordsurge.shared.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleLineTest {

    private fun roundTrip(rule: String): String =
        RuleLine.parse(rule).let { RuleLine.format(it.type, it.payload, it.target, it.params) }

    @Test
    fun parametersSurviveForEveryRuleType() {
        for (rule in listOf(
            "RULE-SET,ads,REJECT,no-resolve",
            "IP-CIDR,10.0.0.0/8,DIRECT,no-resolve",
            "IP-CIDR6,fd00::/8,DIRECT,no-resolve,src",
            "GEOIP,CN,DIRECT,no-resolve",
            "SRC-IP-CIDR,10.0.0.0/8,DIRECT",
            "DOMAIN-REGEX,^a{1,3}\\.com$,PROXY",
            "MATCH,PROXY",
        )) {
            assertEquals(rule, roundTrip(rule))
            assertFalse(rule, RuleLine.parse(rule).textOnly)
        }
    }

    @Test
    fun nestedRulesAreEditedAsText() {
        val and = RuleLine.parse("AND,((DOMAIN,a.com),(NETWORK,udp)),REJECT")
        assertTrue(and.textOnly)
        assertEquals("((DOMAIN,a.com),(NETWORK,udp))", and.payload)
        assertEquals("REJECT", and.target)
        for (type in listOf("OR", "NOT", "SUB-RULE")) {
            assertTrue(RuleLine.isComposite(type))
            assertTrue(RuleLine.parse(RuleLine.template(type, "DIRECT")).textOnly)
        }
        assertTrue(RuleLine.parse("URL-REGEX,\"a,b\",DIRECT").let { it.textOnly && it.target == "DIRECT" })
    }

    @Test
    fun onlyTheTargetIsReplaced() {
        assertEquals("ip-cidr, 1.1.1.1/32 , new,no-resolve", RuleLine.parse("ip-cidr, 1.1.1.1/32 , old,no-resolve").withTarget("new"))
        assertEquals("NOT,((DOMAIN,old)),new", RuleLine.parse("NOT,((DOMAIN,old)),old").withTarget("new"))
        assertEquals("MATCH,new", RuleLine.parse("MATCH,old").withTarget("new"))
    }

    @Test
    fun incompleteRulesDoNotCrash() {
        for (rule in listOf("", "DOMAIN", "DOMAIN,", "MATCH", "AND", ",,,", "DOMAIN-REGEX,x")) {
            val line = RuleLine.parse(rule)
            assertEquals(rule, "", line.target)
            assertEquals(rule, line.withTarget("X"))
        }
        assertTrue(RuleLine.parse("DOMAIN,a.com").textOnly)
    }
}
