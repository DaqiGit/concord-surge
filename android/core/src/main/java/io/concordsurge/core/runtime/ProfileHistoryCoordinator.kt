package io.concordsurge.core.runtime

import io.concordsurge.core.config.LineDiff
import io.concordsurge.core.config.ProfileHistoryStore
import io.concordsurge.core.config.ProfileStore
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.ProfileHistoryDiff
import io.concordsurge.shared.model.ProfileHistoryListResult
import io.concordsurge.shared.model.ProfileHistorySource
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.SubscriptionUsage

/**
 * Pure-JVM coordinator for profile commit + history archiving + diff + rollback so the full
 * validation/apply/archive/rollback chain is unit-testable without JNI or Android Context.
 */
internal class ProfileHistoryCoordinator(
    private val store: ProfileStore,
    private val historyStore: ProfileHistoryStore,
    private val onHistoryError: (Throwable) -> Unit = {},
) {
    /**
     * Validates [yaml], applies when [profile] is active, writes to [ProfileStore], and archives
     * the previous YAML into [ProfileHistoryStore] under [source].
     */
    suspend fun commit(
        profile: ProfileItem,
        yaml: String,
        newName: String = profile.name,
        subscription: SubscriptionUsage? = null,
        source: ProfileHistorySource = ProfileHistorySource.MANUAL,
        validate: suspend (String) -> Unit,
        applyIfActive: suspend (ProfileItem, String, String) -> List<CoreWarning>,
    ): List<CoreWarning> {
        validate(yaml)
        val previousYaml = runCatching { store.readYaml(profile.id) }.getOrNull()
        val warnings = if (profile.active) applyIfActive(profile, yaml, newName) else emptyList()
        store.updateProfileYaml(
            profileId = profile.id,
            yamlContent = yaml,
            newName = newName,
            subscription = subscription,
        )
        if (previousYaml != null) {
            runCatching {
                historyStore.recordBeforeOverwrite(
                    profileId = profile.id,
                    previousYaml = previousYaml,
                    newYaml = yaml,
                    source = source,
                )
            }.onFailure(onHistoryError)
        }
        return warnings
    }

    fun list(profileId: String): ProfileHistoryListResult {
        val resolvedId = resolveProfileId(profileId)
        return ProfileHistoryListResult(
            profileId = resolvedId,
            entries = historyStore.list(resolvedId),
        )
    }

    /**
     * Computes a rollback preview diff comparing current YAML (`old`) to the archived snapshot
     * (`new`), so `+` highlights lines restored and `-` highlights lines removed on rollback.
     */
    fun diffAgainstCurrent(profileId: String, versionId: String): ProfileHistoryDiff {
        val resolvedId = resolveProfileId(profileId)
        val currentYaml = store.readYaml(resolvedId)
        val (entry, historicalYaml) = historyStore.readSnapshot(resolvedId, versionId)
        val result = LineDiff.diff(oldText = currentYaml, newText = historicalYaml)
        return ProfileHistoryDiff(
            entry = entry,
            addedLines = result.addedLines,
            removedLines = result.removedLines,
            hunks = result.hunks,
            truncated = result.truncated,
            fallbackUsed = result.fallbackUsed,
        )
    }

    /**
     * Restores [profileId] to [versionId] through the standard commit pipeline (`validate -> apply
     * -> write -> archive pre-rollback snapshot`), always recording the rollback itself as [ProfileHistorySource.MANUAL].
     */
    suspend fun rollback(
        profileId: String,
        versionId: String,
        validate: suspend (String) -> Unit,
        applyIfActive: suspend (ProfileItem, String, String) -> List<CoreWarning>,
    ): OperationResult {
        val resolvedId = resolveProfileId(profileId)
        val target = requireNotNull(store.listProfiles().second.firstOrNull { it.id == resolvedId }) {
            "未找到配置"
        }
        val (_, restoredYaml) = historyStore.readSnapshot(target.id, versionId)
        val warnings = commit(
            profile = target,
            yaml = restoredYaml,
            source = ProfileHistorySource.MANUAL,
            validate = validate,
            applyIfActive = applyIfActive,
        )
        return OperationResult(
            ok = true,
            message = "已恢复「${target.name}」到所选历史版本",
            warnings = warnings,
        )
    }

    private fun resolveProfileId(profileId: String): String =
        profileId.trim().ifEmpty { store.activeProfile().id }
}
