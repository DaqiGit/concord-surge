package io.concordsurge

import android.app.Application
import android.os.Build
import io.concordsurge.core.runtime.SubscriptionScheduleManager
import io.concordsurge.data.AppConcordScriptingHost
import io.concordsurge.scripting.host.ScriptingHostRegistry
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.SubscriptionAutoUpdateConfig
import java.io.File

internal fun isCoreProcessName(processName: String?): Boolean =
    processName?.trim()?.endsWith(":core") == true

internal fun parseCmdlineProcessName(cmdlineBytes: ByteArray): String? {
    val nullIdx = cmdlineBytes.indexOf(0)
    val length = if (nullIdx >= 0) nullIdx else cmdlineBytes.size
    if (length <= 0) return null
    return String(cmdlineBytes, 0, length, Charsets.UTF_8).trim().ifEmpty { null }
}

/**
 * Registers the lightweight [AppConcordScriptingHost] on main-process creation so background
 * `ScriptWidgetProvider` and `ScriptWidgetWorker` refreshes always have Concord state
 * available even when [MainActivity] is not open.
 *
 * Explicitly skips scripting initialization inside the `:core` process to preserve `:core`'s
 * strict minimal memory footprint.
 */
class ConcordSurgeApplication : Application() {

    @Volatile
    var scriptingHost: AppConcordScriptingHost? = null
        private set

    override fun onCreate() {
        super.onCreate()
        if (!isCoreProcessName(resolveCurrentProcessName())) {
            initMainProcessScriptingHost()
        }
    }

    private fun initMainProcessScriptingHost() {
        val host = AppConcordScriptingHost(this)
        scriptingHost = host
        ScriptingHostRegistry.register(host)
    }

    /** Schedules/cancels background subscription auto-updates strictly in the main app process. */
    suspend fun syncSubscriptionSchedule(
        config: SubscriptionAutoUpdateConfig,
        profiles: List<ProfileItem>,
    ): Result<Int?> {
        check(!isCoreProcessName(resolveCurrentProcessName())) {
            "WorkManager subscription scheduling must run in the main process, never :core"
        }
        return SubscriptionScheduleManager.syncSchedule(this, config, profiles)
    }

    private fun resolveCurrentProcessName(): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return getProcessName()
        }
        return runCatching {
            parseCmdlineProcessName(File("/proc/self/cmdline").readBytes())
        }.getOrNull()
    }
}
