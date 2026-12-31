package io.concordsurge.core.config

import io.concordsurge.shared.model.MemoryBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlMemoryGuardTest {

    @Test
    fun appendsMitmLimitsWhenMitmSectionIsAbsent() {
        val input = """
            mode: rule
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        val result = YamlMemoryGuard.applyConservativeMitmLimits(input)
        assertTrue(result.contains("mitm:\n  limits:\n"))
        assertTrue(result.contains("    capture-entries: 500"))
        assertTrue(result.contains("    capture-bytes: 8388608"))
        assertTrue(result.contains("    max-body-size: 2097152"))
        assertTrue(result.contains("    body-buffer: 8388608"))
        assertTrue(result.contains("    certificate-cache: 256"))
        assertTrue(result.contains("    script-concurrency: 2"))
        assertTrue(result.contains("    script-memory: 25165824"))
        // Must NOT silently turn on mitm.enable if the user did not enable MITM.
        assertFalse(result.contains("enable: true"))
    }

    @Test
    fun insertsLimitsBlockInsideExistingMitmSectionWithoutLimits() {
        val input = """
            mode: rule
            mitm:
              enable: true
              decrypt-tls: true
              hostname:
                - "*.example.com"
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        val result = YamlMemoryGuard.applyConservativeMitmLimits(input)
        assertTrue(result.contains("  enable: true"))
        assertTrue(result.contains("  limits:\n    capture-entries: 500"))
        assertTrue(result.indexOf("  limits:") < result.indexOf("rules:"))
    }

    @Test
    fun preservesExplicitUserLimitsAndOnlyFillsMissingKeys() {
        val input = """
            mitm:
              enable: true
              limits:
                capture-entries: 1200
                capture-bytes: 16777216
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        val result = YamlMemoryGuard.applyConservativeMitmLimits(input)
        assertTrue(result.contains("    capture-entries: 1200"))
        assertTrue(result.contains("    capture-bytes: 16777216"))
        assertFalse(result.contains("capture-entries: 500"))
        assertFalse(result.contains("capture-bytes: 8388608"))
        // Missing keys are injected.
        assertTrue(result.contains("    max-body-size: 2097152"))
        assertTrue(result.contains("    body-buffer: 8388608"))
        assertTrue(result.contains("    certificate-cache: 256"))
        assertTrue(result.contains("    script-concurrency: 2"))
        assertTrue(result.contains("    script-memory: 25165824"))
    }

    @Test
    fun watchdogLimitProvidesSixtyFourMibCodePageHeadroomAcrossAllBudgets() {
        val mib = 1024L * 1024L
        assertEquals(64L * mib, YamlMemoryGuard.CODE_PAGES_HEADROOM_BYTES)

        val baselineRss = 120L * mib
        val minimalLimit = YamlMemoryGuard.watchdogLimitBytes(MemoryBudget.MINIMAL, baselineRss)
        val balancedLimit = YamlMemoryGuard.watchdogLimitBytes(MemoryBudget.BALANCED, baselineRss)
        val captureLimit = YamlMemoryGuard.watchdogLimitBytes(MemoryBudget.CAPTURE, baselineRss)

        assertEquals(baselineRss + 64L * mib + 32L * mib, minimalLimit)
        assertEquals(baselineRss + 64L * mib + 64L * mib, balancedLimit)
        assertEquals(baselineRss + 64L * mib + 128L * mib, captureLimit)

        // Even on the 32 MB minimal preset, effective trigger (limit - margin) must exceed baseline + 42 MiB native .so.
        val minimalTrigger = minimalLimit - YamlMemoryGuard.watchdogMarginBytes(MemoryBudget.MINIMAL)
        assertTrue(minimalTrigger > baselineRss + 42L * mib)
    }
}
