package io.concordsurge.core.runtime

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import io.concordsurge.core.ipc.CoreIpcService
import io.concordsurge.shared.ipc.ICoreService
import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.SettingsState
import io.concordsurge.shared.model.SharedJson
import io.concordsurge.shared.model.SubscriptionAutoUpdateConfig
import io.concordsurge.shared.model.SubscriptionAutoUpdateMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Periodic `WorkManager` worker running in the **main app process** that delegates background
 * subscription updates to `:core` over [ICoreService] (`CoreIpcService`).
 *
 * Strictly never calls `CoreRuntime.attachContext()` or writes profile/settings files from the
 * main process; all disk writes and runtime reloads execute single-point inside `:core`.
 */
class SubscriptionAutoUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = executeAutoUpdateWork(
        runAttemptCount = runAttemptCount,
        withCoreService = { block -> bindAndInvokeCoreService(applicationContext, block) },
        cancelSchedule = { SubscriptionScheduleManager.cancel(applicationContext) },
    )

    companion object {
        private const val TAG = "SubAutoUpdateWorker"
        internal const val MAX_RETRY_ATTEMPTS = 2
        private const val BIND_TIMEOUT_MS = 10_000L
        internal const val RETRYABLE_FAILURE = "RETRYABLE_FAILURE"

        internal suspend fun executeAutoUpdateWork(
            runAttemptCount: Int,
            withCoreService: suspend (suspend (ICoreService) -> ListenableWorker.Result) -> ListenableWorker.Result?,
            cancelSchedule: () -> Unit,
        ): ListenableWorker.Result {
            return try {
                val boundResult = withCoreService { service ->
                    val settingsRaw = withContext(Dispatchers.IO) { service.settingsJson.orEmpty() }
                    val cfg: SubscriptionAutoUpdateConfig? = runCatching {
                        SharedJson.codec.decodeFromString<SettingsState>(settingsRaw)
                            .settings
                            .subscriptionAutoUpdate
                    }.getOrNull()
                    if (cfg != null && (!cfg.enabled || cfg.mode == SubscriptionAutoUpdateMode.OFF)) {
                        cancelSchedule()
                        return@withCoreService ListenableWorker.Result.success()
                    }
                    val outcomeRaw = withContext(Dispatchers.IO) {
                        service.runAutoSubscriptionUpdatesJson(false).orEmpty()
                    }
                    val outcome = runCatching {
                        SharedJson.codec.decodeFromString<OperationResult>(outcomeRaw)
                    }.getOrElse {
                        OperationResult(ok = false, message = "decode failed", data = RETRYABLE_FAILURE)
                    }
                    if (!outcome.ok && outcome.data == RETRYABLE_FAILURE && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                        ListenableWorker.Result.retry()
                    } else {
                        ListenableWorker.Result.success()
                    }
                }
                boundResult ?: if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                    ListenableWorker.Result.retry()
                } else {
                    ListenableWorker.Result.success()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "SubscriptionAutoUpdateWorker failed: ${t.message}", t)
                if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                    ListenableWorker.Result.retry()
                } else {
                    ListenableWorker.Result.success()
                }
            }
        }

        private suspend fun <T> bindAndInvokeCoreService(
            context: Context,
            block: suspend (ICoreService) -> T,
        ): T? {
            val appCtx = context.applicationContext
            val connected = CompletableDeferred<ICoreService?>()
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    connected.complete(ICoreService.Stub.asInterface(binder))
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    connected.complete(null)
                }

                override fun onBindingDied(name: ComponentName?) {
                    connected.complete(null)
                }

                override fun onNullBinding(name: ComponentName?) {
                    connected.complete(null)
                }
            }
            val intent = Intent(appCtx, CoreIpcService::class.java)
            val bound = runCatching {
                appCtx.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!bound) return null
            return try {
                val svc = withTimeoutOrNull(BIND_TIMEOUT_MS) { connected.await() } ?: return null
                block(svc)
            } finally {
                runCatching { appCtx.unbindService(conn) }
            }
        }
    }
}
