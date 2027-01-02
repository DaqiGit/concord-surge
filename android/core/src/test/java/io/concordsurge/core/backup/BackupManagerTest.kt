package io.concordsurge.core.backup

import io.concordsurge.core.config.ProfileHistoryStore
import io.concordsurge.core.config.ProfileIdValidator
import io.concordsurge.core.config.ProfileStore
import io.concordsurge.core.config.SubscriptionBaseStore
import io.concordsurge.core.jni.ConcordFrameReceiver
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.jni.ConcordTransport
import io.concordsurge.core.rpc.JsonRpcClient
import io.concordsurge.core.runtime.CoreRuntime
import io.concordsurge.core.runtime.StartupRecoveryGate
import io.concordsurge.core.settings.SettingsStore
import io.concordsurge.shared.model.SubscriptionAutoUpdateMode
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BackupManagerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private data class TestCaPair(
        val certPem: String,
        val keyPem: String,
    )

    private val caPairA: TestCaPair by lazy { generateTestCertPair(isCa = true, commonName = "Concord Test CA A") }
    private val caPairB: TestCaPair by lazy { generateTestCertPair(isCa = true, commonName = "Concord Test CA B") }
    private val leafPair: TestCaPair by lazy { generateTestCertPair(isCa = false, commonName = "Not A CA Leaf") }

    private fun seedWorkspace(
        root: File,
        profileMode: String = "rule",
        caPair: TestCaPair = caPairA,
    ) {
        File(root, "concord/profiles/default.yaml").apply {
            parentFile?.mkdirs()
            writeText("mode: $profileMode\nproxies: []\nrules:\n  - MATCH,DIRECT\n")
        }
        File(root, "concord/profiles/profiles_index.json").writeText(
            """{"activeId":"default","profiles":[{"id":"default","name":"default.yaml"}]}""",
        )
        File(root, "concord/profiles/selections.json").writeText("""{"byProfile":{"default":{"PROXY":"HK-01"}}}""")
        File(root, "concord/profiles/active.effective.yaml").writeText("ephemeral: true\n")
        File(root, "concord/profiles_remote_base/p_sub/base.yaml.gz").apply {
            parentFile?.mkdirs()
            writeText("base-data")
        }
        File(root, "concord/mitm/modules/adblock.sgmodule").apply {
            parentFile?.mkdirs()
            writeText("#!name=AdBlock\n")
        }
        File(root, "concord/mitm/resources/script.js").apply {
            parentFile?.mkdirs()
            writeText("console.log('hi');\n")
        }
        File(root, "concord/mitm/ca.key").apply {
            parentFile?.mkdirs()
            writeText(caPair.keyPem)
        }
        File(root, "concord/mitm/ca.crt").writeText(caPair.certPem)
        File(root, "concord/settings.json").writeText("""{"memoryBudget":"CAPTURE","maxRequests":1000}""")
        File(root, "scripting/scripts/hello.js").apply {
            parentFile?.mkdirs()
            writeText("Widget.present({text:'ok'});\n")
        }
    }

    private fun listZipEntries(zipBytes: ByteArray): Set<String> {
        val names = LinkedHashSet<String>()
        ZipInputStream(zipBytes.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                names += entry.name
                zis.closeEntry()
            }
        }
        return names
    }

    @Test
    fun plaintextZipRoundTripRestoresAllManagedDataAndRollbackSnapshotExcludesCaAndIsRestorable() {
        val srcRoot = folder.newFolder("src")
        seedWorkspace(srcRoot)

        val created = BackupManager.createBackup(
            filesDir = srcRoot,
            password = null,
            includeCaKey = false,
            uiPrefsJson = """{"batteryHintDismissed":true}""",
            appVersion = "1.2.22",
            nowMs = 1_700_000_000_000L,
        )

        assertFalse(created.encrypted)
        assertFalse(created.includeCaKey)
        assertTrue(BackupManager.isPlainZip(created.bytes))
        assertFalse(BackupManager.isEncryptedBackup(created.bytes))

        val entries = listZipEntries(created.bytes)
        assertTrue("concord/profiles/default.yaml" in entries)
        assertTrue("concord/profiles/selections.json" in entries)
        assertTrue("concord/profiles_remote_base/p_sub/base.yaml.gz" in entries)
        assertTrue("concord/mitm/modules/adblock.sgmodule" in entries)
        assertTrue("concord/mitm/resources/script.js" in entries)
        assertTrue("concord/settings.json" in entries)
        assertTrue("scripting/scripts/hello.js" in entries)
        assertTrue(BackupManager.UI_PREFS_ENTRY in entries)
        assertFalse("concord/profiles/active.effective.yaml" in entries)
        assertFalse("concord/mitm/ca.key" in entries)
        assertFalse("concord/mitm/ca.crt" in entries)

        val dstRoot = folder.newFolder("dst")
        seedWorkspace(dstRoot, profileMode = "direct", caPair = caPairB)

        val restored = BackupManager.restoreBackup(
            filesDir = dstRoot,
            archiveBytes = created.bytes,
            password = null,
            createRollbackSnapshot = true,
            nowMs = 1_700_000_100_000L,
        )

        assertFalse(restored.includedCaKey)
        assertEquals("""{"batteryHintDismissed":true}""", restored.uiPrefsJson)
        assertNotNull(restored.rollbackSnapshotFile)
        val snapFile = restored.rollbackSnapshotFile!!
        assertTrue(snapFile.isFile)
        // P0-2: Persisted pre_restore_*.zip MUST exclude CA private keys AND remain directly restorable.
        val snapEntries = listZipEntries(snapFile.readBytes())
        assertFalse("concord/mitm/ca.key" in snapEntries)
        assertFalse("concord/mitm/ca.crt" in snapEntries)
        val reRestoreDir = folder.newFolder("rerestore_snap")
        val snapOutcome = BackupManager.restoreBackup(
            filesDir = reRestoreDir,
            archiveBytes = snapFile.readBytes(),
            password = null,
            createRollbackSnapshot = false,
        )
        assertTrue(snapOutcome.restoredFileCount > 0)
        assertTrue(File(reRestoreDir, "concord/profiles/default.yaml").readText().contains("mode: direct"))

        // Destination received source profile while preserving its own local CA.
        assertTrue(File(dstRoot, "concord/profiles/default.yaml").readText().contains("mode: rule"))
        assertEquals(caPairB.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())
        assertEquals(caPairB.certPem, File(dstRoot, "concord/mitm/ca.crt").readText())
        assertFalse(File(dstRoot, BackupManager.RESTORE_TXN_REL_PATH).exists())
    }

    @Test
    fun aesGcmEncryptedRoundTripRespectsExplicitRestoreCaKeyOptInAndWrongPasswordRejection() {
        val srcRoot = folder.newFolder("enc_src")
        seedWorkspace(srcRoot, caPair = caPairA)

        val created = BackupManager.createBackup(
            filesDir = srcRoot,
            password = "correct-horse-battery-staple",
            includeCaKey = true,
            uiPrefsJson = """{"dnsHintDismissed":true}""",
            appVersion = "1.2.22",
        )

        assertTrue(created.encrypted)
        assertTrue(created.includeCaKey)
        assertTrue(BackupManager.isEncryptedBackup(created.bytes))
        assertFalse(BackupManager.isPlainZip(created.bytes))

        val dstRoot = folder.newFolder("enc_dst")
        seedWorkspace(dstRoot, caPair = caPairB)

        // Wrong password must fail with BackupDecryptionException.
        var wrongPwdFailed = false
        try {
            BackupManager.restoreBackup(dstRoot, created.bytes, password = "wrong-password")
        } catch (_: BackupManager.BackupDecryptionException) {
            wrongPwdFailed = true
        }
        assertTrue("Expected wrong password to throw BackupDecryptionException", wrongPwdFailed)

        // Tampered ciphertext byte must fail GCM authentication tag check.
        val tampered = created.bytes.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        var tamperedFailed = false
        try {
            BackupManager.restoreBackup(dstRoot, tampered, password = "correct-horse-battery-staple")
        } catch (_: BackupManager.BackupDecryptionException) {
            tamperedFailed = true
        }
        assertTrue("Expected tampered ciphertext to fail GCM authentication", tamperedFailed)

        // Default restoreCaKey=false must NOT overwrite existing local CA even for encrypted backups.
        val restoredWithoutCa = BackupManager.restoreBackup(
            filesDir = dstRoot,
            archiveBytes = created.bytes,
            password = "correct-horse-battery-staple",
            restoreCaKey = false,
        )
        assertFalse(restoredWithoutCa.includedCaKey)
        assertTrue(restoredWithoutCa.archiveHasCaKey)
        assertEquals(caPairB.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())
        assertEquals(caPairB.certPem, File(dstRoot, "concord/mitm/ca.crt").readText())

        // Explicit restoreCaKey=true restores the cryptographically matched CA pair.
        val restoredWithCa = BackupManager.restoreBackup(
            filesDir = dstRoot,
            archiveBytes = created.bytes,
            password = "correct-horse-battery-staple",
            restoreCaKey = true,
        )
        assertTrue(restoredWithCa.includedCaKey)
        assertEquals(caPairA.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())
        assertEquals(caPairA.certPem, File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals("""{"dnsHintDismissed":true}""", restoredWithCa.uiPrefsJson)
        // Temporary CA rollback directory must be deleted immediately after commit.
        val tempCaLeftovers = File(dstRoot, "concord/tmp").listFiles().orEmpty()
            .filter { it.name.startsWith("restore_ca_old_") }
        assertTrue("Temporary CA backup dir must be deleted on commit", tempCaLeftovers.isEmpty())
    }

    @Test
    fun rejectsMismatchedCaPairNonCaLeafCertAndMalformedPrivateKey() {
        val dstRoot = folder.newFolder("ca_crypto_dst")
        seedWorkspace(dstRoot, caPair = caPairB)

        val validProfileYaml = "mode: rule\nproxies: []\nrules:\n  - MATCH,DIRECT\n".toByteArray()
        val validManifest = """{"schemaVersion":1}""".toByteArray()

        // 1. Mismatched cert A + private key B -> rejected!
        val mismatchedArchive = BackupManager.encryptEnvelope(
            buildCustomZip(
                BackupManager.MANIFEST_ENTRY to validManifest,
                "concord/profiles/default.yaml" to validProfileYaml,
                "concord/mitm/ca.crt" to caPairA.certPem.toByteArray(),
                "concord/mitm/ca.key" to caPairB.keyPem.toByteArray(),
            ),
            "pw",
        )
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, mismatchedArchive, password = "pw", restoreCaKey = true)
        }

        // 2. Validly matched leaf cert (basicConstraints = -1, NOT a CA) -> rejected!
        val leafArchive = BackupManager.encryptEnvelope(
            buildCustomZip(
                BackupManager.MANIFEST_ENTRY to validManifest,
                "concord/profiles/default.yaml" to validProfileYaml,
                "concord/mitm/ca.crt" to leafPair.certPem.toByteArray(),
                "concord/mitm/ca.key" to leafPair.keyPem.toByteArray(),
            ),
            "pw",
        )
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, leafArchive, password = "pw", restoreCaKey = true)
        }

        // 3. Malformed/garbage private key PEM -> rejected!
        val malformedKeyArchive = BackupManager.encryptEnvelope(
            buildCustomZip(
                BackupManager.MANIFEST_ENTRY to validManifest,
                "concord/profiles/default.yaml" to validProfileYaml,
                "concord/mitm/ca.crt" to caPairA.certPem.toByteArray(),
                "concord/mitm/ca.key" to "-----BEGIN PRIVATE KEY-----\nNOT_VALID_DER\n-----END PRIVATE KEY-----\n".toByteArray(),
            ),
            "pw",
        )
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, malformedKeyArchive, password = "pw", restoreCaKey = true)
        }

        // Original CA must stay completely untouched.
        assertEquals(caPairB.certPem, File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals(caPairB.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())
    }

    @Test
    fun rejectsPlaintextZipCaOverwriteUnpairedCaAndArbitraryKeyFiles() {
        val dstRoot = folder.newFolder("ca_sec_dst")
        seedWorkspace(dstRoot, caPair = caPairB)

        val validProfileYaml = "mode: rule\nproxies: []\nrules:\n  - MATCH,DIRECT\n".toByteArray()
        val validManifest = """{"schemaVersion":1}""".toByteArray()

        val plainWithCa = buildCustomZip(
            BackupManager.MANIFEST_ENTRY to validManifest,
            "concord/profiles/default.yaml" to validProfileYaml,
            "concord/mitm/ca.crt" to caPairA.certPem.toByteArray(),
            "concord/mitm/ca.key" to caPairA.keyPem.toByteArray(),
        )
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, plainWithCa, password = null, restoreCaKey = false)
        }
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, plainWithCa, password = null, restoreCaKey = true)
        }

        val encArbitraryKey = BackupManager.encryptEnvelope(
            buildCustomZip(
                BackupManager.MANIFEST_ENTRY to validManifest,
                "concord/profiles/default.yaml" to validProfileYaml,
                "concord/mitm/other.key" to "BAD".toByteArray(),
            ),
            "pw",
        )
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, encArbitraryKey, password = "pw", restoreCaKey = true)
        }

        val encUnpaired = BackupManager.encryptEnvelope(
            buildCustomZip(
                BackupManager.MANIFEST_ENTRY to validManifest,
                "concord/profiles/default.yaml" to validProfileYaml,
                "concord/mitm/ca.key" to caPairA.keyPem.toByteArray(),
            ),
            "pw",
        )
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, encUnpaired, password = "pw", restoreCaKey = true)
        }

        assertEquals(caPairB.certPem, File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals(caPairB.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())
    }

    @Test
    fun coldStartRecoveryRevertsInterruptedApplyingTxnAndCleansCommittedTxn() {
        val srcRoot = folder.newFolder("crash_src")
        seedWorkspace(srcRoot, profileMode = "global", caPair = caPairA)
        File(srcRoot, "concord/settings.json").writeText("""{"memoryBudget":"MINIMAL","maxRequests":500}""")

        val archive = BackupManager.createBackup(
            filesDir = srcRoot,
            password = "secret-password",
            includeCaKey = true,
        )

        // Scenario 1: Process killed mid-restore while journal is APPLYING (after swap, before commit).
        val dstCrashApplying = folder.newFolder("crash_applying_dst")
        seedWorkspace(dstCrashApplying, profileMode = "rule", caPair = caPairB)
        File(dstCrashApplying, "concord/settings.json").writeText("""{"memoryBudget":"CAPTURE","maxRequests":1000}""")

        val pending = BackupManager.beginRestore(
            filesDir = dstCrashApplying,
            archiveBytes = archive.bytes,
            password = "secret-password",
            restoreCaKey = true,
        )
        assertTrue(File(dstCrashApplying, BackupManager.RESTORE_TXN_REL_PATH).isFile)
        assertTrue(File(dstCrashApplying, "concord/profiles/default.yaml").readText().contains("mode: global"))
        assertEquals(caPairA.keyPem, File(dstCrashApplying, "concord/mitm/ca.key").readText())

        // Simulate abrupt process kill: abandon `pending` without commit/rollback, then cold-start recover!
        @Suppress("UNUSED_VARIABLE")
        val abandoned = pending
        assertTrue(BackupManager.recoverInterruptedRestore(dstCrashApplying))

        assertFalse(File(dstCrashApplying, BackupManager.RESTORE_TXN_REL_PATH).exists())
        assertTrue(File(dstCrashApplying, "concord/profiles/default.yaml").readText().contains("mode: rule"))
        assertTrue(File(dstCrashApplying, "concord/settings.json").readText().contains("CAPTURE"))
        assertEquals(caPairB.certPem, File(dstCrashApplying, "concord/mitm/ca.crt").readText())
        assertEquals(caPairB.keyPem, File(dstCrashApplying, "concord/mitm/ca.key").readText())
        val leftovers = dstCrashApplying.walkTopDown().filter { ".old_" in it.name || it.name.startsWith("restore_ca_old_") }.toList()
        assertTrue("Expected no leftovers after APPLYING recovery, found: $leftovers", leftovers.isEmpty())

        // Scenario 2: Process killed AFTER writing COMMITTED journal before cleaning .old backups.
        val dstCrashCommitted = folder.newFolder("crash_committed_dst")
        seedWorkspace(dstCrashCommitted, profileMode = "rule", caPair = caPairB)
        val pending2 = BackupManager.beginRestore(
            filesDir = dstCrashCommitted,
            archiveBytes = archive.bytes,
            password = "secret-password",
            restoreCaKey = true,
        )
        val txnFile = File(dstCrashCommitted, BackupManager.RESTORE_TXN_REL_PATH)
        txnFile.writeText(txnFile.readText().replace("\"APPLYING\"", "\"COMMITTED\""))
        @Suppress("UNUSED_VARIABLE")
        val abandoned2 = pending2

        assertTrue(BackupManager.recoverInterruptedRestore(dstCrashCommitted))
        assertFalse(txnFile.exists())
        assertTrue(File(dstCrashCommitted, "concord/profiles/default.yaml").readText().contains("mode: global"))
        assertEquals(caPairA.keyPem, File(dstCrashCommitted, "concord/mitm/ca.key").readText())
        val leftovers2 = dstCrashCommitted.walkTopDown().filter { ".old_" in it.name || it.name.startsWith("restore_ca_old_") }.toList()
        assertTrue("Expected no leftovers after COMMITTED recovery, found: $leftovers2", leftovers2.isEmpty())
    }

    @Test
    fun createBackupEnforcesSharedLimitsSoOversizedExportsFailBeforeCompleting() {
        val srcRoot = folder.newFolder("create_limits_src")
        seedWorkspace(srcRoot)
        // Add a 64 KiB file in resources and enforce tighter test limits matching restore contract.
        File(srcRoot, "concord/mitm/resources/large.bin").writeBytes(ByteArray(64 * 1024) { it.toByte() })

        // Single entry exceeds maxEntryBytes -> rejected on create!
        assertThrowsSecurity {
            BackupManager.createBackup(
                filesDir = srcRoot,
                password = null,
                maxEntryBytes = 32 * 1024L,
            )
        }

        // Total uncompressed exceeds maxTotalBytes -> rejected on create!
        assertThrowsSecurity {
            BackupManager.createBackup(
                filesDir = srcRoot,
                password = null,
                maxTotalBytes = 48 * 1024L,
            )
        }

        // Entry count exceeds maxEntries -> rejected on create!
        assertThrowsSecurity {
            BackupManager.createBackup(
                filesDir = srcRoot,
                password = null,
                maxEntries = 3,
            )
        }

        // Final archive size exceeds maxArchiveBytes -> rejected on create!
        val randomBytes = ByteArray(48 * 1024).also { java.util.Random(42L).nextBytes(it) }
        File(srcRoot, "concord/mitm/resources/large.bin").writeBytes(randomBytes)
        assertThrowsSecurity {
            BackupManager.createBackup(
                filesDir = srcRoot,
                password = "pw",
                maxArchiveBytes = 16 * 1024L,
            )
        }
    }

    @Test
    fun rejectsMalformedOrWrongTypeSettingsJsonDuringPreValidationAndStrictReload() {
        val dstRoot = folder.newFolder("bad_settings_dst")
        seedWorkspace(dstRoot)

        val badSettingsZip = buildCustomZip(
            BackupManager.MANIFEST_ENTRY to """{"schemaVersion":1}""".toByteArray(),
            "concord/profiles/default.yaml" to "mode: global\nproxies: []\nrules:\n  - MATCH,DIRECT\n".toByteArray(),
            "concord/settings.json" to """{"memoryBudget":"CAPTURE","maxRequests":"NOT_A_NUMBER"}""".toByteArray(),
        )

        var rejected = false
        try {
            BackupManager.restoreBackup(dstRoot, badSettingsZip, password = null)
        } catch (_: IOException) {
            rejected = true
        }
        assertTrue("Expected wrong-type settings.json to be rejected before mutating live data", rejected)
        // Live data untouched
        assertTrue(File(dstRoot, "concord/profiles/default.yaml").readText().contains("mode: rule"))
        assertTrue(File(dstRoot, "concord/settings.json").readText().contains("1000"))

        // SettingsStore.reloadFromDiskStrict must also throw rather than silently defaulting.
        val corruptSettingsFile = File(folder.newFolder("strict_settings"), "settings.json").apply {
            writeText("""{"maxRequests":"invalid-int"}""")
        }
        val store = SettingsStore(corruptSettingsFile)
        assertTrue(runCatching { store.reloadFromDiskStrict() }.isFailure)
    }

    @Test
    fun rejectsMaliciousProfileIdsInBackupAndPreventsTraversalDelete() {
        val dstRoot = folder.newFolder("malicious_id_dst")
        seedWorkspace(dstRoot)
        val sentinel = File(dstRoot, "concord/keep_me.txt").apply { writeText("DO-NOT-DELETE") }

        val validYaml = "mode: rule\nproxies: []\nrules:\n  - MATCH,DIRECT\n".toByteArray()
        for (evilId in listOf("..", ".", "../escape", "a/b", "a\\b", "")) {
            val badZip = buildCustomZip(
                BackupManager.MANIFEST_ENTRY to """{"schemaVersion":1}""".toByteArray(),
                "concord/profiles/default.yaml" to validYaml,
                "concord/profiles/profiles_index.json" to
                    """{"activeId":"default","profiles":[{"id":"default","name":"ok.yaml"},{"id":"${evilId.replace("\\", "\\\\")}","name":"evil.yaml"}]}""".toByteArray(),
            )
            assertThrowsSecurity {
                BackupManager.restoreBackup(dstRoot, badZip, password = null)
            }
        }

        val historyStore = ProfileHistoryStore(File(dstRoot, "concord/profiles_history"))
        val baseStore = SubscriptionBaseStore(File(dstRoot, "concord/profiles_remote_base"))
        val profileStore = ProfileStore(
            profilesDir = File(dstRoot, "concord/profiles"),
            historyStore = historyStore,
            subscriptionBaseStore = baseStore,
        )
        assertFalse(ProfileIdValidator.isValidId(".."))
        assertFalse(ProfileIdValidator.isValidId("."))
        assertFalse(ProfileIdValidator.isValidId("foo..bar"))
        assertFalse(ProfileIdValidator.isValidId("a/b"))
        assertFalse(ProfileIdValidator.isValidId("a\\b"))

        historyStore.deleteProfileHistory("..")
        historyStore.deleteProfileHistory(".")
        baseStore.deleteBase("..")
        baseStore.deleteBase(".")
        assertTrue(runCatching { profileStore.delete("..") }.isFailure)
        assertTrue(sentinel.isFile)
        assertEquals("DO-NOT-DELETE", sentinel.readText())
    }

    @Test
    fun includeCaKeyRequiresPassword() {
        val srcRoot = folder.newFolder("ca_req")
        seedWorkspace(srcRoot)

        var threw = false
        try {
            BackupManager.createBackup(
                filesDir = srcRoot,
                password = "",
                includeCaKey = true,
            )
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("includeCaKey=true without password must throw IllegalArgumentException", threw)
    }

    @Test
    fun zipSlipAttacksAreBlockedBeforeTouchingLiveFiles() {
        val dstRoot = folder.newFolder("zipslip_dst")
        val sentinel = File(dstRoot, "concord/profiles/keep.yaml").apply {
            parentFile?.mkdirs()
            writeText("keep: true\n")
        }

        val evilPaths = listOf(
            "../escaped.txt",
            "concord/profiles/../../escaped.txt",
            "/etc/passwd",
            "concord\\profiles\\..\\..\\evil.txt",
            "unauthorized/evil.txt",
        )

        for (evilPath in evilPaths) {
            val badZip = buildCustomZip(
                BackupManager.MANIFEST_ENTRY to """{"schemaVersion":1}""".toByteArray(),
                evilPath to "pwned".toByteArray(),
            )
            assertThrowsSecurity {
                BackupManager.restoreBackup(dstRoot, badZip, password = null)
            }
        }

        assertEquals("keep: true\n", sentinel.readText())
        assertNull(dstRoot.parentFile?.let { File(it, "escaped.txt").takeIf(File::exists) })
    }

    @Test
    fun enforcesMaxArchiveBytesZipBombAndRejectsDirectoryEntriesWithPayload() {
        val dstRoot = folder.newFolder("limits_dst")
        val largePayload = ByteArray(1024 * 128) { 'A'.code.toByte() }
        val bombZip = buildCustomZip(
            BackupManager.MANIFEST_ENTRY to """{"schemaVersion":1}""".toByteArray(),
            "concord/profiles/huge.yaml" to largePayload,
        )

        assertThrowsSecurity {
            BackupManager.restoreBackup(
                filesDir = dstRoot,
                archiveBytes = bombZip,
                password = null,
                maxTotalBytes = 32 * 1024L,
            )
        }

        assertThrowsSecurity {
            BackupManager.restoreBackup(
                filesDir = dstRoot,
                archiveBytes = bombZip,
                password = null,
                maxArchiveBytes = (bombZip.size - 1).toLong(),
            )
        }

        val dirPayloadZip = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry(BackupManager.MANIFEST_ENTRY))
                zos.write("""{"schemaVersion":1}""".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("concord/profiles/sub/"))
                zos.write("hidden-dir-payload".toByteArray())
                zos.closeEntry()
            }
        }.toByteArray()
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, dirPayloadZip, password = null)
        }
    }

    @Test
    fun atomicRollbackRestoresDirectoriesSettingsAndCaOnMidApplyAndReloadFailure() {
        val srcRoot = folder.newFolder("rb_src")
        seedWorkspace(srcRoot, profileMode = "global", caPair = caPairA)
        File(srcRoot, "concord/settings.json").writeText("""{"memoryBudget":"MINIMAL","maxRequests":500}""")

        val archive = BackupManager.createBackup(
            filesDir = srcRoot,
            password = "secret-password",
            includeCaKey = true,
        )

        val dstRoot = folder.newFolder("rb_dst")
        seedWorkspace(dstRoot, profileMode = "rule", caPair = caPairB)
        File(dstRoot, "concord/settings.json").writeText("""{"memoryBudget":"CAPTURE","maxRequests":1000}""")

        var midApplyFailed = false
        try {
            BackupManager.beginRestore(
                filesDir = dstRoot,
                archiveBytes = archive.bytes,
                password = "secret-password",
                restoreCaKey = true,
                faultInjector = { step ->
                    if (step == "ca:ca.key") throw IOException("simulated disk full during ca.key")
                },
            )
        } catch (_: IOException) {
            midApplyFailed = true
        }
        assertTrue(midApplyFailed)
        assertTrue(File(dstRoot, "concord/profiles/default.yaml").readText().contains("mode: rule"))
        assertTrue(File(dstRoot, "concord/settings.json").readText().contains("CAPTURE"))
        assertEquals(caPairB.certPem, File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals(caPairB.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())

        var reloadFailed = false
        try {
            BackupManager.restoreBackup(
                filesDir = dstRoot,
                archiveBytes = archive.bytes,
                password = "secret-password",
                restoreCaKey = true,
                onBeforeCommit = {
                    throw IOException("simulated core reapplyActiveLocked failure")
                },
            )
        } catch (_: IOException) {
            reloadFailed = true
        }
        assertTrue(reloadFailed)
        assertTrue(File(dstRoot, "concord/profiles/default.yaml").readText().contains("mode: rule"))
        assertTrue(File(dstRoot, "concord/settings.json").readText().contains("CAPTURE"))
        assertEquals(caPairB.certPem, File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals(caPairB.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())

        val leftovers = dstRoot.walkTopDown().filter { ".old_" in it.name || it.name.startsWith("restore_ca_old_") }.toList()
        assertTrue("Expected no leftovers after rollback, found: $leftovers", leftovers.isEmpty())
        assertFalse(File(dstRoot, BackupManager.RESTORE_TXN_REL_PATH).exists())
    }

    @Test
    fun partialBackupDoesNotWipeUndeclaredOptionalDirectories() {
        val dstRoot = folder.newFolder("partial_dst")
        seedWorkspace(dstRoot)

        val partialZip = buildCustomZip(
            BackupManager.MANIFEST_ENTRY to """{"schemaVersion":1}""".toByteArray(),
            "concord/profiles/default.yaml" to "mode: global\nproxies: []\nrules:\n  - MATCH,DIRECT\n".toByteArray(),
        )

        BackupManager.restoreBackup(dstRoot, partialZip, password = null)

        assertTrue(File(dstRoot, "concord/profiles/default.yaml").readText().contains("mode: global"))
        assertTrue(File(dstRoot, "concord/mitm/modules/adblock.sgmodule").isFile)
        assertTrue(File(dstRoot, "concord/mitm/resources/script.js").isFile)
        assertTrue(File(dstRoot, "concord/profiles_remote_base/p_sub/base.yaml.gz").isFile)
    }

    @Test
    fun rollbackFailurePreservesCaBackupAndJournalForColdStartRetry() {
        val srcRoot = folder.newFolder("rb_ca_fail_src")
        seedWorkspace(srcRoot, profileMode = "global", caPair = caPairA)
        val archive = BackupManager.createBackup(
            filesDir = srcRoot,
            password = "secret-password",
            includeCaKey = true,
        )

        val dstRoot = folder.newFolder("rb_ca_fail_dst")
        seedWorkspace(dstRoot, profileMode = "rule", caPair = caPairB)

        val pending = BackupManager.beginRestore(
            filesDir = dstRoot,
            archiveBytes = archive.bytes,
            password = "secret-password",
            restoreCaKey = true,
            rollbackFaultInjector = { targetRelPath ->
                if (targetRelPath == "concord/mitm/ca.key") {
                    throw IOException("simulated ca.key rename failure during rollback")
                }
            },
        )
        assertEquals(caPairA.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())

        // Rollback fails on ca.key -> MUST NOT delete journal or temporary CA backup directory!
        var rollbackThrew = false
        try {
            pending.rollback()
        } catch (_: IOException) {
            rollbackThrew = true
        }
        assertTrue("Expected rollback() to throw when ca.key restore fails", rollbackThrew)
        assertTrue(
            "Restore txn journal must remain on disk when rollback encounters errors",
            File(dstRoot, BackupManager.RESTORE_TXN_REL_PATH).isFile,
        )
        val preservedCaBackupDirs = File(dstRoot, "concord/tmp").listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("restore_ca_old_") }
        assertEquals(1, preservedCaBackupDirs.size)
        val preservedCaKey = File(preservedCaBackupDirs.single(), "ca.key")
        assertTrue("Original CA private key backup must be preserved on rollback failure", preservedCaKey.isFile)
        assertEquals(caPairB.keyPem, preservedCaKey.readText())

        // Subsequent cold-start recovery retries cleanly and restores original CA + cleans up.
        assertTrue(BackupManager.recoverInterruptedRestore(dstRoot))
        assertFalse(File(dstRoot, BackupManager.RESTORE_TXN_REL_PATH).exists())
        assertTrue(File(dstRoot, "concord/profiles/default.yaml").readText().contains("mode: rule"))
        assertEquals(caPairB.certPem, File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals(caPairB.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())
        val leftovers = File(dstRoot, "concord/tmp").listFiles().orEmpty()
            .filter { it.name.startsWith("restore_ca_old_") || it.name.startsWith("restore_staging_") }
        assertTrue("Expected all temp restore dirs cleaned after successful retry: $leftovers", leftovers.isEmpty())
    }

    @Test
    fun commitJournalWriteFailureTriggersFullRollbackAndCommittedCannotRollBack() {
        val srcRoot = folder.newFolder("commit_fail_src")
        seedWorkspace(srcRoot, profileMode = "global", caPair = caPairA)
        File(srcRoot, "concord/settings.json").writeText("""{"memoryBudget":"MINIMAL","maxRequests":500}""")
        val archive = BackupManager.createBackup(
            filesDir = srcRoot,
            password = "secret-password",
            includeCaKey = true,
        )

        val dstRoot = folder.newFolder("commit_fail_dst")
        seedWorkspace(dstRoot, profileMode = "rule", caPair = caPairB)
        File(dstRoot, "concord/settings.json").writeText("""{"memoryBudget":"CAPTURE","maxRequests":1000}""")

        // 1. Failing writeRestoreTxn(COMMITTED) during restoreBackup must roll back everything.
        var commitFailed = false
        try {
            BackupManager.restoreBackup(
                filesDir = dstRoot,
                archiveBytes = archive.bytes,
                password = "secret-password",
                restoreCaKey = true,
                commitFaultInjector = { throw IOException("simulated disk full writing COMMITTED") },
            )
        } catch (_: IOException) {
            commitFailed = true
        }
        assertTrue(commitFailed)
        assertTrue(File(dstRoot, "concord/profiles/default.yaml").readText().contains("mode: rule"))
        assertTrue(File(dstRoot, "concord/settings.json").readText().contains("CAPTURE"))
        assertEquals(caPairB.certPem, File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals(caPairB.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())
        assertFalse(File(dstRoot, BackupManager.RESTORE_TXN_REL_PATH).exists())

        // 2. Direct PendingRestore: failed markCommitted leaves isCommitted == false so rollback works.
        val pendingFail = BackupManager.beginRestore(
            filesDir = dstRoot,
            archiveBytes = archive.bytes,
            password = "secret-password",
            restoreCaKey = true,
            commitFaultInjector = { throw IOException("commit write failed") },
        )
        assertTrue(runCatching { pendingFail.markCommitted() }.isFailure)
        assertFalse(pendingFail.isCommitted)
        pendingFail.rollback()
        assertTrue(File(dstRoot, "concord/profiles/default.yaml").readText().contains("mode: rule"))
        assertEquals(caPairB.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())

        // 3. Once markCommitted succeeds, isCommitted == true and rollback() is forbidden.
        val pendingOk = BackupManager.beginRestore(
            filesDir = dstRoot,
            archiveBytes = archive.bytes,
            password = "secret-password",
            restoreCaKey = false,
        )
        pendingOk.markCommitted()
        assertTrue(pendingOk.isCommitted)
        assertTrue(runCatching { pendingOk.rollback() }.isFailure)
        pendingOk.cleanupAfterCommit()
        assertFalse(File(dstRoot, BackupManager.RESTORE_TXN_REL_PATH).exists())
        assertTrue(File(dstRoot, "concord/profiles/default.yaml").readText().contains("mode: global"))
    }

    @Test
    fun startupRecoveryGateBlocksStoreInitOnFailureAndUnblocksAfterRetry() {
        var shouldFail = true
        var initCount = 0
        val gate = StartupRecoveryGate(
            recover = {
                if (shouldFail) throw IOException("simulated interrupted txn recovery failure")
                true
            },
            initStores = { initCount++ },
        )

        val first = gate.ensureInitialized()
        assertTrue(first.isFailure)
        assertFalse(gate.initialized)
        assertEquals(0, initCount)
        assertNotNull(gate.restoreRecoveryError)
        assertTrue(runCatching { gate.checkHealthy() }.isFailure)

        // Still failing on retry -> remains blocked.
        val failedRetry = gate.retryRecovery()
        assertTrue(failedRetry.isFailure)
        assertEquals(0, initCount)
        assertTrue(runCatching { gate.checkHealthy() }.isFailure)

        // Once underlying fault clears, retryRecovery succeeds, initializes stores once, and unblocks.
        shouldFail = false
        val okRetry = gate.retryRecovery()
        assertTrue(okRetry.isSuccess)
        assertTrue(gate.initialized)
        assertNull(gate.restoreRecoveryError)
        assertEquals(1, initCount)
        gate.checkHealthy()

        // Idempotent subsequent retry does not re-run initStores.
        assertTrue(gate.retryRecovery().isSuccess)
        assertEquals(1, initCount)
    }

    @Test
    fun runtimeRollbackFailureBlocksCoreRuntimeMutationsNativeInitAndUnblocksOnRetry() = runTest {
        val srcRoot = folder.newFolder("rt_rb_src")
        seedWorkspace(srcRoot, profileMode = "global", caPair = caPairA)
        val archive = BackupManager.createBackup(
            filesDir = srcRoot,
            password = "secret-password",
            includeCaKey = true,
        )

        val dstRoot = folder.newFolder("rt_rb_dst")
        seedWorkspace(dstRoot, profileMode = "rule", caPair = caPairB)

        var initCount = 0
        var recoveredReloadCount = 0
        val gate = StartupRecoveryGate(
            recover = { BackupManager.recoverInterruptedRestore(dstRoot) },
            initStores = { initCount++ },
            onRecoveredWhenInitialized = { recoveredReloadCount++ },
        )
        assertTrue(gate.ensureInitialized().isSuccess)
        assertEquals(1, initCount)
        assertFalse(gate.isBlocked)

        CoreRuntime.installStartupGateForTesting(gate)
        try {
            assertTrue(CoreRuntime.isStartupRecoveryHealthy())

            val pending = BackupManager.beginRestore(
                filesDir = dstRoot,
                archiveBytes = archive.bytes,
                password = "secret-password",
                restoreCaKey = true,
                rollbackFaultInjector = { targetRelPath ->
                    if (targetRelPath == "concord/mitm/ca.key") {
                        throw IOException("simulated runtime ca.key rollback failure")
                    }
                },
            )

            var reloadAfterRollbackCalled = false
            val res = CoreRuntime.finalizePendingRestoreLocked(
                pending = pending,
                reloadAndReapply = { throw IOException("simulated reapply failure") },
                reloadAfterRollback = { reloadAfterRollbackCalled = true },
            )

            // 1. Restore fails, mixed-state reload/reapply is NOT run, and CoreRuntime gate is blocked!
            assertFalse(res.ok)
            assertFalse(
                "Must NOT reload or reapply mixed-state config after rollback failure",
                reloadAfterRollbackCalled,
            )
            assertFalse(CoreRuntime.isStartupRecoveryHealthy())
            assertTrue(gate.isBlocked)
            assertTrue(File(dstRoot, BackupManager.RESTORE_TXN_REL_PATH).isFile)

            // 2. Native Core init, mutating RPC (mitm.generateCertificate), restore, and config writes are ALL blocked!
            val rpcBlocked = CoreRuntime.invokeRawRpc("mitm.generateCertificate", null)
            assertFalse("mitm.generateCertificate must be rejected while recovery is blocked", rpcBlocked.ok)
            assertTrue(rpcBlocked.errorMessage.orEmpty().contains("已阻止"))

            val nativeStartBlocked = runCatching { CoreRuntime.ensureConfigRunning() }
            assertTrue("ensureConfigRunning/ensureRpcInitialized must throw while blocked", nativeStartBlocked.isFailure)

            val secondRestoreBlocked = CoreRuntime.restoreBackupFromFile("/nonexistent/backup.zip", null)
            assertFalse("restoreBackupFromFile must be refused while blocked", secondRestoreBlocked.ok)
            assertTrue(secondRestoreBlocked.message.contains("已阻止"))

            val settingsWriteBlocked = runCatching {
                CoreRuntime.setSubscriptionAutoUpdate(true, SubscriptionAutoUpdateMode.EVERY_6H)
            }
            assertTrue("Config write must throw while blocked", settingsWriteBlocked.isFailure)

            // 3. Retrying recovery executes BackupManager.recoverInterruptedRestore(dstRoot), reloads, and unblocks!
            val retryResult = CoreRuntime.retryInterruptedRestoreRecovery()
            assertTrue("Expected retry recovery to succeed: ${retryResult.message}", retryResult.ok)
            assertTrue(CoreRuntime.isStartupRecoveryHealthy())
            assertFalse(gate.isBlocked)
            assertEquals(1, initCount)
            assertEquals(1, recoveredReloadCount)
            assertFalse(File(dstRoot, BackupManager.RESTORE_TXN_REL_PATH).exists())
            assertTrue(File(dstRoot, "concord/profiles/default.yaml").readText().contains("mode: rule"))
            assertEquals(caPairB.certPem, File(dstRoot, "concord/mitm/ca.crt").readText())
            assertEquals(caPairB.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())
        } finally {
            CoreRuntime.installStartupGateForTesting(null)
        }
    }

    @Test
    fun beginRestoreInternalRollbackFailureThrowsDedicatedExceptionAndBlocksCoreRuntime() = runTest {
        val srcRoot = folder.newFolder("begin_rb_fail_src")
        seedWorkspace(srcRoot, profileMode = "global", caPair = caPairA)
        val archive = BackupManager.createBackup(
            filesDir = srcRoot,
            password = "secret-password",
            includeCaKey = true,
        )

        val dstRoot = folder.newFolder("begin_rb_fail_dst")
        seedWorkspace(dstRoot, profileMode = "rule", caPair = caPairB)

        var recoveredReloadCount = 0
        val gate = StartupRecoveryGate(
            recover = { BackupManager.recoverInterruptedRestore(dstRoot) },
            initStores = {},
            onRecoveredWhenInitialized = { recoveredReloadCount++ },
        )
        assertTrue(gate.ensureInitialized().isSuccess)
        CoreRuntime.installStartupGateForTesting(gate)
        try {
            // Inject BOTH an apply fault (on ca.key) AND a rollback fault (on ca.crt) inside beginRestore:
            // PendingRestore is never returned; RestoreRollbackFailedException MUST be thrown!
            var caught: Throwable? = null
            try {
                BackupManager.beginRestore(
                    filesDir = dstRoot,
                    archiveBytes = archive.bytes,
                    password = "secret-password",
                    restoreCaKey = true,
                    faultInjector = { step ->
                        if (step == "ca:ca.key") throw IOException("simulated disk full writing ca.key")
                    },
                    rollbackFaultInjector = { targetRelPath ->
                        if (targetRelPath == "concord/mitm/ca.crt") {
                            throw IOException("simulated ca.crt rollback rename failure")
                        }
                    },
                )
            } catch (t: Throwable) {
                caught = t
            }
            assertTrue(
                "Expected RestoreRollbackFailedException, got: $caught",
                caught is BackupManager.RestoreRollbackFailedException,
            )
            val rbEx = caught as BackupManager.RestoreRollbackFailedException
            assertTrue(rbEx.applyCause.message.orEmpty().contains("ca.key"))
            assertTrue(rbEx.rollbackCause.message.orEmpty().contains("ca.crt"))
            assertTrue(File(dstRoot, BackupManager.RESTORE_TXN_REL_PATH).isFile)

            // CoreRuntime's beginRestore error handler immediately transitions gate to blocked!
            val handled = CoreRuntime.handleBeginRestoreFailure(rbEx)
            assertFalse(handled.ok)
            assertFalse(CoreRuntime.isStartupRecoveryHealthy())
            assertTrue(gate.isBlocked)
            assertFalse(CoreRuntime.invokeRawRpc("mitm.generateCertificate", null).ok)

            // Retry recovery heals disk, runs cache reload callback, and unblocks CoreRuntime.
            val retried = CoreRuntime.retryInterruptedRestoreRecovery()
            assertTrue("Expected retry recovery success: ${retried.message}", retried.ok)
            assertTrue(CoreRuntime.isStartupRecoveryHealthy())
            assertFalse(gate.isBlocked)
            assertEquals(1, recoveredReloadCount)
            assertFalse(File(dstRoot, BackupManager.RESTORE_TXN_REL_PATH).exists())
            assertEquals(caPairB.certPem, File(dstRoot, "concord/mitm/ca.crt").readText())
            assertEquals(caPairB.keyPem, File(dstRoot, "concord/mitm/ca.key").readText())
        } finally {
            CoreRuntime.installStartupGateForTesting(null)
        }
    }

    @Test
    fun repeatedAttachEnsureInitializedReloadsCachesBeforeUnblockingAndStaysBlockedOnReloadFailure() {
        var failReload = true
        var reloadCount = 0
        var wasStillBlockedDuringReload = false
        lateinit var gate: StartupRecoveryGate
        gate = StartupRecoveryGate(
            recover = { true },
            initStores = {},
            onRecoveredWhenInitialized = {
                wasStillBlockedDuringReload = gate.isBlocked
                if (failReload) throw IOException("simulated corrupt settings.json on cache reload")
                reloadCount++
            },
        )

        assertTrue(gate.ensureInitialized().isSuccess)
        assertTrue(gate.initialized)
        assertFalse(gate.isBlocked)

        // Simulate runtime rollback failure leaving gate in initialized=true && isBlocked=true.
        gate.markBlocked("runtime rollback failed")
        assertTrue(gate.isBlocked)

        // Re-attach (ensureInitialized) when cache reload fails MUST remain blocked!
        val failedAttach = gate.ensureInitialized()
        assertTrue(failedAttach.isFailure)
        assertTrue("Gate must stay blocked when post-recovery cache reload fails", gate.isBlocked)
        assertEquals(0, reloadCount)

        // Re-attach when cache reload succeeds MUST keep isBlocked=true during reload, then unblock.
        failReload = false
        val okAttach = gate.ensureInitialized()
        assertTrue(okAttach.isSuccess)
        assertTrue(
            "External threads must still see blocked state while cache reload is in progress",
            wasStillBlockedDuringReload,
        )
        assertEquals(1, reloadCount)
        assertFalse(gate.isBlocked)
    }

    @Test
    fun readyClientFastPathRejectsConnectedRpcWhileBlockedAndAllowsAfterRecovery() = runBlocking {
        val fakeTransport = object : ConcordTransport {
            private var receiver: ConcordFrameReceiver? = null
            override fun start(): Int = 0
            override fun setPlatformHost(host: ConcordPlatformHost?): Int = 0
            override fun openCallback(receiver: ConcordFrameReceiver): Long {
                this.receiver = receiver
                return 1L
            }
            override fun send(session: Long, data: ByteArray): Int {
                val reply = """{"jsonrpc":"2.0","id":1,"result":{"server":"fake-concord"}}"""
                receiver?.onFrame(reply.toByteArray(Charsets.UTF_8))
                return 1
            }
            override fun close(session: Long) {}
            override fun adoptFd(fd: Int): Long = 0L
        }
        val openClient = JsonRpcClient(transport = fakeTransport)
        openClient.openAndHello()
        assertTrue("Test RPC client must be open", openClient.isOpen())

        val gate = StartupRecoveryGate(
            recover = { true },
            initStores = {},
        )
        assertTrue(gate.ensureInitialized().isSuccess)
        gate.markBlocked("runtime rollback failed")

        CoreRuntime.installStartupGateForTesting(gate)
        CoreRuntime.installRunningRpcClientForTesting(openClient)
        try {
            assertTrue("Fast-path running RPC must be connected", CoreRuntime.hasRunningRpcForTesting())
            assertFalse(CoreRuntime.isStartupRecoveryHealthy())

            // Even with an already-connected running RPC fast path, readyClient() MUST throw while blocked!
            val blockedResult = runCatching { CoreRuntime.readyClient() }
            assertTrue("readyClient() must reject connected fast path while blocked", blockedResult.isFailure)
            assertTrue(blockedResult.exceptionOrNull()?.message.orEmpty().contains("已阻止"))

            // After recovery succeeds, readyClient() returns the connected client cleanly.
            assertTrue(CoreRuntime.retryInterruptedRestoreRecovery().ok)
            CoreRuntime.installRunningRpcClientForTesting(openClient)
            assertTrue(CoreRuntime.readyClient() === openClient)
        } finally {
            CoreRuntime.installRunningRpcClientForTesting(null)
            CoreRuntime.installStartupGateForTesting(null)
            openClient.close()
        }
    }

    @Test
    fun coldStartRecoveryCleansStaleTempFilesAndSkipCaRestoreNeverWritesCaToStaging() {
        val root = folder.newFolder("tmp_sweep_root")
        seedWorkspace(root, profileMode = "rule", caPair = caPairB)

        val tmpDir = File(root, "concord/tmp").apply { mkdirs() }
        val staleZip = File(tmpDir, "create_zip_12345.tmp").apply { writeText("stale") }
        val staleDec = File(tmpDir, "restore_dec_12345.zip").apply { writeText("stale") }
        val staleStageDir = File(tmpDir, "restore_staging_12345").apply { mkdirs() }
        val staleStageFile = File(staleStageDir, "secret.txt").apply { writeText("stale") }
        val unrelatedFile = File(tmpDir, "unrelated_keep.txt").apply { writeText("keep") }

        assertFalse(BackupManager.recoverInterruptedRestore(root))
        assertFalse("Stale create_zip_* must be deleted", staleZip.exists())
        assertFalse("Stale restore_dec_* must be deleted", staleDec.exists())
        assertFalse("Stale restore_staging_* must be deleted", staleStageDir.exists())
        assertFalse(staleStageFile.exists())
        assertTrue("Non-backup files in concord/tmp must not be touched", unrelatedFile.isFile)

        // Encrypted backup containing CA pair restored with restoreCaKey=false must NEVER write
        // ca.crt or ca.key into stagingDir on disk.
        val srcRoot = folder.newFolder("no_ca_stage_src")
        seedWorkspace(srcRoot, profileMode = "global", caPair = caPairA)
        val archive = BackupManager.createBackup(
            filesDir = srcRoot,
            password = "secret-password",
            includeCaKey = true,
        )

        val pending = BackupManager.beginRestore(
            filesDir = root,
            archiveBytes = archive.bytes,
            password = "secret-password",
            restoreCaKey = false,
        )
        assertTrue(pending.outcome.archiveHasCaKey)
        assertFalse(pending.outcome.includedCaKey)
        val stagingDirs = tmpDir.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("restore_staging_") }
        assertEquals(1, stagingDirs.size)
        val stagedMitmDir = File(stagingDirs.single(), "concord/mitm")
        assertFalse(
            "ca.key must NOT be extracted to staging when restoreCaKey=false",
            File(stagedMitmDir, BackupManager.CA_KEY_FILE_NAME).exists(),
        )
        assertFalse(
            "ca.crt must NOT be extracted to staging when restoreCaKey=false",
            File(stagedMitmDir, BackupManager.CA_CERT_FILE_NAME).exists(),
        )
        pending.commit()
        assertEquals(caPairB.keyPem, File(root, "concord/mitm/ca.key").readText())
        assertEquals(caPairB.certPem, File(root, "concord/mitm/ca.crt").readText())
    }

    private fun assertThrowsSecurity(block: () -> Unit) {
        var caught = false
        try {
            block()
        } catch (_: BackupManager.BackupSecurityException) {
            caught = true
        }
        assertTrue("Expected BackupSecurityException", caught)
    }

    private fun buildCustomZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /**
     * Generates a real EC P-256 self-signed X.509 v3 certificate (CA or leaf) and matching
     * PKCS#8 PEM private key using standard JDK crypto + minimal ASN.1 DER encoding.
     */
    private fun generateTestCertPair(isCa: Boolean, commonName: String): TestCaPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()

        // OIDs: ecdsa-with-SHA256 = 1.2.840.10045.4.3.2, CN = 2.5.4.3, basicConstraints = 2.5.29.19
        val sigAlgId = derSeq(derOid(intArrayOf(1, 2, 840, 10045, 4, 3, 2)))
        val version = derExplicit(0, derInt(BigInteger.valueOf(2))) // v3
        val serial = derInt(BigInteger.valueOf(System.nanoTime().let { if (it > 0) it else -it + 1 }))
        val cnAttr = derSeq(derOid(intArrayOf(2, 5, 4, 3)), derUtf8(commonName))
        val name = derSeq(derSet(cnAttr))
        val validity = derSeq(derUtcTime("250101000000Z"), derUtcTime("350101000000Z"))
        val spki = kp.public.encoded

        val bcValue = if (isCa) derSeq(byteArrayOf(0x01, 0x01, 0xFF.toByte())) else derSeq()
        val bcExt = derSeq(
            derOid(intArrayOf(2, 5, 29, 19)),
            byteArrayOf(0x01, 0x01, 0xFF.toByte()), // critical = TRUE
            derOctetString(bcValue),
        )
        val extensions = derExplicit(3, derSeq(bcExt))

        val tbsCert = derSeq(version, serial, sigAlgId, name, validity, name, spki, extensions)
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(kp.private)
            update(tbsCert)
        }.sign()

        val certDer = derSeq(tbsCert, sigAlgId, derBitString(sig))
        val certPem = toPem("CERTIFICATE", certDer)
        val keyPem = toPem("PRIVATE KEY", kp.private.encoded)
        return TestCaPair(certPem = certPem, keyPem = keyPem)
    }

    private fun toPem(label: String, der: ByteArray): String {
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)
        return "-----BEGIN $label-----\n$b64\n-----END $label-----\n"
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 0x80 -> out.write(len)
            len <= 0xFF -> {
                out.write(0x81)
                out.write(len)
            }
            else -> {
                out.write(0x82)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun derSeq(vararg items: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        items.forEach { out.write(it) }
        return derTag(0x30, out.toByteArray())
    }

    private fun derSet(vararg items: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        items.forEach { out.write(it) }
        return derTag(0x31, out.toByteArray())
    }

    private fun derExplicit(tagNum: Int, inner: ByteArray): ByteArray = derTag(0xA0 or tagNum, inner)

    private fun derInt(v: BigInteger): ByteArray = derTag(0x02, v.toByteArray())

    private fun derUtf8(s: String): ByteArray = derTag(0x0C, s.toByteArray(Charsets.UTF_8))

    private fun derUtcTime(s: String): ByteArray = derTag(0x17, s.toByteArray(Charsets.US_ASCII))

    private fun derOctetString(b: ByteArray): ByteArray = derTag(0x04, b)

    private fun derBitString(b: ByteArray): ByteArray {
        val prefixed = ByteArray(b.size + 1)
        prefixed[0] = 0
        System.arraycopy(b, 0, prefixed, 1, b.size)
        return derTag(0x03, prefixed)
    }

    private fun derOid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var v = arcs[i]
            val stack = IntArray(8)
            var sp = 0
            stack[sp++] = v and 0x7F
            v = v ushr 7
            while (v > 0) {
                stack[sp++] = (v and 0x7F) or 0x80
                v = v ushr 7
            }
            for (j in sp - 1 downTo 0) out.write(stack[j])
        }
        return derTag(0x06, out.toByteArray())
    }
}
