package io.concordsurge.scripting.host

import kotlinx.serialization.Serializable

@Serializable
data class ConcordPolicyGroupInfo(
    val name: String,
    val selected: String,
    val type: String = "select",
    val candidates: List<String> = emptyList(),
)

@Serializable
data class ConcordSnapshot(
    val isRunning: Boolean = false,
    val activeProfileName: String = "",
    val outboundMode: String = "rule",
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val uploadRateBps: Long = 0L,
    val downloadRateBps: Long = 0L,
    val policyGroups: List<ConcordPolicyGroupInfo> = emptyList(),
    val httpProxyHost: String? = null,
    val httpProxyPort: Int = 0,
)

/**
 * Pure decoupled host interface implemented by `:app` in Phase S2 so `:scripting`
 * never directly depends on `:core` or `:shared`.
 */
interface ConcordScriptingHost {
    fun getSnapshot(): ConcordSnapshot

    fun openAppUrl(url: String): Boolean = false
}

/**
 * Default fallback host used when `:scripting` runs standalone or before `:app` attaches.
 */
object DefaultConcordScriptingHost : ConcordScriptingHost {
    override fun getSnapshot(): ConcordSnapshot = ConcordSnapshot()
}

/**
 * Process-wide registry so background `AppWidgetProvider` and `WorkManager` workers
 * can query Concord status without holding Context or Activity references.
 */
object ScriptingHostRegistry {
    @Volatile
    private var host: ConcordScriptingHost = DefaultConcordScriptingHost

    fun register(provider: ConcordScriptingHost) {
        host = provider
    }

    fun get(): ConcordScriptingHost = host
}
