package io.concordsurge.scripting.widget

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Battery-friendly `WorkManager` scheduler for Concord Script Widgets (zero persistent services).
 *
 * Enforces a strict minimum periodic interval of [MIN_REFRESH_INTERVAL_MINUTES] (15 minutes),
 * honors Android Doze, applies exponential backoff, and optionally requires network connectivity.
 */
object ScriptScheduleManager {
    const val MIN_REFRESH_INTERVAL_MINUTES: Long = 15L
    const val MANUAL_ONLY_INTERVAL: Long = 0L

    val presetIntervalsMinutes: List<Long> = listOf(15L, 30L, 60L, 180L, 360L, MANUAL_ONLY_INTERVAL)

    /**
     * Clamp any positive interval to at least [MIN_REFRESH_INTERVAL_MINUTES].
     * Returns `0L` (manual-only) if `requestedMinutes <= 0`.
     */
    fun normalizeIntervalMinutes(requestedMinutes: Long): Long {
        if (requestedMinutes <= MANUAL_ONLY_INTERVAL) return MANUAL_ONLY_INTERVAL
        return requestedMinutes.coerceAtLeast(MIN_REFRESH_INTERVAL_MINUTES)
    }

    /**
     * Heuristic check to determine whether a script requires network connectivity.
     */
    fun scriptRequiresNetwork(source: String): Boolean =
        source.contains("fetch(") || source.contains("\$httpClient")

    fun periodicWorkName(appWidgetId: Int): String = "concord_script_widget_periodic_$appWidgetId"

    fun immediateWorkName(appWidgetId: Int): String = "concord_script_widget_now_$appWidgetId"

    fun schedulePeriodicRefresh(
        context: Context,
        appWidgetId: Int,
        requestedIntervalMinutes: Long,
        requiresNetwork: Boolean = false,
    ) {
        val wm = WorkManager.getInstance(context)
        val interval = normalizeIntervalMinutes(requestedIntervalMinutes)
        if (interval == MANUAL_ONLY_INTERVAL) {
            wm.cancelUniqueWork(periodicWorkName(appWidgetId))
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (requiresNetwork) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED)
            .build()

        val input = Data.Builder()
            .putInt(ScriptWidgetWorker.KEY_WIDGET_ID, appWidgetId)
            .build()

        val request = PeriodicWorkRequestBuilder<ScriptWidgetWorker>(interval, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setInputData(input)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()

        wm.enqueueUniquePeriodicWork(
            periodicWorkName(appWidgetId),
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    fun enqueueImmediateRefresh(context: Context, appWidgetId: Int) {
        val wm = WorkManager.getInstance(context)
        val input = Data.Builder()
            .putInt(ScriptWidgetWorker.KEY_WIDGET_ID, appWidgetId)
            .build()

        val request = OneTimeWorkRequestBuilder<ScriptWidgetWorker>()
            .setInputData(input)
            .build()

        wm.enqueueUniqueWork(
            immediateWorkName(appWidgetId),
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun cancelWidgetSchedule(context: Context, appWidgetId: Int) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(periodicWorkName(appWidgetId))
        wm.cancelUniqueWork(immediateWorkName(appWidgetId))
    }
}
