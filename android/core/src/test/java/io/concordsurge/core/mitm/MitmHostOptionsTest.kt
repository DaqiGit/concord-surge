package io.concordsurge.core.mitm

import org.junit.Assert.assertEquals
import org.junit.Test

class MitmHostOptionsTest {
    @Test
    fun aPatchAlwaysCarriesBothOptions() {
        assertEquals(
            """{"options":{"mitmCapture":true,"mitmTrustedCa":"AB:CD"}}""",
            MitmHostOptions(capture = true, trustedCa = "AB:CD").toPatch().toString(),
        )
        // An empty fingerprint says "trusts none"; leaving it out would lift the check.
        assertEquals(
            """{"options":{"mitmCapture":false,"mitmTrustedCa":""}}""",
            MitmHostOptions(capture = false, trustedCa = "").toPatch().toString(),
        )
    }
}
