package io.concordsurge.shared.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ConfigWarningsTest {

    @Test
    fun levelsAcceptTheirAliasesAndUnknownOnesAreNotPlayedDown() {
        assertEquals(WarningLevel.INFO, WarningLevel.fromWire("info"))
        assertEquals(WarningLevel.WARN, WarningLevel.fromWire("warning"))
        assertEquals(WarningLevel.WARN, WarningLevel.fromWire("WARN"))
        assertEquals(WarningLevel.ERROR, WarningLevel.fromWire("error"))
        assertEquals(WarningLevel.WARN, WarningLevel.fromWire(null))
    }

    @Test
    fun textFallsBackFromExplanationToMessageToCode() {
        assertEquals("`secret`：由客户端接管，已忽略配置中的值", CoreWarning("host_owned_key", "m", "secret").friendlyText)
        assertEquals("m", CoreWarning("no_such_code", "m", "p").friendlyText)
        assertEquals("no_such_code", CoreWarning("no_such_code").friendlyText)
        assertEquals("当前配置无法加载，已改用上次成功的配置（why）", CoreWarning("last_good", "why").friendlyText)
    }

    @Test
    fun subscriptionUrlsShowNoCredentials() {
        assertEquals("https://a.com:8443", maskSubscriptionUrl("https://a.com:8443/link/TOKEN?x=1"))
        assertEquals("https://a.com", maskSubscriptionUrl(" https://user:pw@a.com?token=1"))
        assertEquals("***", maskSubscriptionUrl("TOKEN"))
        assertEquals("", maskSubscriptionUrl(""))
    }
}
