package io.concordsurge.core.runtime

import io.concordsurge.shared.model.TailscaleLoginState
import io.concordsurge.shared.model.TailscalePeer
import io.concordsurge.shared.model.TailscalePingResult
import io.concordsurge.shared.model.TailscaleState
import io.concordsurge.shared.model.TailscaleStatus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Parses Concord's `mesh.status`, `mesh.watch`, and `mesh.ping` JSON-RPC replies. */
object MeshStatusParser {

    fun parseStatus(
        obj: JsonObject,
        enabled: Boolean,
        effectiveInboundTcpPorts: List<Int> = emptyList(),
        effectiveInboundUdpPorts: List<Int> = emptyList(),
        controllerExposed: Boolean = false,
        goMemoryBytes: Long? = null,
    ): TailscaleStatus {
        val state = TailscaleState.fromWire(obj.str("state"))
        val loginObj = obj["login"] as? JsonObject
        val loginStateStr = loginObj?.str("state")?.lowercase()
        val loginState = when (loginStateStr) {
            "fetching" -> TailscaleLoginState.FETCHING
            "ready" -> TailscaleLoginState.READY
            "failed" -> TailscaleLoginState.FAILED
            else -> TailscaleLoginState.IDLE
        }
        val loginUrl = if (loginState == TailscaleLoginState.READY) loginObj?.str("url").orEmpty() else ""
        val loginError = if (loginState == TailscaleLoginState.FAILED) loginObj?.str("error").orEmpty() else ""

        val ownObj = obj["own"] as? JsonObject
        val peersArr = obj["peers"] as? JsonArray

        return TailscaleStatus(
            enabled = enabled,
            state = state,
            loginState = loginState,
            loginUrl = loginUrl,
            loginError = loginError,
            error = obj.str("error").orEmpty(),
            tailnetName = obj.str("name").orEmpty(),
            own = ownObj?.let(::parsePeer),
            exitNode = obj.str("exitNode").orEmpty(),
            peers = peersArr?.mapNotNull { (it as? JsonObject)?.let(::parsePeer) } ?: emptyList(),
            effectiveInboundTcpPorts = effectiveInboundTcpPorts,
            effectiveInboundUdpPorts = effectiveInboundUdpPorts,
            controllerExposed = controllerExposed,
            goMemoryBytes = goMemoryBytes,
        )
    }

    fun parsePeer(obj: JsonObject): TailscalePeer = TailscalePeer(
        id = obj.str("id").orEmpty(),
        name = obj.str("name").orEmpty(),
        dnsName = obj.str("dnsName").orEmpty(),
        addrs = obj.stringList("addrs"),
        os = obj.str("os").orEmpty(),
        online = obj.bool("online") ?: false,
        exitOption = obj.bool("exitOption") ?: false,
        lastSeenMs = obj.long("lastSeen") ?: 0L,
        keyExpiryMs = obj.long("keyExpiry") ?: 0L,
        routes = obj.stringList("routes"),
        rx = obj.long("rx") ?: 0L,
        tx = obj.long("tx") ?: 0L,
    )

    fun parsePing(addr: String, obj: JsonObject): TailscalePingResult = TailscalePingResult(
        ok = true,
        addr = addr,
        latencyUs = obj.long("latencyUs") ?: 0L,
        path = obj.str("path").orEmpty(),
        via = obj.str("via").orEmpty(),
    )

    private fun JsonObject.str(key: String): String? =
        this[key]?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }

    private fun JsonObject.bool(key: String): Boolean? =
        this[key]?.let { if (it is JsonNull) null else it.jsonPrimitive.booleanOrNull }

    private fun JsonObject.long(key: String): Long? =
        this[key]?.let { if (it is JsonNull) null else it.jsonPrimitive.longOrNull }

    private fun JsonObject.stringList(key: String): List<String> =
        (this[key] as? JsonArray)?.mapNotNull {
            if (it is JsonNull) null else it.jsonPrimitive.contentOrNull
        } ?: emptyList()
}
