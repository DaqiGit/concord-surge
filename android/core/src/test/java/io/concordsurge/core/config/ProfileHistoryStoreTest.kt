package io.concordsurge.core.config

import io.concordsurge.shared.model.ProfileHistorySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class ProfileHistoryStoreTest {

    @Test
    fun savesGzipSnapshotAndReadsBackLosslessly() {
        val root = createTempDirectory("history-store-gzip").toFile()
        try {
            val store = ProfileHistoryStore(root)
            val prevYaml = buildString {
                appendLine("mode: rule")
                appendLine("proxies:")
                repeat(40) { i ->
                    appendLine("  - { name: Node-$i, type: ss, server: 1.2.3.$i, port: 8388, cipher: aes-128-gcm, password: secret-$i }")
                }
            }
            val nextYaml = prevYaml + "  - { name: Node-Extra, type: ss, server: 9.9.9.9, port: 443 }\n"

            val entry = store.recordBeforeOverwrite(
                profileId = "default",
                previousYaml = prevYaml,
                newYaml = nextYaml,
                source = ProfileHistorySource.MANUAL,
                timestampMs = 1_700_000_000_000L,
            )
            assertNotNull(entry)
            assertEquals("default", entry!!.profileId)
            assertEquals(ProfileHistorySource.MANUAL, entry.source)
            assertEquals(1, entry.addedLines)
            assertEquals(0, entry.removedLines)
            assertEquals(prevYaml.toByteArray(Charsets.UTF_8).size.toLong(), entry.byteSize)

            // Verify file on disk is GZIP compressed (magic bytes 0x1F 0x8B) and smaller than raw text.
            val gzFile = File(File(root, "default"), "${entry.id}.yaml.gz")
            assertTrue(gzFile.isFile)
            val rawBytes = gzFile.readBytes()
            assertTrue(rawBytes.size > 2)
            assertEquals(0x1f.toByte(), rawBytes[0])
            assertEquals(0x8b.toByte(), rawBytes[1])
            assertTrue(rawBytes.size < prevYaml.toByteArray(Charsets.UTF_8).size)

            val (loadedMeta, loadedYaml) = store.readSnapshot("default", entry.id)
            assertEquals(entry, loadedMeta)
            assertEquals(prevYaml, loadedYaml)

            // Identical overwrite is a no-op.
            assertNull(
                store.recordBeforeOverwrite(
                    profileId = "default",
                    previousYaml = nextYaml,
                    newYaml = nextYaml,
                    source = ProfileHistorySource.MANUAL,
                ),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deduplicatesBySha256AndBumpsEntryToTop() {
        val root = createTempDirectory("history-store-dedupe").toFile()
        try {
            val store = ProfileHistoryStore(root)
            val v1 = "mode: rule\nlog-level: info\n"
            val v2 = "mode: global\nlog-level: info\n"
            val v3 = "mode: direct\nlog-level: debug\n"

            val first = store.recordBeforeOverwrite("default", v1, v2, ProfileHistorySource.MANUAL, timestampMs = 1000L)!!
            val second = store.recordBeforeOverwrite("default", v2, v3, ProfileHistorySource.REMOTE, timestampMs = 2000L)!!
            // Archive v1 again with a newer timestamp and different source.
            val bumped = store.recordBeforeOverwrite("default", v1, v3, ProfileHistorySource.REMOTE, timestampMs = 3000L)!!

            assertEquals(first.id, bumped.id)
            assertEquals(3000L, bumped.timestampMs)
            assertEquals(ProfileHistorySource.REMOTE, bumped.source)

            val list = store.list("default")
            assertEquals(2, list.size)
            assertEquals(first.id, list[0].id)
            assertEquals(second.id, list[1].id)

            val gzFiles = File(root, "default").listFiles().orEmpty().filter { it.name.endsWith(".yaml.gz") }
            assertEquals(2, gzFiles.size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun enforcesTotalQuotaOf20AndCleansOrphanSnapshotFiles() {
        val root = createTempDirectory("history-store-cap20").toFile()
        try {
            val store = ProfileHistoryStore(root)
            val recordedIds = mutableListOf<String>()
            for (i in 1..25) {
                val entry = store.recordBeforeOverwrite(
                    profileId = "default",
                    previousYaml = "version: $i\n",
                    newYaml = "version: ${i + 1}\n",
                    source = if (i % 2 == 0) ProfileHistorySource.REMOTE else ProfileHistorySource.MANUAL,
                    timestampMs = 1_000L + i,
                )!!
                recordedIds += entry.id
            }

            val list = store.list("default")
            assertEquals(ProfileHistoryStore.MAX_ENTRIES_PER_PROFILE, list.size)
            // Newest 20 survive (versions 25 down to 6); oldest 5 (versions 1..5) evicted.
            assertEquals(recordedIds.last(), list.first().id)
            assertEquals(recordedIds[5], list.last().id)

            val gzNames = File(root, "default").listFiles().orEmpty()
                .filter { it.name.endsWith(".yaml.gz") }
                .map { it.name.removeSuffix(".yaml.gz") }
                .toSet()
            assertEquals(list.map { it.id }.toSet(), gzNames)
            for (evicted in recordedIds.take(5)) {
                assertFalse("Evicted snapshot $evicted should be deleted from disk", evicted in gzNames)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun enforcesSubscriptionQuotaOf5IndependentlyFromManualAndRemote() {
        val root = createTempDirectory("history-store-sub-cap5").toFile()
        try {
            val store = ProfileHistoryStore(root)
            // Seed 16 manual/remote versions first.
            val nonSubIds = mutableListOf<String>()
            for (i in 1..16) {
                nonSubIds += store.recordBeforeOverwrite(
                    profileId = "p_sub",
                    previousYaml = "manual: $i\n",
                    newYaml = "manual: ${i + 1}\n",
                    source = if (i % 3 == 0) ProfileHistorySource.REMOTE else ProfileHistorySource.MANUAL,
                    timestampMs = 1_000L + i,
                )!!.id
            }
            // Add 8 subscription updates: only the newest 5 subscription snapshots should remain,
            // and 15 non-subscription snapshots remain (15 + 5 = 20 total; oldest 1 manual evicted by total cap).
            val subIds = mutableListOf<String>()
            for (j in 1..8) {
                subIds += store.recordBeforeOverwrite(
                    profileId = "p_sub",
                    previousYaml = "sub: $j\n",
                    newYaml = "sub: ${j + 1}\n",
                    source = ProfileHistorySource.SUBSCRIPTION,
                    timestampMs = 2_000L + j,
                )!!.id
            }

            val list = store.list("p_sub")
            assertEquals(20, list.size)
            val retainedSubs = list.filter { it.source == ProfileHistorySource.SUBSCRIPTION }
            assertEquals(ProfileHistoryStore.MAX_SUBSCRIPTION_ENTRIES, retainedSubs.size)
            // Newest 5 subscription snapshots retained (8, 7, 6, 5, 4); oldest 3 (1, 2, 3) evicted.
            assertEquals(subIds.takeLast(5).reversed(), retainedSubs.map { it.id })
            // Non-subscription entries kept: 15 newest of the 16 (entries 2..16).
            val retainedNonSubs = list.filterNot { it.source == ProfileHistorySource.SUBSCRIPTION }
            assertEquals(15, retainedNonSubs.size)
            assertFalse(nonSubIds.first() in retainedNonSubs.map { it.id })
            assertTrue(nonSubIds[1] in retainedNonSubs.map { it.id })

            // Orphan files deleted cleanly.
            val gzCount = File(root, "p_sub").listFiles().orEmpty().count { it.name.endsWith(".yaml.gz") }
            assertEquals(20, gzCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deletingProfileFromProfileStoreCleansItsHistoryDirectory() {
        val tempRoot = createTempDirectory("history-store-delete").toFile()
        try {
            val profilesDir = File(tempRoot, "profiles")
            val historyDir = File(tempRoot, "profiles_history")
            val historyStore = ProfileHistoryStore(historyDir)
            val profileStore = ProfileStore(profilesDir, historyStore = historyStore)

            val created = profileStore.createProfile(
                name = "Disposable.yaml",
                yamlContent = "mode: rule\n",
                activate = false,
            )
            historyStore.recordBeforeOverwrite(
                profileId = created.id,
                previousYaml = "mode: rule\n",
                newYaml = "mode: global\n",
                source = ProfileHistorySource.MANUAL,
            )
            val createdHistoryDir = File(historyDir, created.id)
            assertTrue(createdHistoryDir.isDirectory)
            assertEquals(1, historyStore.list(created.id).size)

            profileStore.delete(created.id)
            assertFalse("History directory should be removed when profile is deleted", createdHistoryDir.exists())
            assertTrue(historyStore.list(created.id).isEmpty())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun toleratesCorruptIndexJsonAndRecoversOnNextWrite() {
        val root = createTempDirectory("history-store-corrupt").toFile()
        try {
            val profileDir = File(root, "default").apply { mkdirs() }
            File(profileDir, "index.json").writeText("{not valid json!!!")
            File(profileDir, "orphan.yaml.gz").writeText("garbage")

            val store = ProfileHistoryStore(root)
            assertTrue(store.list("default").isEmpty())

            val saved = store.recordBeforeOverwrite(
                profileId = "default",
                previousYaml = "mode: rule\n",
                newYaml = "mode: global\n",
                source = ProfileHistorySource.MANUAL,
            )
            assertNotNull(saved)
            assertEquals(1, store.list("default").size)
            assertFalse(File(profileDir, "orphan.yaml.gz").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsPathTraversalIds() {
        val root = createTempDirectory("history-store-traversal").toFile()
        try {
            val store = ProfileHistoryStore(root)
            assertTrue(
                runCatching {
                    store.recordBeforeOverwrite("../escape", "a\n", "b\n", ProfileHistorySource.MANUAL)
                }.isFailure,
            )
            assertTrue(
                runCatching {
                    store.readSnapshot("default", "../../etc/passwd")
                }.isFailure,
            )
        } finally {
            root.deleteRecursively()
        }
    }
}
