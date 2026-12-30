package io.concordsurge.data.update

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

enum class UpdateSourceType(val wireValue: String, val label: String) {
    GITHUB_RELEASE("github", "GitHub Releases"),
    CUSTOM_URL("custom", "自定义更新源");

    companion object {
        fun fromWire(raw: String?): UpdateSourceType =
            entries.firstOrNull { it.wireValue.equals(raw, ignoreCase = true) } ?: GITHUB_RELEASE
    }
}

@Immutable
data class UpdateConfig(
    val sourceType: UpdateSourceType = UpdateSourceType.GITHUB_RELEASE,
    val githubRepo: String = DEFAULT_GITHUB_REPO,
    val githubToken: String = "",
    val customManifestUrl: String = "",
    val customToken: String = "",
    val includePrerelease: Boolean = false,
    val autoCheckOnLaunch: Boolean = true,
    val lastCheckedMs: Long = 0L,
) {
    companion object {
        const val DEFAULT_GITHUB_REPO = "DaqiGit/concord-surge"
    }
}

@Immutable
@Serializable
data class UpdateReleaseInfo(
    val versionName: String,
    val versionCode: Int? = null,
    val tagName: String = "",
    val title: String = "",
    val releaseNotes: String = "",
    val publishedAt: String = "",
    val apkUrl: String,
    /** Set for GitHub Release assets so private repos can fetch via API with Accept: application/octet-stream. */
    val apkAssetApiUrl: String? = null,
    val apkFileName: String = "concord-surge-update.apk",
    val apkSizeBytes: Long = 0L,
    val sha256: String? = null,
    val isPrerelease: Boolean = false,
    val htmlUrl: String? = null,
    val sourceLabel: String = "",
)

@Immutable
sealed interface UpdateCheckState {
    data object Idle : UpdateCheckState
    data object Checking : UpdateCheckState
    data class UpToDate(val checkedAtMs: Long, val latest: UpdateReleaseInfo? = null) : UpdateCheckState
    data class UpdateAvailable(val release: UpdateReleaseInfo, val checkedAtMs: Long) : UpdateCheckState
    data class Error(val message: String, val checkedAtMs: Long) : UpdateCheckState
}

@Immutable
sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState
    data class Downloading(
        val release: UpdateReleaseInfo,
        val bytesRead: Long,
        val totalBytes: Long,
    ) : UpdateDownloadState {
        val progress: Float?
            get() = if (totalBytes > 0L) (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
    }

    data class Verifying(val release: UpdateReleaseInfo) : UpdateDownloadState

    data class ReadyToInstall(
        val release: UpdateReleaseInfo,
        val filePath: String,
        val sha256Computed: String,
        val sha256Verified: Boolean,
        val signatureMatches: Boolean?,
        val apkVersionName: String?,
        val apkVersionCode: Long?,
    ) : UpdateDownloadState

    data class Error(val message: String) : UpdateDownloadState
}

@Immutable
data class AppUpdateUiState(
    val config: UpdateConfig = UpdateConfig(),
    val checkState: UpdateCheckState = UpdateCheckState.Idle,
    val downloadState: UpdateDownloadState = UpdateDownloadState.Idle,
    val needsInstallPermission: Boolean = false,
) {
    val availableRelease: UpdateReleaseInfo?
        get() = (checkState as? UpdateCheckState.UpdateAvailable)?.release
}
