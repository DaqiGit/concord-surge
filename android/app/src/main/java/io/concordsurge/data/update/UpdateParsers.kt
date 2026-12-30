package io.concordsurge.data.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI

internal object UpdateParsers {
    private val json = Json { ignoreUnknownKeys = true }
    private val SHA256_REGEX = Regex("""\b([0-9a-fA-F]{64})\b""")
    private val SHA256_LINE_REGEX = Regex("""(?i)(?:sha-?256\s*[:=]\s*|\b)([0-9a-f]{64})\b""")

    data class SemVer(
        val numbers: List<Int>,
        val prerelease: String?,
    ) : Comparable<SemVer> {
        override fun compareTo(other: SemVer): Int {
            val len = maxOf(numbers.size, other.numbers.size)
            for (i in 0 until len) {
                val a = numbers.getOrElse(i) { 0 }
                val b = other.numbers.getOrElse(i) { 0 }
                if (a != b) return a.compareTo(b)
            }
            return when {
                prerelease == null && other.prerelease == null -> 0
                prerelease == null -> 1 // stable > prerelease
                other.prerelease == null -> -1
                else -> comparePrerelease(prerelease, other.prerelease)
            }
        }

        private fun comparePrerelease(a: String, b: String): Int {
            val pa = a.split('.', '-')
            val pb = b.split('.', '-')
            val len = maxOf(pa.size, pb.size)
            for (i in 0 until len) {
                val sa = pa.getOrNull(i) ?: return -1
                val sb = pb.getOrNull(i) ?: return 1
                val na = sa.toIntOrNull()
                val nb = sb.toIntOrNull()
                val cmp = when {
                    na != null && nb != null -> na.compareTo(nb)
                    na != null -> -1
                    nb != null -> 1
                    else -> sa.compareTo(sb, ignoreCase = true)
                }
                if (cmp != 0) return cmp
            }
            return 0
        }
    }

    fun parseSemVer(raw: String): SemVer? {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('+')
            .trim()
        if (cleaned.isEmpty()) return null
        val dashIdx = cleaned.indexOf('-')
        val core = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
        val pre = if (dashIdx >= 0) cleaned.substring(dashIdx + 1).takeIf { it.isNotBlank() } else null
        val parts = core.split('.').map { it.toIntOrNull() ?: return null }
        if (parts.isEmpty()) return null
        return SemVer(parts, pre)
    }

    /**
     * Returns true when [candidate] is newer than the currently installed build.
     * Prefers `versionCode` when the release provides one; otherwise compares SemVer strings.
     */
    fun isNewer(
        candidate: UpdateReleaseInfo,
        currentVersionCode: Int,
        currentVersionName: String,
    ): Boolean {
        val remoteCode = candidate.versionCode
        if (remoteCode != null && remoteCode > 0 && currentVersionCode > 0) {
            if (remoteCode != currentVersionCode) return remoteCode > currentVersionCode
        }
        val remoteVer = parseSemVer(candidate.versionName.ifBlank { candidate.tagName })
        val localVer = parseSemVer(currentVersionName)
        if (remoteVer != null && localVer != null) {
            return remoteVer > localVer
        }
        val normalizedRemote = candidate.versionName.trim().removePrefix("v").removePrefix("V")
        val normalizedLocal = currentVersionName.trim().removePrefix("v").removePrefix("V")
        return normalizedRemote.isNotEmpty() && !normalizedRemote.equals(normalizedLocal, ignoreCase = true)
    }

    /**
     * Parses a custom `latest.json` manifest. Relative `apkUrl` paths are resolved against [manifestUrl].
     */
    fun parseCustomManifest(
        rawJson: String,
        manifestUrl: String,
        sourceLabel: String = "自定义更新源",
    ): UpdateReleaseInfo {
        val obj = json.parseToJsonElement(rawJson) as? JsonObject
            ?: throw IllegalArgumentException("更新清单格式无效：根节点必须是 JSON 对象")
        val versionName = (obj.str("versionName") ?: obj.str("version") ?: obj.str("tagName"))
            ?.trim()
            ?.removePrefix("v")
            ?.removePrefix("V")
            ?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("更新清单缺少 versionName 字段")
        val rawApkUrl = (obj.str("apkUrl") ?: obj.str("url") ?: obj.str("downloadUrl"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("更新清单缺少 apkUrl 字段")
        val resolvedApkUrl = resolveUrl(manifestUrl, rawApkUrl)
        val fileName = obj.str("apkFileName")
            ?.takeIf { it.isNotBlank() }
            ?: resolvedApkUrl.substringBefore('?').substringAfterLast('/').takeIf { it.endsWith(".apk", ignoreCase = true) }
            ?: "concord-surge-$versionName.apk"
        val sha = obj.str("sha256")?.trim()?.lowercase()?.takeIf { SHA256_REGEX.matches(it) }

        return UpdateReleaseInfo(
            versionName = versionName,
            versionCode = obj.int("versionCode"),
            tagName = obj.str("tagName") ?: "v$versionName",
            title = obj.str("title") ?: "Concord Surge v$versionName",
            releaseNotes = obj.str("releaseNotes") ?: obj.str("notes") ?: obj.str("body") ?: "",
            publishedAt = obj.str("publishedAt") ?: "",
            apkUrl = resolvedApkUrl,
            apkAssetApiUrl = obj.str("apkAssetApiUrl"),
            apkFileName = fileName,
            apkSizeBytes = obj.long("apkSizeBytes") ?: obj.long("size") ?: 0L,
            sha256 = sha,
            isPrerelease = obj.bool("prerelease") ?: obj.bool("isPrerelease") ?: false,
            htmlUrl = obj.str("htmlUrl"),
            sourceLabel = sourceLabel,
        )
    }

    data class GitHubReleaseCandidate(
        val release: UpdateReleaseInfo,
        val manifestAssetUrl: String?,
        val manifestAssetApiUrl: String?,
        val checksumAssetUrl: String?,
        val checksumAssetApiUrl: String?,
    )

    /**
     * Parses a GitHub `/releases/latest` object or `/releases` array and returns the best release
     * containing an Android APK asset.
     */
    fun parseGitHubReleases(
        rawJson: String,
        repo: String,
        includePrerelease: Boolean,
    ): GitHubReleaseCandidate? {
        val root = json.parseToJsonElement(rawJson)
        val releases = when (root) {
            is JsonObject -> listOf(root)
            is JsonArray -> root.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
        for (rel in releases) {
            if (rel.bool("draft") == true) continue
            val prerelease = rel.bool("prerelease") == true
            if (prerelease && !includePrerelease) continue
            val assets = (rel["assets"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            val apkAsset = pickBestApkAsset(assets) ?: continue

            val tagName = rel.str("tag_name").orEmpty()
            val versionName = tagName.trim().removePrefix("v").removePrefix("V")
                .ifEmpty { rel.str("name").orEmpty().trim().removePrefix("v").removePrefix("V") }
                .ifEmpty { "unknown" }
            val body = rel.str("body").orEmpty()
            val apkName = apkAsset.str("name") ?: "concord-surge-$versionName.apk"
            val apkUrl = apkAsset.str("browser_download_url") ?: continue
            val apkApiUrl = apkAsset.str("url")
            val apkSize = apkAsset.long("size") ?: 0L

            val manifestAsset = assets.firstOrNull {
                val n = it.str("name").orEmpty().lowercase()
                n == "latest.json" || n == "update.json"
            }
            val checksumAsset = assets.firstOrNull {
                val n = it.str("name").orEmpty().lowercase()
                n == "${apkName.lowercase()}.sha256" ||
                    n == "sha256sums.txt" ||
                    n == "sha256sums" ||
                    n.endsWith(".sha256")
            }

            val inlineSha = extractSha256FromText(body, apkName)
            val info = UpdateReleaseInfo(
                versionName = versionName,
                versionCode = extractVersionCodeFromText(body),
                tagName = tagName,
                title = rel.str("name")?.takeIf { it.isNotBlank() } ?: "Concord Surge $tagName",
                releaseNotes = body,
                publishedAt = rel.str("published_at").orEmpty(),
                apkUrl = apkUrl,
                apkAssetApiUrl = apkApiUrl,
                apkFileName = apkName,
                apkSizeBytes = apkSize,
                sha256 = inlineSha,
                isPrerelease = prerelease,
                htmlUrl = rel.str("html_url"),
                sourceLabel = "GitHub ($repo)",
            )
            return GitHubReleaseCandidate(
                release = info,
                manifestAssetUrl = manifestAsset?.str("browser_download_url"),
                manifestAssetApiUrl = manifestAsset?.str("url"),
                checksumAssetUrl = checksumAsset?.str("browser_download_url"),
                checksumAssetApiUrl = checksumAsset?.str("url"),
            )
        }
        return null
    }

    /** Prefers arm64 release APKs over debug or non-arm64 builds. */
    private fun pickBestApkAsset(assets: List<JsonObject>): JsonObject? {
        val apks = assets.filter { it.str("name").orEmpty().endsWith(".apk", ignoreCase = true) }
        if (apks.isEmpty()) return null
        return apks.maxByOrNull { asset ->
            val name = asset.str("name").orEmpty().lowercase()
            var score = 0
            if ("arm64" in name || "aarch64" in name) score += 40
            if ("release" in name) score += 20
            if ("debug" in name) score -= 25
            if ("unsigned" in name) score -= 15
            if ("x86" in name || "armeabi" in name) score -= 30
            score
        }
    }

    /** Extracts a 64-hex SHA-256 matching [apkFileName] (or the sole checksum) from a `SHA256SUMS` or release body. */
    fun extractSha256FromText(text: String, apkFileName: String): String? {
        if (text.isBlank()) return null
        val target = apkFileName.lowercase()
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        // First pass: line explicitly mentioning the target APK filename
        for (line in lines) {
            if (target in line.lowercase()) {
                SHA256_REGEX.find(line)?.groupValues?.getOrNull(1)?.let { return it.lowercase() }
            }
        }
        // Second pass: single-line bare checksum or `sha256: <hex>`
        if (lines.size == 1) {
            SHA256_REGEX.find(lines.first())?.groupValues?.getOrNull(1)?.let { return it.lowercase() }
        }
        for (line in lines) {
            if ("sha256" in line.lowercase() || "sha-256" in line.lowercase()) {
                SHA256_LINE_REGEX.find(line)?.groupValues?.getOrNull(1)?.let { return it.lowercase() }
            }
        }
        return null
    }

    private fun extractVersionCodeFromText(text: String): Int? =
        Regex("""(?i)versionCode\s*[:=]\s*(\d+)""").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()

    fun resolveUrl(baseUrl: String, target: String): String {
        if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) {
            return target
        }
        return runCatching { URI(baseUrl).resolve(target).toString() }.getOrDefault(target)
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
}
