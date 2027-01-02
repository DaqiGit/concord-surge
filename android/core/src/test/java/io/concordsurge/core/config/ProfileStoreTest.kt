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

    @Test
    fun blankProfileYamlOmitsGeoipRuleToAvoidColdStartDownloadStall() {
        val blank = ProfileStore.blankProfileYaml()
        assertFalse("blank starter profile must not trigger GeoIP download on first launch", blank.contains("GEOIP,"))
        assertEquals(null, LosslessYamlNodeEditor.parseError(blank))
        assertEquals(listOf("PROXY", "Auto"), LosslessYamlNodeEditor.extractGroupNames(blank))
        val rules = YamlRuleEditor.listRules(blank)
        assertTrue(rules.isNotEmpty())
        assertEquals("MATCH,PROXY", rules.last())
    }

    @Test
    fun cachesIndexAndSelectionsInMemoryAndReloadsWhenFileChangesExternally() {
        val tempDir = createTempDirectory("profile-store-cache-test").toFile()
        try {
            val store = ProfileStore(tempDir)
            val created = store.createProfile("Cache-Test", ProfileStore.blankProfileYaml(), activate = true)
            store.saveSelection(created.id, "PROXY", "DIRECT")
            assertEquals(mapOf("PROXY" to "DIRECT"), store.getSelections(created.id))

            // Repeated reads should return consistent cached values.
            repeat(5) {
                assertEquals(created.id, store.activeProfile().id)
                assertEquals(2, store.listProfiles().second.size)
                assertEquals(mapOf("PROXY" to "DIRECT"), store.getSelections(created.id))
            }

            // External modification on disk must invalidate the in-memory cache.
            val selectionsFile = File(tempDir, "selections.json")
            val updatedSelections = """{"byProfile":{"${created.id}":{"PROXY":"Auto","Extra":"Node-99"}}}"""
            selectionsFile.writeText(updatedSelections)
            selectionsFile.setLastModified(System.currentTimeMillis() + 5_000L)
            assertEquals(mapOf("PROXY" to "Auto", "Extra" to "Node-99"), store.getSelections(created.id))

            // External index corruption on disk must be detected and recovered.
            val indexFile = File(tempDir, "profiles_index.json")
            indexFile.writeText("{corrupt")
            indexFile.setLastModified(System.currentTimeMillis() + 5_000L)
            assertEquals(2, store.listProfiles().second.size)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
