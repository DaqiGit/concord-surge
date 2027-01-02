package io.concordsurge.core.config

import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.ProfileMeta
import io.concordsurge.shared.model.SubscriptionUsage
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.UUID

@Serializable
private data class ProfileStoreIndex(
    val activeId: String = "",
    val profiles: List<ProfileEntryRecord> = emptyList(),
)

@Serializable
private data class ProfileEntryRecord(
    val id: String,
    val name: String,
    val sourceUrl: String? = null,
    val updatedAtMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val proxyCount: Int = 0,
    val groupCount: Int = 0,
    val ruleCount: Int = 0,
    val subscription: SubscriptionUsage? = null,
    val yamlParseError: String? = null,
    val updateIntervalHours: Int? = null,
    val webPageUrl: String? = null,
)

@Serializable
private data class SelectionsFile(
    val byProfile: Map<String, Map<String, String>> = emptyMap(),
)

/**
 * Multi-profile & subscription directory manager inside `concord/profiles/`.
 * Pure JVM (no Android Context dependency) for straightforward unit testing.
 */
class ProfileStore(
    private val profilesDir: File,
    private val metadataCache: ProfileMetadataCache? = null,
    private val historyStore: ProfileHistoryStore? = null,
    private val subscriptionBaseStore: SubscriptionBaseStore? = null,
) {

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val indexFile: File = File(profilesDir, "profiles_index.json")
    private val selectionsFile: File = File(profilesDir, "selections.json")
    private val legacyActiveYaml: File = File(profilesDir, "active.yaml")
    private val legacyActiveName: File = File(profilesDir, "active.name")

    private data class FileStamp(val exists: Boolean, val lastModified: Long, val length: Long)

    private var cachedIndex: ProfileStoreIndex? = null
    private var cachedIndexStamp: FileStamp? = null
    private var cachedSelections: SelectionsFile? = null
    private var cachedSelectionsStamp: FileStamp? = null

    private fun File.stamp(): FileStamp =
        if (exists()) FileStamp(true, lastModified(), length()) else FileStamp(false, 0L, 0L)

    init {
        profilesDir.mkdirs()
        ensureInitialized()
    }

    private fun profileFile(id: String): File {
        val clean = ProfileIdValidator.requireValidId(id, "配置 ID")
        val target = File(profilesDir, "$clean.yaml")
        ProfileIdValidator.assertDirectChildOf(target, profilesDir, "配置文件")
        return target
    }

    fun ensureInitialized() = synchronized(lock) {
        profilesDir.mkdirs()
        if (indexFile.exists()) {
            val current = readIndexLocked()
            if (current.profiles.isNotEmpty() &&
                ProfileIdValidator.isValidId(current.activeId) &&
                profileFile(current.activeId).exists()
            ) {
                return
            }
        }
        if (recoverIndexLocked()) return

        // Migrate Stage 1/2 single `active.yaml` if present; otherwise seed starter template.
        val initialYaml = if (legacyActiveYaml.exists()) {
            legacyActiveYaml.readText()
        } else {
            blankProfileYaml()
        }
        val initialName = if (legacyActiveName.exists()) {
            legacyActiveName.readText().trim().ifEmpty { "default.yaml" }
        } else {
            "default.yaml"
        }
        val id = "default"
        val file = profileFile(id)
        val bytes = initialYaml.toByteArray(Charsets.UTF_8)
        file.writeAtomically(bytes)
        val entry = buildEntry(id = id, name = initialName, sourceUrl = null, bytes = bytes, yaml = initialYaml)
        writeIndexLocked(ProfileStoreIndex(activeId = id, profiles = listOf(entry)))
    }

    /**
     * Rebuilds the index from the profile files on disk when it is unreadable or names a missing
     * active profile, instead of replacing every profile with the starter template.
     */
    private fun recoverIndexLocked(): Boolean {
        val known = readIndexLocked().profiles.associateBy { it.id }
        val entries = profilesDir.listFiles().orEmpty()
            .filter { PROFILE_FILE.matches(it.name) }
            .sortedBy { it.name }
            .map { file ->
                val id = file.name.removeSuffix(".yaml")
                known[id] ?: file.readBytes().let { bytes ->
                    buildEntry(id, file.name, sourceUrl = null, bytes = bytes, yaml = bytes.toString(Charsets.UTF_8))
                }
            }
        if (entries.isEmpty()) return false
        writeIndexLocked(ProfileStoreIndex(activeId = entries.first().id, profiles = entries))
        return true
    }

    fun listProfiles(): Pair<String, List<ProfileItem>> = synchronized(lock) {
        ensureInitialized()
        val idx = readIndexLocked()
        idx.activeId to idx.profiles.map { it.toItem(active = it.id == idx.activeId) }
    }

    fun activeProfile(): ProfileItem = synchronized(lock) {
        val (activeId, list) = listProfiles()
        list.firstOrNull { it.id == activeId } ?: list.first()
    }

    fun activeProfileMeta(): ProfileMeta = synchronized(lock) {
        val active = activeProfile()
        ProfileMeta(
            name = active.name,
            path = profileFile(active.id).absolutePath,
            updatedAtMs = active.updatedAtMs,
            sizeBytes = active.sizeBytes,
            sha256 = active.sha256,
            updateIntervalHours = active.updateIntervalHours,
            webPageUrl = active.webPageUrl,
        )
    }

    /** Clears in-memory caches so a restored `profiles/` directory is picked up immediately. */
    fun reloadFromDisk() = synchronized(lock) {
        cachedIndex = null
        cachedIndexStamp = null
        cachedSelections = null
        cachedSelectionsStamp = null
        ensureInitialized()
    }

    fun readYaml(profileId: String): String = synchronized(lock) {
        ensureInitialized()
        val file = profileFile(profileId)
        require(file.exists()) { "配置不存在: $profileId" }
        file.readText()
    }

    fun readActiveYaml(): String = synchronized(lock) {
        readYaml(activeProfile().id)
    }

    fun createProfile(
        name: String,
        yamlContent: String,
        sourceUrl: String? = null,
        activate: Boolean = true,
        subscription: SubscriptionUsage? = null,
        updateIntervalHours: Int? = null,
        webPageUrl: String? = null,
    ): ProfileItem = synchronized(lock) {
        ensureInitialized()
        val idx = readIndexLocked()
        val id = "p_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val cleanName = name.trim().ifEmpty { "新配置.yaml" }
        val bytes = yamlContent.toByteArray(Charsets.UTF_8)
        profileFile(id).writeAtomically(bytes)
        val entry = buildEntry(id = id, name = cleanName, sourceUrl = sourceUrl?.trim()?.ifEmpty { null }, bytes = bytes, yaml = yamlContent)
            .copy(
                subscription = subscription,
                updateIntervalHours = updateIntervalHours,
                webPageUrl = webPageUrl?.trim()?.ifEmpty { null },
            )
        val nextActive = if (activate) id else idx.activeId
        writeIndexLocked(idx.copy(activeId = nextActive, profiles = idx.profiles + entry))
        entry.toItem(active = nextActive == id)
    }

    fun updateProfileYaml(
        profileId: String,
        yamlContent: String,
        newName: String? = null,
        sourceUrl: String? = null,
        subscription: SubscriptionUsage? = null,
        updateIntervalHours: Int? = null,
        webPageUrl: String? = null,
    ): ProfileItem = synchronized(lock) {
        ensureInitialized()
        val idx = readIndexLocked()
        val existing = idx.profiles.firstOrNull { it.id == profileId }
            ?: throw IllegalArgumentException("配置不存在: $profileId")
        val bytes = yamlContent.toByteArray(Charsets.UTF_8)
        profileFile(profileId).writeAtomically(bytes)
        val updated = buildEntry(
            id = profileId,
            name = newName?.trim()?.ifEmpty { existing.name } ?: existing.name,
            sourceUrl = sourceUrl ?: existing.sourceUrl,
            bytes = bytes,
            yaml = yamlContent,
        ).copy(
            subscription = subscription ?: existing.subscription,
            updateIntervalHours = updateIntervalHours ?: existing.updateIntervalHours,
            webPageUrl = webPageUrl?.trim()?.ifEmpty { null } ?: existing.webPageUrl,
        )
        val nextList = idx.profiles.map { if (it.id == profileId) updated else it }
        writeIndexLocked(idx.copy(profiles = nextList))
        updated.toItem(active = idx.activeId == profileId)
    }

    fun updateSubscriptionMetadata(
        profileId: String,
        subscription: SubscriptionUsage?,
        updatedAtMs: Long = System.currentTimeMillis(),
        updateIntervalHours: Int? = null,
        webPageUrl: String? = null,
    ): ProfileItem = synchronized(lock) {
        ensureInitialized()
        val idx = readIndexLocked()
        val existing = idx.profiles.firstOrNull { it.id == profileId }
            ?: throw IllegalArgumentException("配置不存在: $profileId")
        val updated = existing.copy(
            updatedAtMs = updatedAtMs,
            subscription = subscription ?: existing.subscription,
            updateIntervalHours = updateIntervalHours ?: existing.updateIntervalHours,
            webPageUrl = webPageUrl?.trim()?.ifEmpty { null } ?: existing.webPageUrl,
        )
        writeIndexLocked(idx.copy(profiles = idx.profiles.map { if (it.id == profileId) updated else it }))
        updated.toItem(active = idx.activeId == profileId)
    }

    fun updateInspectCounts(profileId: String, proxyCount: Int, groupCount: Int, ruleCount: Int) =
        synchronized(lock) {
            val idx = readIndexLocked()
            val nextList = idx.profiles.map {
                if (it.id == profileId) {
                    it.copy(proxyCount = proxyCount, groupCount = groupCount, ruleCount = ruleCount)
                } else {
                    it
                }
            }
            writeIndexLocked(idx.copy(profiles = nextList))
        }

    fun switchActive(profileId: String): ProfileItem = synchronized(lock) {
        ensureInitialized()
        val idx = readIndexLocked()
        val target = idx.profiles.firstOrNull { it.id == profileId }
            ?: throw IllegalArgumentException("配置不存在: $profileId")
        writeIndexLocked(idx.copy(activeId = profileId))
        target.toItem(active = true)
    }

    fun rename(profileId: String, newName: String): ProfileItem = synchronized(lock) {
        val clean = newName.trim()
        require(clean.isNotEmpty()) { "配置名称不能为空" }
        val idx = readIndexLocked()
        val target = idx.profiles.firstOrNull { it.id == profileId }
            ?: throw IllegalArgumentException("配置不存在: $profileId")
        val updated = target.copy(name = clean, updatedAtMs = System.currentTimeMillis())
        writeIndexLocked(idx.copy(profiles = idx.profiles.map { if (it.id == profileId) updated else it }))
        updated.toItem(active = idx.activeId == profileId)
    }

    fun duplicate(profileId: String): ProfileItem = synchronized(lock) {
        val idx = readIndexLocked()
        val src = idx.profiles.firstOrNull { it.id == profileId }
            ?: throw IllegalArgumentException("配置不存在: $profileId")
        val yaml = readYaml(profileId)
        createProfile(
            name = "${src.name.removeSuffix(".yaml")} (Copy).yaml",
            yamlContent = yaml,
            sourceUrl = src.sourceUrl,
            activate = false,
            subscription = src.subscription,
            updateIntervalHours = src.updateIntervalHours,
            webPageUrl = src.webPageUrl,
        )
    }

    fun delete(profileId: String): String = synchronized(lock) {
        val cleanId = ProfileIdValidator.requireValidId(profileId, "配置 ID")
        val idx = readIndexLocked()
        require(idx.profiles.size > 1) { "至少需保留一份配置，无法删除最后一份" }
        val remaining = idx.profiles.filterNot { it.id == cleanId }
        require(remaining.size < idx.profiles.size) { "配置不存在: $cleanId" }
        val targetFile = profileFile(cleanId)
        ProfileIdValidator.assertDirectChildOf(targetFile, profilesDir, "配置文件")
        targetFile.delete()
        val nextActive = if (idx.activeId == cleanId) remaining.first().id else idx.activeId
        writeIndexLocked(ProfileStoreIndex(activeId = nextActive, profiles = remaining))
        // Clean persisted selections, version history, and remote subscription baseline.
        val sel = readSelectionsLocked()
        if (cleanId in sel.byProfile) {
            writeSelectionsLocked(SelectionsFile(sel.byProfile - cleanId))
        }
        historyStore?.deleteProfileHistory(cleanId)
        subscriptionBaseStore?.deleteBase(cleanId)
        nextActive
    }

    fun getSelections(profileId: String): Map<String, String> = synchronized(lock) {
        readSelectionsLocked().byProfile[profileId].orEmpty()
    }

    fun saveSelection(profileId: String, groupName: String, proxyName: String) = synchronized(lock) {
        val current = readSelectionsLocked()
        val profileMap = current.byProfile[profileId].orEmpty().toMutableMap()
        if (proxyName.isBlank()) {
            profileMap.remove(groupName)
        } else {
            profileMap[groupName] = proxyName
        }
        writeSelectionsLocked(SelectionsFile(current.byProfile + (profileId to profileMap)))
    }

    private fun buildEntry(
        id: String,
        name: String,
        sourceUrl: String?,
        bytes: ByteArray,
        yaml: String,
    ): ProfileEntryRecord {
        val sha256 = sha256Hex(bytes)
        val metadata = metadataCache?.parseAndCache(yaml, sha256)
            ?: ProfileMetadataCache.parse(yaml, sha256)
        return ProfileEntryRecord(
            id = id,
            name = name,
            sourceUrl = sourceUrl,
            updatedAtMs = System.currentTimeMillis(),
            sizeBytes = bytes.size.toLong(),
            sha256 = sha256,
            proxyCount = metadata.proxyNodes.size,
            groupCount = metadata.yamlGroupNames.size,
            ruleCount = metadata.yamlRules.size,
            yamlParseError = metadata.yamlParseError,
        )
    }

    private fun ProfileEntryRecord.toItem(active: Boolean): ProfileItem = ProfileItem(
        id = id,
        name = name,
        sourceUrl = sourceUrl,
        updatedAtMs = updatedAtMs,
        sizeBytes = sizeBytes,
        sha256 = sha256,
        proxyCount = proxyCount,
        groupCount = groupCount,
        ruleCount = ruleCount,
        active = active,
        subscription = subscription,
        yamlParseError = yamlParseError,
        updateIntervalHours = updateIntervalHours,
        webPageUrl = webPageUrl,
    )

    private fun readIndexLocked(): ProfileStoreIndex {
        val stamp = indexFile.stamp()
        val cached = cachedIndex
        if (cached != null && cachedIndexStamp == stamp) return cached
        if (!stamp.exists) {
            cachedIndex = null
            cachedIndexStamp = null
            return ProfileStoreIndex()
        }
        val parsed = runCatching { json.decodeFromString<ProfileStoreIndex>(indexFile.readText()) }
            .getOrDefault(ProfileStoreIndex())
        val sanitizedProfiles = parsed.profiles.filter { ProfileIdValidator.isValidId(it.id) }
        val sanitizedActive = parsed.activeId.takeIf { ProfileIdValidator.isValidId(it) }.orEmpty()
        val sanitized = parsed.copy(activeId = sanitizedActive, profiles = sanitizedProfiles)
        if (sanitized.profiles.isNotEmpty()) {
            cachedIndex = sanitized
            cachedIndexStamp = stamp
        } else {
            cachedIndex = null
            cachedIndexStamp = null
        }
        return sanitized
    }

    private fun writeIndexLocked(index: ProfileStoreIndex) {
        indexFile.writeAtomically(json.encodeToString(index).toByteArray())
        cachedIndex = index
        cachedIndexStamp = indexFile.stamp()
    }

    private fun readSelectionsLocked(): SelectionsFile {
        val stamp = selectionsFile.stamp()
        val cached = cachedSelections
        if (cached != null && cachedSelectionsStamp == stamp) return cached
        val parsed = if (!stamp.exists) {
            SelectionsFile()
        } else {
            runCatching { json.decodeFromString<SelectionsFile>(selectionsFile.readText()) }
                .getOrDefault(SelectionsFile())
        }
        cachedSelections = parsed
        cachedSelectionsStamp = stamp
        return parsed
    }

    private fun writeSelectionsLocked(file: SelectionsFile) {
        selectionsFile.writeAtomically(json.encodeToString(file).toByteArray())
        cachedSelections = file
        cachedSelectionsStamp = selectionsFile.stamp()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        bytesToHexLower(MessageDigest.getInstance("SHA-256").digest(bytes))

    companion object {
        private val PROFILE_FILE = Regex("(default|p_[0-9a-f]+)\\.yaml")

        /**
         * Clean ready-to-use Clash YAML template with `PROXY` (`select`) & `Auto` (`smart`)
         * groups plus standard private/CN/global routing rules so users can add a manual node
         * and immediately browse.
         */
        /**
         * Deliberately opens no local port: the VPN does not need one, and the usual 7890 would
         * fight over it with any other proxy app on the device.
         *
         * Also intentionally omits `GEOIP,CN,DIRECT`: on a fresh install `proxies: []` routes
         * everything through `DIRECT` anyway, whereas a `GEOIP` rule forces Concord to download
         * ~8.6 MiB `geoip.metadb` synchronously during the first `config.apply` (up to a 90s stall).
         */
        fun blankProfileYaml(): String =
            """
            allow-lan: false
            mode: rule
            log-level: info
            ipv6: true
            find-process-mode: always
            dns:
              enable: true
              enhanced-mode: fake-ip
              fake-ip-range: 198.18.0.1/16
              nameserver:
                - 223.5.5.5
                - 119.29.29.29
              fallback:
                - https://1.1.1.1/dns-query
                - https://8.8.8.8/dns-query
            mitm:
              enable: false
              decrypt-tls: false
            proxies: []
            proxy-groups:
              - name: PROXY
                type: select
                proxies:
                  - Auto
                  - DIRECT
              - name: Auto
                type: smart
                url: https://www.gstatic.com/generate_204
                interval: 300
                proxies:
                  - DIRECT
            rules:
              - IP-CIDR,127.0.0.0/8,DIRECT,no-resolve
              - IP-CIDR,10.0.0.0/8,DIRECT,no-resolve
              - IP-CIDR,172.16.0.0/12,DIRECT,no-resolve
              - IP-CIDR,192.168.0.0/16,DIRECT,no-resolve
              - MATCH,PROXY
            """.trimIndent() + "\n"
    }
}
