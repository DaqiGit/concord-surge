package io.concordsurge.core.runtime

import io.concordsurge.core.config.ProfileStore
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.ProfileItem
import kotlinx.coroutines.CancellationException

/** Deletes a profile. The active one goes only after another one is confirmed to be running. */
internal class ProfileDeletion(
    private val store: ProfileStore,
    /** Runs a profile; throws, with the previous one back in force, when it does not load. */
    private val apply: suspend (ProfileItem, yaml: String) -> List<CoreWarning>,
) {
    suspend fun delete(profileId: String): OperationResult {
        val profiles = store.listProfiles().second
        val target = requireNotNull(profiles.firstOrNull { it.id == profileId }) { "未找到配置" }
        if (!target.active) {
            store.delete(profileId)
            return OperationResult(ok = true, message = "已删除配置")
        }
        val next = requireNotNull(profiles.firstOrNull { it.id != profileId }) { "至少需保留一份配置，无法删除最后一份" }
        val warnings = try {
            apply(next, store.readYaml(next.id))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            throw IllegalStateException("备用配置「${next.name}」无法加载，「${target.name}」已保留：${t.message}", t)
        }
        try {
            store.switchActive(next.id)
            store.delete(profileId)
        } catch (t: Throwable) {
            // The files say one thing and the core runs another: go back to what the files say.
            val active = store.activeProfile()
            runCatching { apply(active, store.readYaml(active.id)) }
            throw t
        }
        return OperationResult(ok = true, message = "已删除并切换到「${next.name}」", warnings = warnings)
    }
}
