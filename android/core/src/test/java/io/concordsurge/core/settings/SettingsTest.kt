package io.concordsurge.core.settings

import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.Ipv6Mode
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.shared.model.QuicBlockMode
import io.concordsurge.shared.model.RejectDropMode
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.ThemePalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val own = "io.concordsurge"

    private fun plan(mode: PerAppMode, vararg packages: String, installed: (String) -> Boolean = { true }) =
        PerAppPlan.resolve(PerAppConfig(mode, packages.toList()), own, installed)

    @Test
    fun ownPackageNeverEntersTheVpn() {
        assertEquals(PerAppPlan.Disallow(listOf(own)), plan(PerAppMode.ALL, "a.b"))
        assertEquals(PerAppPlan.Disallow(listOf(own, "a.b")), plan(PerAppMode.BYPASS_SELECTED, "a.b", own))
        assertEquals(PerAppPlan.Allow(listOf("a.b")), plan(PerAppMode.ONLY_SELECTED, own, "a.b"))
    }

    @Test
    fun onlySelectedWithoutUsableAppsIsRefused() {
        assertEquals(PerAppPlan.NothingSelected, plan(PerAppMode.ONLY_SELECTED))
        assertEquals(PerAppPlan.NothingSelected, plan(PerAppMode.ONLY_SELECTED, own))
        assertEquals(PerAppPlan.NothingSelected, plan(PerAppMode.ONLY_SELECTED, "gone") { it != "gone" })
    }

    @Test
    fun uninstalledAppsAreSkipped() {
        assertEquals(
            PerAppPlan.Disallow(listOf(own, "a.b")),
            plan(PerAppMode.BYPASS_SELECTED, "gone", "a.b") { it != "gone" },
        )
    }

    @Test
    fun theThemeIsReadBackFromTheFileTheUiProcessOpens() {
        val file = SettingsStore.fileIn(folder.root)
        assertEquals(ThemeMode.SYSTEM, SettingsStore(file).get().themeMode)
        SettingsStore(file).update { it.copy(themeMode = ThemeMode.LIGHT) }
        assertEquals(ThemeMode.LIGHT, SettingsStore(SettingsStore.fileIn(folder.root)).get().themeMode)
    }

    @Test
    fun thePaletteDefaultsToTidePersistsAndHandlesOldFiles() {
        val file = SettingsStore.fileIn(folder.root)
        assertEquals(ThemePalette.TIDE, SettingsStore(file).get().themePalette)
        SettingsStore(file).update { it.copy(themePalette = ThemePalette.DOUSHA) }
        assertEquals(ThemePalette.DOUSHA, SettingsStore(SettingsStore.fileIn(folder.root)).get().themePalette)

        val oldFile = File(folder.root, "legacy/settings.json").apply {
            parentFile?.mkdirs()
            writeText("""{"memoryBudget":"CAPTURE","maxRequests":1000,"mitmCapture":true,"themeMode":"DARK"}""")
        }
        val loaded = SettingsStore(oldFile).get()
        assertEquals(ThemePalette.TIDE, loaded.themePalette)
        assertEquals(MemoryBudget.CAPTURE, loaded.memoryBudget)
        assertEquals(1000, loaded.maxRequests)
        assertEquals(true, loaded.mitmCapture)
        assertEquals(ThemeMode.DARK, loaded.themeMode)
    }

    @Test
    fun settingsSurviveARestartAndAreSanitized() {
        val file = File(folder.root, "home/settings.json")
        SettingsStore(file).update {
            it.copy(
                memoryBudget = MemoryBudget.CAPTURE,
                maxRequests = 1,
                maxDns = 1_000_000,
                perApp = PerAppConfig(PerAppMode.ONLY_SELECTED, listOf("b", " a ", "b", "")),
            )
        }
        val loaded = SettingsStore(file).get()
        assertEquals(MemoryBudget.CAPTURE, loaded.memoryBudget)
        assertEquals(100, loaded.maxRequests)
        assertEquals(5000, loaded.maxDns)
        assertEquals(listOf("a", "b"), loaded.perApp.packages)
        assertFalse(File(file.parentFile, "settings.json.tmp").exists())
    }

    @Test
    fun damagedFileFallsBackToDefaults() {
        val file = folder.newFile("settings.json").apply { writeText("{\"memoryBudget\":\"HUGE\"") }
        assertEquals(CoreSettings(), SettingsStore(file).get())
        assertEquals(64, SettingsStore(file).get().memoryBudget.megabytes)
    }

    @Test
    fun captureAndIpv6ChoicesSurviveARestart() {
        val file = File(folder.root, "capture/settings.json")
        assertFalse(SettingsStore(file).get().mitmCapture)
        SettingsStore(file).update { it.copy(mitmCapture = true, ipv6Mode = Ipv6Mode.FORCE_OFF) }
        assertEquals(true, SettingsStore(file).get().mitmCapture)
        assertEquals(Ipv6Mode.FORCE_OFF, SettingsStore(file).get().ipv6Mode)
    }

    @Test
    fun rejectDropModeDefaultsToPostHandshakePersistsAndHandlesLegacyFiles() {
        val file = File(folder.root, "rejectdrop/settings.json")
        assertEquals(RejectDropMode.POST_HANDSHAKE_HOLD, SettingsStore(file).get().rejectDropMode)

        SettingsStore(file).update { it.copy(rejectDropMode = RejectDropMode.PRE_CONNECT_DROP) }
        assertEquals(RejectDropMode.PRE_CONNECT_DROP, SettingsStore(file).get().rejectDropMode)

        val legacy = File(folder.root, "rejectdrop-legacy/settings.json").apply {
            parentFile?.mkdirs()
            writeText("""{"memoryBudget":"BALANCED","maxRequests":500,"ipv6Mode":"FORCE_ON"}""")
        }
        val loaded = SettingsStore(legacy).get()
        assertEquals(RejectDropMode.POST_HANDSHAKE_HOLD, loaded.rejectDropMode)
        assertEquals(Ipv6Mode.FORCE_ON, loaded.ipv6Mode)

        assertEquals(RejectDropMode.PRE_CONNECT_DROP, RejectDropMode.fromWire("pre_connect_drop"))
        assertEquals(RejectDropMode.POST_HANDSHAKE_HOLD, RejectDropMode.fromWire("post_handshake_hold"))
        assertEquals(RejectDropMode.POST_HANDSHAKE_HOLD, RejectDropMode.fromWire("unknown"))
    }

    @Test
    fun quicBlockModeDefaultsToProxyPersistsAndHandlesLegacyFiles() {
        val file = File(folder.root, "quicblock/settings.json")
        assertEquals(QuicBlockMode.PROXY, SettingsStore(file).get().quicBlockMode)

        SettingsStore(file).update { it.copy(quicBlockMode = QuicBlockMode.ALL) }
        assertEquals(QuicBlockMode.ALL, SettingsStore(file).get().quicBlockMode)

        SettingsStore(file).update { it.copy(quicBlockMode = QuicBlockMode.OFF) }
        assertEquals(QuicBlockMode.OFF, SettingsStore(file).get().quicBlockMode)

        // Legacy settings.json without quicBlockMode must default to PROXY.
        val legacy = File(folder.root, "quicblock-legacy/settings.json").apply {
            parentFile?.mkdirs()
            writeText("""{"memoryBudget":"BALANCED","maxRequests":500,"ipv6Mode":"FORCE_ON"}""")
        }
        val loaded = SettingsStore(legacy).get()
        assertEquals(QuicBlockMode.PROXY, loaded.quicBlockMode)
        assertEquals(Ipv6Mode.FORCE_ON, loaded.ipv6Mode)

        assertEquals(QuicBlockMode.OFF, QuicBlockMode.fromWire("off"))
        assertEquals(QuicBlockMode.PROXY, QuicBlockMode.fromWire("proxy"))
        assertEquals(QuicBlockMode.ALL, QuicBlockMode.fromWire("all"))
        assertEquals(QuicBlockMode.ALL, QuicBlockMode.fromWire(" ALL "))
        assertEquals(QuicBlockMode.PROXY, QuicBlockMode.fromWire("unknown"))
        assertEquals(QuicBlockMode.PROXY, QuicBlockMode.fromWire(null))
    }
}
