package io.concordsurge.core.config

import io.concordsurge.shared.model.ShelvedSubscriptionRule
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@Serializable
data class SubscriptionBaseMeta(
    val baseSha256: String = "",
    val updatedAtMs: Long = 0L,
    val shelvedRules: List<ShelvedSubscriptionRule> = emptyList(),
)

data class SubscriptionBaseSnapshot(
    val meta: SubscriptionBaseMeta,
    val baseYaml: String,
)

/**
 * Disk-backed remote baseline and shelved-rule store under `profiles_remote_base/<profileId>/`.
 *
 * - Stores the last resolved remote subscription YAML GZIP-compressed in `base.yaml.gz`.
 * - Stores digest, timestamp, and shelved custom rules in lightweight `meta.json`.
 * - Never caches YAML bodies in RAM and never logs profile content.
 */
class SubscriptionBaseStore(
    private val baseRootDir: File,
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private fun validateProfileId(profileId: String): String {
        val clean = profileId.trim()
        require(SAFE_ID_PATTERN.matches(clean)) { "非法的配置 ID: $profileId" }
        return clean
    }

    private fun profileBaseDir(profileId: String): File =
        File(baseRootDir, validateProfileId(profileId))

    private fun baseYamlFile(dir: File): File = File(dir, BASE_YAML_FILE)

    private fun metaFile(dir: File): File = File(dir, META_FILE)

    fun hasBase(profileId: String): Boolean = synchronized(lock) {
        val dir = profileBaseDir(profileId)
        baseYamlFile(dir).isFile
    }

    /** Returns the stored remote baseline snapshot and metadata, or `null` if absent/unreadable. */
    fun readBase(profileId: String): SubscriptionBaseSnapshot? = synchronized(lock) {
        val dir = profileBaseDir(profileId)
        val gzFile = baseYamlFile(dir)
        if (!gzFile.isFile) return null
        val yaml = runCatching { gzipDecompress(gzFile).toString(Charsets.UTF_8) }.getOrNull() ?: return null
        val meta = readMetaLocked(dir) ?: SubscriptionBaseMeta(
            baseSha256 = sha256Hex(yaml.toByteArray(Charsets.UTF_8)),
            updatedAtMs = gzFile.lastModified(),
        )
        val normalizedMeta = if (meta.baseSha256.isBlank()) {
            meta.copy(baseSha256 = sha256Hex(yaml.toByteArray(Charsets.UTF_8)))
        } else {
            meta
        }
        SubscriptionBaseSnapshot(meta = normalizedMeta, baseYaml = yaml)
    }

    /** Atomically persists [remoteYaml] (GZIP) and [shelvedRules] as the new remote baseline. */
    fun saveBase(
        profileId: String,
        remoteYaml: String,
        shelvedRules: List<ShelvedSubscriptionRule> = emptyList(),
        timestampMs: Long = System.currentTimeMillis(),
    ): SubscriptionBaseMeta = synchronized(lock) {
        val dir = profileBaseDir(profileId).apply { mkdirs() }
        val bytes = remoteYaml.toByteArray(Charsets.UTF_8)
        val meta = SubscriptionBaseMeta(
            baseSha256 = sha256Hex(bytes),
            updatedAtMs = timestampMs,
            shelvedRules = shelvedRules,
        )
        baseYamlFile(dir).writeAtomically(gzipCompress(bytes))
        metaFile(dir).writeAtomically(json.encodeToString(meta).toByteArray(Charsets.UTF_8))
        meta
    }

    /** Recursively removes the remote baseline directory for [profileId]. */
    fun deleteBase(profileId: String) = synchronized(lock) {
        val clean = profileId.trim()
        if (!SAFE_ID_PATTERN.matches(clean)) return
        val dir = File(baseRootDir, clean)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    private fun readMetaLocked(dir: File): SubscriptionBaseMeta? {
        val file = metaFile(dir)
        if (!file.isFile) return null
        return runCatching {
            json.decodeFromString<SubscriptionBaseMeta>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun gzipCompress(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(minOf(bytes.size, 16 * 1024).coerceAtLeast(64))
        GZIPOutputStream(out).use { gz -> gz.write(bytes) }
        return out.toByteArray()
    }

    private fun gzipDecompress(file: File): ByteArray =
        GZIPInputStream(file.inputStream().buffered()).use { it.readBytes() }

    companion object {
        private const val BASE_YAML_FILE = "base.yaml.gz"
        private const val META_FILE = "meta.json"
        private val SAFE_ID_PATTERN = Regex("[A-Za-z0-9._-]+")

        internal fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
