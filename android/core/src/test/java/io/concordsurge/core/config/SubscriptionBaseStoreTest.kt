package io.concordsurge.core.config

import io.concordsurge.shared.model.RulePlacement
import io.concordsurge.shared.model.ShelvedSubscriptionRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class SubscriptionBaseStoreTest {

    @Test
    fun savesGzipBaselineAndShelvedRulesLosslessly() {
        val root = createTempDirectory("sub-base-gzip").toFile()
        try {
            val store = SubscriptionBaseStore(root)
            assertFalse(store.hasBase("sub_1"))
            assertNull(store.readBase("sub_1"))

            val yaml = buildString {
                appendLine("# remote subscription")
                appendLine("mode: rule")
                appendLine("proxies:")
                repeat(30) { i ->
                    appendLine("  - { name: HK-$i, type: ss, server: 1.2.3.$i, port: 8388, cipher: aes-128-gcm, password: secret-$i }")
                }
            }
            val shelved = listOf(
                ShelvedSubscriptionRule(
                    rule = "DOMAIN-SUFFIX,openai.com,US-Special",
                    target = "US-Special",
                    placement = RulePlacement.TOP,
                    anchorRule = null,
                    shelvedAtMs = 1_700_000_000_000L,
                ),
            )

            val savedMeta = store.saveBase(
                profileId = "sub_1",
                remoteYaml = yaml,
                shelvedRules = shelved,
                timestampMs = 1_700_000_000_000L,
            )
            assertTrue(store.hasBase("sub_1"))
            assertEquals(64, savedMeta.baseSha256.length)
            assertEquals(shelved, savedMeta.shelvedRules)

            // Verify base.yaml.gz uses GZIP compression (0x1F 0x8B) and is smaller than raw UTF-8.
            val gzFile = File(File(root, "sub_1"), "base.yaml.gz")
            assertTrue(gzFile.isFile)
            val rawBytes = gzFile.readBytes()
            assertTrue(rawBytes.size > 2)
            assertEquals(0x1f.toByte(), rawBytes[0])
            assertEquals(0x8b.toByte(), rawBytes[1])
            assertTrue(rawBytes.size < yaml.toByteArray(Charsets.UTF_8).size)

            val snapshot = store.readBase("sub_1")
            assertNotNull(snapshot)
            assertEquals(yaml, snapshot!!.baseYaml)
            assertEquals(savedMeta.baseSha256, snapshot.meta.baseSha256)
            assertEquals(shelved, snapshot.meta.shelvedRules)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun recoversGracefullyWhenMetaJsonIsCorrupt() {
        val root = createTempDirectory("sub-base-corrupt").toFile()
        try {
            val store = SubscriptionBaseStore(root)
            val yaml = "mode: rule\nproxies: []\n"
            val meta = store.saveBase("sub_2", yaml)

            File(File(root, "sub_2"), "meta.json").writeText("{corrupt json!!!")
            val snapshot = store.readBase("sub_2")
            assertNotNull(snapshot)
            assertEquals(yaml, snapshot!!.baseYaml)
            assertEquals(meta.baseSha256, snapshot.meta.baseSha256)
            assertTrue(snapshot.meta.shelvedRules.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsPathTraversalIds() {
        val root = createTempDirectory("sub-base-traversal").toFile()
        try {
            val store = SubscriptionBaseStore(root)
            assertTrue(runCatching { store.saveBase("../escape", "mode: rule\n") }.isFailure)
            assertTrue(runCatching { store.readBase("../escape") }.isFailure)
            assertTrue(runCatching { store.hasBase("foo/bar") }.isFailure)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deletingProfileFromProfileStoreCleansItsRemoteBaseDirectory() {
        val tempRoot = createTempDirectory("sub-base-delete").toFile()
        try {
            val profilesDir = File(tempRoot, "profiles")
            val baseDir = File(tempRoot, "profiles_remote_base")
            val baseStore = SubscriptionBaseStore(baseDir)
            val profileStore = ProfileStore(profilesDir, subscriptionBaseStore = baseStore)

            val created = profileStore.createProfile(
                name = "Airport",
                yamlContent = "mode: rule\n",
                sourceUrl = "https://example.com/sub",
                activate = false,
            )
            baseStore.saveBase(created.id, "mode: rule\n")
            val createdBaseDir = File(baseDir, created.id)
            assertTrue(createdBaseDir.isDirectory)
            assertTrue(baseStore.hasBase(created.id))

            profileStore.delete(created.id)
            assertFalse("Remote baseline directory should be removed on profile delete", createdBaseDir.exists())
            assertFalse(baseStore.hasBase(created.id))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
