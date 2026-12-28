package io.concordsurge.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class ProfileStoreTest {

    @Test
    fun migratesLegacyActiveYamlAndManagesMultipleProfilesAndSelections() {
        val tempDir = createTempDirectory("profile-store-test").toFile()
        try {
            File(tempDir, "active.yaml").writeText(ProfileStore.blankProfileYaml())
            File(tempDir, "active.name").writeText("legacy-main.yaml")

            val store = ProfileStore(tempDir)
            val (activeId, initial) = store.listProfiles()
            assertEquals("default", activeId)
            assertEquals(1, initial.size)
            assertEquals("legacy-main.yaml", initial.first().name)
            assertTrue(initial.first().active)

            // Persist selection for default profile
            store.saveSelection("default", "PROXY", "HK-01")
            assertEquals(mapOf("PROXY" to "HK-01"), store.getSelections("default"))

            // Create second profile with subscription URL
            val second = store.createProfile(
                name = "Airport-Sub",
                yamlContent = ProfileStore.blankProfileYaml(),
                sourceUrl = "https://sub.example.com/clash",
                activate = true,
            )
            assertTrue(second.active)
            assertEquals("https://sub.example.com/clash", second.sourceUrl)
            assertEquals(second.id, store.activeProfile().id)

            // Rename & duplicate
            val renamed = store.rename(second.id, "Main-Sub")
            assertEquals("Main-Sub", renamed.name)
            val dup = store.duplicate(second.id)
            assertFalse(dup.active)
            assertEquals(3, store.listProfiles().second.size)

            // Switch back & delete
            store.switchActive("default")
            assertEquals("default", store.activeProfile().id)
            store.delete(second.id)
            store.delete(dup.id)
            assertEquals(1, store.listProfiles().second.size)

            // Cannot delete the last remaining profile
            val failedDelete = runCatching { store.delete("default") }.isFailure
            assertTrue(failedDelete)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun subscriptionDetectorDistinguishesClashYamlFromBase64AndLinks() {
        assertTrue(SubscriptionFetcher.looksLikeFullClashYaml(ProfileStore.blankProfileYaml()))
        assertFalse(SubscriptionFetcher.looksLikeFullClashYaml("dmxlc3M6Ly91dWlkQGV4YW1wbGUuY29tOjQ0MyNub2RlCg=="))
        assertFalse(
            SubscriptionFetcher.looksLikeFullClashYaml(
                "vless://uuid@example.com:443#Node1\nss://YWVzLTI1Ni1nY206cGFzcw@1.2.3.4:8388#Node2",
            ),
        )
    }
}
