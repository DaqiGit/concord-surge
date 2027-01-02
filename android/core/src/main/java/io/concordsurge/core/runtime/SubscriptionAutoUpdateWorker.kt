package io.concordsurge.core.runtime

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.concordsurge.shared.model.SubscriptionAutoUpdateMode

/**
 * Periodic `WorkManager` worker that safely updates remote subscriptions in the background using
 * three-way merge. Legacy subscriptions without a remote baseline are skipped without modifying
 * user edits; the last run timestamp and outcome summary are persisted in `SettingsStore`.
 */
class SubscriptionAutoUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            CoreRuntime.attachContext(applicationContext)
            val cfg = CoreRuntime.settings().subscriptionAutoUpdate
            if (!cfg.enabled || cfg.mode == SubscriptionAutoUpdateMode.OFF) {
                SubscriptionScheduleManager.cancel(applicationContext)
                return Result.success()
            }
            val outcome = CoreRuntime.runAutoSubscriptionUpdates(forceAllDue = false)
            if (!outcome.ok && outcome.data == RETRYABLE_FAILURE && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.success()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "SubscriptionAutoUpdateWorker failed: ${t.message}", t)
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val TAG = "SubAutoUpdateWorker"
        private const val MAX_RETRY_ATTEMPTS = 2
        internal const val RETRYABLE_FAILURE = "RETRYABLE_FAILURE"
    }
}
