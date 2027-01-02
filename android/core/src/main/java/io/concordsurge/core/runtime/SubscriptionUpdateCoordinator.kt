package io.concordsurge.core.runtime

import io.concordsurge.core.config.LineDiff
import io.concordsurge.core.config.ProfileStore
import io.concordsurge.core.config.SubscriptionBaseStore
import io.concordsurge.core.config.SubscriptionThreeWayMerger
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.PendingSubscriptionUpdatePreview
import io.concordsurge.shared.model.ProfileHistorySource
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.SUBSCRIPTION_NEEDS_CONFIRMATION
import io.concordsurge.shared.model.SubscriptionUsage
import io.concordsurge.shared.model.WarningLevel

/**
 * Pure-JVM coordinator for subscription updates with three-way merge, remote baseline persistence,
 * and single-slot TTL-bounded pending confirmation for legacy subscriptions without a baseline.
 */
internal class SubscriptionUpdateCoordinator(
    private val profileStore: ProfileStore,
    private val baseStore: SubscriptionBaseStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val pendingTtlMs: Long = PENDING_TTL_MS,
) {
    private data class PendingUpdate(
        val profileId: String,
        val profileName: String,
        val remoteYaml: String,
        val usage: SubscriptionUsage?,
        val createdAtMs: Long,
    )

    private val pendingLock = Any()
    private var pending: PendingUpdate? = null

    /**
     * Applies a freshly downloaded [remoteYaml] to [target]:
     * - If a baseline exists: runs three-way merge; skips reload when remote SHA-256 is unchanged;
     *   commits merged YAML through [commit]; only saves updated baseline AFTER commit succeeds.
     * - If no baseline exists (legacy subscription):
     *   - Identical content -> silently establishes baseline and updates metadata.
     *   - Different content and `!forceBaselineOverwrite` -> stashes single-slot pending update and
     *     returns `SUBSCRIPTION_NEEDS_CONFIRMATION` without touching active config.
     *   - Different content and `forceBaselineOverwrite` -> commits remote YAML and establishes baseline.
     */
    suspend fun applyDownloadedUpdate(
        target: ProfileItem,
        remoteYaml: String,
        usage: SubscriptionUsage?,
        source: ProfileHistorySource,
        forceBaselineOverwrite: Boolean = false,
        updateIntervalHours: Int? = null,
        webPageUrl: String? = null,
        allowPendingStash: Boolean = true,
        commit: suspend (ProfileItem, String, SubscriptionUsage?, ProfileHistorySource) -> List<CoreWarning>,
    ): OperationResult {
        val localYaml = profileStore.readYaml(target.id)
        val existingBase = baseStore.readBase(target.id)

        if (existingBase == null) {
            val localSha = SubscriptionBaseStore.sha256Hex(localYaml.toByteArray(Charsets.UTF_8))
            val remoteSha = SubscriptionBaseStore.sha256Hex(remoteYaml.toByteArray(Charsets.UTF_8))
            if (localSha == remoteSha) {
                baseStore.saveBase(target.id, remoteYaml, timestampMs = nowMs())
                profileStore.updateSubscriptionMetadata(
                    profileId = target.id,
                    subscription = usage,
                    updatedAtMs = nowMs(),
                    updateIntervalHours = updateIntervalHours,
                    webPageUrl = webPageUrl,
                )
                clearPending(target.id)
                return OperationResult(ok = true, message = "订阅「${target.name}」已是最新，已建立合并基准")
            }
            if (!forceBaselineOverwrite) {
                if (allowPendingStash) {
                    synchronized(pendingLock) {
                        pending = PendingUpdate(
                            profileId = target.id,
                            profileName = target.name,
                            remoteYaml = remoteYaml,
                            usage = usage,
                            createdAtMs = nowMs(),
                        )
                    }
                }
                return OperationResult(
                    ok = false,
                    message = "此订阅首次启用智能保留更新，请确认差异后继续",
                    data = SUBSCRIPTION_NEEDS_CONFIRMATION,
                )
            }
            val warnings = commit(target, remoteYaml, usage, source)
            baseStore.saveBase(target.id, remoteYaml, timestampMs = nowMs())
            clearPending(target.id)
            return OperationResult(
                ok = true,
                message = "订阅「${target.name}」已更新并建立合并基准",
                warnings = warnings,
            )
        }

        clearPending(target.id)
        val mergeResult = SubscriptionThreeWayMerger.merge(
            baseYaml = existingBase.baseYaml,
            localYaml = localYaml,
            remoteYaml = remoteYaml,
            previouslyShelvedRules = existingBase.meta.shelvedRules,
            nowMs = nowMs(),
        )
        if (mergeResult.remoteUnchanged) {
            profileStore.updateSubscriptionMetadata(
                profileId = target.id,
                subscription = usage,
                updatedAtMs = nowMs(),
                updateIntervalHours = updateIntervalHours,
                webPageUrl = webPageUrl,
            )
            return OperationResult(ok = true, message = "订阅「${target.name}」内容无变化，已刷新用量信息")
        }

        // Validation/apply/write happens inside `commit`; if it throws, baseline is NOT updated.
        val warnings = commit(target, mergeResult.mergedYaml, usage, source).toMutableList()
        baseStore.saveBase(
            profileId = target.id,
            remoteYaml = remoteYaml,
            shelvedRules = mergeResult.shelvedRules,
            timestampMs = nowMs(),
        )

        if (mergeResult.newlyShelvedRules.isNotEmpty()) {
            warnings += CoreWarning(
                code = "subscription_rules_shelved",
                level = WarningLevel.WARN,
                message = "有 ${mergeResult.newlyShelvedRules.size} 条自定义规则指向的节点已下线，已暂存待节点恢复后自动还原",
            )
        }
        val msg = buildString {
            append("订阅「${target.name}」已更新")
            if (mergeResult.preservedLocalChanges) append("，已保留本地修改")
            if (mergeResult.newlyShelvedRules.isNotEmpty()) {
                append("；${mergeResult.newlyShelvedRules.size} 条规则指向的节点已下线，已暂存待恢复")
            }
            if (mergeResult.restoredRules.isNotEmpty()) {
                append("；已自动还原 ${mergeResult.restoredRules.size} 条暂存规则")
            }
        }
        return OperationResult(ok = true, message = msg, warnings = warnings)
    }

    /** Returns an on-demand diff preview for a stashed legacy subscription update. */
    fun getPendingPreview(profileId: String): PendingSubscriptionUpdatePreview {
        val entry = readValidPending(profileId)
            ?: return PendingSubscriptionUpdatePreview(
                profileId = profileId,
                error = "待确认的订阅更新已过期或不存在，请重新点击更新订阅",
            )
        val localYaml = runCatching { profileStore.readYaml(entry.profileId) }.getOrNull()
            ?: return PendingSubscriptionUpdatePreview(
                profileId = entry.profileId,
                profileName = entry.profileName,
                error = "当前配置不存在",
            )
        val diff = LineDiff.diff(oldText = localYaml, newText = entry.remoteYaml)
        return PendingSubscriptionUpdatePreview(
            profileId = entry.profileId,
            profileName = entry.profileName,
            addedLines = diff.addedLines,
            removedLines = diff.removedLines,
            hunks = diff.hunks,
            truncated = diff.truncated,
            fallbackUsed = diff.fallbackUsed,
        )
    }

    /** Confirms and commits the stashed legacy subscription update, establishing the baseline. */
    suspend fun confirmPendingUpdate(
        profileId: String,
        source: ProfileHistorySource = ProfileHistorySource.SUBSCRIPTION,
        commit: suspend (ProfileItem, String, SubscriptionUsage?, ProfileHistorySource) -> List<CoreWarning>,
    ): OperationResult {
        val entry = readValidPending(profileId)
            ?: return OperationResult(ok = false, message = "待确认的订阅更新已过期，请重新点击更新订阅")
        val target = profileStore.listProfiles().second.firstOrNull { it.id == entry.profileId }
            ?: run {
                clearPending(entry.profileId)
                return OperationResult(ok = false, message = "未找到配置")
            }
        val warnings = commit(target, entry.remoteYaml, entry.usage, source)
        baseStore.saveBase(target.id, entry.remoteYaml, timestampMs = nowMs())
        clearPending(target.id)
        return OperationResult(
            ok = true,
            message = "订阅「${target.name}」已更新并建立合并基准",
            warnings = warnings,
        )
    }

    fun clearPending(profileId: String? = null) {
        synchronized(pendingLock) {
            val cur = pending ?: return
            if (profileId.isNullOrBlank() || cur.profileId == profileId) {
                pending = null
            }
        }
    }

    private fun readValidPending(profileId: String): PendingUpdate? = synchronized(pendingLock) {
        val cur = pending ?: return null
        if (nowMs() - cur.createdAtMs > pendingTtlMs) {
            pending = null
            return null
        }
        if (profileId.isNotBlank() && cur.profileId != profileId) return null
        cur
    }

    companion object {
        const val PENDING_TTL_MS = 10 * 60_000L
    }
}
