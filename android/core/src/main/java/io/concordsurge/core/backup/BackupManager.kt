package io.concordsurge.core.backup

import io.concordsurge.core.config.LosslessYamlNodeEditor
import io.concordsurge.core.config.ProfileIdValidator
import io.concordsurge.core.config.writeAtomically
import io.concordsurge.core.settings.SettingsStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-JVM full-device backup & restore manager for Concord Surge.
 *
 * Archive contents (relative to app `filesDir`):
 * - `concord/profiles/` (`*.yaml`, `profiles_index.json`, `selections.json`; skips ephemeral files)
 * - `concord/profiles_remote_base/`
 * - `concord/mitm/modules/`
 * - `concord/mitm/resources/`
 * - `concord/settings.json`
 * - `scripting/`
 * - Optional `ui_prefs.json`
 * - Optional MITM CA pair (`concord/mitm/ca.crt` + `concord/mitm/ca.key`, matching Concord
 *   `crates/mitm/src/ca.rs`) ONLY when [includeCaKey] is explicitly true (which strictly requires
 *   a non-empty encryption password).
 *
 * Encryption envelope (`CSBK01`):
 * `[6B magic "CSBK01"][16B random salt][12B random IV][AES-256-GCM ciphertext + 16B auth tag]`
 * Key derived via `PBKDF2WithHmacSHA256` with 120,000 iterations; AAD binds magic + salt.
 *
 * Atomicity & crash safety:
 * - Writes a persistent transaction journal (`concord/.restore_txn.json`) before each live
 *   mutation (`phase = APPLYING`), switches to `phase = COMMITTED` only after runtime reload
 *   succeeds, and cleans up `.old` backups and temporary CA rollback files afterward.
 * - [recoverInterruptedRestore] must be called on `:core` startup before initializing
 *   `ProfileStore`, `SettingsStore`, or MITM state.
 * - Long-lived local safety snapshots (`concord/backups/pre_restore_*.zip`) strictly exclude
 *   CA private keys so sensitive keys are never persisted in plaintext ZIPs and snapshots stay
 *   directly restorable.
 */
object BackupManager {
    private val MAGIC = "CSBK01".toByteArray(Charsets.US_ASCII)
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
    private const val KEY_BITS = 256
    private const val STREAM_CHUNK_BYTES = 64 * 1024 // 64 KiB streaming chunk size
    const val PBKDF2_ITERATIONS = 120_000
    const val SCHEMA_VERSION = 1

    const val MANIFEST_ENTRY = "backup_manifest.json"
    const val UI_PREFS_ENTRY = "ui_prefs.json"
    const val RESTORE_TXN_REL_PATH = "concord/.restore_txn.json"

    private const val PHASE_APPLYING = "APPLYING"
    private const val PHASE_COMMITTED = "COMMITTED"

    const val MAX_ARCHIVE_BYTES = 50L * 1024L * 1024L // 50 MiB compressed archive ceiling
    const val MAX_ENTRY_COUNT = 2_000
    const val MAX_SINGLE_ENTRY_BYTES = 20L * 1024L * 1024L // 20 MiB
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 100L * 1024L * 1024L // 100 MiB
    private const val MAX_ROLLBACK_SNAPSHOTS = 3

    // Exact filenames from Concord `crates/mitm/src/ca.rs`: CERT_FILE_NAME & KEY_FILE_NAME.
    const val CA_CERT_FILE_NAME = "ca.crt"
    const val CA_KEY_FILE_NAME = "ca.key"
    private val CA_WHITELIST = setOf(CA_CERT_FILE_NAME, CA_KEY_FILE_NAME)

    private val EPHEMERAL_PROFILE_FILES = setOf(
        "active.effective.yaml",
        "last_good.json",
    )

    private val MANAGED_DIRS = listOf(
        "concord/profiles",
        "concord/profiles_remote_base",
        "concord/mitm/modules",
        "concord/mitm/resources",
        "scripting",
    )

    private val OPTIONAL_CLEARABLE_DIRS = setOf(
        "concord/profiles_remote_base",
        "concord/mitm/modules",
        "concord/mitm/resources",
    )

    private val ALLOWED_ROOT_PREFIXES = listOf(
        "concord/profiles/",
        "concord/profiles_remote_base/",
        "concord/mitm/modules/",
        "concord/mitm/resources/",
        "scripting/",
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val secureRandom = SecureRandom()

    @Serializable
    data class BackupManifest(
        val schemaVersion: Int = SCHEMA_VERSION,
        val appVersion: String = "",
        val createdAtMs: Long = 0L,
        val includeCaKey: Boolean = false,
        val entryCount: Int = 0,
        val totalUncompressedBytes: Long = 0L,
        val hasUiPrefs: Boolean = false,
        val includedDirs: List<String> = emptyList(),
    )

    @Serializable
    private data class StagedProfileIndex(
        val activeId: String = "",
        val profiles: List<StagedProfileIndexEntry> = emptyList(),
    )

    @Serializable
    private data class StagedProfileIndexEntry(
        val id: String = "",
    )

    @Serializable
    internal data class PersistedRestoreStep(
        val targetRelPath: String,
        val backupRelPath: String? = null,
        val existed: Boolean,
        val isDirectory: Boolean,
    )

    @Serializable
    internal data class PersistedRestoreTxn(
        val txnId: String,
        val phase: String,
        val stagingDirRelPath: String,
        val tempCaBackupDirRelPath: String? = null,
        val steps: List<PersistedRestoreStep> = emptyList(),
    )

    data class CreateOutcome(
        val bytes: ByteArray,
        val encrypted: Boolean,
        val includeCaKey: Boolean,
        val entryCount: Int,
        val totalUncompressedBytes: Long,
    )

    data class CreateFileOutcome(
        val destFile: File,
        val archiveBytes: Long,
        val encrypted: Boolean,
        val includeCaKey: Boolean,
        val entryCount: Int,
        val totalUncompressedBytes: Long,
    )

    data class RestoreOutcome(
        val restoredFileCount: Int,
        val includedCaKey: Boolean,
        val uiPrefsJson: String?,
        val rollbackSnapshotFile: File?,
        val manifest: BackupManifest,
        val archiveHasCaKey: Boolean = false,
    )

    /**
     * Represents an in-flight transactional restore backed by `concord/.restore_txn.json`.
     * All `.old` backups and temporary old CA credentials stay on disk until [commit] marks the
     * journal `COMMITTED` and cleans them up, or [rollback] reverts them in reverse order.
     */
    class PendingRestore internal constructor(
        val outcome: RestoreOutcome,
        private val filesDir: File,
        private val txnId: String,
        private val appliedSteps: List<PersistedRestoreStep>,
        private val stagingDirRelPath: String,
        private val tempCaBackupDirRelPath: String?,
    ) {
        private var finished = false

        fun commit() {
            if (finished) return
            finished = true
            // 1. Atomic commit point: transition persisted journal to COMMITTED before deleting .old backups.
            writeRestoreTxn(
                filesDir,
                PersistedRestoreTxn(
                    txnId = txnId,
                    phase = PHASE_COMMITTED,
                    stagingDirRelPath = stagingDirRelPath,
                    tempCaBackupDirRelPath = tempCaBackupDirRelPath,
                    steps = appliedSteps,
                ),
            )
            // 2. Clean up .old backups, temporary CA rollback dir, staging dir, and journal.
            cleanupCommittedTxn(
                filesDir = filesDir,
                txn = PersistedRestoreTxn(
                    txnId = txnId,
                    phase = PHASE_COMMITTED,
                    stagingDirRelPath = stagingDirRelPath,
                    tempCaBackupDirRelPath = tempCaBackupDirRelPath,
                    steps = appliedSteps,
                ),
            )
        }

        fun rollback() {
            if (finished) return
            finished = true
            revertPersistedSteps(
                filesDir = filesDir,
                steps = appliedSteps,
                stagingDirRelPath = stagingDirRelPath,
                tempCaBackupDirRelPath = tempCaBackupDirRelPath,
            )
        }
    }

    class BackupDecryptionException(message: String, cause: Throwable? = null) : IOException(message, cause)

    class BackupSecurityException(message: String) : SecurityException(message)

    fun isEncryptedBackup(bytes: ByteArray): Boolean {
        if (bytes.size < MAGIC.size + SALT_BYTES + IV_BYTES + GCM_TAG_BYTES) return false
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return false
        }
        return true
    }

    fun isEncryptedBackupFile(file: File): Boolean {
        if (!file.isFile || file.length() < (MAGIC.size + SALT_BYTES + IV_BYTES + GCM_TAG_BYTES).toLong()) return false
        val header = readHeaderBytes(file, MAGIC.size)
        if (header.size < MAGIC.size) return false
        for (i in MAGIC.indices) {
            if (header[i] != MAGIC[i]) return false
        }
        return true
    }

    fun isPlainZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte())

    fun isPlainZipFile(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        return isPlainZip(readHeaderBytes(file, 4))
    }

    private fun readHeaderBytes(file: File, maxLen: Int): ByteArray {
        val buf = ByteArray(maxLen)
        FileInputStream(file).use { fis ->
            var offset = 0
            while (offset < maxLen) {
                val n = fis.read(buf, offset, maxLen - offset)
                if (n < 0) break
                offset += n
            }
            return if (offset == maxLen) buf else buf.copyOf(offset)
        }
    }

    /**
     * Recovers any restore transaction interrupted by process kill/crash.
     * MUST be called at `:core` startup BEFORE initializing `ProfileStore`, `SettingsStore`,
     * or MITM state.
     *
     * - `phase == APPLYING`: reverts recorded steps in reverse order, restores original data &
     *   old CA credentials, cleans staging/temp CA dirs, and deletes the journal.
     * - `phase == COMMITTED`: cleans up leftover `.old` backups, temporary CA rollback dir,
     *   staging dir, and deletes the journal.
     *
     * Returns `true` if an interrupted transaction was found and recovered.
     */
    fun recoverInterruptedRestore(filesDir: File): Boolean {
        val txnFile = File(filesDir, RESTORE_TXN_REL_PATH)
        if (!txnFile.isFile) return false
        val txn = runCatching {
            json.decodeFromString<PersistedRestoreTxn>(txnFile.readText(Charsets.UTF_8))
        }.getOrElse { err ->
            throw IOException("恢复事务日志损坏，无法自动恢复：${err.message}", err)
        }
        when (txn.phase) {
            PHASE_COMMITTED -> cleanupCommittedTxn(filesDir, txn)
            PHASE_APPLYING -> revertPersistedSteps(
                filesDir = filesDir,
                steps = txn.steps,
                stagingDirRelPath = txn.stagingDirRelPath,
                tempCaBackupDirRelPath = txn.tempCaBackupDirRelPath,
            )
            else -> throw IOException("无法识别的恢复事务阶段：${txn.phase}")
        }
        return true
    }

    /**
     * Streams application data from [filesDir] directly into [destFile] as a standard ZIP or an
     * AES-256-GCM encrypted `CSBK01` envelope when [password] is provided, enforcing the exact
     * same entry-count, single-entry, uncompressed-total, and final archive byte ceilings as
     * restore so an exported backup can never exceed what this app can restore.
     */
    fun createBackupToFile(
        filesDir: File,
        destFile: File,
        password: String? = null,
        includeCaKey: Boolean = false,
        uiPrefsJson: String? = null,
        appVersion: String = "",
        nowMs: Long = System.currentTimeMillis(),
        maxArchiveBytes: Long = MAX_ARCHIVE_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
        maxEntryBytes: Long = MAX_SINGLE_ENTRY_BYTES,
        maxEntries: Int = MAX_ENTRY_COUNT,
    ): CreateFileOutcome {
        val cleanPassword = password?.takeIf { it.isNotEmpty() }
        if (includeCaKey) {
            require(cleanPassword != null) { "包含 CA 私钥时必须设置加密密码" }
        }
        return createArchiveToFileInternal(
            filesDir = filesDir,
            destFile = destFile,
            password = cleanPassword,
            includeCaKey = includeCaKey,
            uiPrefsJson = uiPrefsJson,
            appVersion = appVersion,
            nowMs = nowMs,
            maxArchiveBytes = maxArchiveBytes,
            maxTotalBytes = maxTotalBytes,
            maxEntryBytes = maxEntryBytes,
            maxEntries = maxEntries,
        )
    }

    /**
     * Packages application data from [filesDir] into a byte array (delegating to streaming
     * [createBackupToFile] with shared limits).
     */
    fun createBackup(
        filesDir: File,
        password: String? = null,
        includeCaKey: Boolean = false,
        uiPrefsJson: String? = null,
        appVersion: String = "",
        nowMs: Long = System.currentTimeMillis(),
        maxArchiveBytes: Long = MAX_ARCHIVE_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
        maxEntryBytes: Long = MAX_SINGLE_ENTRY_BYTES,
        maxEntries: Int = MAX_ENTRY_COUNT,
    ): CreateOutcome {
        val tmpRoot = File(filesDir, "concord/tmp").apply { mkdirs() }
        val tmpOut = File(tmpRoot, "create_bytes_${nowMs}_${System.nanoTime()}.tmp")
        try {
            val fileOutcome = createBackupToFile(
                filesDir = filesDir,
                destFile = tmpOut,
                password = password,
                includeCaKey = includeCaKey,
                uiPrefsJson = uiPrefsJson,
                appVersion = appVersion,
                nowMs = nowMs,
                maxArchiveBytes = maxArchiveBytes,
                maxTotalBytes = maxTotalBytes,
                maxEntryBytes = maxEntryBytes,
                maxEntries = maxEntries,
            )
            return CreateOutcome(
                bytes = tmpOut.readBytes(),
                encrypted = fileOutcome.encrypted,
                includeCaKey = fileOutcome.includeCaKey,
                entryCount = fileOutcome.entryCount,
                totalUncompressedBytes = fileOutcome.totalUncompressedBytes,
            )
        } finally {
            runCatching { tmpOut.delete() }
        }
    }

    private data class PlannedFileEntry(
        val zipPath: String,
        val sourceFile: File,
        val expectedBytes: Long,
    )

    private fun createArchiveToFileInternal(
        filesDir: File,
        destFile: File,
        password: String?,
        includeCaKey: Boolean,
        uiPrefsJson: String?,
        appVersion: String,
        nowMs: Long,
        maxArchiveBytes: Long,
        maxTotalBytes: Long,
        maxEntryBytes: Long,
        maxEntries: Int,
    ): CreateFileOutcome {
        val planned = ArrayList<PlannedFileEntry>(64)

        // 1. profiles/ (profiles YAML, profiles_index.json, selections.json)
        scanDirectory(
            baseDir = File(filesDir, "concord/profiles"),
            zipPrefix = "concord/profiles/",
            out = planned,
            filter = { rel, file ->
                file.isFile &&
                    !file.name.endsWith(".tmp") &&
                    file.name !in EPHEMERAL_PROFILE_FILES &&
                    !rel.contains("..")
            },
        )

        // 2. profiles_remote_base/
        scanDirectory(
            baseDir = File(filesDir, "concord/profiles_remote_base"),
            zipPrefix = "concord/profiles_remote_base/",
            out = planned,
            filter = { _, file -> file.isFile && !file.name.endsWith(".tmp") },
        )

        // 3. mitm/modules/ and mitm/resources/
        scanDirectory(
            baseDir = File(filesDir, "concord/mitm/modules"),
            zipPrefix = "concord/mitm/modules/",
            out = planned,
            filter = { _, file -> file.isFile && !file.name.endsWith(".tmp") },
        )
        scanDirectory(
            baseDir = File(filesDir, "concord/mitm/resources"),
            zipPrefix = "concord/mitm/resources/",
            out = planned,
            filter = { _, file -> file.isFile && !file.name.endsWith(".tmp") },
        )

        // 4. Optional CA certificate + private key pair (`ca.crt` & `ca.key` only) directly in concord/mitm/
        var packedCa = false
        if (includeCaKey) {
            val mitmDir = File(filesDir, "concord/mitm")
            val certFile = File(mitmDir, CA_CERT_FILE_NAME)
            val keyFile = File(mitmDir, CA_KEY_FILE_NAME)
            val hasCert = certFile.isFile && certFile.length() > 0L
            val hasKey = keyFile.isFile && keyFile.length() > 0L
            if (hasCert && hasKey) {
                planned += PlannedFileEntry("concord/mitm/$CA_CERT_FILE_NAME", certFile, certFile.length())
                planned += PlannedFileEntry("concord/mitm/$CA_KEY_FILE_NAME", keyFile, keyFile.length())
                packedCa = true
            } else if (hasCert || hasKey) {
                throw IOException("MITM CA 证书与私钥不完整（缺少 $CA_CERT_FILE_NAME 或 $CA_KEY_FILE_NAME），无法打包 CA 凭据")
            }
        }

        // 5. SettingsStore settings.json
        val settingsFile = File(filesDir, "concord/settings.json")
        if (settingsFile.isFile) {
            planned += PlannedFileEntry("concord/settings.json", settingsFile, settingsFile.length())
        }

        // 6. Scripting directory
        scanDirectory(
            baseDir = File(filesDir, "scripting"),
            zipPrefix = "scripting/",
            out = planned,
            filter = { _, file -> file.isFile && !file.name.endsWith(".tmp") },
        )

        // 7. Optional UI preferences snapshot
        val cleanUiPrefsBytes = uiPrefsJson?.takeIf { it.isNotBlank() }?.toByteArray(Charsets.UTF_8)

        val dataEntryCount = planned.size + if (cleanUiPrefsBytes != null) 1 else 0
        val totalZipEntryCount = dataEntryCount + 1 // +1 for backup_manifest.json
        if (totalZipEntryCount > maxEntries) {
            throw BackupSecurityException("备份文件数量（$totalZipEntryCount）超过上限（$maxEntries），无法导出")
        }

        var plannedTotalUncompressed = 0L
        for (entry in planned) {
            if (entry.expectedBytes > maxEntryBytes) {
                throw BackupSecurityException("单个文件体积超过上限（${maxEntryBytes / (1024 * 1024)} MiB）：${entry.zipPath}")
            }
            plannedTotalUncompressed += entry.expectedBytes
            if (plannedTotalUncompressed > maxTotalBytes) {
                throw BackupSecurityException("备份总未压缩体积超过上限（${maxTotalBytes / (1024 * 1024)} MiB），无法导出")
            }
        }
        if (cleanUiPrefsBytes != null) {
            if (cleanUiPrefsBytes.size.toLong() > maxEntryBytes) {
                throw BackupSecurityException("UI 偏好设置快照超过单文件上限")
            }
            plannedTotalUncompressed += cleanUiPrefsBytes.size.toLong()
        }

        val manifest = BackupManifest(
            schemaVersion = SCHEMA_VERSION,
            appVersion = appVersion,
            createdAtMs = nowMs,
            includeCaKey = packedCa,
            entryCount = dataEntryCount,
            totalUncompressedBytes = plannedTotalUncompressed,
            hasUiPrefs = cleanUiPrefsBytes != null,
            includedDirs = MANAGED_DIRS,
        )
        val manifestBytes = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)
        if (manifestBytes.size.toLong() > maxEntryBytes) {
            throw BackupSecurityException("备份清单超过单文件上限")
        }
        if (plannedTotalUncompressed + manifestBytes.size.toLong() > maxTotalBytes) {
            throw BackupSecurityException("备份总未压缩体积（含清单）超过上限（${maxTotalBytes / (1024 * 1024)} MiB），无法导出")
        }

        val tmpRoot = File(filesDir, "concord/tmp").apply { mkdirs() }
        val nonce = System.nanoTime()
        val tmpZipFile = File(tmpRoot, "create_zip_${nowMs}_$nonce.tmp")
        val tmpFinalFile = File(tmpRoot, "create_final_${nowMs}_$nonce.tmp")

        try {
            var actualTotalUncompressed = manifestBytes.size.toLong()
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpZipFile), STREAM_CHUNK_BYTES)).use { zos ->
                zos.putNextEntry(ZipEntry(MANIFEST_ENTRY))
                zos.write(manifestBytes)
                zos.closeEntry()

                val buf = ByteArray(STREAM_CHUNK_BYTES)
                for (item in planned) {
                    zos.putNextEntry(ZipEntry(item.zipPath))
                    var entryBytes = 0L
                    FileInputStream(item.sourceFile).use { fis ->
                        while (true) {
                            val read = fis.read(buf)
                            if (read <= 0) break
                            entryBytes += read
                            actualTotalUncompressed += read
                            if (entryBytes > maxEntryBytes) {
                                throw BackupSecurityException("单个文件体积超过上限：${item.zipPath}")
                            }
                            if (actualTotalUncompressed > maxTotalBytes) {
                                throw BackupSecurityException("备份总未压缩体积超过上限，已中止导出")
                            }
                            zos.write(buf, 0, read)
                        }
                    }
                    zos.closeEntry()
                }

                if (cleanUiPrefsBytes != null) {
                    zos.putNextEntry(ZipEntry(UI_PREFS_ENTRY))
                    zos.write(cleanUiPrefsBytes)
                    zos.closeEntry()
                    actualTotalUncompressed += cleanUiPrefsBytes.size.toLong()
                    if (actualTotalUncompressed > maxTotalBytes) {
                        throw BackupSecurityException("备份总未压缩体积超过上限，已中止导出")
                    }
                }
            }

            val finalSource: File
            if (password != null) {
                val overhead = (MAGIC.size + SALT_BYTES + IV_BYTES + GCM_TAG_BYTES).toLong()
                if (tmpZipFile.length() + overhead > maxArchiveBytes) {
                    throw BackupSecurityException(
                        "加密备份最终体积将超过上限（${maxArchiveBytes / (1024 * 1024)} MiB），无法导出",
                    )
                }
                encryptFileToEnvelope(
                    plainZipFile = tmpZipFile,
                    destEnvelopeFile = tmpFinalFile,
                    password = password,
                    maxArchiveBytes = maxArchiveBytes,
                )
                finalSource = tmpFinalFile
            } else {
                if (tmpZipFile.length() > maxArchiveBytes) {
                    throw BackupSecurityException(
                        "备份归档体积（${tmpZipFile.length() / (1024 * 1024)} MiB）超过上限（${maxArchiveBytes / (1024 * 1024)} MiB），无法导出",
                    )
                }
                finalSource = tmpZipFile
            }

            val finalSize = finalSource.length()
            if (finalSize > maxArchiveBytes) {
                throw BackupSecurityException(
                    "备份归档体积（${finalSize / (1024 * 1024)} MiB）超过上限（${maxArchiveBytes / (1024 * 1024)} MiB），无法导出",
                )
            }

            destFile.parentFile?.mkdirs()
            val destTmp = File(destFile.parentFile, ".${destFile.name}.write_$nonce.tmp")
            try {
                if (!finalSource.renameTo(destTmp)) {
                    copyFileStreaming(finalSource, destTmp)
                }
                if (!destTmp.renameTo(destFile)) {
                    copyFileStreaming(destTmp, destFile)
                    destTmp.delete()
                }
            } catch (t: Throwable) {
                runCatching { destTmp.delete() }
                throw t
            }

            return CreateFileOutcome(
                destFile = destFile,
                archiveBytes = finalSize,
                encrypted = password != null,
                includeCaKey = packedCa,
                entryCount = dataEntryCount,
                totalUncompressedBytes = (actualTotalUncompressed - manifestBytes.size.toLong()).coerceAtLeast(0L),
            )
        } finally {
            runCatching { tmpZipFile.delete() }
            runCatching { tmpFinalFile.delete() }
        }
    }

    /**
     * Validates, creates a rollback snapshot, and applies a backup archive transactionally from
     * in-memory [archiveBytes].
     */
    fun restoreBackup(
        filesDir: File,
        archiveBytes: ByteArray,
        password: String? = null,
        restoreCaKey: Boolean = false,
        createRollbackSnapshot: Boolean = true,
        maxArchiveBytes: Long = MAX_ARCHIVE_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
        maxEntryBytes: Long = MAX_SINGLE_ENTRY_BYTES,
        maxEntries: Int = MAX_ENTRY_COUNT,
        nowMs: Long = System.currentTimeMillis(),
        onBeforeCommit: ((RestoreOutcome) -> Unit)? = null,
    ): RestoreOutcome {
        require(archiveBytes.isNotEmpty()) { "备份文件为空" }
        if (archiveBytes.size.toLong() > maxArchiveBytes) {
            throw BackupSecurityException(
                "备份归档体积（${archiveBytes.size / (1024 * 1024)} MiB）超过上限（${maxArchiveBytes / (1024 * 1024)} MiB）",
            )
        }
        val tmpRoot = File(filesDir, "concord/tmp").apply { mkdirs() }
        val tmpArchive = File(tmpRoot, "restore_in_${nowMs}_${System.nanoTime()}.tmp")
        try {
            tmpArchive.writeBytes(archiveBytes)
            return restoreBackupFromFile(
                filesDir = filesDir,
                archiveFile = tmpArchive,
                password = password,
                restoreCaKey = restoreCaKey,
                createRollbackSnapshot = createRollbackSnapshot,
                maxArchiveBytes = maxArchiveBytes,
                maxTotalBytes = maxTotalBytes,
                maxEntryBytes = maxEntryBytes,
                maxEntries = maxEntries,
                nowMs = nowMs,
                onBeforeCommit = onBeforeCommit,
            )
        } finally {
            runCatching { tmpArchive.delete() }
        }
    }

    fun restoreBackupFromFile(
        filesDir: File,
        archiveFile: File,
        password: String? = null,
        restoreCaKey: Boolean = false,
        createRollbackSnapshot: Boolean = true,
        maxArchiveBytes: Long = MAX_ARCHIVE_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
        maxEntryBytes: Long = MAX_SINGLE_ENTRY_BYTES,
        maxEntries: Int = MAX_ENTRY_COUNT,
        nowMs: Long = System.currentTimeMillis(),
        onBeforeCommit: ((RestoreOutcome) -> Unit)? = null,
    ): RestoreOutcome {
        val pending = beginRestoreFromFile(
            filesDir = filesDir,
            archiveFile = archiveFile,
            password = password,
            restoreCaKey = restoreCaKey,
            createRollbackSnapshot = createRollbackSnapshot,
            maxArchiveBytes = maxArchiveBytes,
            maxTotalBytes = maxTotalBytes,
            maxEntryBytes = maxEntryBytes,
            maxEntries = maxEntries,
            nowMs = nowMs,
        )
        try {
            onBeforeCommit?.invoke(pending.outcome)
        } catch (reloadErr: Throwable) {
            try {
                pending.rollback()
            } catch (rollbackErr: Throwable) {
                reloadErr.addSuppressed(rollbackErr)
            }
            throw reloadErr
        }
        pending.commit()
        return pending.outcome
    }

    fun beginRestore(
        filesDir: File,
        archiveBytes: ByteArray,
        password: String? = null,
        restoreCaKey: Boolean = false,
        createRollbackSnapshot: Boolean = true,
        maxArchiveBytes: Long = MAX_ARCHIVE_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
        maxEntryBytes: Long = MAX_SINGLE_ENTRY_BYTES,
        maxEntries: Int = MAX_ENTRY_COUNT,
        nowMs: Long = System.currentTimeMillis(),
        faultInjector: ((stepName: String) -> Unit)? = null,
    ): PendingRestore {
        require(archiveBytes.isNotEmpty()) { "备份文件为空" }
        if (archiveBytes.size.toLong() > maxArchiveBytes) {
            throw BackupSecurityException(
                "备份归档体积（${archiveBytes.size / (1024 * 1024)} MiB）超过上限（${maxArchiveBytes / (1024 * 1024)} MiB）",
            )
        }
        val tmpRoot = File(filesDir, "concord/tmp").apply { mkdirs() }
        val tmpArchive = File(tmpRoot, "restore_begin_${nowMs}_${System.nanoTime()}.tmp")
        try {
            tmpArchive.writeBytes(archiveBytes)
            return beginRestoreFromFile(
                filesDir = filesDir,
                archiveFile = tmpArchive,
                password = password,
                restoreCaKey = restoreCaKey,
                createRollbackSnapshot = createRollbackSnapshot,
                maxArchiveBytes = maxArchiveBytes,
                maxTotalBytes = maxTotalBytes,
                maxEntryBytes = maxEntryBytes,
                maxEntries = maxEntries,
                nowMs = nowMs,
                faultInjector = faultInjector,
            )
        } finally {
            runCatching { tmpArchive.delete() }
        }
    }

    /**
     * Stages, validates (including cryptographic X.509 CA + PKCS#8 key pairing and strict
     * [CoreSettings] decoding), creates a non-CA local rollback snapshot, persists
     * `concord/.restore_txn.json`, and atomically applies staged files via same-filesystem
     * renames. Returns a [PendingRestore] whose `.old` backups and temporary CA rollback files
     * remain intact until [PendingRestore.commit] or [PendingRestore.rollback].
     */
    fun beginRestoreFromFile(
        filesDir: File,
        archiveFile: File,
        password: String? = null,
        restoreCaKey: Boolean = false,
        createRollbackSnapshot: Boolean = true,
        maxArchiveBytes: Long = MAX_ARCHIVE_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
        maxEntryBytes: Long = MAX_SINGLE_ENTRY_BYTES,
        maxEntries: Int = MAX_ENTRY_COUNT,
        nowMs: Long = System.currentTimeMillis(),
        faultInjector: ((stepName: String) -> Unit)? = null,
    ): PendingRestore {
        if (!archiveFile.isFile || archiveFile.length() <= 0L) {
            throw IllegalArgumentException("备份文件为空或不存在")
        }
        if (archiveFile.length() > maxArchiveBytes) {
            throw BackupSecurityException(
                "备份归档体积（${archiveFile.length() / (1024 * 1024)} MiB）超过上限（${maxArchiveBytes / (1024 * 1024)} MiB）",
            )
        }

        // Clean up or recover any leftover interrupted restore before starting a new one.
        recoverInterruptedRestore(filesDir)

        val txnId = "${nowMs}_${UUID.randomUUID().toString().replace("-", "").take(8)}"
        val tmpRoot = File(filesDir, "concord/tmp").apply { mkdirs() }
        val decryptedZipTemp = File(tmpRoot, "restore_dec_$txnId.zip")
        val stagingDirRelPath = "concord/tmp/restore_staging_$txnId"
        val stagingDir = File(filesDir, stagingDirRelPath)
        val tempCaBackupDirRelPath = "concord/tmp/restore_ca_old_$txnId"
        if (stagingDir.exists()) stagingDir.deleteRecursively()
        if (!stagingDir.mkdirs()) {
            throw IOException("无法创建恢复临时目录：${stagingDir.path}")
        }

        var handoffToPending = false
        try {
            val fromEncryptedEnvelope = isEncryptedBackupFile(archiveFile)
            val zipSourceFile = if (fromEncryptedEnvelope) {
                val pwd = password?.takeIf { it.isNotEmpty() }
                    ?: throw BackupDecryptionException("该备份已加密，请输入密码")
                decryptEnvelopeFileToTempFile(
                    envelopeFile = archiveFile,
                    password = pwd,
                    destZipFile = decryptedZipTemp,
                    maxArchiveBytes = maxArchiveBytes,
                )
                decryptedZipTemp
            } else if (isPlainZipFile(archiveFile)) {
                if (restoreCaKey) {
                    throw BackupSecurityException("明文备份不允许恢复 MITM CA 私钥，仅允许认证加密备份")
                }
                archiveFile
            } else {
                throw IOException("无法识别的备份文件格式（既非加密备份也非标准 ZIP）")
            }

            val staged = FileInputStream(zipSourceFile).use { fis ->
                extractAndValidateZip(
                    zipStream = BufferedInputStream(fis, STREAM_CHUNK_BYTES),
                    stagingDir = stagingDir,
                    maxTotalBytes = maxTotalBytes,
                    maxEntryBytes = maxEntryBytes,
                    maxEntries = maxEntries,
                )
            }
            // Decrypted temp ZIP is no longer needed once staging is complete.
            runCatching { decryptedZipTemp.delete() }

            // Strict CA policy: plaintext ZIP may NEVER contain or overwrite CA credentials;
            // encrypted archives must contain a cryptographically matched (ca.crt + ca.key) CA pair.
            if (staged.caFileNames.isNotEmpty()) {
                if (!fromEncryptedEnvelope) {
                    throw BackupSecurityException("明文 ZIP 备份禁止包含或覆盖 MITM CA 证书/私钥")
                }
                if (staged.caFileNames != CA_WHITELIST) {
                    throw BackupSecurityException(
                        "备份中的 MITM CA 证书与私钥必须成对出现（$CA_CERT_FILE_NAME 与 $CA_KEY_FILE_NAME）",
                    )
                }
                val stagedCert = File(stagingDir, "concord/mitm/$CA_CERT_FILE_NAME")
                val stagedKey = File(stagingDir, "concord/mitm/$CA_KEY_FILE_NAME")
                if (!stagedCert.isFile || stagedCert.length() <= 0L || !stagedKey.isFile || stagedKey.length() <= 0L) {
                    throw BackupSecurityException("备份中的 MITM CA 文件无效或为空")
                }
                validateCaCertificateAndKeyPair(
                    certBytes = stagedCert.readBytes(),
                    keyBytes = stagedKey.readBytes(),
                )
            }
            val archiveHasCaPair = fromEncryptedEnvelope && staged.caFileNames == CA_WHITELIST
            val willRestoreCa = archiveHasCaPair && restoreCaKey

            val manifest = validateStagedContents(stagingDir)

            // Create local safety rollback snapshot (strictly WITHOUT CA private key so no plaintext
            // CA ever persists on disk and the snapshot remains directly restorable).
            val rollbackFile = if (createRollbackSnapshot) {
                createLocalRollbackSnapshot(filesDir, nowMs)
            } else {
                null
            }

            val uiPrefsFile = File(stagingDir, UI_PREFS_ENTRY)
            val uiPrefsJson = if (uiPrefsFile.isFile) uiPrefsFile.readText(Charsets.UTF_8) else null

            val appliedSteps = mutableListOf<PersistedRestoreStep>()
            val activeTempCaDir = if (willRestoreCa) tempCaBackupDirRelPath else null
            // Persist initial APPLYING journal BEFORE touching any live file.
            writeRestoreTxn(
                filesDir,
                PersistedRestoreTxn(
                    txnId = txnId,
                    phase = PHASE_APPLYING,
                    stagingDirRelPath = stagingDirRelPath,
                    tempCaBackupDirRelPath = activeTempCaDir,
                    steps = emptyList(),
                ),
            )

            try {
                applyStagedRestoreTransaction(
                    txnId = txnId,
                    stagingDir = stagingDir,
                    stagingDirRelPath = stagingDirRelPath,
                    tempCaBackupDirRelPath = activeTempCaDir,
                    filesDir = filesDir,
                    manifest = manifest,
                    restoreCaKey = willRestoreCa,
                    appliedSteps = appliedSteps,
                    faultInjector = faultInjector,
                )
            } catch (applyErr: Throwable) {
                try {
                    revertPersistedSteps(
                        filesDir = filesDir,
                        steps = appliedSteps,
                        stagingDirRelPath = stagingDirRelPath,
                        tempCaBackupDirRelPath = activeTempCaDir,
                    )
                } catch (rbErr: Throwable) {
                    applyErr.addSuppressed(rbErr)
                }
                throw applyErr
            }

            val restoredCount = if (willRestoreCa) {
                staged.restoredDataFileCount
            } else {
                (staged.restoredDataFileCount - staged.caFileNames.size).coerceAtLeast(0)
            }

            val outcome = RestoreOutcome(
                restoredFileCount = restoredCount,
                includedCaKey = willRestoreCa,
                uiPrefsJson = uiPrefsJson,
                rollbackSnapshotFile = rollbackFile,
                manifest = manifest,
                archiveHasCaKey = archiveHasCaPair,
            )
            handoffToPending = true
            return PendingRestore(
                outcome = outcome,
                filesDir = filesDir,
                txnId = txnId,
                appliedSteps = appliedSteps.toList(),
                stagingDirRelPath = stagingDirRelPath,
                tempCaBackupDirRelPath = activeTempCaDir,
            )
        } finally {
            runCatching { decryptedZipTemp.delete() }
            if (!handoffToPending) {
                runCatching { stagingDir.deleteRecursively() }
            }
        }
    }

    /**
     * Cryptographically validates that [certBytes] is a valid X.509 CA certificate
     * (`basicConstraints >= 0`), [keyBytes] is a valid PKCS#8 PEM private key matching the
     * certificate's algorithm (EC/RSA/EdDSA), and that a freshly signed random challenge verifies
     * cleanly against the certificate's public key.
     */
    internal fun validateCaCertificateAndKeyPair(certBytes: ByteArray, keyBytes: ByteArray) {
        val cert = try {
            val cf = CertificateFactory.getInstance("X.509")
            cf.generateCertificate(ByteArrayInputStream(certBytes)) as? X509Certificate
                ?: throw BackupSecurityException("CA 证书格式无效（非 X.509 证书）")
        } catch (se: BackupSecurityException) {
            throw se
        } catch (t: Throwable) {
            throw BackupSecurityException("无法解析 CA 证书（$CA_CERT_FILE_NAME）：${t.message}")
        }

        if (cert.basicConstraints < 0) {
            throw BackupSecurityException("提供的证书不是有效的 CA 证书（缺少 BasicConstraints CA=true）")
        }

        val keyPem = keyBytes.toString(Charsets.UTF_8)
        val beginMarker = "-----BEGIN PRIVATE KEY-----"
        val endMarker = "-----END PRIVATE KEY-----"
        val startIdx = keyPem.indexOf(beginMarker)
        val endIdx = keyPem.indexOf(endMarker)
        if (startIdx < 0 || endIdx <= startIdx) {
            throw BackupSecurityException("CA 私钥格式无效（仅支持未加密 PKCS#8 PEM 私钥）")
        }
        val b64Body = keyPem
            .substring(startIdx + beginMarker.length, endIdx)
            .replace(Regex("\\s+"), "")
        if (b64Body.isEmpty()) {
            throw BackupSecurityException("CA 私钥内容为空")
        }
        val keyDer = try {
            Base64.getDecoder().decode(b64Body)
        } catch (t: Throwable) {
            throw BackupSecurityException("CA 私钥 Base64 解码失败：${t.message}")
        }

        val pubAlg = cert.publicKey.algorithm
        val sigAlg = when (pubAlg.uppercase()) {
            "EC", "ECDSA" -> "SHA256withECDSA"
            "RSA" -> "SHA256withRSA"
            "EDDSA", "ED25519" -> "Ed25519"
            else -> throw BackupSecurityException("不支持的 CA 公钥算法：$pubAlg")
        }
        val keyFactoryAlg = if (pubAlg.equals("ECDSA", ignoreCase = true)) "EC" else pubAlg
        val privateKey = try {
            KeyFactory.getInstance(keyFactoryAlg).generatePrivate(PKCS8EncodedKeySpec(keyDer))
        } catch (t: Throwable) {
            throw BackupSecurityException("CA 私钥与证书算法（$pubAlg）不兼容或格式损坏：${t.message}")
        }

        val challenge = ByteArray(32).also(secureRandom::nextBytes)
        val verified = try {
            val signer = Signature.getInstance(sigAlg)
            signer.initSign(privateKey)
            signer.update(challenge)
            val sigBytes = signer.sign()

            val verifier = Signature.getInstance(sigAlg)
            verifier.initVerify(cert.publicKey)
            verifier.update(challenge)
            verifier.verify(sigBytes)
        } catch (t: Throwable) {
            throw BackupSecurityException("CA 证书与私钥配对验证失败：${t.message}")
        }
        if (!verified) {
            throw BackupSecurityException("CA 证书与私钥不匹配（签名验签失败），已拒绝恢复 CA")
        }
    }

    private data class StagedSummary(
        val restoredDataFileCount: Int,
        val caFileNames: Set<String>,
    )

    private fun extractAndValidateZip(
        zipStream: InputStream,
        stagingDir: File,
        maxTotalBytes: Long,
        maxEntryBytes: Long,
        maxEntries: Int,
    ): StagedSummary {
        val canonicalRoot = stagingDir.canonicalPath + File.separator
        var entryCount = 0
        var totalBytes = 0L
        var restoredDataFiles = 0
        val caFileNames = LinkedHashSet<String>()

        ZipInputStream(zipStream).use { zis ->
            val buffer = ByteArray(16 * 1024)
            val dirProbe = ByteArray(64)
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > maxEntries) {
                    throw BackupSecurityException("备份条目数量超过上限（$maxEntries），疑似异常压缩包")
                }

                val name = entry.name
                validateEntryPath(name)

                if (entry.isDirectory) {
                    val extraRead = zis.read(dirProbe)
                    if (extraRead > 0) {
                        throw BackupSecurityException("备份目录条目包含非法数据：$name")
                    }
                    zis.closeEntry()
                    continue
                }

                if (!isAllowedRestoreEntry(name)) {
                    throw BackupSecurityException("备份包含未授权的路径：$name")
                }

                val outFile = File(stagingDir, name)
                val canonicalTarget = outFile.canonicalPath
                if (!canonicalTarget.startsWith(canonicalRoot)) {
                    throw BackupSecurityException("检测到非法路径穿越（Zip-Slip）：$name")
                }

                outFile.parentFile?.mkdirs()
                var entryBytes = 0L
                outFile.outputStream().use { fos ->
                    while (true) {
                        val read = zis.read(buffer)
                        if (read <= 0) break
                        entryBytes += read
                        totalBytes += read
                        if (entryBytes > maxEntryBytes) {
                            throw BackupSecurityException("单个文件解压体积超过上限：$name")
                        }
                        if (totalBytes > maxTotalBytes) {
                            throw BackupSecurityException("备份总解压体积超过上限，已中止恢复（防 Zip Bomb）")
                        }
                        fos.write(buffer, 0, read)
                    }
                }
                zis.closeEntry()

                if (name != MANIFEST_ENTRY && name != UI_PREFS_ENTRY) {
                    restoredDataFiles++
                }
                if (isCaEntry(name)) {
                    caFileNames += name.removePrefix("concord/mitm/")
                }
            }
        }

        return StagedSummary(
            restoredDataFileCount = restoredDataFiles,
            caFileNames = caFileNames,
        )
    }

    private fun validateStagedContents(stagingDir: File): BackupManifest {
        val manifestFile = File(stagingDir, MANIFEST_ENTRY)
        if (!manifestFile.isFile) {
            throw IOException("备份文件缺少清单（$MANIFEST_ENTRY）")
        }
        val manifest = runCatching {
            json.decodeFromString<BackupManifest>(manifestFile.readText(Charsets.UTF_8))
        }.getOrElse { err ->
            throw IOException("备份清单格式损坏：${err.message}", err)
        }
        if (manifest.schemaVersion != SCHEMA_VERSION) {
            throw IOException("不支持的备份版本：v${manifest.schemaVersion}（当前仅支持 v$SCHEMA_VERSION）")
        }

        // Validate concord/profiles/ required files, profile IDs, index consistency, and YAML syntax.
        val stagedProfilesDir = File(stagingDir, "concord/profiles")
        if (!stagedProfilesDir.isDirectory) {
            throw IOException("备份文件缺少必需的配置目录（concord/profiles/）")
        }
        val yamlFiles = stagedProfilesDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".yaml") }
        if (yamlFiles.isEmpty()) {
            throw IOException("备份文件缺少必需的 YAML 配置文件")
        }
        val validatedYamlIds = HashSet<String>()
        for (yamlFile in yamlFiles) {
            val stem = yamlFile.name.removeSuffix(".yaml")
            if (!ProfileIdValidator.isValidId(stem)) {
                throw BackupSecurityException("备份包含非法配置文件 ID：$stem")
            }
            ProfileIdValidator.assertDirectChildOf(yamlFile, stagedProfilesDir, "配置文件")
            val text = yamlFile.readText(Charsets.UTF_8)
            runCatching { LosslessYamlNodeEditor.parseRootMapReadOnly(text) }.getOrElse { err ->
                throw IOException("备份中的配置文件 ${yamlFile.name} YAML 语法无效：${err.message}", err)
            }
            validatedYamlIds += stem
        }

        val stagedIndexFile = File(stagedProfilesDir, "profiles_index.json")
        if (stagedIndexFile.isFile) {
            val index = runCatching {
                json.decodeFromString<StagedProfileIndex>(stagedIndexFile.readText(Charsets.UTF_8))
            }.getOrElse { err ->
                throw IOException("备份中的 profiles_index.json 格式损坏：${err.message}", err)
            }
            if (index.activeId.isNotEmpty()) {
                if (!ProfileIdValidator.isValidId(index.activeId)) {
                    throw BackupSecurityException("profiles_index.json 包含非法 activeId：${index.activeId}")
                }
                if (index.activeId !in validatedYamlIds) {
                    throw IOException("profiles_index.json 指定的活动配置缺少对应 YAML：${index.activeId}.yaml")
                }
            }
            val seenIds = HashSet<String>()
            for (entry in index.profiles) {
                if (!ProfileIdValidator.isValidId(entry.id)) {
                    throw BackupSecurityException("profiles_index.json 包含非法配置 ID：${entry.id}")
                }
                if (!seenIds.add(entry.id)) {
                    throw IOException("profiles_index.json 包含重复的配置 ID：${entry.id}")
                }
                if (entry.id !in validatedYamlIds) {
                    throw IOException("profiles_index.json 中的配置缺少对应 YAML：${entry.id}.yaml")
                }
            }
            if (index.profiles.isNotEmpty() && index.activeId.isNotEmpty() && index.activeId !in seenIds) {
                throw IOException("profiles_index.json 的 activeId 未出现在配置列表中：${index.activeId}")
            }
        }

        // Validate remote base profile IDs if present in staging.
        val stagedRemoteBaseDir = File(stagingDir, "concord/profiles_remote_base")
        if (stagedRemoteBaseDir.isDirectory) {
            stagedRemoteBaseDir.listFiles().orEmpty()
                .filter { it.isDirectory }
                .forEach { child ->
                    if (!ProfileIdValidator.isValidId(child.name)) {
                        throw BackupSecurityException("备份订阅基准目录包含非法配置 ID：${child.name}")
                    }
                }
        }

        // Strictly validate settings.json against CoreSettings schema (no silent default fallback).
        val stagedSettings = File(stagingDir, "concord/settings.json")
        if (stagedSettings.isFile) {
            runCatching {
                SettingsStore.decodeStrict(stagedSettings.readText(Charsets.UTF_8))
            }.getOrElse { err ->
                throw IOException("备份中的 settings.json 字段格式或类型无效：${err.message}", err)
            }
        }

        // Validate ui_prefs.json if present.
        val stagedUiPrefs = File(stagingDir, UI_PREFS_ENTRY)
        if (stagedUiPrefs.isFile) {
            val parsed = runCatching { json.parseToJsonElement(stagedUiPrefs.readText(Charsets.UTF_8)) }.getOrElse { err ->
                throw IOException("备份中的 $UI_PREFS_ENTRY 格式损坏：${err.message}", err)
            }
            if (parsed !is JsonObject) {
                throw IOException("备份中的 $UI_PREFS_ENTRY 根节点必须为 JSON 对象")
            }
        }

        return manifest
    }

    private fun applyStagedRestoreTransaction(
        txnId: String,
        stagingDir: File,
        stagingDirRelPath: String,
        tempCaBackupDirRelPath: String?,
        filesDir: File,
        manifest: BackupManifest,
        restoreCaKey: Boolean,
        appliedSteps: MutableList<PersistedRestoreStep>,
        faultInjector: ((stepName: String) -> Unit)?,
    ) {
        val declaredDirs = manifest.includedDirs.toSet()

        fun persistCurrentJournal() {
            writeRestoreTxn(
                filesDir,
                PersistedRestoreTxn(
                    txnId = txnId,
                    phase = PHASE_APPLYING,
                    stagingDirRelPath = stagingDirRelPath,
                    tempCaBackupDirRelPath = tempCaBackupDirRelPath,
                    steps = appliedSteps.toList(),
                ),
            )
        }

        for (rel in MANAGED_DIRS) {
            val stagedDir = File(stagingDir, rel)
            val liveDir = File(filesDir, rel)
            if (stagedDir.isDirectory) {
                faultInjector?.invoke("dir:$rel")
                val parentRel = rel.substringBeforeLast('/', "")
                val name = rel.substringAfterLast('/')
                val backupRel = if (parentRel.isEmpty()) ".$name.old_$txnId" else "$parentRel/.$name.old_$txnId"
                val existed = liveDir.exists()
                val step = PersistedRestoreStep(
                    targetRelPath = rel,
                    backupRelPath = if (existed) backupRel else null,
                    existed = existed,
                    isDirectory = true,
                )
                appliedSteps += step
                persistCurrentJournal()

                replaceDirectoryAtomicSameFs(
                    stagedDir = stagedDir,
                    liveDir = liveDir,
                    backupDir = if (existed) File(filesDir, backupRel) else null,
                )
            } else if (rel in OPTIONAL_CLEARABLE_DIRS && rel in declaredDirs && liveDir.isDirectory) {
                faultInjector?.invoke("clear:$rel")
                val parentRel = rel.substringBeforeLast('/', "")
                val name = rel.substringAfterLast('/')
                val backupRel = if (parentRel.isEmpty()) ".$name.old_$txnId" else "$parentRel/.$name.old_$txnId"
                val step = PersistedRestoreStep(
                    targetRelPath = rel,
                    backupRelPath = backupRel,
                    existed = true,
                    isDirectory = true,
                )
                appliedSteps += step
                persistCurrentJournal()

                clearDirectoryAtomicSameFs(
                    liveDir = liveDir,
                    backupDir = File(filesDir, backupRel),
                )
            }
        }

        // Settings file
        val stagedSettings = File(stagingDir, "concord/settings.json")
        if (stagedSettings.isFile) {
            faultInjector?.invoke("file:concord/settings.json")
            val liveRel = "concord/settings.json"
            val liveSettings = File(filesDir, liveRel)
            val existed = liveSettings.exists()
            val backupRel = "concord/.settings.json.old_$txnId"
            val step = PersistedRestoreStep(
                targetRelPath = liveRel,
                backupRelPath = if (existed) backupRel else null,
                existed = existed,
                isDirectory = false,
            )
            appliedSteps += step
            persistCurrentJournal()

            replaceFileAtomicSameFs(
                stagedFile = stagedSettings,
                liveFile = liveSettings,
                backupFile = if (existed) File(filesDir, backupRel) else null,
            )
        }

        // Optional CA credentials (`ca.crt` and `ca.key`) backed up in dedicated temp txn directory
        // (never in long-lived plaintext ZIP) and removed immediately on commit.
        if (restoreCaKey) {
            val caBackupDirRel = requireNotNull(tempCaBackupDirRelPath)
            val caBackupDir = File(filesDir, caBackupDirRel).apply { mkdirs() }
            val stagedMitm = File(stagingDir, "concord/mitm")
            File(filesDir, "concord/mitm").mkdirs()

            for (caName in listOf(CA_CERT_FILE_NAME, CA_KEY_FILE_NAME)) {
                faultInjector?.invoke("ca:$caName")
                val liveRel = "concord/mitm/$caName"
                val liveCa = File(filesDir, liveRel)
                val existed = liveCa.exists()
                val backupRel = "$caBackupDirRel/$caName"
                val step = PersistedRestoreStep(
                    targetRelPath = liveRel,
                    backupRelPath = if (existed) backupRel else null,
                    existed = existed,
                    isDirectory = false,
                )
                appliedSteps += step
                persistCurrentJournal()

                replaceFileAtomicSameFs(
                    stagedFile = File(stagedMitm, caName),
                    liveFile = liveCa,
                    backupFile = if (existed) File(caBackupDir, caName) else null,
                )
            }
        }
    }

    private fun replaceDirectoryAtomicSameFs(
        stagedDir: File,
        liveDir: File,
        backupDir: File?,
    ) {
        val parent = liveDir.parentFile ?: throw IOException("Missing parent dir for ${liveDir.path}")
        parent.mkdirs()
        if (backupDir != null) {
            if (backupDir.exists()) backupDir.deleteRecursively()
            if (!liveDir.renameTo(backupDir)) {
                throw IOException("无法原子移走现有目录（已中止以防部分写入）：${liveDir.path}")
            }
        }
        if (!stagedDir.renameTo(liveDir)) {
            throw IOException("无法原子移入新目录：${liveDir.path}")
        }
    }

    private fun clearDirectoryAtomicSameFs(
        liveDir: File,
        backupDir: File,
    ) {
        if (backupDir.exists()) backupDir.deleteRecursively()
        if (!liveDir.renameTo(backupDir)) {
            throw IOException("无法原子移走可选目录：${liveDir.path}")
        }
        if (!liveDir.mkdirs() && !liveDir.isDirectory) {
            throw IOException("无法重建目录：${liveDir.path}")
        }
    }

    private fun replaceFileAtomicSameFs(
        stagedFile: File,
        liveFile: File,
        backupFile: File?,
    ) {
        liveFile.parentFile?.mkdirs()
        if (backupFile != null) {
            backupFile.parentFile?.mkdirs()
            if (backupFile.exists()) backupFile.delete()
            if (!liveFile.renameTo(backupFile)) {
                throw IOException("无法原子移走现有文件（已中止以防部分写入）：${liveFile.path}")
            }
        }
        if (!stagedFile.renameTo(liveFile)) {
            throw IOException("无法原子移入新文件：${liveFile.path}")
        }
    }

    private fun writeRestoreTxn(filesDir: File, txn: PersistedRestoreTxn) {
        val txnFile = File(filesDir, RESTORE_TXN_REL_PATH)
        txnFile.parentFile?.mkdirs()
        txnFile.writeAtomically(json.encodeToString(txn).toByteArray(Charsets.UTF_8))
    }

    private fun cleanupCommittedTxn(filesDir: File, txn: PersistedRestoreTxn) {
        for (step in txn.steps) {
            val backupRel = step.backupRelPath ?: continue
            val backup = runCatching { resolveInsideFilesDir(filesDir, backupRel) }.getOrNull() ?: continue
            if (backup.exists()) {
                runCatching { backup.deleteRecursively() }
            }
        }
        txn.tempCaBackupDirRelPath?.let { rel ->
            runCatching { resolveInsideFilesDir(filesDir, rel).deleteRecursively() }
        }
        runCatching { resolveInsideFilesDir(filesDir, txn.stagingDirRelPath).deleteRecursively() }
        runCatching { File(filesDir, RESTORE_TXN_REL_PATH).delete() }
    }

    private fun revertPersistedSteps(
        filesDir: File,
        steps: List<PersistedRestoreStep>,
        stagingDirRelPath: String,
        tempCaBackupDirRelPath: String?,
    ) {
        val errors = mutableListOf<Throwable>()
        for (step in steps.asReversed()) {
            try {
                val liveTarget = resolveInsideFilesDir(filesDir, step.targetRelPath)
                val backup = step.backupRelPath?.let { resolveInsideFilesDir(filesDir, it) }
                if (step.existed) {
                    if (backup != null && backup.exists()) {
                        // Backup exists -> original was moved out. Remove any partially placed liveTarget and restore backup.
                        if (liveTarget.exists()) {
                            val deleted = if (liveTarget.isDirectory) liveTarget.deleteRecursively() else liveTarget.delete()
                            if (!deleted && liveTarget.exists()) {
                                throw IOException("回滚时无法清理新写入路径：${liveTarget.path}")
                            }
                        }
                        liveTarget.parentFile?.mkdirs()
                        if (!backup.renameTo(liveTarget)) {
                            throw IOException("回滚时无法恢复原有路径：${liveTarget.path}")
                        }
                    }
                    // If backup does not exist while existed==true, process died before moving original out; keep liveTarget intact!
                } else {
                    // Target did not exist before restore -> delete it if created.
                    if (liveTarget.exists()) {
                        val deleted = if (liveTarget.isDirectory) liveTarget.deleteRecursively() else liveTarget.delete()
                        if (!deleted && liveTarget.exists()) {
                            throw IOException("回滚时无法清理新建路径：${liveTarget.path}")
                        }
                    }
                }
            } catch (t: Throwable) {
                errors += t
            }
        }
        tempCaBackupDirRelPath?.let { rel ->
            runCatching { resolveInsideFilesDir(filesDir, rel).deleteRecursively() }
        }
        runCatching { resolveInsideFilesDir(filesDir, stagingDirRelPath).deleteRecursively() }
        if (errors.isNotEmpty()) {
            val primary = IOException("恢复回滚失败（${errors.size} 项）：${errors.first().message}", errors.first())
            errors.drop(1).forEach { primary.addSuppressed(it) }
            throw primary
        }
        runCatching { File(filesDir, RESTORE_TXN_REL_PATH).delete() }
    }

    private fun resolveInsideFilesDir(filesDir: File, relPath: String): File {
        validateEntryPath(relPath)
        val canonicalBase = filesDir.canonicalPath + File.separator
        val candidate = File(filesDir, relPath)
        if (!candidate.canonicalPath.startsWith(canonicalBase)) {
            throw BackupSecurityException("恢复事务路径越界：$relPath")
        }
        return candidate
    }

    /**
     * Creates a local safety rollback snapshot under `concord/backups/pre_restore_<ts>.zip`
     * strictly WITHOUT MITM CA private keys (`includeCaKey = false`) so sensitive CA keys never
     * persist in plaintext ZIPs and the snapshot can be restored directly by this app.
     * Streams directly to disk without buffering all files in memory, and propagates any I/O error.
     */
    private fun createLocalRollbackSnapshot(filesDir: File, nowMs: Long): File {
        val backupsDir = File(filesDir, "concord/backups")
        if (!backupsDir.isDirectory && !backupsDir.mkdirs()) {
            throw IOException("无法创建回滚快照目录：${backupsDir.path}")
        }
        val outFile = File(backupsDir, "pre_restore_$nowMs.zip")
        createArchiveToFileInternal(
            filesDir = filesDir,
            destFile = outFile,
            password = null,
            includeCaKey = false,
            uiPrefsJson = null,
            appVersion = "rollback",
            nowMs = nowMs,
            maxArchiveBytes = MAX_ARCHIVE_BYTES,
            maxTotalBytes = MAX_TOTAL_UNCOMPRESSED_BYTES,
            maxEntryBytes = MAX_SINGLE_ENTRY_BYTES,
            maxEntries = MAX_ENTRY_COUNT,
        )
        // Prune older rollback snapshots, keeping the most recent MAX_ROLLBACK_SNAPSHOTS.
        backupsDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("pre_restore_") && it.name.endsWith(".zip") }
            .sortedByDescending { it.name }
            .drop(MAX_ROLLBACK_SNAPSHOTS)
            .forEach { runCatching { it.delete() } }
        return outFile
    }

    private fun validateEntryPath(rawName: String) {
        if (rawName.isBlank()) {
            throw BackupSecurityException("备份包含空路径条目")
        }
        if (rawName.startsWith("/") || rawName.startsWith("\\") || rawName.contains('\\')) {
            throw BackupSecurityException("检测到非法路径分隔符或绝对路径：$rawName")
        }
        if (rawName.contains('\u0000')) {
            throw BackupSecurityException("检测到非法空字符路径：$rawName")
        }
        val segments = rawName.split('/')
        if (segments.any { it == ".." || it == "." }) {
            throw BackupSecurityException("检测到非法路径穿越（Zip-Slip）：$rawName")
        }
    }

    private fun isAllowedRestoreEntry(name: String): Boolean {
        if (name == MANIFEST_ENTRY || name == UI_PREFS_ENTRY || name == "concord/settings.json") {
            return true
        }
        if (isCaEntry(name)) return true
        return ALLOWED_ROOT_PREFIXES.any { prefix -> name.startsWith(prefix) && name.length > prefix.length }
    }

    private fun isCaEntry(name: String): Boolean {
        if (!name.startsWith("concord/mitm/")) return false
        val leaf = name.removePrefix("concord/mitm/")
        if ('/' in leaf) return false
        return isCaCredentialFile(leaf)
    }

    internal fun isCaCredentialFile(fileName: String): Boolean =
        fileName in CA_WHITELIST

    private fun scanDirectory(
        baseDir: File,
        zipPrefix: String,
        out: MutableList<PlannedFileEntry>,
        filter: (String, File) -> Boolean,
    ) {
        if (!baseDir.isDirectory) return
        val basePath = baseDir.canonicalPath
        baseDir.walkTopDown()
            .filter { it.isFile }
            .sortedBy { it.path }
            .forEach { file ->
                val canonical = file.canonicalPath
                if (!canonical.startsWith(basePath + File.separator)) return@forEach
                val rel = canonical.removePrefix(basePath + File.separator).replace(File.separatorChar, '/')
                if (filter(rel, file)) {
                    out += PlannedFileEntry(zipPrefix + rel, file, file.length())
                }
            }
    }

    private fun copyFileStreaming(src: File, dst: File) {
        val buf = ByteArray(STREAM_CHUNK_BYTES)
        FileInputStream(src).use { fis ->
            FileOutputStream(dst).use { fos ->
                while (true) {
                    val read = fis.read(buf)
                    if (read <= 0) break
                    fos.write(buf, 0, read)
                }
            }
        }
    }

    private fun encryptFileToEnvelope(
        plainZipFile: File,
        destEnvelopeFile: File,
        password: String,
        maxArchiveBytes: Long,
    ) {
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val key = deriveAesKey(password, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(MAGIC)
        cipher.updateAAD(salt)

        var written = 0L
        BufferedOutputStream(FileOutputStream(destEnvelopeFile), STREAM_CHUNK_BYTES).use { bos ->
            bos.write(MAGIC)
            bos.write(salt)
            bos.write(iv)
            written += (MAGIC.size + SALT_BYTES + IV_BYTES).toLong()

            val inBuf = ByteArray(STREAM_CHUNK_BYTES)
            FileInputStream(plainZipFile).use { fis ->
                while (true) {
                    val read = fis.read(inBuf)
                    if (read <= 0) break
                    val outChunk = cipher.update(inBuf, 0, read)
                    if (outChunk != null && outChunk.isNotEmpty()) {
                        written += outChunk.size.toLong()
                        if (written > maxArchiveBytes) {
                            throw BackupSecurityException("加密备份归档超过体积上限，已中止导出")
                        }
                        bos.write(outChunk)
                    }
                }
            }
            val finalBlock = cipher.doFinal()
            if (finalBlock.isNotEmpty()) {
                written += finalBlock.size.toLong()
                if (written > maxArchiveBytes) {
                    throw BackupSecurityException("加密备份归档超过体积上限，已中止导出")
                }
                bos.write(finalBlock)
            }
            bos.flush()
        }
    }

    /**
     * Streams an encrypted `CSBK01` envelope in 64 KiB chunks via `cipher.update()` into
     * [destZipFile] and verifies the 128-bit GCM auth tag via `cipher.doFinal()`.
     * Deletes [destZipFile] immediately on any authentication or I/O error before returning.
     */
    private fun decryptEnvelopeFileToTempFile(
        envelopeFile: File,
        password: String,
        destZipFile: File,
        maxArchiveBytes: Long,
    ) {
        val headerSize = MAGIC.size + SALT_BYTES + IV_BYTES
        val minSize = (headerSize + GCM_TAG_BYTES).toLong()
        val fileLen = envelopeFile.length()
        if (fileLen < minSize || fileLen > maxArchiveBytes) {
            throw BackupDecryptionException("加密备份头部无效或体积超出上限")
        }

        try {
            FileInputStream(envelopeFile).use { fis ->
                val header = ByteArray(headerSize)
                var readHeader = 0
                while (readHeader < headerSize) {
                    val n = fis.read(header, readHeader, headerSize - readHeader)
                    if (n < 0) break
                    readHeader += n
                }
                if (readHeader < headerSize) {
                    throw BackupDecryptionException("加密备份头部不完整")
                }
                for (i in MAGIC.indices) {
                    if (header[i] != MAGIC[i]) {
                        throw BackupDecryptionException("加密备份魔数无效")
                    }
                }
                val salt = header.copyOfRange(MAGIC.size, MAGIC.size + SALT_BYTES)
                val iv = header.copyOfRange(MAGIC.size + SALT_BYTES, headerSize)
                val key = deriveAesKey(password, salt)

                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.updateAAD(MAGIC)
                cipher.updateAAD(salt)

                BufferedOutputStream(FileOutputStream(destZipFile), STREAM_CHUNK_BYTES).use { bos ->
                    val inBuf = ByteArray(STREAM_CHUNK_BYTES)
                    while (true) {
                        val n = fis.read(inBuf)
                        if (n <= 0) break
                        val plainChunk = cipher.update(inBuf, 0, n)
                        if (plainChunk != null && plainChunk.isNotEmpty()) {
                            bos.write(plainChunk)
                        }
                    }
                    val tail = cipher.doFinal()
                    if (tail.isNotEmpty()) {
                        bos.write(tail)
                    }
                    bos.flush()
                }
            }
        } catch (err: GeneralSecurityException) {
            runCatching { destZipFile.delete() }
            throw BackupDecryptionException("密码错误或备份文件已被篡改", err)
        } catch (err: Throwable) {
            runCatching { destZipFile.delete() }
            throw err
        }
    }

    internal fun encryptEnvelope(plainZipBytes: ByteArray, password: String): ByteArray {
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val key = deriveAesKey(password, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(MAGIC)
        cipher.updateAAD(salt)
        val ciphertext = cipher.doFinal(plainZipBytes)

        val out = ByteArray(MAGIC.size + SALT_BYTES + IV_BYTES + ciphertext.size)
        var offset = 0
        System.arraycopy(MAGIC, 0, out, offset, MAGIC.size)
        offset += MAGIC.size
        System.arraycopy(salt, 0, out, offset, SALT_BYTES)
        offset += SALT_BYTES
        System.arraycopy(iv, 0, out, offset, IV_BYTES)
        offset += IV_BYTES
        System.arraycopy(ciphertext, 0, out, offset, ciphertext.size)
        return out
    }

    internal fun decryptEnvelope(envelopeBytes: ByteArray, password: String): ByteArray {
        val minSize = MAGIC.size + SALT_BYTES + IV_BYTES + GCM_TAG_BYTES
        if (!isEncryptedBackup(envelopeBytes) || envelopeBytes.size < minSize) {
            throw BackupDecryptionException("加密备份头部无效或文件已损坏")
        }
        val saltStart = MAGIC.size
        val ivStart = saltStart + SALT_BYTES
        val cipherStart = ivStart + IV_BYTES

        val salt = envelopeBytes.copyOfRange(saltStart, ivStart)
        val iv = envelopeBytes.copyOfRange(ivStart, cipherStart)
        val ciphertext = envelopeBytes.copyOfRange(cipherStart, envelopeBytes.size)
        val key = deriveAesKey(password, salt)

        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(MAGIC)
            cipher.updateAAD(salt)
            cipher.doFinal(ciphertext)
        } catch (err: GeneralSecurityException) {
            throw BackupDecryptionException("密码错误或备份文件已被篡改", err)
        }
    }

    private fun deriveAesKey(password: String, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        return try {
            val keyBytes = factory.generateSecret(spec).encoded
            SecretKeySpec(keyBytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
