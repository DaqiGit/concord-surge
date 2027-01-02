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
import java.io.OutputStream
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
 *   mutation (`phase = APPLYING`), transitions to `phase = COMMITTED` only after runtime reload
 *   succeeds, and cleans up `.old` backups and temporary CA rollback files only after `COMMITTED`
 *   is durably persisted.
 * - Rollback errors NEVER delete unrecovered CA backups or the transaction journal so recovery
 *   can be retried cleanly on cold start.
 * - [recoverInterruptedRestore] must be called on `:core` startup BEFORE initializing
 *   `ProfileStore`, `SettingsStore`, or MITM state; it also sweeps orphaned temporary files in
 *   `concord/tmp/` once no active transaction remains.
 * - Long-lived local safety snapshots (`concord/backups/pre_restore_*.zip`) strictly exclude
 *   CA private keys so sensitive keys never persist in plaintext ZIPs and snapshots stay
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

    private val STALE_TMP_PREFIXES = listOf(
        "create_zip_",
        "create_final_",
        "create_bytes_",
        "restore_dec_",
        "restore_staging_",
        "restore_in_",
        "restore_begin_",
        "restore_ca_old_",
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
     *
     * Lifecycle invariant:
     * - [markCommitted] persists `phase = COMMITTED` BEFORE setting [isCommitted] = true; if
     *   writing `COMMITTED` fails, [isCommitted] remains false so [rollback] can still execute.
     * - [cleanupAfterCommit] only runs after [isCommitted] == true; cleanup failures are non-fatal
     *   and deferred to next cold-start recovery (never rolled back).
     * - [rollback] retains the transaction journal and all unrecovered backups (including old CA
     *   files) if ANY rollback step fails.
     */
    class PendingRestore internal constructor(
        val outcome: RestoreOutcome,
        private val filesDir: File,
        private val txnId: String,
        private val appliedSteps: List<PersistedRestoreStep>,
        private val stagingDirRelPath: String,
        private val tempCaBackupDirRelPath: String?,
        private val commitFaultInjector: ((phase: String) -> Unit)? = null,
        private val rollbackFaultInjector: ((targetRelPath: String) -> Unit)? = null,
    ) {
        var isCommitted: Boolean = false
            private set

        var isRolledBack: Boolean = false
            private set

        /**
         * Persists `phase = COMMITTED` into `concord/.restore_txn.json`.
         * Only flips [isCommitted] = true AFTER the durable journal write succeeds.
         */
        fun markCommitted() {
            if (isCommitted) return
            check(!isRolledBack) { "恢复事务已回滚，无法提交" }
            commitFaultInjector?.invoke("write_committed")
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
            isCommitted = true
        }

        /**
         * Cleans `.old` backups, temporary CA rollback dir, staging dir, and journal AFTER
         * [markCommitted] has durably persisted `COMMITTED`.
         */
        fun cleanupAfterCommit() {
            check(isCommitted) { "恢复事务尚未持久化 COMMITTED，禁止清理备份" }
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

        /** Convenience wrapper: persists `COMMITTED`, then best-effort cleans `.old` backups. */
        fun commit() {
            markCommitted()
            runCatching { cleanupAfterCommit() }
        }

        fun rollback() {
            if (isRolledBack) return
            check(!isCommitted) { "恢复事务已持久化 COMMITTED，无法回滚" }
            revertPersistedSteps(
                filesDir = filesDir,
                steps = appliedSteps,
                stagingDirRelPath = stagingDirRelPath,
                tempCaBackupDirRelPath = tempCaBackupDirRelPath,
                rollbackFaultInjector = rollbackFaultInjector,
            )
            isRolledBack = true
        }
    }

    class BackupDecryptionException(message: String, cause: Throwable? = null) : IOException(message, cause)

    class BackupSecurityException(message: String) : SecurityException(message)

    /**
     * Thrown when applying a backup fails AND the subsequent reverse rollback ALSO fails,
     * leaving persisted restore transaction material on disk so the runtime must enter blocked state.
     */
    class RestoreRollbackFailedException(
        message: String,
        val applyCause: Throwable,
        val rollbackCause: Throwable,
    ) : IOException(message, rollbackCause) {
        init {
            addSuppressed(applyCause)
        }
    }

    /** Walks a throwable cause chain to find any [RestoreRollbackFailedException]. */
    fun findRollbackFailure(err: Throwable?): RestoreRollbackFailedException? {
        var cur = err
        var hops = 0
        while (cur != null && hops < 16) {
            if (cur is RestoreRollbackFailedException) return cur
            cur = cur.cause
            hops++
        }
        return null
    }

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
     * Recovers any restore transaction interrupted by process kill/crash, then sweeps orphaned
     * backup/restore temporary files in `concord/tmp/` (such as `create_zip_*`, `restore_dec_*`,
     * `restore_staging_*`) that do not belong to an active transaction.
     *
     * MUST be called at `:core` startup BEFORE initializing `ProfileStore`, `SettingsStore`,
     * or MITM state. If recovery fails, throws without deleting the journal or unrecovered backups.
     *
     * Returns `true` if an interrupted transaction journal was found and recovered.
     */
    fun recoverInterruptedRestore(
        filesDir: File,
        rollbackFaultInjector: ((targetRelPath: String) -> Unit)? = null,
        protectedRelPaths: Set<String> = emptySet(),
    ): Boolean {
        val txnFile = File(filesDir, RESTORE_TXN_REL_PATH)
        val recoveredTxn = if (txnFile.isFile) {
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
                    rollbackFaultInjector = rollbackFaultInjector,
                )
                else -> throw IOException("无法识别的恢复事务阶段：${txn.phase}")
            }
            true
        } else {
            false
        }
        // Only sweep orphaned temp artifacts once no active transaction journal remains.
        cleanupStaleBackupTempFiles(filesDir, protectedRelPaths)
        return recoveredTxn
    }

    /**
     * Deletes orphaned backup/restore temporary files under `concord/tmp/` that do not belong to
     * any active transaction path in [protectedRelPaths].
     */
    internal fun cleanupStaleBackupTempFiles(
        filesDir: File,
        protectedRelPaths: Set<String> = emptySet(),
    ) {
        val tmpDir = File(filesDir, "concord/tmp")
        if (!tmpDir.isDirectory) return
        val protectedCanonical = protectedRelPaths.mapNotNull { rel ->
            runCatching { File(filesDir, rel).canonicalPath }.getOrNull()
        }.toSet()
        tmpDir.listFiles().orEmpty().forEach { child ->
            val matchesPrefix = STALE_TMP_PREFIXES.any { child.name.startsWith(it) }
            if (!matchesPrefix) return@forEach
            val canonical = runCatching { child.canonicalPath }.getOrNull() ?: return@forEach
            if (canonical in protectedCanonical) return@forEach
            runCatching { child.deleteRecursively() }
        }
    }

    /**
     * Streams application data from [filesDir] directly into [destFile] as a standard ZIP or an
     * AES-256-GCM encrypted `CSBK01` envelope when [password] is provided, enforcing the exact
     * same entry-count, single-entry, uncompressed-total, and final archive byte ceilings as
     * restore so an exported backup can never exceed what this app can restore.
     *
     * When [password] is provided, ZIP output streams directly through AES-256-GCM encryption
     * without ever writing an unencrypted plaintext ZIP temporary file to disk.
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
        scanDirectory(
            baseDir = File(filesDir, "concord/profiles_remote_base"),
            zipPrefix = "concord/profiles_remote_base/",
            out = planned,
            filter = { _, file -> file.isFile && !file.name.endsWith(".tmp") },
        )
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

        val settingsFile = File(filesDir, "concord/settings.json")
        if (settingsFile.isFile) {
            planned += PlannedFileEntry("concord/settings.json", settingsFile, settingsFile.length())
        }

        scanDirectory(
            baseDir = File(filesDir, "scripting"),
            zipPrefix = "scripting/",
            out = planned,
            filter = { _, file -> file.isFile && !file.name.endsWith(".tmp") },
        )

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
        val tmpFinalFile = File(tmpRoot, "create_final_${nowMs}_$nonce.tmp")

        try {
            var actualTotalUncompressed = manifestBytes.size.toLong()
            val rawOut = BufferedOutputStream(FileOutputStream(tmpFinalFile), STREAM_CHUNK_BYTES)
            val sinkOut: OutputStream = if (password != null) {
                GcmEncryptingOutputStream(
                    delegate = rawOut,
                    password = password,
                    maxArchiveBytes = maxArchiveBytes,
                )
            } else {
                BoundedOutputStream(rawOut, maxArchiveBytes)
            }

            ZipOutputStream(sinkOut).use { zos ->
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

            val finalSize = tmpFinalFile.length()
            if (finalSize > maxArchiveBytes) {
                throw BackupSecurityException(
                    "备份归档体积（${finalSize / (1024 * 1024)} MiB）超过上限（${maxArchiveBytes / (1024 * 1024)} MiB），无法导出",
                )
            }

            destFile.parentFile?.mkdirs()
            val destTmp = File(destFile.parentFile, ".${destFile.name}.write_$nonce.tmp")
            try {
                if (!tmpFinalFile.renameTo(destTmp)) {
                    copyFileStreaming(tmpFinalFile, destTmp)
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
            runCatching { tmpFinalFile.delete() }
        }
    }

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
        commitFaultInjector: ((phase: String) -> Unit)? = null,
        rollbackFaultInjector: ((targetRelPath: String) -> Unit)? = null,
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
                commitFaultInjector = commitFaultInjector,
                rollbackFaultInjector = rollbackFaultInjector,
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
        commitFaultInjector: ((phase: String) -> Unit)? = null,
        rollbackFaultInjector: ((targetRelPath: String) -> Unit)? = null,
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
            commitFaultInjector = commitFaultInjector,
            rollbackFaultInjector = rollbackFaultInjector,
        )
        try {
            onBeforeCommit?.invoke(pending.outcome)
            pending.markCommitted()
        } catch (err: Throwable) {
            if (!pending.isCommitted) {
                try {
                    pending.rollback()
                } catch (rollbackErr: Throwable) {
                    err.addSuppressed(rollbackErr)
                }
            }
            throw err
        }
        runCatching { pending.cleanupAfterCommit() }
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
        commitFaultInjector: ((phase: String) -> Unit)? = null,
        rollbackFaultInjector: ((targetRelPath: String) -> Unit)? = null,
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
                commitFaultInjector = commitFaultInjector,
                rollbackFaultInjector = rollbackFaultInjector,
            )
        } finally {
            runCatching { tmpArchive.delete() }
        }
    }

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
        commitFaultInjector: ((phase: String) -> Unit)? = null,
        rollbackFaultInjector: ((targetRelPath: String) -> Unit)? = null,
    ): PendingRestore {
        if (!archiveFile.isFile || archiveFile.length() <= 0L) {
            throw IllegalArgumentException("备份文件为空或不存在")
        }
        if (archiveFile.length() > maxArchiveBytes) {
            throw BackupSecurityException(
                "备份归档体积（${archiveFile.length() / (1024 * 1024)} MiB）超过上限（${maxArchiveBytes / (1024 * 1024)} MiB）",
            )
        }

        // Recover any leftover interrupted transaction before starting a new restore, while
        // preserving archiveFile if it happens to live in concord/tmp/.
        val archiveCanonical = runCatching { archiveFile.canonicalPath }.getOrNull()
        val protectedRel = archiveCanonical?.let {
            val base = filesDir.canonicalPath + File.separator
            if (it.startsWith(base)) setOf(it.removePrefix(base).replace(File.separatorChar, '/')) else emptySet()
        } ?: emptySet()
        val txnFile = File(filesDir, RESTORE_TXN_REL_PATH)
        if (txnFile.isFile) {
            recoverInterruptedRestore(filesDir, protectedRelPaths = protectedRel)
        } else {
            cleanupStaleBackupTempFiles(filesDir, protectedRel)
        }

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

            // When !restoreCaKey, skip extracting CA files onto staging disk altogether.
            val writeCaToStaging = fromEncryptedEnvelope && restoreCaKey
            val staged = FileInputStream(zipSourceFile).use { fis ->
                extractAndValidateZip(
                    zipStream = BufferedInputStream(fis, STREAM_CHUNK_BYTES),
                    stagingDir = stagingDir,
                    fromEncryptedEnvelope = fromEncryptedEnvelope,
                    writeCaToStaging = writeCaToStaging,
                    maxTotalBytes = maxTotalBytes,
                    maxEntryBytes = maxEntryBytes,
                    maxEntries = maxEntries,
                )
            }
            // Decrypted temp ZIP is no longer needed once staging is complete.
            runCatching { decryptedZipTemp.delete() }

            if (staged.caFileNames.isNotEmpty()) {
                if (!fromEncryptedEnvelope) {
                    throw BackupSecurityException("明文 ZIP 备份禁止包含或覆盖 MITM CA 证书/私钥")
                }
                if (staged.caFileNames != CA_WHITELIST) {
                    throw BackupSecurityException(
                        "备份中的 MITM CA 证书与私钥必须成对出现（$CA_CERT_FILE_NAME 与 $CA_KEY_FILE_NAME）",
                    )
                }
                if (writeCaToStaging) {
                    val stagedCert = File(stagingDir, "concord/mitm/$CA_CERT_FILE_NAME")
                    val stagedKey = File(stagingDir, "concord/mitm/$CA_KEY_FILE_NAME")
                    if (!stagedCert.isFile || stagedCert.length() <= 0L || !stagedKey.isFile || stagedKey.length() <= 0L) {
                        throw BackupSecurityException("备份中的 MITM CA 文件无效或为空")
                    }
                    validateCaCertificateAndKeyPair(
                        certBytes = stagedCert.readBytes(),
                        keyBytes = stagedKey.readBytes(),
                    )
                } else {
                    // Verify non-empty sizes in-memory even though CA files were not written to staging.
                    for (caName in CA_WHITELIST) {
                        if ((staged.caByteSizes[caName] ?: 0L) <= 0L) {
                            throw BackupSecurityException("备份中的 MITM CA 文件无效或为空：$caName")
                        }
                    }
                }
            }
            val archiveHasCaPair = fromEncryptedEnvelope && staged.caFileNames == CA_WHITELIST
            val willRestoreCa = archiveHasCaPair && restoreCaKey

            val manifest = validateStagedContents(stagingDir)

            val rollbackFile = if (createRollbackSnapshot) {
                createLocalRollbackSnapshot(filesDir, nowMs)
            } else {
                null
            }

            val uiPrefsFile = File(stagingDir, UI_PREFS_ENTRY)
            val uiPrefsJson = if (uiPrefsFile.isFile) uiPrefsFile.readText(Charsets.UTF_8) else null

            val appliedSteps = mutableListOf<PersistedRestoreStep>()
            val activeTempCaDir = if (willRestoreCa) tempCaBackupDirRelPath else null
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
                        rollbackFaultInjector = rollbackFaultInjector,
                    )
                } catch (rbErr: Throwable) {
                    throw RestoreRollbackFailedException(
                        message = "备份应用失败且回滚异常（${rbErr.message ?: rbErr.javaClass.simpleName}），原始错误：${applyErr.message ?: applyErr.javaClass.simpleName}",
                        applyCause = applyErr,
                        rollbackCause = rbErr,
                    )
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
                commitFaultInjector = commitFaultInjector,
                rollbackFaultInjector = rollbackFaultInjector,
            )
        } finally {
            runCatching { decryptedZipTemp.delete() }
            if (!handoffToPending && !File(filesDir, RESTORE_TXN_REL_PATH).isFile) {
                runCatching { stagingDir.deleteRecursively() }
            }
        }
    }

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
        val caByteSizes: Map<String, Long>,
    )

    private fun extractAndValidateZip(
        zipStream: InputStream,
        stagingDir: File,
        fromEncryptedEnvelope: Boolean,
        writeCaToStaging: Boolean,
        maxTotalBytes: Long,
        maxEntryBytes: Long,
        maxEntries: Int,
    ): StagedSummary {
        val canonicalRoot = stagingDir.canonicalPath + File.separator
        var entryCount = 0
        var totalBytes = 0L
        var restoredDataFiles = 0
        val caFileNames = LinkedHashSet<String>()
        val caByteSizes = LinkedHashMap<String, Long>()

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

                val isCa = isCaEntry(name)
                if (isCa && !fromEncryptedEnvelope) {
                    throw BackupSecurityException("明文 ZIP 备份禁止包含或覆盖 MITM CA 证书/私钥")
                }

                val outFile = File(stagingDir, name)
                val canonicalTarget = outFile.canonicalPath
                if (!canonicalTarget.startsWith(canonicalRoot)) {
                    throw BackupSecurityException("检测到非法路径穿越（Zip-Slip）：$name")
                }

                var entryBytes = 0L
                if (isCa && !writeCaToStaging) {
                    // User did not opt in to restore CA: count bytes for Zip-Bomb checks without
                    // ever writing plaintext CA private key material into stagingDir.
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
                    }
                } else {
                    outFile.parentFile?.mkdirs()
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
                }
                zis.closeEntry()

                if (name != MANIFEST_ENTRY && name != UI_PREFS_ENTRY) {
                    restoredDataFiles++
                }
                if (isCa) {
                    val leaf = name.removePrefix("concord/mitm/")
                    caFileNames += leaf
                    caByteSizes[leaf] = entryBytes
                }
            }
        }

        return StagedSummary(
            restoredDataFileCount = restoredDataFiles,
            caFileNames = caFileNames,
            caByteSizes = caByteSizes,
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

        val stagedSettings = File(stagingDir, "concord/settings.json")
        if (stagedSettings.isFile) {
            runCatching {
                SettingsStore.decodeStrict(stagedSettings.readText(Charsets.UTF_8))
            }.getOrElse { err ->
                throw IOException("备份中的 settings.json 字段格式或类型无效：${err.message}", err)
            }
        }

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
        rollbackFaultInjector: ((targetRelPath: String) -> Unit)? = null,
    ) {
        val errors = mutableListOf<Throwable>()
        for (step in steps.asReversed()) {
            try {
                rollbackFaultInjector?.invoke(step.targetRelPath)
                val liveTarget = resolveInsideFilesDir(filesDir, step.targetRelPath)
                val backup = step.backupRelPath?.let { resolveInsideFilesDir(filesDir, it) }
                if (step.existed) {
                    if (backup != null && backup.exists()) {
                        if (liveTarget.exists()) {
                            val deleted = if (liveTarget.isDirectory) liveTarget.deleteRecursively() else liveTarget.delete()
                            if (!deleted && liveTarget.exists()) {
                                throw IOException("回滚时无法清理新写入路径：${liveTarget.path}")
                            }
                        }
                        liveTarget.parentFile?.mkdirs()
                        if (!backup.renameTo(liveTarget) || !liveTarget.exists()) {
                            throw IOException("回滚时无法恢复原有路径：${liveTarget.path}")
                        }
                    } else if (!liveTarget.exists()) {
                        throw IOException("回滚校验失败：原目标与备份均缺失：${liveTarget.path}")
                    }
                } else {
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
        // CRITICAL: Never delete tempCaBackupDir, stagingDir, or journal when ANY rollback error occurred!
        if (errors.isNotEmpty()) {
            val primary = IOException("恢复回滚失败（${errors.size} 项）：${errors.first().message}", errors.first())
            errors.drop(1).forEach { primary.addSuppressed(it) }
            throw primary
        }
        tempCaBackupDirRelPath?.let { rel ->
            runCatching { resolveInsideFilesDir(filesDir, rel).deleteRecursively() }
        }
        runCatching { resolveInsideFilesDir(filesDir, stagingDirRelPath).deleteRecursively() }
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

    /** Enforces [maxBytes] on plaintext ZIP streaming output. */
    private class BoundedOutputStream(
        private val delegate: OutputStream,
        private val maxBytes: Long,
    ) : OutputStream() {
        private var written = 0L

        override fun write(b: Int) {
            checkLimit(1L)
            delegate.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            checkLimit(len.toLong())
            delegate.write(b, off, len)
        }

        override fun flush() = delegate.flush()

        override fun close() = delegate.close()

        private fun checkLimit(delta: Long) {
            written += delta
            if (written > maxBytes) {
                throw BackupSecurityException("备份归档体积超过上限（${maxBytes / (1024 * 1024)} MiB），无法导出")
            }
        }
    }

    /**
     * Streams ZIP output directly into an authenticated `CSBK01` AES-256-GCM envelope without
     * ever writing an unencrypted plaintext ZIP temporary file to disk.
     */
    private class GcmEncryptingOutputStream(
        private val delegate: OutputStream,
        password: String,
        private val maxArchiveBytes: Long,
    ) : OutputStream() {
        private val cipher: Cipher
        private var written = 0L
        private var closed = false
        private val singleByte = ByteArray(1)

        init {
            val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
            val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
            val key = deriveAesKey(password, salt)
            cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                updateAAD(MAGIC)
                updateAAD(salt)
            }
            val headerBytes = (MAGIC.size + SALT_BYTES + IV_BYTES).toLong()
            checkLimit(headerBytes + GCM_TAG_BYTES)
            written = headerBytes
            delegate.write(MAGIC)
            delegate.write(salt)
            delegate.write(iv)
        }

        override fun write(b: Int) {
            singleByte[0] = b.toByte()
            write(singleByte, 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            val chunk = cipher.update(b, off, len)
            if (chunk != null && chunk.isNotEmpty()) {
                checkLimit(written + chunk.size.toLong() + GCM_TAG_BYTES)
                written += chunk.size.toLong()
                delegate.write(chunk)
            }
        }

        override fun flush() = delegate.flush()

        override fun close() {
            if (closed) return
            closed = true
            try {
                val tail = cipher.doFinal()
                if (tail.isNotEmpty()) {
                    checkLimit(written + tail.size.toLong())
                    written += tail.size.toLong()
                    delegate.write(tail)
                }
                delegate.flush()
            } finally {
                delegate.close()
            }
        }

        private fun checkLimit(projectedBytes: Long) {
            if (projectedBytes > maxArchiveBytes) {
                throw BackupSecurityException("加密备份归档体积超过上限（${maxArchiveBytes / (1024 * 1024)} MiB），已中止导出")
            }
        }
    }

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
