package io.concordsurge.core.runtime

import androidx.work.ListenableWorker
import io.concordsurge.shared.ipc.ICoreService
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.SettingsState
import io.concordsurge.shared.model.SharedJson
import io.concordsurge.shared.model.SubscriptionAutoUpdateConfig
import io.concordsurge.shared.model.SubscriptionAutoUpdateMode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

class SubscriptionScheduleManagerTest {

    private fun remoteProfile(
        id: String,
        active: Boolean = false,
        intervalHours: Int? = null,
        updatedAtMs: Long = 0L,
    ) = ProfileItem(
        id = id,
        name = "$id.yaml",
        sourceUrl = "https://sub.example.com/$id",
        active = active,
        updateIntervalHours = intervalHours,
        updatedAtMs = updatedAtMs,
    )

    private fun localProfile(id: String) = ProfileItem(
        id = id,
        name = "$id.yaml",
        sourceUrl = null,
        active = true,
    )

    @Test
    fun disabledOrNoRemoteProfilesCancelsSchedule() {
        val remote = listOf(remoteProfile("p1", active = true, intervalHours = 6))
        assertNull(
            SubscriptionScheduleManager.resolveIntervalHours(
                SubscriptionAutoUpdateConfig(enabled = false, mode = SubscriptionAutoUpdateMode.EVERY_6H),
                remote,
            ),
        )
        assertNull(
            SubscriptionScheduleManager.resolveIntervalHours(
                SubscriptionAutoUpdateConfig(enabled = true, mode = SubscriptionAutoUpdateMode.OFF),
                remote,
            ),
        )
        assertNull(
            SubscriptionScheduleManager.resolveIntervalHours(
                SubscriptionAutoUpdateConfig(enabled = true, mode = SubscriptionAutoUpdateMode.EVERY_12H),
                listOf(localProfile("local")),
            ),
        )
    }

    @Test
    fun fixedModesUseExplicitHoursRegardlessOfHeader() {
        val remote = listOf(remoteProfile("p1", active = true, intervalHours = 48))
        assertEquals(
            6,
            SubscriptionScheduleManager.resolveIntervalHours(
                SubscriptionAutoUpdateConfig(enabled = true, mode = SubscriptionAutoUpdateMode.EVERY_6H),
                remote,
            ),
        )
        assertEquals(
            12,
            SubscriptionScheduleManager.resolveIntervalHours(
                SubscriptionAutoUpdateConfig(enabled = true, mode = SubscriptionAutoUpdateMode.EVERY_12H),
                remote,
            ),
        )
        assertEquals(
            24,
            SubscriptionScheduleManager.resolveIntervalHours(
                SubscriptionAutoUpdateConfig(enabled = true, mode = SubscriptionAutoUpdateMode.EVERY_24H),
                remote,
            ),
        )
    }

    @Test
    fun followHeaderPrefersActiveProfileThenMinHeaderThenFallback24h() {
        val cfg = SubscriptionAutoUpdateConfig(enabled = true, mode = SubscriptionAutoUpdateMode.FOLLOW_HEADER)

        // Active remote has 8h header -> 8h
        assertEquals(
            8,
            SubscriptionScheduleManager.resolveIntervalHours(
                cfg,
                listOf(
                    remoteProfile("p1", active = true, intervalHours = 8),
                    remoteProfile("p2", active = false, intervalHours = 4),
                ),
            ),
        )

        // Active remote has no header -> picks smallest valid remote header (6h)
        assertEquals(
            6,
            SubscriptionScheduleManager.resolveIntervalHours(
                cfg,
                listOf(
                    remoteProfile("p1", active = true, intervalHours = null),
                    remoteProfile("p2", active = false, intervalHours = 12),
                    remoteProfile("p3", active = false, intervalHours = 6),
                ),
            ),
        )

        // No headers anywhere -> falls back to 24h
        assertEquals(
            24,
            SubscriptionScheduleManager.resolveIntervalHours(
                cfg,
                listOf(remoteProfile("p1", active = true, intervalHours = null)),
            ),
        )

        // Excessively large header clamped to MAX_INTERVAL_HOURS (168h)
        assertEquals(
            SubscriptionScheduleManager.MAX_INTERVAL_HOURS,
            SubscriptionScheduleManager.resolveIntervalHours(
                cfg,
                listOf(remoteProfile("p1", active = true, intervalHours = 720)),
            ),
        )
    }

    @Test
    fun dueCheckRespectsIntervalGraceWindowAndSkipsLocalProfiles() {
        val now = 1_700_000_000_000L
        val cfg = SubscriptionAutoUpdateConfig(enabled = true, mode = SubscriptionAutoUpdateMode.FOLLOW_HEADER)

        assertFalse(SubscriptionScheduleManager.isProfileDueForUpdate(localProfile("loc"), cfg, now))

        val fresh = remoteProfile("p1", intervalHours = 6, updatedAtMs = now - TimeUnit.HOURS.toMillis(3))
        assertFalse(SubscriptionScheduleManager.isProfileDueForUpdate(fresh, cfg, now))

        // Within 15-minute grace window of 6h -> due
        val nearDue = remoteProfile("p2", intervalHours = 6, updatedAtMs = now - TimeUnit.MINUTES.toMillis(350))
        assertTrue(SubscriptionScheduleManager.isProfileDueForUpdate(nearDue, cfg, now))

        // Never updated before -> due
        val neverUpdated = remoteProfile("p3", intervalHours = 12, updatedAtMs = 0L)
        assertTrue(SubscriptionScheduleManager.isProfileDueForUpdate(neverUpdated, cfg, now))
    }

    @Test
    fun workerCancelsScheduleWithoutCallingUpdateWhenDisabledOverIpc() = runTest {
        var runCalled = false
        var cancelCalled = false
        val fakeService = fakeCoreService(
            settingsJson = SharedJson.codec.encodeToString(
                SettingsState(
                    settings = CoreSettings(
                        subscriptionAutoUpdate = SubscriptionAutoUpdateConfig(
                            enabled = false,
                            mode = SubscriptionAutoUpdateMode.OFF,
                        ),
                    ),
                ),
            ),
            onRunAutoUpdates = {
                runCalled = true
                SharedJson.codec.encodeToString(OperationResult(ok = true, message = "ok"))
            },
        )

        val result = SubscriptionAutoUpdateWorker.executeAutoUpdateWork(
            runAttemptCount = 0,
            withCoreService = { block -> block(fakeService) },
            cancelSchedule = { cancelCalled = true },
        )

        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue("Disabled config must cancel WorkManager schedule", cancelCalled)
        assertFalse("Disabled config must not invoke runAutoSubscriptionUpdatesJson", runCalled)
    }

    @Test
    fun workerDelegatesToCoreServiceOverIpcAndRetriesRetryableFailure() = runTest {
        var lastForceAllDue: Boolean? = null
        val enabledSettings = SharedJson.codec.encodeToString(
            SettingsState(
                settings = CoreSettings(
                    subscriptionAutoUpdate = SubscriptionAutoUpdateConfig(
                        enabled = true,
                        mode = SubscriptionAutoUpdateMode.EVERY_6H,
                    ),
                ),
            ),
        )

        val okService = fakeCoreService(
            settingsJson = enabledSettings,
            onRunAutoUpdates = { force ->
                lastForceAllDue = force
                SharedJson.codec.encodeToString(OperationResult(ok = true, message = "updated"))
            },
        )
        val okResult = SubscriptionAutoUpdateWorker.executeAutoUpdateWork(
            runAttemptCount = 0,
            withCoreService = { block -> block(okService) },
            cancelSchedule = { error("should not cancel") },
        )
        assertEquals(ListenableWorker.Result.success(), okResult)
        assertEquals(false, lastForceAllDue)

        val failingService = fakeCoreService(
            settingsJson = enabledSettings,
            onRunAutoUpdates = {
                SharedJson.codec.encodeToString(
                    OperationResult(
                        ok = false,
                        message = "network error",
                        data = SubscriptionAutoUpdateWorker.RETRYABLE_FAILURE,
                    ),
                )
            },
        )
        val retryResult = SubscriptionAutoUpdateWorker.executeAutoUpdateWork(
            runAttemptCount = 0,
            withCoreService = { block -> block(failingService) },
            cancelSchedule = { error("should not cancel") },
        )
        assertEquals(ListenableWorker.Result.retry(), retryResult)

        // When bind fails, retry up to MAX_RETRY_ATTEMPTS, then finish cleanly.
        assertEquals(
            ListenableWorker.Result.retry(),
            SubscriptionAutoUpdateWorker.executeAutoUpdateWork(
                runAttemptCount = 0,
                withCoreService = { null },
                cancelSchedule = {},
            ),
        )
        assertEquals(
            ListenableWorker.Result.success(),
            SubscriptionAutoUpdateWorker.executeAutoUpdateWork(
                runAttemptCount = SubscriptionAutoUpdateWorker.MAX_RETRY_ATTEMPTS,
                withCoreService = { null },
                cancelSchedule = {},
            ),
        )
    }

    private fun fakeCoreService(
        settingsJson: String,
        onRunAutoUpdates: (Boolean) -> String,
    ): ICoreService = Proxy.newProxyInstance(
        ICoreService::class.java.classLoader,
        arrayOf(ICoreService::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getSettingsJson" -> settingsJson
            "runAutoSubscriptionUpdatesJson" -> onRunAutoUpdates((args?.firstOrNull() as? Boolean) == true)
            else -> throw UnsupportedOperationException("Unexpected ICoreService method: ${method.name}")
        }
    } as ICoreService
}
