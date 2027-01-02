package io.concordsurge.core.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
 * - Optional CA key/cert files under `concord/mitm/` ONLY when [includeCaKey] is explicitly true
 *   (which strictly requires a non-empty encryption password).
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

    const val MAX_ENTRY_COUNT = 2_000
    const val MAX_SINGLE_ENTRY_BYTES = 20L * 1024L * 1024L // 20 MiB
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 100L * 1024L * 1024L // 100 MiB
    private const val MAX_ROLLBACK_SNAPSHOTS = 3

    private val EPHEMERAL_PROFILE_FILES = setOf(
        "active.effective.yaml",
        "last_good.json",
    )

    private val ALLOWED_ROOT_PREFIXES = listOf(
        "concord/profiles/",
        "concord/profiles_remote_base/",
        "concord/mitm/modules/",
        "concord/mitm/resources/",
        "scripting/",
    )

    private val CA_FILE_NAME_REGEX = Regex("^ca\\.(key|crt|pem|cer|p12)$", RegexOption.IGNORE_CASE)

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
    )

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

        // 4. Optional CA private key & certificate files directly inside concord/mitm/
        if (includeCaKey) {
            val mitmDir = File(filesDir, "concord/mitm")
            mitmDir.listFiles().orEmpty()
                .filter { it.isFile && isCaCredentialFile(it.name) }
                .sortedBy { it.name }
                .forEach { file ->
                    collected["concord/mitm/${file.name}"] = file.readBytes()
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
            includeCaKey = includeCaKey,
            entryCount = collected.size,
            totalUncompressedBytes = totalUncompressed,
            hasUiPrefs = cleanUiPrefs != null,
        )
        val manifestBytes = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)

        val zipBytes = buildZipBytes(manifestBytes, collected)
        val finalBytes = if (cleanPassword != null) {
            encryptEnvelope(zipBytes, cleanPassword)
        } else {
            zipBytes
        }

        return CreateOutcome(
            bytes = finalBytes,
            encrypted = cleanPassword != null,
            includeCaKey = includeCaKey,
            entryCount = collected.size,
            totalUncompressedBytes = totalUncompressed,
        )
    }

    /**
     * Validates and restores a backup archive into [filesDir].
     *
     * Security & atomicity guarantees:
     * 1. Decrypts & verifies AES-256-GCM authentication tag if encrypted (`CSBK01`).
     * 2. Extracts into an isolated staging directory with strict Zip-Slip canonical path checks,
     *    entry whitelist enforcement, and Zip-Bomb byte/count ceilings.
     * 3. Validates `backup_manifest.json` schema version.
     * 4. Creates an automatic local rollback snapshot under `concord/backups/` before touching live data.
     * 5. Applies staged files cleanly; attempts automatic rollback if replacement fails mid-way.
     */
    fun restoreBackup(
        filesDir: File,
        archiveBytes: ByteArray,
        password: String? = null,
        createRollbackSnapshot: Boolean = true,
        maxTotalBytes: Long = MAX_TOTAL_UNCOMPRESSED_BYTES,
        maxEntryBytes: Long = MAX_SINGLE_ENTRY_BYTES,
        maxEntries: Int = MAX_ENTRY_COUNT,
        nowMs: Long = System.currentTimeMillis(),
    ): RestoreOutcome {
        require(archiveBytes.isNotEmpty()) { "备份文件为空" }

        val zipBytes = if (isEncryptedBackup(archiveBytes)) {
            val pwd = password?.takeIf { it.isNotEmpty() }
                ?: throw BackupDecryptionException("该备份已加密，请输入密码")
            decryptEnvelope(archiveBytes, pwd)
        } else if (isPlainZip(archiveBytes)) {
            archiveBytes
        } else {
            throw IOException("无法识别的备份文件格式（既非加密备份也非标准 ZIP）")
        }

        val tmpRoot = File(filesDir, "concord/tmp").apply { mkdirs() }
        val stagingDir = File(tmpRoot, "restore_staging_$nowMs")
        if (stagingDir.exists()) stagingDir.deleteRecursively()
        stagingDir.mkdirs()

        try {
            val staged = extractAndValidateZip(
                zipBytes = zipBytes,
                stagingDir = stagingDir,
                maxTotalBytes = maxTotalBytes,
                maxEntryBytes = maxEntryBytes,
                maxEntries = maxEntries,
            )

            val manifestFile = File(stagingDir, MANIFEST_ENTRY)
            if (!manifestFile.isFile) {
                throw IOException("备份文件缺少清单（backup_manifest.json）")
            }
            val manifest = runCatching {
                json.decodeFromString<BackupManifest>(manifestFile.readText(Charsets.UTF_8))
            }.getOrElse { err ->
                throw IOException("备份清单格式损坏：${err.message}", err)
            }
            if (manifest.schemaVersion != SCHEMA_VERSION) {
                throw IOException("不支持的备份版本：v${manifest.schemaVersion}（当前仅支持 v$SCHEMA_VERSION）")
            }

            // Create local safety rollback snapshot before mutating live data.
            val rollbackFile = if (createRollbackSnapshot) {
                createLocalRollbackSnapshot(filesDir, nowMs)
            } else {
                null
            }

            val uiPrefsFile = File(stagingDir, UI_PREFS_ENTRY)
            val uiPrefsJson = if (uiPrefsFile.isFile) uiPrefsFile.readText(Charsets.UTF_8) else null

            try {
                applyStagedRestore(stagingDir = stagingDir, filesDir = filesDir, includeCaKey = staged.hasCaFiles)
            } catch (applyErr: Throwable) {
                if (rollbackFile != null && rollbackFile.isFile) {
                    runCatching {
                        restoreBackup(
                            filesDir = filesDir,
                            archiveBytes = rollbackFile.readBytes(),
                            password = null,
                            createRollbackSnapshot = false,
                            nowMs = nowMs + 1L,
                        )
                    }
                }
                throw applyErr
            }

            return RestoreOutcome(
                restoredFileCount = staged.restoredDataFileCount,
                includedCaKey = staged.hasCaFiles,
                uiPrefsJson = uiPrefsJson,
                rollbackSnapshotFile = rollbackFile,
                manifest = manifest,
            )
        } finally {
            runCatching { stagingDir.deleteRecursively() }
        }
    }

    private data class StagedSummary(
        val restoredDataFileCount: Int,
        val hasCaFiles: Boolean,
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
        var hasCaFiles = false

        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > maxEntries) {
                    throw BackupSecurityException("备份条目数量超过上限（$maxEntries），疑似异常压缩包")
                }

                val name = entry.name
                validateEntryPath(name)

                if (entry.isDirectory) {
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
                    hasCaFiles = true
                }
            }
        }

        return StagedSummary(
            restoredDataFileCount = restoredDataFiles,
            hasCaFiles = hasCaFiles,
        )
    }

    private fun applyStagedRestore(stagingDir: File, filesDir: File, includeCaKey: Boolean) {
        // Directories whose contents are replaced atomically from staging.
        val managedDirs = listOf(
            "concord/profiles",
            "concord/profiles_remote_base",
            "concord/mitm/modules",
            "concord/mitm/resources",
            "scripting",
        )

        for (rel in managedDirs) {
            val stagedDir = File(stagingDir, rel)
            val liveDir = File(filesDir, rel)
            if (stagedDir.isDirectory) {
                replaceDirectoryAtomically(stagedDir = stagedDir, liveDir = liveDir)
            } else if (rel == "concord/profiles_remote_base" || rel == "concord/mitm/modules" || rel == "concord/mitm/resources") {
                // Clean stale entries when backup had none for optional subdirectories.
                if (liveDir.isDirectory) {
                    liveDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
                }
            }
        }

        // Settings file
        val stagedSettings = File(stagingDir, "concord/settings.json")
        if (stagedSettings.isFile) {
            val liveSettings = File(filesDir, "concord/settings.json")
            liveSettings.parentFile?.mkdirs()
            val tmp = File(liveSettings.parentFile, "settings.json.restore.tmp")
            stagedSettings.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(liveSettings)) {
                tmp.copyTo(liveSettings, overwrite = true)
                tmp.delete()
            }
        }

        // Optional CA credentials directly in concord/mitm/
        if (includeCaKey) {
            val stagedMitm = File(stagingDir, "concord/mitm")
            val liveMitm = File(filesDir, "concord/mitm").apply { mkdirs() }
            stagedMitm.listFiles().orEmpty()
                .filter { it.isFile && isCaCredentialFile(it.name) }
                .forEach { file ->
                    val target = File(liveMitm, file.name)
                    val tmp = File(liveMitm, "${file.name}.restore.tmp")
                    file.copyTo(tmp, overwrite = true)
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                }
        }
    }

    private fun replaceDirectoryAtomically(stagedDir: File, liveDir: File) {
        val parent = liveDir.parentFile ?: error("Missing parent dir for ${liveDir.path}")
        parent.mkdirs()
        val oldBackup = File(parent, ".${liveDir.name}.old_${System.nanoTime()}")
        if (oldBackup.exists()) oldBackup.deleteRecursively()

        val hadLive = liveDir.exists()
        if (hadLive && !liveDir.renameTo(oldBackup)) {
            // Fallback copy-replace when rename across mount points is unavailable.
            liveDir.deleteRecursively()
            stagedDir.copyRecursively(liveDir, overwrite = true)
            return
        }

        if (!stagedDir.renameTo(liveDir)) {
            try {
                stagedDir.copyRecursively(liveDir, overwrite = true)
            } catch (t: Throwable) {
                runCatching { liveDir.deleteRecursively() }
                if (oldBackup.exists()) runCatching { oldBackup.renameTo(liveDir) }
                throw t
            }
        }
        if (oldBackup.exists()) {
            runCatching { oldBackup.deleteRecursively() }
        }
    }

    private fun createLocalRollbackSnapshot(filesDir: File, nowMs: Long): File? = runCatching {
        val backupsDir = File(filesDir, "concord/backups").apply { mkdirs() }
        val snap = createBackup(
            filesDir = filesDir,
            password = null,
            includeCaKey = false,
            uiPrefsJson = null,
            appVersion = "rollback",
            nowMs = nowMs,
        )
        val outFile = File(backupsDir, "pre_restore_$nowMs.zip")
        val tmp = File(backupsDir, "pre_restore_$nowMs.zip.tmp")
        tmp.writeBytes(snap.bytes)
        if (!tmp.renameTo(outFile)) {
            tmp.copyTo(outFile, overwrite = true)
            tmp.delete()
        }
        // Prune older rollback snapshots, keeping the most recent MAX_ROLLBACK_SNAPSHOTS.
        backupsDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("pre_restore_") && it.name.endsWith(".zip") }
            .sortedByDescending { it.name }
            .drop(MAX_ROLLBACK_SNAPSHOTS)
            .forEach { it.delete() }
        outFile
    }.getOrNull()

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
        if (segments.any { it == ".." }) {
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

    private fun isCaCredentialFile(fileName: String): Boolean =
        CA_FILE_NAME_REGEX.matches(fileName) || fileName.endsWith(".key", ignoreCase = true)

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
