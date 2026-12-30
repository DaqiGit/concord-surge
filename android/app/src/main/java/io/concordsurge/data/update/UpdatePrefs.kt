package io.concordsurge.data.update

import android.content.Context
import androidx.core.content.edit
import io.concordsurge.BuildConfig

class UpdatePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("app_update", Context.MODE_PRIVATE)

    fun load(): UpdateConfig = UpdateConfig(
        sourceType = UpdateSourceType.fromWire(prefs.getString(KEY_SOURCE_TYPE, null)),
        githubRepo = prefs.getString(KEY_GITHUB_REPO, null)?.takeIf { it.isNotBlank() }
            ?: BuildConfig.GITHUB_REPO,
        githubToken = prefs.getString(KEY_GITHUB_TOKEN, null).orEmpty(),
        customManifestUrl = prefs.getString(KEY_CUSTOM_URL, null).orEmpty(),
        customToken = prefs.getString(KEY_CUSTOM_TOKEN, null).orEmpty(),
        includePrerelease = prefs.getBoolean(KEY_INCLUDE_PRERELEASE, false),
        autoCheckOnLaunch = prefs.getBoolean(KEY_AUTO_CHECK, true),
        lastCheckedMs = prefs.getLong(KEY_LAST_CHECKED_MS, 0L),
    )

    fun save(config: UpdateConfig): UpdateConfig {
        val clean = config.copy(
            githubRepo = config.githubRepo.trim().ifEmpty { BuildConfig.GITHUB_REPO },
            githubToken = config.githubToken.trim(),
            customManifestUrl = config.customManifestUrl.trim(),
            customToken = config.customToken.trim(),
        )
        prefs.edit {
            putString(KEY_SOURCE_TYPE, clean.sourceType.wireValue)
            putString(KEY_GITHUB_REPO, clean.githubRepo)
            putString(KEY_GITHUB_TOKEN, clean.githubToken)
            putString(KEY_CUSTOM_URL, clean.customManifestUrl)
            putString(KEY_CUSTOM_TOKEN, clean.customToken)
            putBoolean(KEY_INCLUDE_PRERELEASE, clean.includePrerelease)
            putBoolean(KEY_AUTO_CHECK, clean.autoCheckOnLaunch)
            putLong(KEY_LAST_CHECKED_MS, clean.lastCheckedMs)
        }
        return clean
    }

    fun recordChecked(timestampMs: Long) {
        prefs.edit { putLong(KEY_LAST_CHECKED_MS, timestampMs) }
    }

    private companion object {
        const val KEY_SOURCE_TYPE = "source_type"
        const val KEY_GITHUB_REPO = "github_repo"
        const val KEY_GITHUB_TOKEN = "github_token"
        const val KEY_CUSTOM_URL = "custom_manifest_url"
        const val KEY_CUSTOM_TOKEN = "custom_token"
        const val KEY_INCLUDE_PRERELEASE = "include_prerelease"
        const val KEY_AUTO_CHECK = "auto_check_on_launch"
        const val KEY_LAST_CHECKED_MS = "last_checked_ms"
    }
}
