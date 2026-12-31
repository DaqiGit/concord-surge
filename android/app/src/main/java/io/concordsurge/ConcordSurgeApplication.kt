package io.concordsurge

import android.app.Application
import io.concordsurge.data.AppConcordScriptingHost
import io.concordsurge.scripting.host.ScriptingHostRegistry

/**
 * Registers the lightweight [AppConcordScriptingHost] on process creation so background
 * `ScriptWidgetProvider` and `ScriptWidgetWorker` refreshes always have Concord state
 * available even when [MainActivity] is not open.
 */
class ConcordSurgeApplication : Application() {

    lateinit var scriptingHost: AppConcordScriptingHost
        private set

    override fun onCreate() {
        super.onCreate()
        scriptingHost = AppConcordScriptingHost(this)
        ScriptingHostRegistry.register(scriptingHost)
    }
}
