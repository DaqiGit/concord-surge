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
)

@Serializable
private data class SelectionsFile(
    val byProfile: Map<String, Map<String, String>> = emptyMap(),
)

/**
 * Multi-profile & subscription directory manager inside `concord/profiles/`.
 * Pure JVM (no Android Context dependency) for straightforward unit testing.
 */
class ProfileStore(private val profilesDir: File) {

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

    private fun profileFile(id: String): File = File(profilesDir, "$id.yaml")

    fun ensureInitialized() = synchronized(lock) {
        profilesDir.mkdirs()
        if (indexFile.exists()) {
            val current = readIndexLocked()
            if (current.profiles.isNotEmpty() && profileFile(current.activeId).exists()) {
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
        )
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
    ): ProfileItem = synchronized(lock) {
        ensureInitialized()
        val idx = readIndexLocked()
        val id = "p_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val cleanName = name.trim().ifEmpty { "新配置.yaml" }
        val bytes = yamlContent.toByteArray(Charsets.UTF_8)
        profileFile(id).writeAtomically(bytes)
        val entry = buildEntry(id = id, name = cleanName, sourceUrl = sourceUrl?.trim()?.ifEmpty { null }, bytes = bytes, yaml = yamlContent)
            .copy(subscription = subscription)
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
        ).copy(subscription = subscription ?: existing.subscription)
        val nextList = idx.profiles.map { if (it.id == profileId) updated else it }
        writeIndexLocked(idx.copy(profiles = nextList))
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
        )
    }

    fun delete(profileId: String): String = synchronized(lock) {
        val idx = readIndexLocked()
        require(idx.profiles.size > 1) { "至少需保留一份配置，无法删除最后一份" }
        val remaining = idx.profiles.filterNot { it.id == profileId }
        require(remaining.size < idx.profiles.size) { "配置不存在: $profileId" }
        profileFile(profileId).delete()
        val nextActive = if (idx.activeId == profileId) remaining.first().id else idx.activeId
        writeIndexLocked(ProfileStoreIndex(activeId = nextActive, profiles = remaining))
        // Clean persisted selections for deleted profile.
        val sel = readSelectionsLocked()
        if (profileId in sel.byProfile) {
            writeSelectionsLocked(SelectionsFile(sel.byProfile - profileId))
        }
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
        var nodes = 0
        var groups = 0
        var rules = 0
        var parseError: String? = null
        try {
            val root = LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
            nodes = runCatching { LosslessYamlNodeEditor.countProxyNodes(root) }.getOrDefault(0)
            groups = runCatching { LosslessYamlNodeEditor.extractGroupNames(root).size }.getOrDefault(0)
            rules = runCatching { YamlRuleEditor.listRules(root).size }.getOrDefault(0)
        } catch (e: YamlParseException) {
            parseError = e.message
        }
        return ProfileEntryRecord(
            id = id,
            name = name,
            sourceUrl = sourceUrl,
            updatedAtMs = System.currentTimeMillis(),
            sizeBytes = bytes.size.toLong(),
            sha256 = sha256Hex(bytes),
            proxyCount = nodes,
            groupCount = groups,
            ruleCount = rules,
            yamlParseError = parseError,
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
    )

    private fun readIndexLocked(): ProfileStoreIndex {
        val stamp = indexFile.stamp()
        val cached = cachedIndex
        if (cached != null && cachedIndexStamp == stamp) return cached
        val parsed = if (!stamp.exists) {
            ProfileStoreIndex()
        } else {
            runCatching { json.decodeFromString<ProfileStoreIndex>(indexFile.readText()) }
                .getOrDefault(ProfileStoreIndex())
        }
        cachedIndex = parsed
        cachedIndexStamp = stamp
        return parsed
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
         * Clean ready-to-use Clash YAML template with `PROXY` (`select`) & `Auto` (`url-test`)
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
                type: url-test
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
