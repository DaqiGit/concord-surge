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

/** What an app may read of Android's "always-on VPN", which refuses everybody else's request unasked. */
data class AlwaysOnVpn(
    /** Null when there is none, or when it could not be read: see [readable]. */
    val packageName: String? = null,
    val lockdown: Boolean = false,
    /** False where Android keeps the setting from apps. */
    val readable: Boolean = true,
)

enum class VpnConsentDenialKind {
    /** Another app is the always-on VPN. */
    ALWAYS_ON,

    /** The answer came back sooner than anybody could have read the question. */
    BLOCKED,

    /** The user saw the dialog and turned it down. */
    CANCELLED,
}

data class VpnConsentDenial(val kind: VpnConsentDenialKind, val title: String, val message: String)

/** Below this the consent dialog cannot have been read and answered by a person. */
const val VPN_CONSENT_MIN_ANSWER_MS = 500L

/**
 * Below this the answer may still be the system's: it has to start the process of the dialog first,
 * and one that then refuses without showing anything took 1.6 s on an overloaded emulator.
 */
const val VPN_CONSENT_CERTAIN_ANSWER_MS = 3_000L

/**
 * Tells why the system answered a consent request with "cancelled".
 *
 * @param elapsedMs from asking to the answer; null when that is not known.
 * @param labelOf the name of an installed app, or null.
 */
fun diagnoseVpnConsentDenial(
    alwaysOn: AlwaysOnVpn,
    ownPackage: String,
    elapsedMs: Long?,
    labelOf: (String) -> String? = { null },
): VpnConsentDenial {
    val holder = alwaysOn.packageName?.takeIf { it.isNotBlank() }
    if (holder != ownPackage && (holder != null || alwaysOn.lockdown)) {
        val label = holder?.let(labelOf)?.takeIf { it.isNotBlank() && it != holder }
        val who = when {
            holder == null -> "另一个 VPN 应用"
            label == null -> holder
            else -> "「$label」（$holder）"
        }
        return VpnConsentDenial(
            kind = VpnConsentDenialKind.ALWAYS_ON,
            title = "「始终开启的 VPN」被占用",
            message = "$who 开启了「始终开启的 VPN」，系统因此不会显示授权窗口，直接拒绝了请求。\n\n" +
                "请在系统 VPN 设置里关闭它的「始终开启的 VPN」，再回来重试。",
        )
    }
    if (elapsedMs != null && elapsedMs >= VPN_CONSENT_MIN_ANSWER_MS) {
        val certain = alwaysOn.readable || elapsedMs >= VPN_CONSENT_CERTAIN_ANSWER_MS
        return VpnConsentDenial(
            kind = VpnConsentDenialKind.CANCELLED,
            title = "已取消 VPN 授权",
            message = if (certain) "已取消 VPN 授权" else "已取消 VPN 授权。如果没有看到授权窗口，请在系统 VPN 设置里检查其他应用的「始终开启的 VPN」",
        )
    }
    val alwaysOnHint = if (alwaysOn.readable) {
        "其他 VPN 应用开启了「始终开启的 VPN」。"
    } else {
        "其他 VPN 应用开启了「始终开启的 VPN」。系统不允许应用读取这项设置，需要你在系统 VPN 设置里查看。"
    }
    return VpnConsentDenial(
        kind = VpnConsentDenialKind.BLOCKED,
        title = "系统没有完成 VPN 授权",
        message = "授权请求刚发出就被系统取消了，授权窗口可能没有显示。可能的原因：\n\n" +
            "• $alwaysOnHint\n" +
            "• 系统的权限管控拦截了窗口。小米等系统请在应用权限设置里允许「后台弹出界面」。\n\n" +
            "可以先重试一次。",
    )
}
