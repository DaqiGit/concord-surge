package io.concordsurge

import io.concordsurge.shared.model.AlwaysOnVpn
import io.concordsurge.shared.model.VPN_CONSENT_CERTAIN_ANSWER_MS
import io.concordsurge.shared.model.VPN_CONSENT_MIN_ANSWER_MS
import io.concordsurge.shared.model.VpnConsentDenialKind
import io.concordsurge.shared.model.diagnoseVpnConsentDenial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnConsentDiagnosisTest {

    private fun diagnose(alwaysOn: AlwaysOnVpn, elapsedMs: Long?, labels: Map<String, String> = emptyMap()) =
        diagnoseVpnConsentDenial(alwaysOn, OWN, elapsedMs, labels::get)

    @Test
    fun `names the app that holds the always-on VPN, however long it took`() {
        for (elapsed in listOf(20L, 5_000L, null)) {
            val denial = diagnose(AlwaysOnVpn(OTHER), elapsed, mapOf(OTHER to "FlClash"))
            assertEquals(VpnConsentDenialKind.ALWAYS_ON, denial.kind)
            assertTrue(denial.message.startsWith("「FlClash」（$OTHER）"))
        }
    }

    @Test
    fun `falls back to the package name without a label`() {
        assertTrue(diagnose(AlwaysOnVpn(OTHER), 20).message.startsWith(OTHER))
    }

    @Test
    fun `lockdown alone points at always-on too`() {
        val denial = diagnose(AlwaysOnVpn(packageName = null, lockdown = true), 20)
        assertEquals(VpnConsentDenialKind.ALWAYS_ON, denial.kind)
        assertTrue(denial.message.startsWith("另一个 VPN 应用"))
    }

    @Test
    fun `our own always-on is no obstacle`() {
        assertEquals(VpnConsentDenialKind.CANCELLED, diagnose(AlwaysOnVpn(OWN, lockdown = true), 3_000).kind)
        assertEquals(VpnConsentDenialKind.BLOCKED, diagnose(AlwaysOnVpn(OWN), 50).kind)
    }

    @Test
    fun `an empty setting means there is none`() {
        assertEquals(VpnConsentDenialKind.CANCELLED, diagnose(AlwaysOnVpn(""), 3_000).kind)
    }

    @Test
    fun `a slow answer is the user's and never blames the settings`() {
        val denial = diagnose(AlwaysOnVpn(), VPN_CONSENT_MIN_ANSWER_MS)
        assertEquals(VpnConsentDenialKind.CANCELLED, denial.kind)
        assertFalse(denial.message.contains("设置"))
    }

    @Test
    fun `leaves room for a slow refusal only when always-on could not be read`() {
        val unreadable = AlwaysOnVpn(readable = false)
        assertTrue(diagnose(unreadable, 1_300).message.contains("没有看到授权窗口"))
        assertEquals("已取消 VPN 授权", diagnose(unreadable, VPN_CONSENT_CERTAIN_ANSWER_MS).message)
        assertEquals("已取消 VPN 授权", diagnose(AlwaysOnVpn(), 1_300).message)
    }

    @Test
    fun `an instant answer is the system's`() {
        for (elapsed in listOf(0L, 299L, VPN_CONSENT_MIN_ANSWER_MS - 1, null)) {
            assertEquals(VpnConsentDenialKind.BLOCKED, diagnose(AlwaysOnVpn(), elapsed).kind)
        }
    }

    @Test
    fun `says so when always-on could not be read`() {
        assertTrue(diagnose(AlwaysOnVpn(readable = false), 20).message.contains("不允许应用读取"))
        assertFalse(diagnose(AlwaysOnVpn(), 20).message.contains("不允许应用读取"))
    }

    private companion object {
        const val OWN = "io.concordsurge"
        const val OTHER = "com.follow.clash"
    }
}
