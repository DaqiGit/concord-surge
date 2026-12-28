package io.concordsurge.core.config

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
}
