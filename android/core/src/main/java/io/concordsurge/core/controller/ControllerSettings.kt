package io.concordsurge.core.controller

import android.content.Context
import android.content.SharedPreferences
import io.concordsurge.shared.model.CONTROLLER_ANY_ADDRESS
import io.concordsurge.shared.model.CONTROLLER_LOOPBACK_ADDRESS
import io.concordsurge.shared.model.ControllerAccessMode
import io.concordsurge.shared.model.ControllerConfig
import io.concordsurge.shared.model.ControllerNetworkAddress
import io.concordsurge.shared.model.DEFAULT_CONTROLLER_PORT
import io.concordsurge.shared.model.MAX_CONTROLLER_PORT
import io.concordsurge.shared.model.MIN_CONTROLLER_PORT
import io.concordsurge.core.runtime.CoreRuntime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.SecureRandom

internal val CONTROLLER_PORTS = MIN_CONTROLLER_PORT..MAX_CONTROLLER_PORT

internal fun isControllerBindAddress(value: String): Boolean =
    value == CONTROLLER_LOOPBACK_ADDRESS || value == CONTROLLER_ANY_ADDRESS

internal fun generateControllerToken(random: SecureRandom = SecureRandom()): String =
    ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

/** Whether [addr] is in Tailscale's CGNAT IPv4 range `100.64.0.0/10` or ULA IPv6 `fd7a:115c:a1e0::/48`. */
internal fun isTailscaleIp(addr: InetAddress): Boolean = when (addr) {
    is Inet4Address -> {
        val b = addr.address
        b.size == 4 && (b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 64
    }
    is Inet6Address -> {
        val b = addr.address
        b.size == 16 &&
            (b[0].toInt() and 0xFF) == 0xFD &&
            (b[1].toInt() and 0xFF) == 0x7A &&
            (b[2].toInt() and 0xFF) == 0x11 &&
            (b[3].toInt() and 0xFF) == 0x5C &&
            (b[4].toInt() and 0xFF) == 0xA1 &&
            (b[5].toInt() and 0xFF) == 0xE0
    }
    else -> false
}

/**
 * Conservative Android interface classification: only unambiguous names are categorized,
 * anything uncertain falls back to `"other"` so we never mislabel an interface.
 */
internal fun classifyNetworkInterface(interfaceName: String): String {
    val name = interfaceName.trim().lowercase()
    return when {
        name.startsWith("wlan") || name.startsWith("swlan") || name.startsWith("wifi") -> "wifi"
        name.startsWith("eth") || name.startsWith("usb") || name.startsWith("rndis") -> "ethernet"
        name.startsWith("rmnet") || name.startsWith("v4-rmnet") || name.startsWith("ccmni") ||
            name.startsWith("wwan") || name.startsWith("pdp") -> "cellular"
        else -> "other"
    }
}

private fun interfaceKindPriority(kind: String): Int = when (kind) {
    "wifi" -> 0
    "ethernet" -> 1
    "other" -> 2
    "cellular" -> 3
    else -> 4
}

/** Candidate local IPv4 addresses with interface metadata, prioritizing Wi-Fi and Ethernet. */
internal fun localNetworkAddresses(): List<ControllerNetworkAddress> = runCatching {
    val seen = LinkedHashSet<String>()
    NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && !it.name.startsWith("tun") && !it.name.startsWith("tailscale") }
        .flatMap { iface ->
            val ifaceName = iface.name.orEmpty()
            val kind = classifyNetworkInterface(ifaceName)
            iface.inetAddresses.asSequence()
                .filterIsInstance<Inet4Address>()
                .filterNot { it.isLinkLocalAddress || isTailscaleIp(it) }
                .mapNotNull { addr ->
                    addr.hostAddress?.let { ip ->
                        ControllerNetworkAddress(
                            address = ip,
                            interfaceName = ifaceName,
                            kind = kind,
                        )
                    }
                }
        }
        .filter { seen.add(it.address) }
        .sortedWith(compareBy<ControllerNetworkAddress>({ interfaceKindPriority(it.kind) }, { it.interfaceName }, { it.address }))
        .toList()
}.getOrDefault(emptyList())

/** Where another device on the LAN can reach this one: tunnels lead back to Concord itself. */
internal fun localAddresses(): List<String> = localNetworkAddresses().map { it.address }

/**
 * Tailscale addresses assigned to this device, combining Concord's built-in `mesh.tailscale`
 * node addresses with any kernel/system Tailscale tunnel interface (`100.64.0.0/10` or
 * `fd7a:115c:a1e0::/48`). IPv4 addresses are listed before IPv6.
 */
internal fun tailscaleAddresses(): List<String> {
    val combined = LinkedHashSet<String>()
    CoreRuntime.tailscaleStatus.value.tailscaleIps
        .map { it.substringBefore('%').trim() }
        .filter { it.isNotEmpty() }
        .forEach(combined::add)
    runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .filter(::isTailscaleIp)
            .mapNotNull { it.hostAddress?.substringBefore('%') }
            .forEach(combined::add)
    }
    return combined.sortedBy { if (':' in it) 1 else 0 }
}

/**
 * Pure-JVM migration rule for [ControllerConfig.accessMode]:
 * - Explicit persisted value wins.
 * - Upgrades with remote controller already enabled keep [ControllerAccessMode.FULL_CONTROL].
 * - Fresh/disabled installs default safely to [ControllerAccessMode.READ_ONLY].
 */
internal fun resolveControllerAccessMode(
    storedRaw: String?,
    enabled: Boolean,
): ControllerAccessMode =
    ControllerAccessMode.fromWire(storedRaw)
        ?: if (enabled) ControllerAccessMode.FULL_CONTROL else ControllerAccessMode.READ_ONLY

internal fun resolveAccessModeAfterPatch(
    priorStoredRaw: String?,
    priorEnabled: Boolean,
    patchedMode: ControllerAccessMode?,
): ControllerAccessMode? = when {
    patchedMode != null -> patchedMode
    priorStoredRaw == null -> resolveControllerAccessMode(null, priorEnabled)
    else -> null
}

internal object ControllerSettings {
    private const val PREFERENCES = "concord_surge_mcp_controller"
    private const val ENABLED = "enabled"
    private const val BIND_ADDRESS = "bindAddress"
    private const val PORT = "port"
    private const val TOKEN = "token"
    private const val KEEP_ALIVE = "keepAliveInBackground"
    private const val ACCESS_MODE = "accessMode"
    private const val REDACT_SECRETS = "redactSecrets"
    private const val REQUEST_EXPORT_ENABLED = "requestExportEnabled"

    private fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    @Synchronized
    fun get(context: Context): ControllerConfig {
        val stored = preferences(context)
        val token = stored.getString(TOKEN, null)?.takeIf { it.isNotBlank() } ?: regenerateToken(context)
        val enabled = stored.getBoolean(ENABLED, false)
        val accessMode = resolveControllerAccessMode(stored.getString(ACCESS_MODE, null), enabled)
        return ControllerConfig(
            enabled = enabled,
            bindAddress = stored.getString(BIND_ADDRESS, null)?.takeIf(::isControllerBindAddress)
                ?: CONTROLLER_LOOPBACK_ADDRESS,
            port = stored.getInt(PORT, DEFAULT_CONTROLLER_PORT).takeIf { it in CONTROLLER_PORTS }
                ?: DEFAULT_CONTROLLER_PORT,
            token = token,
            keepAliveInBackground = stored.getBoolean(KEEP_ALIVE, true),
            accessMode = accessMode,
            redactSecrets = stored.getBoolean(REDACT_SECRETS, true),
            requestExportEnabled = stored.getBoolean(REQUEST_EXPORT_ENABLED, false),
        )
    }

    @Synchronized
    fun update(context: Context, patch: JsonObject): ControllerConfig {
        val bindAddress = (patch[BIND_ADDRESS] as? JsonPrimitive)?.contentOrNull
        require(bindAddress == null || isControllerBindAddress(bindAddress)) {
            "不支持的监听地址：$bindAddress"
        }
        val port = (patch[PORT] as? JsonPrimitive)?.intOrNull
        require(port == null || port in CONTROLLER_PORTS) {
            "端口必须在 $MIN_CONTROLLER_PORT–$MAX_CONTROLLER_PORT 之间"
        }
        val rawAccessMode = (patch[ACCESS_MODE] as? JsonPrimitive)?.contentOrNull
        val parsedAccessMode = if (rawAccessMode != null) {
            requireNotNull(ControllerAccessMode.fromWire(rawAccessMode)) {
                "不支持的访问权限：$rawAccessMode"
            }
        } else {
            null
        }
        val stored = preferences(context)
        val priorEnabled = stored.getBoolean(ENABLED, false)
        val priorStoredAccessMode = stored.getString(ACCESS_MODE, null)
        stored.edit().apply {
            (patch[ENABLED] as? JsonPrimitive)?.booleanOrNull?.let { putBoolean(ENABLED, it) }
            bindAddress?.let { putString(BIND_ADDRESS, it) }
            port?.let { putInt(PORT, it) }
            (patch[KEEP_ALIVE] as? JsonPrimitive)?.booleanOrNull?.let { putBoolean(KEEP_ALIVE, it) }
            resolveAccessModeAfterPatch(priorStoredAccessMode, priorEnabled, parsedAccessMode)?.let { mode ->
                putString(ACCESS_MODE, mode.wireValue)
            }
            (patch[REDACT_SECRETS] as? JsonPrimitive)?.booleanOrNull?.let { putBoolean(REDACT_SECRETS, it) }
            (patch[REQUEST_EXPORT_ENABLED] as? JsonPrimitive)?.booleanOrNull?.let { putBoolean(REQUEST_EXPORT_ENABLED, it) }
        }.commit()
        return get(context)
    }

    @Synchronized
    fun regenerateToken(context: Context): String = generateControllerToken().also { token ->
        preferences(context).edit().putString(TOKEN, token).commit()
    }
}
