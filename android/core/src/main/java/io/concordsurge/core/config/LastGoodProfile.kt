package io.concordsurge.core.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The configuration that loaded last. Concord cannot supply it: an apply that fails replaces the
 * running configuration, and the one its `replay` source would use, with an empty default that
 * sends everything direct.
 */
@Serializable
data class LastGoodProfile(val profileId: String?, val name: String, val yaml: String) {

    fun save(file: File) {
        file.writeAtomically(Json.encodeToString(serializer(), this).toByteArray(Charsets.UTF_8))
    }

    companion object {
        /** Null when nothing usable is stored. */
        fun load(file: File): LastGoodProfile? = runCatching {
            Json.decodeFromString(serializer(), file.readText(Charsets.UTF_8))
        }.getOrNull()

        /** What to go back to after [failedYaml] did not load; retrying the same text is pointless. */
        fun fallbackFor(file: File, failedYaml: String): LastGoodProfile? =
            load(file)?.takeIf { it.yaml != failedYaml }
    }
}
