package io.concordsurge.core.backup

import io.concordsurge.core.config.LosslessYamlNodeEditor
import io.concordsurge.core.config.ProfileIdValidator
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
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
 */
object BackupManager {
    private val MAGIC = "CSBK01".toByteArray(Charsets.US_ASCII)
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val KEY_BITS = 256
    const val PBKDF2_ITERATIONS = 120_000
    const val SCHEMA_VERSION = 1

    const val MANIFEST_ENTRY = "backup_manifest.json"
    const val UI_PREFS_ENTRY = "ui_prefs.json"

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

    data class CreateOutcome(
        val bytes: ByteArray,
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
     * Represents an in-flight transactional restore whose `.old` backups and old CA credentials
     * are preserved on disk until [commit] is called (after runtime reload succeeds), or reverted
     * in strict reverse order via [rollback].
     */
    class PendingRestore internal constructor(
        val outcome: RestoreOutcome,
        private val appliedSteps: List<RollbackStep>,
        private val stagingDir: File,
    ) {
        private var finished = false

        fun commit() {
            if (finished) return
            finished = true
            for (step in appliedSteps) {
                step.backupFile?.let { backup ->
                    if (backup.exists()) {
                        runCatching { backup.deleteRecursively() }
                    }
                }
            }
            runCatching { stagingDir.deleteRecursively() }
        }

        fun rollback() {
            if (finished) return
            finished = true
            val errors = mutableListOf<Throwable>()
            for (step in appliedSteps.asReversed()) {
                try {
                    step.revert()
                } catch (t: Throwable) {
                    errors += t
                }
            }
            runCatching { stagingDir.deleteRecursively() }
            if (errors.isNotEmpty()) {
                val primary = IOException("恢复回滚失败（${errors.size} 项）：${errors.first().message}", errors.first())
                errors.drop(1).forEach { primary.addSuppressed(it) }
                throw primary
            }
        }
    }

    internal data class RollbackStep(
        val liveTarget: File,
        val backupFile: File?,
        val isDirectory: Boolean,
    ) {
        fun revert() {
            if (liveTarget.exists()) {
                val deleted = if (liveTarget.isDirectory) liveTarget.deleteRecursively() else liveTarget.delete()
                if (!deleted && liveTarget.exists()) {
                    throw IOException("回滚时无法清理新写入路径：${liveTarget.path}")
                }
            }
            if (backupFile != null && backupFile.exists()) {
                liveTarget.parentFile?.mkdirs()
                if (!backupFile.renameTo(liveTarget)) {
                    if (isDirectory) {
                        backupFile.copyRecursively(liveTarget, overwrite = true)
                        backupFile.deleteRecursively()
                    } else {
                        backupFile.copyTo(liveTarget, overwrite = true)
                        backupFile.delete()
                    }
                }
                if (!liveTarget.exists()) {
                    throw IOException("回滚时未能恢复原有数据：${liveTarget.path}")
                }
            }
        }
    }

    class BackupDecryptionException(message: String, cause: Throwable? = null) : IOException(message, cause)

    class BackupSecurityException(message: String) : SecurityException(message)

    fun isEncryptedBackup(bytes: ByteArray): Boolean {
        if (bytes.size < MAGIC.size + SALT_BYTES + IV_BYTES + (GCM_TAG_BITS / 8)) return false
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return false
        }
        return true
    }

    fun isPlainZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte())

    /**
     * Packages application data from [filesDir] into a standard ZIP or an AES-256-GCM encrypted
     * `CSBK01` envelope when [password] is provided.
     */
    fun createBackup(
        filesDir: File,
        password: String? = null,
        includeCaKey: Boolean = false,
        uiPrefsJson: String? = null,
        appVersion: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): CreateOutcome {
        val cleanPassword = password?.takeIf { it.isNotEmpty() }
        if (includeCaKey) {
            require(cleanPassword != null) { "包含 CA 私钥时必须设置加密密码" }
        }
        return createArchiveInternal(
            filesDir = filesDir,
            password = cleanPassword,
            includeCaKey = includeCaKey,
            allowPartialCaForInternalRollback = false,
            uiPrefsJson = uiPrefsJson,
            appVersion = appVersion,
            nowMs = nowMs,
        )
    }

    private fun createArchiveInternal(
        filesDir: File,
        password: String?,
        includeCaKey: Boolean,
        allowPartialCaForInternalRollback: Boolean,
        uiPrefsJson: String?,
        appVersion: String,
        nowMs: Long,
    ): CreateOutcome {
        val collected = LinkedHashMap<String, ByteArray>()

        // 1. profiles/ (profiles YAML, profiles_index.json, selections.json)
        collectDirectory(
            baseDir = File(filesDir, "concord/profiles"),
            zipPrefix = "concord/profiles/",
            out = collected,
            filter = { rel, file ->
                file.isFile &&
                    !file.name.endsWith(".tmp") &&
                    file.name !in EPHEMERAL_PROFILE_FILES &&
                    !rel.contains("..")
            },
        )

        // 2. profiles_remote_base/
        collectDirectory(
            baseDir = File(filesDir, "concord/profiles_remote_base"),
            zipPrefix = "concord/profiles_remote_base/",
            out = collected,
            filter = { _, file -> file.isFile && !file.name.endsWith(".tmp") },
        )

        // 3. mitm/modules/ and mitm/resources/
        collectDirectory(
            baseDir = File(filesDir, "concord/mitm/modules"),
            zipPrefix = "concord/mitm/modules/",
            out = collected,
            filter = { _, file -> file.isFile && !file.name.endsWith(".tmp") },
        )
        collectDirectory(
            baseDir = File(filesDir, "concord/mitm/resources"),
            zipPrefix = "concord/mitm/resources/",
            out = collected,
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
                collected["concord/mitm/$CA_CERT_FILE_NAME"] = certFile.readBytes()
                collected["concord/mitm/$CA_KEY_FILE_NAME"] = keyFile.readBytes()
                packedCa = true
            } else if (hasCert || hasKey) {
                if (allowPartialCaForInternalRollback) {
                    if (hasCert) collected["concord/mitm/$CA_CERT_FILE_NAME"] = certFile.readBytes()
                    if (hasKey) collected["concord/mitm/$CA_KEY_FILE_NAME"] = keyFile.readBytes()
                    packedCa = true
                } else {
                    throw IOException("MITM CA 证书与私钥不完整（缺少 $CA_CERT_FILE_NAME 或 $CA_KEY_FILE_NAME），无法打包 CA 凭据")
                }
            }
        }

        // 5. SettingsStore settings.json
        val settingsFile = File(filesDir, "concord/settings.json")
        if (settingsFile.isFile) {
            collected["concord/settings.json"] = settingsFile.readBytes()
        }

        // 6. Scripting directory
        collectDirectory(
            baseDir = File(filesDir, "scripting"),
            zipPrefix = "scripting/",
            out = collected,
            filter = { _, file -> file.isFile && !file.name.endsWith(".tmp") },
        )

        // 7. Optional UI preferences snapshot
        val cleanUiPrefs = uiPrefsJson?.takeIf { it.isNotBlank() }
        if (cleanUiPrefs != null) {
            collected[UI_PREFS_ENTRY] = cleanUiPrefs.toByteArray(Charsets.UTF_8)
        }

        val totalUncompressed = collected.values.sumOf { it.size.toLong() }
        val manifest = BackupManifest(
            schemaVersion = SCHEMA_VERSION,
            appVersion = appVersion,
            createdAtMs = nowMs,
            includeCaKey = packedCa,
            entryCount = collected.size,
            totalUncompressedBytes = totalUncompressed,
            hasUiPrefs = cleanUiPrefs != null,
            includedDirs = MANAGED_DIRS,
        )
        val manifestBytes = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)

        val zipBytes = buildZipBytes(manifestBytes, collected)
        val finalBytes = if (password != null) {
            encryptEnvelope(zipBytes, password)
        } else {
            zipBytes
        }

        return CreateOutcome(
            bytes = finalBytes,
            encrypted = password != null,
            includeCaKey = packedCa,
            entryCount = collected.size,
            totalUncompressedBytes = totalUncompressed,
        )
    }

    /**
     * Validates, creates a rollback snapshot, and applies a backup archive transactionally.
     *
     * Security & atomicity guarantees:
     * 1. Enforces archive size ceiling ([maxArchiveBytes]), AES-256-GCM decryption when encrypted,
     *    strict Zip-Slip canonical path checks, directory-entry payload rejection, entry whitelist,
     *    and Zip-Bomb byte/count ceilings.
     * 2. Rejects any CA files in plaintext ZIPs; allows CA restore ONLY from authenticated
     *    encrypted backups when [restoreCaKey] is explicitly true and both `ca.crt` & `ca.key`
     *    appear as a non-empty pair.
     * 3. Pre-validates `backup_manifest.json`, `profiles_index.json` profile IDs, profile YAMLs,
     *    and optional JSON files before touching any live data.
     * 4. Creates a complete local rollback snapshot (including existing CA files) without
     *    swallowing errors; retains all `.old` directories & old CA credentials until every
     *    replacement and optional [onBeforeCommit] reload succeeds. Any failure rolls back in
     *    reverse order without swallowing rollback errors.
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
        val pending = beginRestore(
            filesDir = filesDir,
            archiveBytes = archiveBytes,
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

    /**
     * Stages, validates, snapshots, and applies a restore into [filesDir], returning a
     * [PendingRestore] that retains all `.old` backups and old CA files until [PendingRestore.commit]
     * or reverts them on [PendingRestore.rollback].
     */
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

        val fromEncryptedEnvelope = isEncryptedBackup(archiveBytes)
        val zipBytes = if (fromEncryptedEnvelope) {
            val pwd = password?.takeIf { it.isNotEmpty() }
                ?: throw BackupDecryptionException("该备份已加密，请输入密码")
            decryptEnvelope(archiveBytes, pwd)
        } else if (isPlainZip(archiveBytes)) {
            if (restoreCaKey) {
                throw BackupSecurityException("明文备份不允许恢复 MITM CA 私钥，仅允许认证加密备份")
            }
            archiveBytes
        } else {
            throw IOException("无法识别的备份文件格式（既非加密备份也非标准 ZIP）")
        }

        val tmpRoot = File(filesDir, "concord/tmp").apply { mkdirs() }
        val stagingDir = File(tmpRoot, "restore_staging_${nowMs}_${System.nanoTime()}")
        if (stagingDir.exists()) stagingDir.deleteRecursively()
        if (!stagingDir.mkdirs()) {
            throw IOException("无法创建恢复临时目录：${stagingDir.path}")
        }

        var handoffToPending = false
        try {
            val staged = extractAndValidateZip(
                zipBytes = zipBytes,
                stagingDir = stagingDir,
                maxTotalBytes = maxTotalBytes,
                maxEntryBytes = maxEntryBytes,
                maxEntries = maxEntries,
            )

            // Strict CA policy: plaintext ZIP may NEVER contain or overwrite CA credentials;
            // encrypted archives must contain a complete (ca.crt + ca.key) pair if any CA file is present.
            if (staged.caFileNames.isNotEmpty()) {
                if (!fromEncryptedEnvelope) {
                    throw BackupSecurityException("明文 ZIP 备份禁止包含或覆盖 MITM CA 证书/私钥")
                }
                if (staged.caFileNames != CA_WHITELIST) {
                    throw BackupSecurityException(
                        "备份中的 MITM CA 证书与私钥必须成对出现（$CA_CERT_FILE_NAME 与 $CA_KEY_FILE_NAME）",
                    )
                }
                for (caName in CA_WHITELIST) {
                    val stagedCa = File(stagingDir, "concord/mitm/$caName")
                    if (!stagedCa.isFile || stagedCa.length() <= 0L) {
                        throw BackupSecurityException("备份中的 MITM CA 文件无效或为空：$caName")
                    }
                }
            }
            val archiveHasCaPair = fromEncryptedEnvelope && staged.caFileNames == CA_WHITELIST
            val willRestoreCa = archiveHasCaPair && restoreCaKey

            val manifest = validateStagedContents(stagingDir)

            // Create complete local rollback snapshot (including CA) before mutating any live file.
            // Never swallow errors here: abort restore if rollback safety cannot be established.
            val rollbackFile = if (createRollbackSnapshot) {
                createLocalRollbackSnapshot(filesDir, nowMs)
            } else {
                null
            }

            val uiPrefsFile = File(stagingDir, UI_PREFS_ENTRY)
            val uiPrefsJson = if (uiPrefsFile.isFile) uiPrefsFile.readText(Charsets.UTF_8) else null

            val appliedSteps = mutableListOf<RollbackStep>()
            try {
                applyStagedRestoreTransaction(
                    stagingDir = stagingDir,
                    filesDir = filesDir,
                    manifest = manifest,
                    restoreCaKey = willRestoreCa,
                    appliedSteps = appliedSteps,
                    faultInjector = faultInjector,
                )
            } catch (applyErr: Throwable) {
                val rollbackErrors = mutableListOf<Throwable>()
                for (step in appliedSteps.asReversed()) {
                    try {
                        step.revert()
                    } catch (rbErr: Throwable) {
                        rollbackErrors += rbErr
                    }
                }
                rollbackErrors.forEach { applyErr.addSuppressed(it) }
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
                appliedSteps = appliedSteps.toList(),
                stagingDir = stagingDir,
            )
        } finally {
            if (!handoffToPending) {
                runCatching { stagingDir.deleteRecursively() }
            }
        }
    }

    private data class StagedSummary(
        val restoredDataFileCount: Int,
        val caFileNames: Set<String>,
    )

    private fun extractAndValidateZip(
        zipBytes: ByteArray,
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

        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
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

        // Validate settings.json if present.
        val stagedSettings = File(stagingDir, "concord/settings.json")
        if (stagedSettings.isFile) {
            val parsed = runCatching { json.parseToJsonElement(stagedSettings.readText(Charsets.UTF_8)) }.getOrElse { err ->
                throw IOException("备份中的 settings.json 格式损坏：${err.message}", err)
            }
            if (parsed !is JsonObject) {
                throw IOException("备份中的 settings.json 根节点必须为 JSON 对象")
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
        stagingDir: File,
        filesDir: File,
        manifest: BackupManifest,
        restoreCaKey: Boolean,
        appliedSteps: MutableList<RollbackStep>,
        faultInjector: ((stepName: String) -> Unit)?,
    ) {
        val nonce = System.nanoTime()
        val declaredDirs = manifest.includedDirs.toSet()

        for (rel in MANAGED_DIRS) {
            val stagedDir = File(stagingDir, rel)
            val liveDir = File(filesDir, rel)
            if (stagedDir.isDirectory) {
                faultInjector?.invoke("dir:$rel")
                replaceDirectoryTransactional(
                    stagedDir = stagedDir,
                    liveDir = liveDir,
                    nonce = nonce,
                    appliedSteps = appliedSteps,
                )
            } else if (rel in OPTIONAL_CLEARABLE_DIRS && rel in declaredDirs && liveDir.isDirectory) {
                // Only clear optional live directories when the backup manifest explicitly declared them.
                faultInjector?.invoke("clear:$rel")
                clearDirectoryTransactional(
                    liveDir = liveDir,
                    nonce = nonce,
                    appliedSteps = appliedSteps,
                )
            }
        }

        // Settings file
        val stagedSettings = File(stagingDir, "concord/settings.json")
        if (stagedSettings.isFile) {
            faultInjector?.invoke("file:concord/settings.json")
            replaceFileTransactional(
                stagedFile = stagedSettings,
                liveFile = File(filesDir, "concord/settings.json"),
                nonce = nonce,
                appliedSteps = appliedSteps,
            )
        }

        // Optional CA credentials (`ca.crt` and `ca.key`) directly in concord/mitm/
        if (restoreCaKey) {
            val stagedMitm = File(stagingDir, "concord/mitm")
            val liveMitm = File(filesDir, "concord/mitm").apply { mkdirs() }
            for (caName in listOf(CA_CERT_FILE_NAME, CA_KEY_FILE_NAME)) {
                faultInjector?.invoke("ca:$caName")
                val stagedCa = File(stagedMitm, caName)
                val liveCa = File(liveMitm, caName)
                replaceFileTransactional(
                    stagedFile = stagedCa,
                    liveFile = liveCa,
                    nonce = nonce,
                    appliedSteps = appliedSteps,
                )
            }
        }
    }

    private fun replaceDirectoryTransactional(
        stagedDir: File,
        liveDir: File,
        nonce: Long,
        appliedSteps: MutableList<RollbackStep>,
    ) {
        val parent = liveDir.parentFile ?: throw IOException("Missing parent dir for ${liveDir.path}")
        parent.mkdirs()
        val oldBackup = File(parent, ".${liveDir.name}.old_$nonce")
        if (oldBackup.exists()) oldBackup.deleteRecursively()

        val backupRef = if (liveDir.exists()) {
            moveOrCopyDir(liveDir, oldBackup)
            oldBackup
        } else {
            null
        }

        val step = RollbackStep(liveTarget = liveDir, backupFile = backupRef, isDirectory = true)
        appliedSteps += step
        moveOrCopyDir(stagedDir, liveDir)
    }

    private fun clearDirectoryTransactional(
        liveDir: File,
        nonce: Long,
        appliedSteps: MutableList<RollbackStep>,
    ) {
        val parent = liveDir.parentFile ?: throw IOException("Missing parent dir for ${liveDir.path}")
        parent.mkdirs()
        val oldBackup = File(parent, ".${liveDir.name}.old_$nonce")
        if (oldBackup.exists()) oldBackup.deleteRecursively()

        moveOrCopyDir(liveDir, oldBackup)
        val step = RollbackStep(liveTarget = liveDir, backupFile = oldBackup, isDirectory = true)
        appliedSteps += step
        if (!liveDir.mkdirs() && !liveDir.isDirectory) {
            throw IOException("无法重建目录：${liveDir.path}")
        }
    }

    private fun replaceFileTransactional(
        stagedFile: File,
        liveFile: File,
        nonce: Long,
        appliedSteps: MutableList<RollbackStep>,
    ) {
        val parent = liveFile.parentFile ?: throw IOException("Missing parent dir for ${liveFile.path}")
        parent.mkdirs()
        val oldBackup = File(parent, ".${liveFile.name}.old_$nonce")
        if (oldBackup.exists()) oldBackup.delete()

        val backupRef = if (liveFile.exists()) {
            if (!liveFile.renameTo(oldBackup)) {
                liveFile.copyTo(oldBackup, overwrite = true)
                if (!liveFile.delete()) {
                    throw IOException("无法移走旧文件：${liveFile.path}")
                }
            }
            oldBackup
        } else {
            null
        }

        val step = RollbackStep(liveTarget = liveFile, backupFile = backupRef, isDirectory = false)
        appliedSteps += step
        val tmp = File(parent, ".${liveFile.name}.restore_$nonce.tmp")
        try {
            stagedFile.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(liveFile)) {
                tmp.copyTo(liveFile, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    private fun moveOrCopyDir(src: File, dst: File) {
        if (src.renameTo(dst)) return
        src.copyRecursively(dst, overwrite = true)
        if (!src.deleteRecursively() && src.exists()) {
            throw IOException("无法清理源目录：${src.path}")
        }
    }

    /**
     * Creates a complete local rollback snapshot (including existing MITM CA credentials if any)
     * under `concord/backups/`. Propagates any I/O error instead of swallowing it.
     */
    private fun createLocalRollbackSnapshot(filesDir: File, nowMs: Long): File {
        val backupsDir = File(filesDir, "concord/backups")
        if (!backupsDir.isDirectory && !backupsDir.mkdirs()) {
            throw IOException("无法创建回滚快照目录：${backupsDir.path}")
        }
        val snap = createArchiveInternal(
            filesDir = filesDir,
            password = null,
            includeCaKey = true,
            allowPartialCaForInternalRollback = true,
            uiPrefsJson = null,
            appVersion = "rollback",
            nowMs = nowMs,
        )
        val outFile = File(backupsDir, "pre_restore_$nowMs.zip")
        val tmp = File(backupsDir, "pre_restore_${nowMs}_${System.nanoTime()}.zip.tmp")
        try {
            tmp.writeBytes(snap.bytes)
            if (!tmp.renameTo(outFile)) {
                tmp.copyTo(outFile, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw IOException("无法写入恢复前安全快照：${t.message}", t)
        }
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

    private fun collectDirectory(
        baseDir: File,
        zipPrefix: String,
        out: MutableMap<String, ByteArray>,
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
                    out[zipPrefix + rel] = file.readBytes()
                }
            }
    }

    private fun buildZipBytes(manifestBytes: ByteArray, entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry(MANIFEST_ENTRY))
            zos.write(manifestBytes)
            zos.closeEntry()

            for ((path, data) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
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
        val minSize = MAGIC.size + SALT_BYTES + IV_BYTES + (GCM_TAG_BITS / 8)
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
