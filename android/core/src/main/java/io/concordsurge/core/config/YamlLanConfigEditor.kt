package io.concordsurge.core.config

import io.concordsurge.shared.model.LanProxyConfig

/**
 * Lossless YAML editor for top-level LAN proxy sharing settings:
 * `allow-lan`, `bind-address`, and `authentication`.
 *
 * Preserves multi-account `authentication` lists without deleting secondary accounts, never
 * trims trailing spaces from passwords, and leaves the `authentication` YAML block completely
 * untouched when credentials were not modified.
 */
object YamlLanConfigEditor {

    private val ALLOWED_MUTATED_KEYS = setOf("allow-lan", "bind-address", "authentication")

    /**
     * Reads `allow-lan`, `bind-address`, `authentication` (first `user:pass` entry without
     * trimming password whitespace), and local proxy ports from [yaml].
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

    /** Returns the full raw `authentication` entries parsed from [yaml]. */
    fun readAuthenticationEntries(yaml: String): List<String> {
        val root = runCatching { LosslessYamlNodeEditor.parseRootMapReadOnly(yaml) }.getOrNull() ?: return emptyList()
        return parseAuthenticationEntries(root["authentication"])
    }

    /**
     * Losslessly updates `allow-lan`, `bind-address`, and `authentication` in [yaml], verifying
     * via [YamlEditGuard] that no unrelated sections or comments are damaged.
     *
     * - If `(username, password)` matches the existing primary account, the `authentication:` block
     *   is kept verbatim (including all secondary accounts and comments).
     * - If credentials are updated, only the primary account entry is updated/removed while all
     *   additional accounts in `authentication:` are preserved.
     */
    fun write(
        yaml: String,
        allowLan: Boolean,
        bindAddress: String = "*",
        username: String = "",
        password: String = "",
    ): String {
        val root = LosslessYamlNodeEditor.parseRootMapReadOnly(yaml)
        val cleanUser = username.trim()
        val rawPass = password
        if (cleanUser.isNotEmpty() || rawPass.isNotEmpty()) {
            require(cleanUser.isNotEmpty() && rawPass.isNotEmpty()) { "启用鉴权时用户名和密码均不能为空" }
            require(':' !in cleanUser) { "用户名不能包含冒号 (:)" }
        }
        val cleanBind = bindAddress.trim().ifEmpty { "*" }

        val existingEntries = parseAuthenticationEntries(root["authentication"])
        val (existingUser, existingPass) = parseFirstAuthentication(root["authentication"])
        val credentialsUnchanged = (cleanUser == existingUser && rawPass == existingPass)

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

        if (!credentialsUnchanged) {
            val nextEntries = mergePrimaryAccount(existingEntries, cleanUser, rawPass)
            updated = if (nextEntries.isNotEmpty()) {
                YamlBlocks.replaceTopLevel(
                    updated,
                    "authentication",
                    buildList(nextEntries.size + 1) {
                        add("authentication:")
                        nextEntries.forEach { add("  - ${quoteScalar(it)}") }
                    },
                )
            } else {
                YamlBlocks.removeTopLevel(updated, "authentication")
            }
        }

        return YamlEditGuard.verify(yaml, updated, ALLOWED_MUTATED_KEYS)
    }

    private fun mergePrimaryAccount(
        existingEntries: List<String>,
        newUser: String,
        newPass: String,
    ): List<String> {
        val firstValidIdx = existingEntries.indexOfFirst { parseCredentialLine(it) != null }
        val mutable = existingEntries.toMutableList()
        if (newUser.isNotEmpty()) {
            val replacement = "$newUser:$newPass"
            if (firstValidIdx >= 0) {
                mutable[firstValidIdx] = replacement
            } else {
                mutable.add(0, replacement)
            }
        } else if (firstValidIdx >= 0) {
            mutable.removeAt(firstValidIdx)
        }
        return mutable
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

    private fun parseAuthenticationEntries(raw: Any?): List<String> {
        val list = raw as? List<*> ?: return emptyList()
        return list.mapNotNull { item ->
            item?.toString()?.takeIf { it.isNotEmpty() }
        }
    }

    private fun parseFirstAuthentication(raw: Any?): Pair<String, String> {
        for (line in parseAuthenticationEntries(raw)) {
            val parsed = parseCredentialLine(line)
            if (parsed != null) return parsed
        }
        return "" to ""
    }

    private fun parseCredentialLine(rawLine: String): Pair<String, String>? {
        val colon = rawLine.indexOf(':')
        if (colon <= 0 || colon >= rawLine.length - 1) return null
        val user = rawLine.substring(0, colon)
        val pass = rawLine.substring(colon + 1)
        // Do NOT trim password: trailing or leading spaces in passwords are significant.
        if (user.isBlank() || pass.isEmpty()) return null
        return user to pass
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
