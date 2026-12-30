package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

const val CONTROLLER_LOOPBACK_ADDRESS = "127.0.0.1"
const val CONTROLLER_ANY_ADDRESS = "0.0.0.0"
const val DEFAULT_CONTROLLER_PORT = 19091
const val MIN_CONTROLLER_PORT = 1024
const val MAX_CONTROLLER_PORT = 65535

@Serializable
data class ControllerConfig(
    val enabled: Boolean = false,
    val bindAddress: String = CONTROLLER_LOOPBACK_ADDRESS,
    val port: Int = DEFAULT_CONTROLLER_PORT,
    val token: String = "",
    val keepAliveInBackground: Boolean = true,
) {
    val isLan: Boolean
        get() = bindAddress == CONTROLLER_ANY_ADDRESS

    fun baseUrl(localIps: List<String>, preferredHost: String? = null): String {
        val host = when {
            !isLan -> CONTROLLER_LOOPBACK_ADDRESS
            !preferredHost.isNullOrBlank() -> formatHostForUrl(preferredHost)
            else -> localIps.firstOrNull()?.let(::formatHostForUrl) ?: CONTROLLER_LOOPBACK_ADDRESS
        }
        return "http://$host:$port"
    }

    private fun formatHostForUrl(host: String): String =
        if (':' in host && !host.startsWith("[")) "[$host]" else host
}

@Serializable
data class ControllerStatus(
    val running: Boolean = false,
    val bindAddress: String? = null,
    val port: Int? = null,
    val error: String? = null,
    val errorCode: String? = null,
    val localIps: List<String> = emptyList(),
    val tailscaleIps: List<String> = emptyList(),
    val tailscaleState: String = "stopped",
    val tailscaleControllerExposed: Boolean = false,
)

@Serializable
data class ControllerState(
    val config: ControllerConfig = ControllerConfig(),
    val status: ControllerStatus = ControllerStatus(),
)
