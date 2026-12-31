package io.concordsurge.scripting.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import io.concordsurge.scripting.model.WidgetInstanceConfig
import io.concordsurge.scripting.storage.ScriptingPaths

/**
 * Native Android home screen [AppWidgetProvider] for Concord Surge scripts.
 *
 * Delegates all script execution to ephemeral [ScriptWidgetWorker] jobs via `WorkManager`
 * (zero persistent background services, zero WebViews).
 */
class ScriptWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_REFRESH_WIDGET -> {
                val widgetId = intent.getIntExtra(EXTRA_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    ScriptScheduleManager.enqueueImmediateRefresh(context, widgetId)
                }
            }
            ACTION_PIN_CONFIRMED -> {
                val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                val scriptId = intent.getStringExtra(EXTRA_SCRIPT_ID)
                val param = intent.getStringExtra(EXTRA_PARAMETER).orEmpty()
                val interval = intent.getLongExtra(EXTRA_INTERVAL_MINUTES, 30L)
                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID && !scriptId.isNullOrBlank()) {
                    bindAndScheduleWidget(context, widgetId, scriptId, param, interval)
                }
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            ScriptScheduleManager.enqueueImmediateRefresh(context, id)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        // Re-run script so Widget.family adapts to resized launcher bounds
        ScriptScheduleManager.enqueueImmediateRefresh(context, appWidgetId)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        val store = ScriptingPaths.widgetInstances(context)
        for (id in appWidgetIds) {
            store.remove(id)
            ScriptScheduleManager.cancelWidgetSchedule(context, id)
        }
    }

    companion object {
        const val ACTION_REFRESH_WIDGET = "io.concordsurge.scripting.ACTION_REFRESH_WIDGET"
        const val ACTION_PIN_CONFIRMED = "io.concordsurge.scripting.ACTION_PIN_CONFIRMED"
        const val EXTRA_WIDGET_ID = "widget_id"
        const val EXTRA_SCRIPT_ID = "script_id"
        const val EXTRA_PARAMETER = "parameter"
        const val EXTRA_INTERVAL_MINUTES = "interval_minutes"

        fun bindAndScheduleWidget(
            context: Context,
            appWidgetId: Int,
            scriptId: String,
            parameter: String,
            intervalMinutes: Long,
            envOverrides: Map<String, String> = emptyMap(),
        ) {
            val normalizedInterval = ScriptScheduleManager.normalizeIntervalMinutes(intervalMinutes)
            val store = ScriptingPaths.widgetInstances(context)
            store.put(
                WidgetInstanceConfig(
                    appWidgetId = appWidgetId,
                    scriptId = scriptId,
                    parameter = parameter,
                    envOverrides = envOverrides,
                    refreshIntervalMinutes = normalizedInterval,
                ),
            )
            val repo = ScriptingPaths.repository(context)
            val source = repo.readSource(scriptId)
            ScriptScheduleManager.schedulePeriodicRefresh(
                context = context,
                appWidgetId = appWidgetId,
                requestedIntervalMinutes = normalizedInterval,
                requiresNetwork = ScriptScheduleManager.scriptRequiresNetwork(source),
            )
            ScriptScheduleManager.enqueueImmediateRefresh(context, appWidgetId)
        }

        fun reloadAllWidgets(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, ScriptWidgetProvider::class.java))
            for (id in ids) {
                ScriptScheduleManager.enqueueImmediateRefresh(context, id)
            }
        }

        /**
         * Requests the Android launcher (API 26+) to pin a new Concord Script Widget
         * pre-bound to [scriptId]. Returns `false` if the launcher does not support pinning.
         */
        fun requestPinWidget(
            context: Context,
            scriptId: String,
            parameter: String = "",
            intervalMinutes: Long = 30L,
        ): Boolean {
            val mgr = AppWidgetManager.getInstance(context)
            if (!mgr.isRequestPinAppWidgetSupported) return false
            val provider = ComponentName(context, ScriptWidgetProvider::class.java)
            val callbackIntent = Intent(context, ScriptWidgetProvider::class.java).apply {
                action = ACTION_PIN_CONFIRMED
                putExtra(EXTRA_SCRIPT_ID, scriptId)
                putExtra(EXTRA_PARAMETER, parameter)
                putExtra(EXTRA_INTERVAL_MINUTES, intervalMinutes)
            }
            val successCallback = PendingIntent.getBroadcast(
                context,
                scriptId.hashCode(),
                callbackIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            return mgr.requestPinAppWidget(provider, null, successCallback)
        }
    }
}
