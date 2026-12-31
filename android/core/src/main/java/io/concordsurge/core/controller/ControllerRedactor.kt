package io.concordsurge.core.controller

import io.concordsurge.core.config.SafeYaml
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.snakeyaml.engine.v2.common.ScalarStyle
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Fail-closed secret redactor and reversible placeholder restorer for MCP / REST responses and
 * write-backs. Pure JVM (no Android Context dependency).
 *
 * Security invariants:
 * - Redaction failures ALWAYS throw `ControllerException(500, "redaction_failed", ...)` and NEVER
 *   fall back to returning raw unredacted text.
 * - Placeholder tokens use HMAC-SHA256 keyed with an ephemeral per-process 256-bit key so the same
 *   secret maps deterministically within a session without leaking plaintext.
 * - Write-backs containing unknown/forged placeholders or bare sentinel strings (`***`, `<redacted>`)
 *   over existing sensitive fields are rejected with `400 invalid_argument`.
 */
internal class ControllerRedactor(
    hmacKey: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) },
) {
    private val keyBytes = hmacKey.copyOf()

    private data class SpanReplacement(
        val start: Int,
        val end: Int,
        val replacement: String,
    )

    private data class SensitiveScalarHit(
        val key: String,
        val node: ScalarNode,
        val rawValue: String,
    )

    fun placeholderFor(secretValue: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        val digest = mac.doFinal(secretValue.toByteArray(Charsets.UTF_8))
        val hex12 = buildString(12) {
            for (i in 0 until 6) {
                append("%02x".format(digest[i]))
            }
        }
        return "$PLACEHOLDER_PREFIX$hex12$PLACEHOLDER_SUFFIX"
    }

    /**
     * Redacts sensitive scalar values in [yaml] while preserving comments, indentation, and
     * structure. Throws `ControllerException(500, "redaction_failed", ...)` if YAML cannot be
     * parsed or safely rewritten.
     */
    fun redactYaml(yaml: String): String {
        if (yaml.isBlank()) return yaml
        return try {
            val normalized = normalizeLineEndings(yaml)
            val root = SafeYaml.compose(normalized)
            if (root == null) {
                // Reject if raw text somehow embeds a PEM key despite empty YAML AST (e.g. inside comments).
                if (PEM_PRIVATE_KEY_REGEX.containsMatchIn(normalized)) {
                    throw redactionFailed("配置包含未受保护的私钥文本，已拒绝返回原文")
                }
                return normalized
            }
            val cpMap = buildCodePointToCharOffsets(normalized)
            val hits = mutableListOf<SensitiveScalarHit>()
            collectSensitiveScalars(root, path = emptyList(), enclosingKeys = emptySet(), out = hits)

            val replacements = hits.mapNotNull { hit ->
                val raw = hit.rawValue
                if (raw.isBlank() || PLACEHOLDER_EXACT_REGEX.matches(raw)) return@mapNotNull null
                val (start, end) = scalarSpan(normalized, cpMap, hit.node)
                SpanReplacement(start = start, end = end, replacement = placeholderFor(raw))
            }
            val redacted = applyReplacements(normalized, replacements)
            if (PEM_PRIVATE_KEY_REGEX.containsMatchIn(redacted)) {
                throw redactionFailed("配置仍残留私钥块，已拒绝返回原文")
            }
            redacted
        } catch (e: ControllerException) {
            throw e
        } catch (_: Throwable) {
            throw redactionFailed("配置无法安全解析以执行脱敏，已拒绝返回原文")
        }
    }

    /**
     * Restores known placeholders in [submittedContent] using sensitive values extracted from
     * [originalYaml], and rejects unknown/forged placeholders or bare `***` / `<redacted>` values
     * that would clobber real secrets.
     */
    fun restoreYamlForWrite(
        originalYaml: String,
        submittedContent: String,
        section: String,
    ): String {
        if (submittedContent.isBlank()) return submittedContent

        val normalizedSubmitted = normalizeLineEndings(submittedContent)
        val hasPlaceholderSyntax = PLACEHOLDER_ANY_REGEX.containsMatchIn(normalizedSubmitted)

        // Extract secrets from original YAML (both full profile and target section).
        val normalizedOriginal = normalizeLineEndings(originalYaml)
        val originalHits = mutableListOf<SensitiveScalarHit>()
        runCatching {
            SafeYaml.compose(normalizedOriginal)?.let { root ->
                collectSensitiveScalars(root, path = emptyList(), enclosingKeys = emptySet(), out = originalHits)
            }
        }
        val secretByPlaceholder = LinkedHashMap<String, String>(originalHits.size)
        val realSecretKeys = HashSet<String>(originalHits.size)
        for (hit in originalHits) {
            val raw = hit.rawValue
            if (raw.isNotBlank() && !PLACEHOLDER_EXACT_REGEX.matches(raw)) {
                secretByPlaceholder[placeholderFor(raw)] = raw
                if (!isBareRedactionSentinel(raw)) {
                    realSecretKeys += hit.key.lowercase()
                }
            }
        }

        // Also inspect target section specifically for sensitive keys when section != ALL.
        if (!section.equals("ALL", ignoreCase = true)) {
            val (_, originalSectionText) = ProfileSections.extractFullSection(normalizedOriginal, section)
            if (originalSectionText.isNotBlank()) {
                val secHits = mutableListOf<SensitiveScalarHit>()
                runCatching {
                    SafeYaml.compose(originalSectionText)?.let { root ->
                        collectSensitiveScalars(root, path = emptyList(), enclosingKeys = emptySet(), out = secHits)
                    }
                }
                for (hit in secHits) {
                    val raw = hit.rawValue
                    if (raw.isNotBlank() && !PLACEHOLDER_EXACT_REGEX.matches(raw)) {
                        secretByPlaceholder[placeholderFor(raw)] = raw
                        if (!isBareRedactionSentinel(raw)) {
                            realSecretKeys += hit.key.lowercase()
                        }
                    }
                }
            }
        }

        val submittedRoot = try {
            SafeYaml.compose(normalizedSubmitted)
        } catch (e: Exception) {
            if (hasPlaceholderSyntax) {
                throw invalidArgument("包含脱敏占位符的配置段 YAML 语法无效，已拒绝写入")
            }
            // Let downstream ProfileSections / CoreRuntime validation report standard YAML errors.
            return submittedContent
        }

        if (submittedRoot == null) {
            if (hasPlaceholderSyntax) {
                throw invalidArgument("包含无法还原的脱敏占位符，已拒绝写入以避免覆盖真实密钥")
            }
            return submittedContent
        }

        val cpMap = buildCodePointToCharOffsets(normalizedSubmitted)
        val replacements = mutableListOf<SpanReplacement>()

        // 1. Check every scalar in submitted AST for placeholder restoration.
        val allScalars = mutableListOf<ScalarNode>()
        collectAllScalars(submittedRoot, allScalars)
        for (scalar in allScalars) {
            val value = scalar.value
            if (PLACEHOLDER_EXACT_REGEX.matches(value)) {
                val original = secretByPlaceholder[value]
                    ?: throw invalidArgument("包含无法还原的脱敏占位符，已拒绝写入以避免覆盖真实密钥")
                val (start, end) = scalarSpan(normalizedSubmitted, cpMap, scalar)
                replacements += SpanReplacement(start, end, formatRestoredYamlScalar(original))
            } else if (PLACEHOLDER_ANY_REGEX.containsMatchIn(value)) {
                val restoredText = PLACEHOLDER_ANY_REGEX.replace(value) { match ->
                    secretByPlaceholder[match.value]
                        ?: throw invalidArgument("包含无法还原的脱敏占位符，已拒绝写入以避免覆盖真实密钥")
                }
                val (start, end) = scalarSpan(normalizedSubmitted, cpMap, scalar)
                replacements += SpanReplacement(start, end, formatRestoredYamlScalar(restoredText))
            }
        }

        // 2. Reject bare fake redaction sentinels (`***`, `<redacted>`, etc.) on sensitive fields
        //    that previously held real secrets.
        val submittedSensitive = mutableListOf<SensitiveScalarHit>()
        collectSensitiveScalars(submittedRoot, path = emptyList(), enclosingKeys = emptySet(), out = submittedSensitive)
        for (hit in submittedSensitive) {
            if (isBareRedactionSentinel(hit.rawValue) && hit.key.lowercase() in realSecretKeys) {
                throw invalidArgument("检测到敏感字段被改写为脱敏占位文本（如 *** 或 <redacted>），已拒绝写入以避免覆盖真实密钥")
            }
        }

        val restored = if (replacements.isEmpty()) {
            normalizedSubmitted
        } else {
            applyReplacements(normalizedSubmitted, replacements)
        }

        // 3. Defense in depth: no placeholder token may survive anywhere in the output.
        if (PLACEHOLDER_ANY_REGEX.containsMatchIn(restored)) {
            throw invalidArgument("包含无法还原的脱敏占位符，已拒绝写入以避免覆盖真实密钥")
        }
        return restored
    }

    /** Rejects any unknown/stale redaction placeholder in standalone YAML creation inputs (e.g. `add_profile`). */
    fun rejectUnknownPlaceholders(content: String) {
        if (PLACEHOLDER_ANY_REGEX.containsMatchIn(content)) {
            throw invalidArgument("包含无法还原的脱敏占位符，已拒绝写入")
        }
    }

    /**
     * Masks a subscription or module URL so only scheme and host remain (no userinfo, path tokens,
     * query parameters, or fragments). Fail-closed on malformed non-empty strings.
     */
    fun redactUrl(rawUrl: String): String {
        val clean = rawUrl.trim()
        if (clean.isEmpty()) return ""
        return try {
            val schemeIdx = clean.indexOf("://")
            if (schemeIdx <= 0) return REDACTED_LITERAL
            val scheme = clean.substring(0, schemeIdx).lowercase()
            if (scheme !in setOf("http", "https")) return REDACTED_LITERAL
            val rest = clean.substring(schemeIdx + 3)
            val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
            val hostPort = authority.substringAfterLast('@').trim()
            if (hostPort.isEmpty()) return REDACTED_LITERAL
            val hasExtra = rest.length > authority.length || '@' in authority
            if (hasExtra) "$scheme://$hostPort/$REDACTED_LITERAL" else "$scheme://$hostPort"
        } catch (_: Throwable) {
            throw redactionFailed("URL 脱敏失败，已拒绝返回原文")
        }
    }

    /**
     * Redacts sensitive query parameters and userinfo in a captured HTTP URL while keeping host and
     * path readable for debugging.
     */
    fun redactHttpUrl(rawUrl: String): String {
        val clean = rawUrl.trim()
        if (clean.isEmpty()) return ""
        return try {
            var working = clean
            // Strip embedded userinfo `scheme://user:pass@host` -> `scheme://<redacted>@host`
            val schemeIdx = working.indexOf("://")
            if (schemeIdx > 0) {
                val afterScheme = working.substring(schemeIdx + 3)
                val pathStart = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
                    .let { if (it < 0) afterScheme.length else it }
                val authority = afterScheme.substring(0, pathStart)
                if ('@' in authority) {
                    val hostPort = authority.substringAfterLast('@')
                    working = working.substring(0, schemeIdx + 3) +
                        "$REDACTED_LITERAL@$hostPort" +
                        afterScheme.substring(pathStart)
                }
            }
            val qIdx = working.indexOf('?')
            if (qIdx < 0) return working
            val fragIdx = working.indexOf('#', startIndex = qIdx + 1)
            val queryPart = if (fragIdx >= 0) working.substring(qIdx + 1, fragIdx) else working.substring(qIdx + 1)
            val fragPart = if (fragIdx >= 0) working.substring(fragIdx) else ""
            if (queryPart.isEmpty()) return working
            val redactedQuery = queryPart.split('&').joinToString("&") { pair ->
                val eq = pair.indexOf('=')
                if (eq <= 0) {
                    pair
                } else {
                    val name = pair.substring(0, eq)
                    if (isSensitiveQueryParam(name)) "$name=$REDACTED_LITERAL" else pair
                }
            }
            working.substring(0, qIdx + 1) + redactedQuery + fragPart
        } catch (_: Throwable) {
            throw redactionFailed("抓包 URL 脱敏失败，已拒绝返回原文")
        }
    }

    /**
     * Redacts authentication headers (`Authorization`, `Proxy-Authorization`, `Cookie`, `Set-Cookie`,
     * `X-Api-Key`, `X-Auth-Token`, `X-Key`) and sensitive URL query params in a `get_mitm_exchange`
     * response object. Fail-closed on any unexpected error.
     */
    fun redactMitmExchange(exchange: JsonObject): JsonObject = try {
        redactMitmObjectRecursive(exchange)
    } catch (e: ControllerException) {
        throw e
    } catch (_: Throwable) {
        throw redactionFailed("抓包详情脱敏失败，已拒绝返回原文")
    }

    /** Redacts sensitive URL query params in a `list_mitm_exchanges` response payload. Fail-closed. */
    fun redactMitmExchanges(payload: JsonElement): JsonElement = try {
        when (payload) {
            is JsonObject -> redactMitmObjectRecursive(payload)
            is JsonArray -> JsonArray(payload.map(::redactMitmExchanges))
            else -> payload
        }
    } catch (e: ControllerException) {
        throw e
    } catch (_: Throwable) {
        throw redactionFailed("抓包列表脱敏失败，已拒绝返回原文")
    }

    private fun redactMitmObjectRecursive(obj: JsonObject): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(obj.size)
        for ((key, value) in obj.entries) {
            val lower = key.lowercase()
            out[key] = when {
                lower in HEADER_MAP_KEYS && value is JsonObject -> redactHeaderMap(value)
                lower in URL_FIELD_KEYS && value is JsonPrimitive && value.isString ->
                    JsonPrimitive(redactHttpUrl(value.content))
                value is JsonObject -> redactMitmObjectRecursive(value)
                value is JsonArray -> JsonArray(
                    value.map { item -> if (item is JsonObject) redactMitmObjectRecursive(item) else item },
                )
                else -> value
            }
        }
        return JsonObject(out)
    }

    private fun redactHeaderMap(headers: JsonObject): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(headers.size)
        for ((name, value) in headers.entries) {
            out[name] = if (isSensitiveHeaderName(name)) {
                when (value) {
                    is JsonArray -> JsonArray(value.map { JsonPrimitive(REDACTED_LITERAL) })
                    else -> JsonPrimitive(REDACTED_LITERAL)
                }
            } else {
                value
            }
        }
        return JsonObject(out)
    }

    private fun collectSensitiveScalars(
        node: Node,
        path: List<String>,
        enclosingKeys: Set<String>,
        out: MutableList<SensitiveScalarHit>,
    ) {
        when (node) {
            is MappingNode -> {
                val keysInMap = node.value.mapNotNull { (it.keyNode as? ScalarNode)?.value?.lowercase() }.toSet()
                for (tuple in node.value) {
                    val keyScalar = tuple.keyNode as? ScalarNode ?: continue
                    val keyName = keyScalar.value
                    val keyLower = keyName.lowercase()
                    val nextPath = path + keyLower
                    val valNode = tuple.valueNode
                    when (valNode) {
                        is ScalarNode -> {
                            if (isSensitiveYamlScalar(keyLower, valNode.value, path, keysInMap)) {
                                out += SensitiveScalarHit(key = keyLower, node = valNode, rawValue = valNode.value)
                            }
                        }
                        is SequenceNode -> {
                            val redactSequenceItems =
                                keyLower == "authentication" ||
                                    (isInsideHeaders(path) && isSensitiveHeaderName(keyLower))
                            for (item in valNode.value) {
                                if (item is ScalarNode) {
                                    if (redactSequenceItems || isEmbeddedPrivateKey(item.value)) {
                                        out += SensitiveScalarHit(key = keyLower, node = item, rawValue = item.value)
                                    }
                                } else {
                                    collectSensitiveScalars(item, nextPath, keysInMap, out)
                                }
                            }
                        }
                        else -> collectSensitiveScalars(valNode, nextPath, keysInMap, out)
                    }
                }
            }
            is SequenceNode -> {
                for (item in node.value) {
                    if (item is ScalarNode && isEmbeddedPrivateKey(item.value)) {
                        out += SensitiveScalarHit(key = path.lastOrNull().orEmpty(), node = item, rawValue = item.value)
                    } else {
                        collectSensitiveScalars(item, path, enclosingKeys, out)
                    }
                }
            }
            is ScalarNode -> {
                if (isEmbeddedPrivateKey(node.value)) {
                    out += SensitiveScalarHit(key = path.lastOrNull().orEmpty(), node = node, rawValue = node.value)
                }
            }
        }
    }

    private fun collectAllScalars(node: Node, out: MutableList<ScalarNode>) {
        when (node) {
            is ScalarNode -> out += node
            is SequenceNode -> node.value.forEach { collectAllScalars(it, out) }
            is MappingNode -> node.value.forEach { tuple ->
                collectAllScalars(tuple.valueNode, out)
            }
        }
    }

    private fun isSensitiveYamlScalar(
        keyLower: String,
        value: String,
        parentPath: List<String>,
        siblingKeys: Set<String>,
    ): Boolean {
        if (value.isBlank()) return false
        if (isEmbeddedPrivateKey(value)) return true
        if (keyLower in SENSITIVE_YAML_KEYS) return true
        if (keyLower in PEM_CERT_OR_KEY_FIELDS && "private key" in value.lowercase()) return true
        if (isInsideHeaders(parentPath) && isSensitiveHeaderName(keyLower)) return true
        if (keyLower == "username") {
            val inProxyContext = parentPath.any { it in PROXY_AUTH_ANCESTORS } ||
                "password" in siblingKeys ||
                ("server" in siblingKeys && "type" in siblingKeys)
            if (inProxyContext) return true
        }
        if (keyLower == "url") {
            if (parentPath.any { it in PROVIDER_ANCESTORS }) return true
            if (urlHasCredentialsOrSensitiveQuery(value)) return true
        }
        return false
    }

    private fun isInsideHeaders(path: List<String>): Boolean =
        path.any { it == "headers" }

    private fun isEmbeddedPrivateKey(value: String): Boolean =
        PEM_PRIVATE_KEY_REGEX.containsMatchIn(value)

    private fun urlHasCredentialsOrSensitiveQuery(value: String): Boolean {
        val schemeIdx = value.indexOf("://")
        if (schemeIdx <= 0) return false
        val after = value.substring(schemeIdx + 3)
        val authority = after.takeWhile { it != '/' && it != '?' && it != '#' }
        if ('@' in authority) return true
        val qIdx = after.indexOf('?')
        if (qIdx < 0) return false
        val query = after.substring(qIdx + 1).substringBefore('#')
        return query.split('&').any { pair ->
            val eq = pair.indexOf('=')
            eq > 0 && isSensitiveQueryParam(pair.substring(0, eq))
        }
    }

    private fun scalarSpan(text: String, cpToChar: IntArray, node: ScalarNode): Pair<Int, Int> {
        val startCp = node.startMark.orElseThrow { IllegalStateException("missing startMark") }.index
        val endCp = node.endMark.orElseThrow { IllegalStateException("missing endMark") }.index
        if (startCp < 0 || endCp < startCp || endCp >= cpToChar.size) {
            throw IllegalStateException("invalid mark range $startCp..$endCp")
        }
        val startChar = cpToChar[startCp]
        var endChar = cpToChar[endCp]
        if (node.scalarStyle == ScalarStyle.LITERAL || node.scalarStyle == ScalarStyle.FOLDED) {
            while (endChar > startChar && text[endChar - 1] == '\n') {
                endChar--
            }
        }
        return startChar to endChar
    }

    private fun applyReplacements(text: String, replacements: List<SpanReplacement>): String {
        if (replacements.isEmpty()) return text
        val sorted = replacements.sortedByDescending { it.start }
        var prevStart = Int.MAX_VALUE
        for (rep in sorted) {
            if (rep.start < 0 || rep.end < rep.start || rep.end > text.length || rep.end > prevStart) {
                throw IllegalStateException("overlapping or out-of-bounds span")
            }
            prevStart = rep.start
        }
        val sb = StringBuilder(text)
        for (rep in sorted) {
            sb.replace(rep.start, rep.end, rep.replacement)
        }
        return sb.toString()
    }

    private fun buildCodePointToCharOffsets(text: String): IntArray {
        val cpCount = text.codePointCount(0, text.length)
        val map = IntArray(cpCount + 1)
        var cpIdx = 0
        var charIdx = 0
        while (charIdx < text.length) {
            map[cpIdx++] = charIdx
            charIdx += Character.charCount(text.codePointAt(charIdx))
        }
        map[cpIdx] = text.length
        return map
    }

    private fun normalizeLineEndings(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n')

    private fun redactionFailed(message: String): ControllerException =
        ControllerException(500, "redaction_failed", message)

    companion object {
        const val PLACEHOLDER_PREFIX = "__CONCORD_REDACTED_"
        const val PLACEHOLDER_SUFFIX = "__"
        const val REDACTED_LITERAL = "<redacted>"

        val PLACEHOLDER_EXACT_REGEX = Regex("""^__CONCORD_REDACTED_[0-9a-fA-F]{12}__$""")
        val PLACEHOLDER_ANY_REGEX = Regex("""__CONCORD_REDACTED_[0-9A-Za-z_-]+__""")

        private val PEM_PRIVATE_KEY_REGEX =
            Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----""", RegexOption.IGNORE_CASE)

        private val SENSITIVE_YAML_KEYS = setOf(
            "password",
            "uuid",
            "psk",
            "private-key",
            "private_key",
            "public-key",
            "public_key",
            "short-id",
            "short_id",
            "auth",
            "auth-str",
            "auth_str",
            "token",
            "secret",
            "passphrase",
            "obfs-password",
            "obfs_password",
            "ca-key",
            "ca_key",
            "ca-p12",
            "ca_p12",
            "ca-passphrase",
            "ca_passphrase",
        )

        private val PEM_CERT_OR_KEY_FIELDS = setOf("ca-pem", "ca_pem")

        private val PROXY_AUTH_ANCESTORS = setOf(
            "proxies",
            "proxy-providers",
            "listeners",
            "inbounds",
            "authentication",
        )

        private val PROVIDER_ANCESTORS = setOf("proxy-providers", "rule-providers")

        private val SENSITIVE_HEADER_NAMES = setOf(
            "authorization",
            "proxy-authorization",
            "cookie",
            "set-cookie",
            "x-api-key",
            "x-auth-token",
            "x-key",
        )

        private val HEADER_MAP_KEYS = setOf(
            "requestheaders",
            "responseheaders",
            "request_headers",
            "response_headers",
        )

        private val URL_FIELD_KEYS = setOf(
            "url",
            "originalurl",
            "original_url",
        )

        private val SENSITIVE_QUERY_PARAMS = setOf(
            "token",
            "access_token",
            "auth",
            "key",
            "api_key",
            "apikey",
            "password",
            "passwd",
            "secret",
            "sig",
            "signature",
        )

        private val BARE_REDACTION_SENTINELS = setOf(
            "***",
            "****",
            "*****",
            "******",
            "<redacted>",
            "[redacted]",
            "redacted",
        )

        private val YAML_RESERVED_WORDS = setOf(
            "true",
            "false",
            "null",
            "~",
            "yes",
            "no",
            "on",
            "off",
        )

        private val YAML_NUMBER_LIKE = Regex("""^[+-]?(\d+(\.\d+)?([eE][+-]?\d+)?|0x[0-9a-fA-F]+|0o[0-7]+)$""")

        fun isSensitiveHeaderName(name: String): Boolean =
            name.trim().lowercase() in SENSITIVE_HEADER_NAMES

        fun isSensitiveQueryParam(name: String): Boolean =
            name.trim().lowercase() in SENSITIVE_QUERY_PARAMS

        fun isBareRedactionSentinel(value: String): Boolean =
            value.trim().lowercase() in BARE_REDACTION_SENTINELS

        /**
         * Formats a restored string as a valid YAML 1.2 scalar safe in both block and flow
         * mappings. Uses double-quoted escaping whenever newlines, special characters, or
         * numeric/boolean ambiguity exist.
         */
        internal fun formatRestoredYamlScalar(value: String): String {
            if (isSafePlainScalar(value)) return value
            return buildString(value.length + 2) {
                append('"')
                for (ch in value) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        else -> if (ch.code < 0x20 || ch.code == 0x7F) {
                            append("\\u%04x".format(ch.code))
                        } else {
                            append(ch)
                        }
                    }
                }
                append('"')
            }
        }

        private fun isSafePlainScalar(value: String): Boolean {
            if (value.isEmpty()) return false
            if (value.first().isWhitespace() || value.last().isWhitespace()) return false
            if (value.first() in charArrayOf('-', '?', ':', ',', '[', ']', '{', '}', '#', '&', '*', '!', '|', '>', '\'', '"', '%', '@', '`')) {
                return false
            }
            if (value.lowercase() in YAML_RESERVED_WORDS) return false
            if (YAML_NUMBER_LIKE.matches(value)) return false
            return value.none { ch ->
                ch.code < 0x20 || ch.code == 0x7F ||
                    ch in charArrayOf(':', '#', '{', '}', '[', ']', ',', '"', '\'', '\\', '\t', '\n', '\r')
            }
        }
    }
}
