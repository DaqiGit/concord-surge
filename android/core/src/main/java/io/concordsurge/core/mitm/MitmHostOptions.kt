package io.concordsurge.core.mitm

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The MITM part of Concord's `options`.
 *
 * `config.patch` merges the general settings, but these two it replaces: a patch without
 * `mitmCapture` stops the capture, and one without `mitmTrustedCa` drops the trust check. They only
 * ever travel together.
 */
data class MitmHostOptions(val capture: Boolean, val trustedCa: String) {
    fun toJson(): JsonObject = buildJsonObject {
        put("mitmCapture", capture)
        put("mitmTrustedCa", trustedCa)
    }

    fun toPatch(): JsonObject = buildJsonObject { put("options", toJson()) }
}
