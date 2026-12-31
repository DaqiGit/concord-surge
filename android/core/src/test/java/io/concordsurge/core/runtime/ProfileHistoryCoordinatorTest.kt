package io.concordsurge.core.runtime

import io.concordsurge.core.config.ProfileHistoryStore
import io.concordsurge.core.config.ProfileStore
import io.concordsurge.shared.model.CoreWarning
import io.concordsurge.shared.model.DiffLineKind
import io.concordsurge.shared.model.ProfileHistorySource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class ProfileHistoryCoordinatorTest {

    @Test
    fun recordsSourcesAndRollsBackThroughValidationWhileArchivingCurrentVersion() = runBlocking {
        val root = createTempDirectory("history-coordinator-test").toFile()
        try {
            val historyStore = ProfileHistoryStore(File(root, "profiles_history"))
            val profileStore = ProfileStore(File(root, "profiles"), historyStore = historyStore)
            val coordinator = ProfileHistoryCoordinator(profileStore, historyStore)

            val initialYaml = profileStore.readActiveYaml()
            val v2Yaml = initialYaml.replace("mode: rule", "mode: global")
            val v3Yaml = v2Yaml.replace("log-level: info", "log-level: debug")
            val appliedYamls = mutableListOf<String>()

            // 1. Subscription update overwrites initialYaml -> archives initialYaml under SUBSCRIPTION.
            coordinator.commit(
                profile = profileStore.activeProfile(),
                yaml = v2Yaml,
                source = ProfileHistorySource.SUBSCRIPTION,
                validate = {},
                applyIfActive = { _, yaml, _ ->
                    appliedYamls += yaml
                    emptyList()
                },
            )

            // 2. Remote controller update overwrites v2Yaml -> archives v2Yaml under REMOTE.
            coordinator.commit(
                profile = profileStore.activeProfile(),
                yaml = v3Yaml,
                source = ProfileHistorySource.REMOTE,
                validate = {},
                applyIfActive = { _, yaml, _ ->
                    appliedYamls += yaml
                    emptyList()
                },
            )

            val history = coordinator.list(profileStore.activeProfile().id).entries
            assertEquals(2, history.size)
            assertEquals(ProfileHistorySource.REMOTE, history[0].source)
            assertEquals(ProfileHistorySource.SUBSCRIPTION, history[1].source)

            // 3. Diff preview against current (v3Yaml -> initialYaml) shows what rollback will change.
            val targetInitialEntry = history[1]
            val diff = coordinator.diffAgainstCurrent(profileStore.activeProfile().id, targetInitialEntry.id)
            assertEquals(2, diff.addedLines)
            assertEquals(2, diff.removedLines)
            val flatLines = diff.hunks.flatMap { it.lines }
            assertTrue(flatLines.any { it.kind == DiffLineKind.REMOVE && it.text == "mode: global" })
            assertTrue(flatLines.any { it.kind == DiffLineKind.ADD && it.text == "mode: rule" })
            assertTrue(flatLines.any { it.kind == DiffLineKind.REMOVE && it.text == "log-level: debug" })
            assertTrue(flatLines.any { it.kind == DiffLineKind.ADD && it.text == "log-level: info" })

            // 4. Rollback to initialYaml restores content, runs validate + apply, and saves v3Yaml as MANUAL.
            var validatedYaml: String? = null
            val rollbackResult = coordinator.rollback(
                profileId = profileStore.activeProfile().id,
                versionId = targetInitialEntry.id,
                validate = { validatedYaml = it },
                applyIfActive = { _, yaml, _ ->
                    appliedYamls += yaml
                    listOf(CoreWarning(code = "test", message = "ok"))
                },
            )
            assertTrue(rollbackResult.ok)
            assertEquals(1, rollbackResult.warnings.size)
            assertEquals(initialYaml, validatedYaml)
            assertEquals(initialYaml, profileStore.readActiveYaml())
            assertEquals(initialYaml, appliedYamls.last())

            // Pre-rollback v3Yaml is now archived at top under MANUAL.
            val afterRollback = coordinator.list(profileStore.activeProfile().id).entries
            assertEquals(3, afterRollback.size)
            assertEquals(ProfileHistorySource.MANUAL, afterRollback.first().source)
            val (_, archivedCurrent) = historyStore.readSnapshot(profileStore.activeProfile().id, afterRollback.first().id)
            assertEquals(v3Yaml, archivedCurrent)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun failedValidationDuringRollbackLeavesActiveConfigAndHistoryUntouched() = runBlocking {
        val root = createTempDirectory("history-coordinator-fail").toFile()
        try {
            val historyStore = ProfileHistoryStore(File(root, "profiles_history"))
            val profileStore = ProfileStore(File(root, "profiles"), historyStore = historyStore)
            val coordinator = ProfileHistoryCoordinator(profileStore, historyStore)

            val brokenOldYaml = profileStore.readActiveYaml()
            val goodCurrentYaml = brokenOldYaml.replace("mode: rule", "mode: direct")
            coordinator.commit(
                profile = profileStore.activeProfile(),
                yaml = goodCurrentYaml,
                source = ProfileHistorySource.MANUAL,
                validate = {},
                applyIfActive = { _, _, _ -> emptyList() },
            )
            val oldVersionId = coordinator.list(profileStore.activeProfile().id).entries.single().id

            var applyCalled = false
            val failed = runCatching {
                coordinator.rollback(
                    profileId = profileStore.activeProfile().id,
                    versionId = oldVersionId,
                    validate = { throw IllegalArgumentException("配置校验失败：不兼容的旧字段") },
                    applyIfActive = { _, _, _ ->
                        applyCalled = true
                        emptyList()
                    },
                )
            }
            assertTrue(failed.isFailure)
            assertEquals(false, applyCalled)
            assertEquals(goodCurrentYaml, profileStore.readActiveYaml())
            assertEquals(1, coordinator.list(profileStore.activeProfile().id).entries.size)
        } finally {
            root.deleteRecursively()
        }
    }
}
