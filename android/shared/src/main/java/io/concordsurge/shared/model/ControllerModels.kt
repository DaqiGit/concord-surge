package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

const val CONTROLLER_LOOPBACK_ADDRESS = "127.0.0.1"
const val CONTROLLER_ANY_ADDRESS = "0.0.0.0"
const val DEFAULT_CONTROLLER_PORT = 19091
const val MIN_CONTROLLER_PORT = 1024
const val MAX_CONTROLLER_PORT = 65535

fun formatControllerHostForUrl(host: String): String {
    val clean = host.trim()
    return if (':' in clean && !clean.startsWith("[")) "[$clean]" else clean
}

@Serializable
data class ControllerNetworkAddress(
    val address: String,
    val interfaceName: String = "",
    val kind: String = "other",
)

@Serializable
data class ControllerConfig(
    val enabled: Boolean = false,
    val bindAddress: String = CONTROLLER_LOOPBACK_ADDRESS,
    val port: Int = DEFAULT_CONTROLLER_PORT,
    val token: String = "",
    val keepAliveInBackground: Boolean = true,
    val requestExportEnabled: Boolean = false,
) {
    val isLan: Boolean
        get() = bindAddress == CONTROLLER_ANY_ADDRESS

    fun baseUrl(localIps: List<String>, preferredHost: String? = null): String {
        val host = when {
            !isLan -> CONTROLLER_LOOPBACK_ADDRESS
            !preferredHost.isNullOrBlank() -> formatControllerHostForUrl(preferredHost)
            else -> localIps.firstOrNull()?.let(::formatControllerHostForUrl) ?: CONTROLLER_LOOPBACK_ADDRESS
        }
        return "http://$host:$port"
    }
}

@Serializable
data class ControllerStatus(
    val running: Boolean = false,
    val bindAddress: String? = null,
    val port: Int? = null,
    val error: String? = null,
    val errorCode: String? = null,
    val localIps: List<String> = emptyList(),
    val localInterfaces: List<ControllerNetworkAddress> = emptyList(),
    val tailscaleIps: List<String> = emptyList(),
    val tailscaleState: String = "stopped",
    val tailscaleControllerExposed: Boolean = false,
    val exportInstanceId: String? = null,
    val exportBufferedCount: Int = 0,
    val exportBufferCapacity: Int = 4096,
    val exportLatestSeq: Long = 0L,
    val exportTotalServed: Long = 0L,
    val exportLastPollAtMs: Long = 0L,
    val exportActiveWaiters: Int = 0,
)

@Serializable
data class ControllerState(
    val config: ControllerConfig = ControllerConfig(),
    val status: ControllerStatus = ControllerStatus(),
)
