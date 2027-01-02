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
import io.concordsurge.shared.model.SharedJson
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
 *
 * Never relies on `getSettingsJson()` (whose fallback default has `enabled = false`) to cancel
 * the schedule; cancels ONLY when `:core` explicitly returns [DISABLED_STATUS].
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
        internal const val DISABLED_STATUS = "AUTO_UPDATE_DISABLED"

        internal suspend fun executeAutoUpdateWork(
            runAttemptCount: Int,
            withCoreService: suspend (suspend (ICoreService) -> ListenableWorker.Result) -> ListenableWorker.Result?,
            cancelSchedule: suspend () -> kotlin.Result<Unit>,
        ): ListenableWorker.Result {
            return try {
                val boundResult = withCoreService { service ->
                    val outcomeRaw = withContext(Dispatchers.IO) {
                        service.runAutoSubscriptionUpdatesJson(false).orEmpty()
                    }
                    val outcome = runCatching {
                        SharedJson.codec.decodeFromString<OperationResult>(outcomeRaw)
                    }.getOrNull()
                    if (outcome == null) {
                        // Malformed IPC payload: keep schedule intact and retry.
                        return@withCoreService if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                            ListenableWorker.Result.retry()
                        } else {
                            ListenableWorker.Result.success()
                        }
                    }
                    if (outcome.ok && outcome.data == DISABLED_STATUS) {
                        // Only cancel WorkManager when :core explicitly confirms user disabled auto-update.
                        // Never swallow cancel failures: retry so the disabled job is reliably cancelled.
                        val cancelResult = cancelSchedule()
                        if (cancelResult.isFailure) {
                            runCatching {
                                Log.w(TAG, "Failed to cancel disabled auto-update schedule: ${cancelResult.exceptionOrNull()?.message}")
                            }
                            return@withCoreService if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                                ListenableWorker.Result.retry()
                            } else {
                                ListenableWorker.Result.success()
                            }
                        }
                        return@withCoreService ListenableWorker.Result.success()
                    }
                    if (!outcome.ok && runAttemptCount < MAX_RETRY_ATTEMPTS) {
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
                runCatching { Log.w(TAG, "SubscriptionAutoUpdateWorker failed: ${t.message}", t) }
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
