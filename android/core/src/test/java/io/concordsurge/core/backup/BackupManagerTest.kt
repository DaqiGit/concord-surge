package io.concordsurge.core.backup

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
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BackupManagerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun seedWorkspace(root: File) {
        File(root, "concord/profiles/default.yaml").apply {
            parentFile?.mkdirs()
            writeText("mode: rule\nproxies: []\nrules:\n  - MATCH,DIRECT\n")
        }
        File(root, "concord/profiles/profiles_index.json").writeText("""{"activeId":"default","profiles":[]}""")
        File(root, "concord/profiles/selections.json").writeText("""{"byProfile":{"default":{"PROXY":"HK-01"}}}""")
        File(root, "concord/profiles/active.effective.yaml").writeText("ephemeral: true\n")
        File(root, "concord/profiles_remote_base/p_sub.base.yaml").apply {
            parentFile?.mkdirs()
            writeText("proxies: []\n")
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
            writeText("PRIVATE-CA-KEY-SECRET")
        }
        File(root, "concord/mitm/ca.crt").writeText("PUBLIC-CA-CERT")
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
        assertTrue("concord/profiles_remote_base/p_sub.base.yaml" in entries)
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
    fun aesGcmEncryptedRoundTripAndWrongPasswordRejection() {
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

        // Correct password restores everything including CA key.
        val restored = BackupManager.restoreBackup(
            filesDir = dstRoot,
            archiveBytes = created.bytes,
            password = "correct-horse-battery-staple",
        )
        assertTrue(restored.includedCaKey)
        assertEquals("PRIVATE-CA-KEY-SECRET", File(dstRoot, "concord/mitm/ca.key").readText())
        assertEquals("PUBLIC-CA-CERT", File(dstRoot, "concord/mitm/ca.crt").readText())
        assertEquals("""{"dnsHintDismissed":true}""", restored.uiPrefsJson)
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
            var blocked = false
            try {
                BackupManager.restoreBackup(dstRoot, badZip, password = null)
            } catch (_: BackupManager.BackupSecurityException) {
                blocked = true
            }
            assertTrue("Expected Zip-Slip/unauthorized entry '$evilPath' to be blocked", blocked)
        }

        assertEquals("keep: true\n", sentinel.readText())
        assertNull(dstRoot.parentFile?.let { File(it, "escaped.txt").takeIf(File::exists) })
    }

    @Test
    fun zipBombExceedingTotalUncompressedLimitIsRejected() {
        val dstRoot = folder.newFolder("zipbomb_dst")
        val largePayload = ByteArray(1024 * 128) { 'A'.code.toByte() }
        val bombZip = buildCustomZip(
            BackupManager.MANIFEST_ENTRY to """{"schemaVersion":1}""".toByteArray(),
            "concord/profiles/huge.yaml" to largePayload,
        )

        var blocked = false
        try {
            BackupManager.restoreBackup(
                filesDir = dstRoot,
                archiveBytes = bombZip,
                password = null,
                maxTotalBytes = 32 * 1024L,
            )
        } catch (_: BackupManager.BackupSecurityException) {
            blocked = true
        }
        assertTrue("Expected archive exceeding maxTotalBytes to be rejected", blocked)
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
