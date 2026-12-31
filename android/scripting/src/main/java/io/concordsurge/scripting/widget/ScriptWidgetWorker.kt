package io.concordsurge.scripting.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.concordsurge.scripting.host.ScriptingHostRegistry
import io.concordsurge.scripting.jni.ScriptExecutionEngine
import io.concordsurge.scripting.model.WidgetFamily
import io.concordsurge.scripting.storage.ScriptingPaths
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Ephemeral `WorkManager` worker that runs a script inside a short-lived QuickJS-NG sandbox,
 * renders the resulting [io.concordsurge.scripting.model.WidgetNode] to native `RemoteViews`,
 * and immediately releases all native memory when done.
 */
class ScriptWidgetWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    override suspend fun doWork(): Result {
        val appWidgetId = inputData.getInt(KEY_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            return Result.failure()
        }

        val appWidgetManager = AppWidgetManager.getInstance(applicationContext)
        val instanceStore = ScriptingPaths.widgetInstances(applicationContext)
        val repository = ScriptingPaths.repository(applicationContext)
        val renderer = RemoteViewsRenderer(applicationContext, ScriptingPaths.imageCache(applicationContext))

        val instance = instanceStore.get(appWidgetId)
        if (instance == null) {
            appWidgetManager.updateAppWidget(
                appWidgetId,
                renderer.renderStatusCard(
                    title = "Concord Script",
                    subtitle = "点击配置要运行的脚本小部件",
                    appWidgetId = appWidgetId,
                ),
            )
            return Result.success()
        }

        val script = repository.getScript(instance.scriptId)
        if (script == null || !script.enabled) {
            appWidgetManager.updateAppWidget(
                appWidgetId,
                renderer.renderStatusCard(
                    title = script?.name ?: "脚本不可用",
                    subtitle = if (script == null) "关联脚本已被删除" else "该脚本当前已停用",
                    appWidgetId = appWidgetId,
                    isError = script == null,
                ),
            )
            return Result.success()
        }

        val options = appWidgetManager.getAppWidgetOptions(appWidgetId)
        val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 240)
        val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120)
        val family = WidgetFamily.fromWidgetDp(minWidth, minHeight)

        val engine = ScriptExecutionEngine(
            context = applicationContext,
            repository = repository,
            concordHost = ScriptingHostRegistry.get(),
            onReloadAllWidgets = { ScriptWidgetProvider.reloadAllWidgets(applicationContext) },
        )

        val result = engine.runScriptById(
            scriptId = script.id,
            parameter = instance.parameter.ifBlank { script.defaultParameter },
            family = family,
            envOverrides = instance.envOverrides,
        )

        val tree = result.widgetTree
        if (result.ok && tree != null) {
            val rv = renderer.render(tree, appWidgetId)
            appWidgetManager.updateAppWidget(appWidgetId, rv)
            runCatching {
                instanceStore.updateLastRendered(appWidgetId, json.encodeToString(tree))
            }
            return Result.success()
        }

        val errorDetail = result.error ?: "脚本未调用 Widget.present() 或 \$done()"
        appWidgetManager.updateAppWidget(
            appWidgetId,
            renderer.renderStatusCard(
                title = script.name,
                subtitle = errorDetail,
                appWidgetId = appWidgetId,
                isError = !result.ok,
            ),
        )
        return Result.success()
    }

    companion object {
        const val KEY_WIDGET_ID = "app_widget_id"
    }
}
