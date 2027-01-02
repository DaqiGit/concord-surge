package io.concordsurge.core.config

import io.concordsurge.shared.model.LanProxyConfig

/**
 * Lossless YAML editor for top-level LAN proxy sharing settings:
 * `allow-lan`, `bind-address`, and `authentication`.
 */
object YamlLanConfigEditor {

    private val ALLOWED_MUTATED_KEYS = setOf("allow-lan", "bind-address", "authentication")

    /**
     * Reads `allow-lan`, `bind-address`, `authentication` (first `user:pass` entry), and local
     * proxy ports from [yaml]. Preserves parse errors cleanly when YAML is malformed.
     */
    fun read(yaml: String): LanProxyConfig {
        val root = try {
            LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        } catch (err: Throwable) {
            return LanProxyConfig(yamlParseError = err.message ?: "配置 YAML 解析失败")
        }
        val allowLan = parseBoolean(root["allow-lan"])
        val bindAddress = root["bind-address"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "*"
        val (username, password) = parseFirstAuthentication(root["authentication"])
        val mixedPort = parsePort(root["mixed-port"])
        val httpPort = parsePort(root["port"])
        val socksPort = parsePort(root["socks-port"])

        return LanProxyConfig(
            allowLan = allowLan,
            bindAddress = bindAddress,
            username = username,
            password = password,
            mixedPort = mixedPort,
            httpPort = httpPort,
            socksPort = socksPort,
        )
    }

    /**
     * Losslessly updates `allow-lan`, `bind-address`, and `authentication` in [yaml], verifying
     * via [YamlEditGuard] that no unrelated sections or comments are damaged.
     */
    fun write(
        yaml: String,
        allowLan: Boolean,
        bindAddress: String = "*",
        username: String = "",
        password: String = "",
    ): String {
        LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        val cleanUser = username.trim()
        val cleanPass = password
        if (cleanUser.isNotEmpty() || cleanPass.isNotEmpty()) {
            require(cleanUser.isNotEmpty() && cleanPass.isNotEmpty()) { "启用鉴权时用户名和密码均不能为空" }
            require(':' !in cleanUser) { "用户名不能包含冒号 (:)" }
        }
        val cleanBind = bindAddress.trim().ifEmpty { "*" }

        var updated = YamlBlocks.replaceTopLevel(yaml, "allow-lan", listOf("allow-lan: $allowLan"))
        updated = if (allowLan) {
            YamlBlocks.replaceTopLevel(updated, "bind-address", listOf("bind-address: ${quoteScalar(cleanBind)}"))
        } else {
            val hasBindAddress = YamlBlocks.findTopLevelKey(YamlBlocks.normalizeLines(updated), "bind-address") >= 0
            if (hasBindAddress && cleanBind.isNotEmpty()) {
                YamlBlocks.replaceTopLevel(updated, "bind-address", listOf("bind-address: ${quoteScalar(cleanBind)}"))
            } else {
                updated
            }
        }
        updated = if (cleanUser.isNotEmpty()) {
            val entry = "$cleanUser:$cleanPass"
            YamlBlocks.replaceTopLevel(
                updated,
                "authentication",
                listOf(
                    "authentication:",
                    "  - ${quoteScalar(entry)}",
                ),
            )
        } else {
            YamlBlocks.removeTopLevel(updated, "authentication")
        }

        return YamlEditGuard.verify(yaml, updated, ALLOWED_MUTATED_KEYS)
    }

    private fun parseBoolean(raw: Any?): Boolean = when (raw) {
        is Boolean -> raw
        else -> raw?.toString()?.trim().equals("true", ignoreCase = true)
    }

    private fun parsePort(raw: Any?): Int {
        val v = when (raw) {
            is Number -> raw.toInt()
            else -> raw?.toString()?.trim()?.toIntOrNull() ?: 0
        }
        return if (v in 1..65535) v else 0
    }

    private fun parseFirstAuthentication(raw: Any?): Pair<String, String> {
        val list = raw as? List<*> ?: return "" to ""
        for (item in list) {
            val line = item?.toString()?.trim() ?: continue
            val colon = line.indexOf(':')
            if (colon > 0 && colon < line.length - 1) {
                val user = line.substring(0, colon)
                val pass = line.substring(colon + 1)
                if (user.isNotBlank() && pass.isNotEmpty()) {
                    return user to pass
                }
            }
        }
        return "" to ""
    }

    private fun quoteScalar(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        return "\"$escaped\""
    }
}
