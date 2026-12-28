package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

/** A local address the engine was asked to serve. */
@Serializable
data class EngineListener(
    /** `mixed`, `http`, `socks`, `redir`, `tproxy`, `dns` or `listener`. */
    val service: String,
    val address: String,
    /** Only a profile's own `listeners:` entries have one. */
    val name: String = "",
)

/** A requested service that did not start, such as a port another app already holds. */
@Serializable
data class EngineFault(
    val service: String = "",
    val name: String = "",
    val address: String = "",
    val reason: String = "other",
    val message: String = "",
) {
    val title: String
        get() {
            val what = when (service) {
                "mixed" -> "混合代理端口"
                "http" -> "HTTP 代理端口"
                "socks" -> "SOCKS 代理端口"
                "redir" -> "Redir 端口"
                "tproxy" -> "TProxy 端口"
                "tun" -> "TUN"
                "dns" -> "DNS 监听"
                "mesh" -> "组网"
                "listener" -> if (name.isBlank()) "自定义监听" else "监听 $name"
                else -> service.ifBlank { "服务" }
            }
            return if (address.isBlank()) what else "$what $address"
        }

    val reasonText: String
        get() = when (reason) {
            "address_in_use" -> "端口已被其他应用占用"
            "address_not_available" -> "地址不可用"
            "permission_denied" -> "没有权限使用这个端口"
            else -> message.ifBlank { "启动失败" }
        }
}

@Serializable
data class EngineInfo(
    /** `created`, `initialized`, `configured`, `running` or `failed`. */
    val state: String = "",
    /** Why the engine is `failed`. */
    val failure: String = "",
    /** Those in service: empty while the engine is not running, and without the faulted ones. */
    val listeners: List<EngineListener> = emptyList(),
    val faults: List<EngineFault> = emptyList(),
) {
    val running: Boolean
        get() = state == "running"
}

@Serializable
data class ProviderItem(
    val name: String,
    val type: ProviderType,
    val vehicleType: String = "",
    val count: Int = 0,
    val path: String = "",
    /** Null while it has never loaded. */
    val updatedAtMs: Long? = null,
    val subscription: SubscriptionUsage? = null,
    val testUrl: String = "",
    val behavior: String = "",
    val format: String = "",
)

@Serializable
enum class ProviderType(val label: String) { PROXY("代理集"), RULE("规则集") }

@Serializable
data class ProviderListResult(
    val providers: List<ProviderItem> = emptyList(),
    val error: String? = null,
)

/** [OperationResult.data] of a refused local proxy start: the profile opens no port to serve. */
const val NO_LOCAL_PORT = "no_local_port"
const val SUGGESTED_LOCAL_PORT = 7890

const val VPN_CONSENT_DENIED_TITLE = "没有获得 VPN 授权"
const val VPN_CONSENT_DENIED_MESSAGE =
    "如果刚才没有出现授权窗口，通常是其他代理应用开启了「始终开启的 VPN」，系统因此直接拒绝了请求。\n\n" +
        "请在系统 VPN 设置里关闭那个应用的「始终开启的 VPN」，再回来启动。"
