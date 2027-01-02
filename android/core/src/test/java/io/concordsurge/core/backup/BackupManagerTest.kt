package io.concordsurge.core.backup

import io.concordsurge.core.config.ProfileHistoryStore
import io.concordsurge.core.config.ProfileIdValidator
import io.concordsurge.core.config.ProfileStore
import io.concordsurge.core.config.SubscriptionBaseStore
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
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BackupManagerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun seedWorkspace(root: File, profileMode: String = "rule", caCert: String = "PUBLIC-CA-CERT", caKey: String = "PRIVATE-CA-KEY-SECRET") {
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
            writeText(caKey)
        }
        File(root, "concord/mitm/ca.crt").writeText(caCert)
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
    fun plaintextZipRoundTripRestoresAllManagedDataAndExcludesCaKeyByDefault() {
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
        // Ephemeral files and CA private key must NEVER be included by default.
        assertFalse("concord/profiles/active.effective.yaml" in entries)
        assertFalse("concord/mitm/ca.key" in entries)
        assertFalse("concord/mitm/ca.crt" in entries)

        val dstRoot = folder.newFolder("dst")
        File(dstRoot, "concord/profiles/old.yaml").apply {
            parentFile?.mkdirs()
            writeText("old: true\n")
        }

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
        assertTrue(restored.rollbackSnapshotFile!!.isFile)
        assertTrue(File(dstRoot, "concord/profiles/default.yaml").isFile)
        assertFalse(File(dstRoot, "concord/profiles/old.yaml").exists())
        assertEquals(
            """{"byProfile":{"default":{"PROXY":"HK-01"}}}""",
            File(dstRoot, "concord/profiles/selections.json").readText(),
        )
        assertEquals("console.log('hi');\n", File(dstRoot, "concord/mitm/resources/script.js").readText())
        assertEquals("Widget.present({text:'ok'});\n", File(dstRoot, "scripting/scripts/hello.js").readText())
        assertFalse(File(dstRoot, "concord/mitm/ca.key").exists())
    }

    @Test
    fun aesGcmEncryptedRoundTripRespectsExplicitRestoreCaKeyOptInAndWrongPasswordRejection() {
        val srcRoot = folder.newFolder("enc_src")
        seedWorkspace(srcRoot)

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
        File(dstRoot, "concord/mitm/ca.key").apply {
            parentFile?.mkdirs()
            writeText("EXISTING-LOCAL-KEY")
        }
        File(dstRoot, "concord/mitm/ca.crt").writeText("EXISTING-LOCAL-CERT")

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
        assertEquals("EXISTING-LOCAL-KEY", File(dstRoot, "concord/mitm/ca.key").readText())
        assertEquals("EXISTING-LOCAL-CERT", File(dstRoot, "concord/mitm/ca.crt").readText())

        // Explicit restoreCaKey=true restores the authenticated CA pair.
        val restoredWithCa = BackupManager.restoreBackup(
            filesDir = dstRoot,
            archiveBytes = created.bytes,
            password = "correct-horse-battery-staple",
            restoreCaKey = true,
        )
        assertTrue(restoredWithCa.includedCaKey)
        assertEquals("PRIVATE-CA-KEY-SECRET", File(dstRoot, "concord/mitm/ca.key").readText())
        assertEquals("PUBLIC-CA-CERT", File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals("""{"dnsHintDismissed":true}""", restoredWithCa.uiPrefsJson)
    }

    @Test
    fun rejectsPlaintextZipCaOverwriteUnpairedCaAndArbitraryKeyFiles() {
        val dstRoot = folder.newFolder("ca_sec_dst")
        seedWorkspace(dstRoot, caCert = "LOCAL-CERT", caKey = "LOCAL-KEY")

        val validProfileYaml = "mode: rule\nproxies: []\nrules:\n  - MATCH,DIRECT\n".toByteArray()
        val validManifest = """{"schemaVersion":1}""".toByteArray()

        // 1. Plaintext ZIP carrying ca.crt + ca.key must be blocked.
        val plainWithCa = buildCustomZip(
            BackupManager.MANIFEST_ENTRY to validManifest,
            "concord/profiles/default.yaml" to validProfileYaml,
            "concord/mitm/ca.crt" to "EVIL-CERT".toByteArray(),
            "concord/mitm/ca.key" to "EVIL-KEY".toByteArray(),
        )
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, plainWithCa, password = null, restoreCaKey = false)
        }
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, plainWithCa, password = null, restoreCaKey = true)
        }

        // 2. Encrypted ZIP carrying arbitrary `.key` or non-whitelist `ca.pem` must be blocked.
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

        val encCaPem = BackupManager.encryptEnvelope(
            buildCustomZip(
                BackupManager.MANIFEST_ENTRY to validManifest,
                "concord/profiles/default.yaml" to validProfileYaml,
                "concord/mitm/ca.pem" to "BAD".toByteArray(),
            ),
            "pw",
        )
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, encCaPem, password = "pw", restoreCaKey = true)
        }

        // 3. Encrypted ZIP carrying only ca.key without ca.crt (unpaired) must be blocked.
        val encUnpaired = BackupManager.encryptEnvelope(
            buildCustomZip(
                BackupManager.MANIFEST_ENTRY to validManifest,
                "concord/profiles/default.yaml" to validProfileYaml,
                "concord/mitm/ca.key" to "ONLY-KEY".toByteArray(),
            ),
            "pw",
        )
        assertThrowsSecurity {
            BackupManager.restoreBackup(dstRoot, encUnpaired, password = "pw", restoreCaKey = true)
        }

        // Local CA must remain intact after all rejected attempts.
        assertEquals("LOCAL-CERT", File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals("LOCAL-KEY", File(dstRoot, "concord/mitm/ca.key").readText())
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

        // Direct store defense: calling delete with `..` or `.` must never touch parent concord/ directory.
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

        // Archive byte ceiling enforced upfront before decompression.
        assertThrowsSecurity {
            BackupManager.restoreBackup(
                filesDir = dstRoot,
                archiveBytes = bombZip,
                password = null,
                maxArchiveBytes = (bombZip.size - 1).toLong(),
            )
        }

        // Directory entry carrying payload data must be rejected.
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
        seedWorkspace(srcRoot, profileMode = "global", caCert = "NEW-CA-CERT", caKey = "NEW-CA-KEY")
        File(srcRoot, "concord/settings.json").writeText("""{"memoryBudget":"MINIMAL","maxRequests":500}""")

        val archive = BackupManager.createBackup(
            filesDir = srcRoot,
            password = "secret-password",
            includeCaKey = true,
        )

        val dstRoot = folder.newFolder("rb_dst")
        seedWorkspace(dstRoot, profileMode = "rule", caCert = "OLD-CA-CERT", caKey = "OLD-CA-KEY")
        File(dstRoot, "concord/settings.json").writeText("""{"memoryBudget":"CAPTURE","maxRequests":1000}""")

        // 1. Fault during CA key replacement (after profiles, settings, and ca.crt already swapped).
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
        assertEquals("OLD-CA-CERT", File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals("OLD-CA-KEY", File(dstRoot, "concord/mitm/ca.key").readText())

        // 2. Fault during post-apply reload (onBeforeCommit throws -> must roll back everything including CA).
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
        assertEquals("OLD-CA-CERT", File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals("OLD-CA-KEY", File(dstRoot, "concord/mitm/ca.key").readText())

        // Verify rollback snapshot itself included CA files and no .old leftovers remain.
        val leftovers = dstRoot.walkTopDown().filter { ".old_" in it.name }.toList()
        assertTrue("Expected no .old_ leftovers after rollback, found: $leftovers", leftovers.isEmpty())
    }

    @Test
    fun partialBackupDoesNotWipeUndeclaredOptionalDirectories() {
        val dstRoot = folder.newFolder("partial_dst")
        seedWorkspace(dstRoot)

        // Partial backup omits `includedDirs` and only contains `concord/profiles/default.yaml`.
        val partialZip = buildCustomZip(
            BackupManager.MANIFEST_ENTRY to """{"schemaVersion":1}""".toByteArray(),
            "concord/profiles/default.yaml" to "mode: global\nproxies: []\nrules:\n  - MATCH,DIRECT\n".toByteArray(),
        )

        BackupManager.restoreBackup(dstRoot, partialZip, password = null)

        assertTrue(File(dstRoot, "concord/profiles/default.yaml").readText().contains("mode: global"))
        // Existing optional directories must NOT be cleared when not declared in manifest.
        assertTrue(File(dstRoot, "concord/mitm/modules/adblock.sgmodule").isFile)
        assertTrue(File(dstRoot, "concord/mitm/resources/script.js").isFile)
        assertTrue(File(dstRoot, "concord/profiles_remote_base/p_sub/base.yaml.gz").isFile)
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
}
