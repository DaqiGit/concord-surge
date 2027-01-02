package io.concordsurge.core.config

import io.concordsurge.shared.model.ProfileHistoryEntry
import io.concordsurge.shared.model.ProfileHistorySource
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@Serializable
private data class ProfileHistoryIndex(
    val entries: List<ProfileHistoryEntry> = emptyList(),
)

/**
 * Disk-backed version history for profiles under `profiles_history/<profileId>/`.
 *
 * - Snapshots are GZIP-compressed (`<versionId>.yaml.gz`) and never kept resident in RAM.
 * - Metadata lives in a lightweight `index.json` per profile, ordered newest-first.
 * - Pure JVM (no Android Context dependency) for straightforward unit testing.
 * - Never logs profile bodies or secrets.
 */
class ProfileHistoryStore(
    private val historyRootDir: File,
    private val maxEntriesPerProfile: Int = MAX_ENTRIES_PER_PROFILE,
    private val maxSubscriptionEntries: Int = MAX_SUBSCRIPTION_ENTRIES,
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    init {
        require(maxEntriesPerProfile >= 1) { "maxEntriesPerProfile must be >= 1" }
        require(maxSubscriptionEntries in 0..maxEntriesPerProfile) {
            "maxSubscriptionEntries must be in 0..$maxEntriesPerProfile"
        }
    }

    private fun validateId(id: String, label: String): String =
        ProfileIdValidator.requireValidId(id, label)

    private fun profileHistoryDir(profileId: String): File =
        ProfileIdValidator.resolveDirectChild(historyRootDir, profileId, "配置 ID")

    private fun indexFile(profileDir: File): File = File(profileDir, INDEX_FILE_NAME)

    private fun snapshotFile(profileDir: File, versionId: String): File {
        val cleanVersion = validateId(versionId, "版本 ID")
        val target = File(profileDir, "$cleanVersion$SNAPSHOT_SUFFIX")
        ProfileIdValidator.assertDirectChildOf(target, profileDir, "历史快照")
        return target
    }

    /**
     * Archives [previousYaml] right before [newYaml] overwrites it.
     *
     * Returns the saved/updated [ProfileHistoryEntry], or `null` when both contents have the same
     * SHA-256 digest (no actual content change).
     */
    fun recordBeforeOverwrite(
        profileId: String,
        previousYaml: String,
        newYaml: String,
        source: ProfileHistorySource,
        timestampMs: Long = System.currentTimeMillis(),
    ): ProfileHistoryEntry? = synchronized(lock) {
        val cleanProfileId = validateId(profileId, "配置 ID")
        val prevBytes = previousYaml.toByteArray(Charsets.UTF_8)
        val newBytes = newYaml.toByteArray(Charsets.UTF_8)
        val prevSha = sha256Hex(prevBytes)
        val newSha = sha256Hex(newBytes)
        if (prevSha == newSha) return null

        val summary = LineDiff.summarize(previousYaml, newYaml)
        val dir = profileHistoryDir(cleanProfileId).apply { mkdirs() }
        val existing = readIndexLocked(dir).entries
            .filter { it.profileId == cleanProfileId }
            .toMutableList()

        // Deduplicate by sha256: reuse existing version file and bump metadata to top.
        val dupIndex = existing.indexOfFirst { it.sha256 == prevSha }
        val entry = if (dupIndex >= 0) {
            val prevEntry = existing.removeAt(dupIndex)
            val file = snapshotFile(dir, prevEntry.id)
            if (!file.isFile) {
                file.writeAtomically(gzipCompress(prevBytes))
            }
            prevEntry.copy(
                timestampMs = timestampMs,
                source = source,
                addedLines = summary.addedLines,
                removedLines = summary.removedLines,
                byteSize = prevBytes.size.toLong(),
            )
        } else {
            val versionId = "v_${timestampMs}_${UUID.randomUUID().toString().replace("-", "").take(6)}"
            snapshotFile(dir, versionId).writeAtomically(gzipCompress(prevBytes))
            ProfileHistoryEntry(
                id = versionId,
                profileId = cleanProfileId,
                timestampMs = timestampMs,
                source = source,
                sha256 = prevSha,
                addedLines = summary.addedLines,
                removedLines = summary.removedLines,
                byteSize = prevBytes.size.toLong(),
            )
        }

        existing.add(0, entry)
        val pruned = enforceQuotas(existing)
        writeIndexLocked(dir, ProfileHistoryIndex(entries = pruned))
        pruneOrphanSnapshotsLocked(dir, pruned.mapTo(HashSet()) { it.id })
        entry
    }

    /** Returns newest-first metadata entries (without snapshot bodies). */
    fun list(profileId: String): List<ProfileHistoryEntry> = synchronized(lock) {
        val cleanProfileId = validateId(profileId, "配置 ID")
        val dir = profileHistoryDir(cleanProfileId)
        if (!dir.isDirectory) return emptyList()
        readIndexLocked(dir).entries.filter { entry ->
            entry.profileId == cleanProfileId &&
                ProfileIdValidator.isValidId(entry.id) &&
                snapshotFile(dir, entry.id).isFile
        }
    }

    /** Reads and decompresses one archived snapshot on demand. */
    fun readSnapshot(profileId: String, versionId: String): Pair<ProfileHistoryEntry, String> = synchronized(lock) {
        val cleanProfileId = validateId(profileId, "配置 ID")
        val cleanVersionId = validateId(versionId, "版本 ID")
        val dir = profileHistoryDir(cleanProfileId)
        val entry = readIndexLocked(dir).entries.firstOrNull {
            it.id == cleanVersionId && it.profileId == cleanProfileId
        } ?: throw IllegalArgumentException("历史版本不存在: $cleanVersionId")
        val file = snapshotFile(dir, cleanVersionId)
        require(file.isFile) { "历史版本快照文件已丢失: $cleanVersionId" }
        val yaml = gzipDecompress(file).toString(Charsets.UTF_8)
        entry to yaml
    }

    /** Deletes the entire history directory for [profileId]. */
    fun deleteProfileHistory(profileId: String) = synchronized(lock) {
        val clean = profileId.trim()
        if (!ProfileIdValidator.isValidId(clean)) return
        val dir = File(historyRootDir, clean)
        ProfileIdValidator.assertDirectChildOf(dir, historyRootDir, "配置历史目录")
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    private fun enforceQuotas(entriesNewestFirst: MutableList<ProfileHistoryEntry>): List<ProfileHistoryEntry> {
        // 1. Cap SUBSCRIPTION entries independently by evicting the oldest subscription snapshots first.
        while (entriesNewestFirst.count { it.source == ProfileHistorySource.SUBSCRIPTION } > maxSubscriptionEntries) {
            val oldestSubIdx = entriesNewestFirst.indexOfLast { it.source == ProfileHistorySource.SUBSCRIPTION }
            if (oldestSubIdx < 0) break
            entriesNewestFirst.removeAt(oldestSubIdx)
        }
        // 2. Cap total entries by evicting the oldest remaining snapshots.
        while (entriesNewestFirst.size > maxEntriesPerProfile) {
            entriesNewestFirst.removeAt(entriesNewestFirst.lastIndex)
        }
        return entriesNewestFirst.toList()
    }

    private fun pruneOrphanSnapshotsLocked(dir: File, retainedIds: Set<String>) {
        dir.listFiles().orEmpty().forEach { file ->
            if (file.isFile && file.name.endsWith(SNAPSHOT_SUFFIX)) {
                val id = file.name.removeSuffix(SNAPSHOT_SUFFIX)
                if (id !in retainedIds) {
                    runCatching { file.delete() }
                }
            }
        }
    }

    private fun readIndexLocked(dir: File): ProfileHistoryIndex {
        val file = indexFile(dir)
        if (!file.isFile) return ProfileHistoryIndex()
        return runCatching {
            json.decodeFromString<ProfileHistoryIndex>(file.readText(Charsets.UTF_8))
        }.getOrDefault(ProfileHistoryIndex())
    }

    private fun writeIndexLocked(dir: File, index: ProfileHistoryIndex) {
        indexFile(dir).writeAtomically(json.encodeToString(index).toByteArray(Charsets.UTF_8))
    }

    private fun gzipCompress(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(minOf(bytes.size, 16 * 1024).coerceAtLeast(64))
        GZIPOutputStream(out).use { gz -> gz.write(bytes) }
        return out.toByteArray()
    }

    private fun gzipDecompress(file: File): ByteArray =
        GZIPInputStream(file.inputStream().buffered()).use { it.readBytes() }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_ENTRIES_PER_PROFILE = 20
        const val MAX_SUBSCRIPTION_ENTRIES = 5
        private const val INDEX_FILE_NAME = "index.json"
        private const val SNAPSHOT_SUFFIX = ".yaml.gz"
    }
}
