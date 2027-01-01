package io.concordsurge.scripting.widget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Internal (`android:exported="false"`) broadcast receiver for widget click refreshes, launcher
 * pin confirmation callbacks, and package-upgrade rebinding.
 *
 * Kept separate from the exported [ScriptWidgetProvider] so third-party apps cannot forge
 * `ACTION_REFRESH_WIDGET` or `ACTION_PIN_CONFIRMED` broadcasts.
 */
class ScriptWidgetActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ScriptWidgetProvider.ACTION_REFRESH_WIDGET -> {
                val widgetId = intent.getIntExtra(
                    ScriptWidgetProvider.EXTRA_WIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID,
                )
                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    ScriptScheduleManager.enqueueImmediateRefresh(context, widgetId)
                }
            }

            ScriptWidgetProvider.ACTION_PIN_CONFIRMED -> {
                val widgetId = intent.getIntExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID,
                )
                val scriptId = intent.getStringExtra(ScriptWidgetProvider.EXTRA_SCRIPT_ID)
                val param = intent.getStringExtra(ScriptWidgetProvider.EXTRA_PARAMETER).orEmpty()
                val interval = intent.getLongExtra(ScriptWidgetProvider.EXTRA_INTERVAL_MINUTES, 30L)
                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID && !scriptId.isNullOrBlank()) {
                    ScriptWidgetProvider.bindAndScheduleWidget(context, widgetId, scriptId, param, interval)
                }
            }

            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // Re-render all existing desktop widgets after app upgrade so cached click
                // PendingIntents rebind to this internal receiver immediately.
                ScriptWidgetProvider.reloadAllWidgets(context)
            }
        }
    }
}
