package io.concordsurge.scripting.net

import io.concordsurge.scripting.host.ConcordScriptingHost
import io.concordsurge.scripting.host.ScriptingHostRegistry
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.Locale

data class HttpResponseData(
    val status: Int,
    val statusText: String,
    val finalUrl: String,
    val headers: Map<String, String>,
    val bodyBytes: ByteArray,
    val usedProxy: Boolean,
) {
    val bodyText: String
        get() = bodyBytes.toString(Charsets.UTF_8)
}

class ScriptingHttpStatusException(
    val code: Int,
    override val message: String = "HTTP $code",
) : IOException(message)

/**
 * Unified pure-JVM proxy-aware HTTP client for `:scripting`.
 *
 * - Automatically routes through Concord's local loopback HTTP proxy when the engine/VPN is
 *   running (Android excludes Concord Surge itself from TUN, so direct GitHub access resets).
 * - Falls back to direct on transport-layer or proxy-level (407/502/503/504) errors, and adds
 *   an actionable hint when direct fails while no local proxy is active.
 * - Manually follows `301/302/303/307/308` redirects including `http <-> https` hops (max 10).
 * - Rewrites GitHub `blob` URLs to `raw.githubusercontent.com` automatically.
 */
object ScriptingHttpClient {
    const val DEFAULT_USER_AGENT = "ConcordSurge-Scripting/1.2"
    private const val MAX_REDIRECTS = 10
    private const val DEFAULT_CONNECT_TIMEOUT_MS = 12_000
    private const val DEFAULT_READ_TIMEOUT_MS = 20_000
    private const val DEFAULT_MAX_BYTES = 2 * 1024 * 1024

    private val GITHUB_BLOB_REGEX =
        Regex("""^https?://(?:www\.)?github\.com/([^/]+)/([^/]+)/blob/([^/]+)/(.+)$""", RegexOption.IGNORE_CASE)

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        val rewritten = GITHUB_BLOB_REGEX.matchEntire(trimmed)?.let { m ->
            val owner = m.groupValues[1]
            val repo = m.groupValues[2]
            val branch = m.groupValues[3]
            val path = m.groupValues[4]
            "https://raw.githubusercontent.com/$owner/$repo/$branch/$path"
        } ?: trimmed
        return encodeUrlIfNeeded(rewritten)
    }

    fun isLoopbackHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase(Locale.US)?.removePrefix("[")?.removeSuffix("]") ?: return false
        return h == "localhost" || h == "::1" || h == "0:0:0:0:0:0:0:1" || h == "127.0.0.1" || h.startsWith("127.")
    }

    fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        proxySpec: String = "auto",
        host: ConcordScriptingHost = ScriptingHostRegistry.get(),
        connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
        maxBytes: Int = DEFAULT_MAX_BYTES,
        throwOnNon2xx: Boolean = false,
    ): HttpResponseData {
        val normalized = normalizeUrl(url)
        val initial = URL(normalized)
        val scheme = initial.protocol.lowercase(Locale.US)
        require(scheme == "http" || scheme == "https") { "仅支持 http:// 或 https:// 链接" }

        val (candidates, proxyAvailable) = resolveProxyCandidates(proxySpec, host, initial.host)

        var firstError: Throwable? = null
        for (proxy in candidates) {
            try {
                return executeWithRedirects(
                    initialUrl = normalized,
                    initialMethod = method.uppercase(Locale.US),
                    headers = headers,
                    initialBody = body,
                    proxy = proxy,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                    maxBytes = maxBytes,
                    throwOnNon2xx = throwOnNon2xx,
                )
            } catch (err: ScriptingHttpStatusException) {
                if (firstError == null) firstError = err
                val retryableProxyError = proxy != null && (err.code == 407 || err.code in 502..504)
                if (!retryableProxyError) throw err
            } catch (err: IOException) {
                if (firstError == null) firstError = err
            }
        }

        val root = firstError ?: IOException("网络请求失败")
        throw wrapNoProxyHintIfNeeded(root, proxyAvailable, proxySpec, initial.host)
    }

    internal fun wrapNoProxyHintIfNeeded(
        root: Throwable,
        proxyAvailable: Boolean,
        proxySpec: String,
        targetHost: String?,
    ): IOException {
        if (!proxyAvailable && proxySpec.equals("auto", ignoreCase = true) && !isLoopbackHost(targetHost)) {
            return IOException("${root.message ?: "网络连接失败"}（若链接位于 GitHub/海外，请先开启 VPN 后重试）", root)
        }
        return (root as? IOException) ?: IOException(root.message ?: "网络请求失败", root)
    }

    fun downloadText(
        url: String,
        host: ConcordScriptingHost = ScriptingHostRegistry.get(),
        maxBytes: Int = DEFAULT_MAX_BYTES,
        timeoutMs: Int = 15_000,
    ): HttpResponseData = request(
        url = url,
        method = "GET",
        proxySpec = "auto",
        host = host,
        connectTimeoutMs = timeoutMs,
        readTimeoutMs = timeoutMs,
        maxBytes = maxBytes,
        throwOnNon2xx = true,
    )

    fun downloadBytes(
        url: String,
        host: ConcordScriptingHost = ScriptingHostRegistry.get(),
        maxBytes: Int = 1024 * 1024,
        timeoutMs: Int = 8_000,
    ): HttpResponseData = request(
        url = url,
        method = "GET",
        proxySpec = "auto",
        host = host,
        connectTimeoutMs = timeoutMs,
        readTimeoutMs = timeoutMs,
        maxBytes = maxBytes,
        throwOnNon2xx = true,
    )

    internal fun resolveProxyCandidates(
        proxySpec: String,
        host: ConcordScriptingHost,
        targetHost: String?,
    ): Pair<List<Proxy?>, Boolean> {
        if (isLoopbackHost(targetHost)) {
            return listOf<Proxy?>(null) to false
        }
        val trimmed = proxySpec.trim()
        if (trimmed.equals("direct", ignoreCase = true)) {
            return listOf<Proxy?>(null) to false
        }
        if (trimmed.startsWith("http://", ignoreCase = true)) {
            val uri = runCatching { URI(trimmed) }.getOrNull()
            if (uri != null && !uri.host.isNullOrBlank() && uri.port in 1..65535) {
                val explicit = Proxy(Proxy.Type.HTTP, InetSocketAddress(uri.host, uri.port))
                return listOf(explicit) to true
            }
        }
        // Default / "auto": try Concord local HTTP proxy when active, then fall back to direct.
        val snap = runCatching { host.getSnapshot() }.getOrNull()
        val localProxy = if (snap != null && snap.isRunning && !snap.httpProxyHost.isNullOrBlank() && snap.httpProxyPort in 1..65535) {
            Proxy(Proxy.Type.HTTP, InetSocketAddress(snap.httpProxyHost, snap.httpProxyPort))
        } else {
            null
        }
        return if (localProxy != null) {
            listOf(localProxy, null) to true
        } else {
            listOf<Proxy?>(null) to false
        }
    }

    private fun executeWithRedirects(
        initialUrl: String,
        initialMethod: String,
        headers: Map<String, String>,
        initialBody: ByteArray?,
        proxy: Proxy?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        maxBytes: Int,
        throwOnNon2xx: Boolean,
    ): HttpResponseData {
        var currentUrl = initialUrl
        var currentMethod = initialMethod
        var currentBody = initialBody

        for (hop in 0..MAX_REDIRECTS) {
            val url = URL(encodeUrlIfNeeded(currentUrl))
            val scheme = url.protocol.lowercase(Locale.US)
            require(scheme == "http" || scheme == "https") { "不支持的重定向协议: $scheme" }

            val conn = openConnection(url, proxy).apply {
                requestMethod = currentMethod
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", DEFAULT_USER_AGENT)
                setRequestProperty("Accept", "*/*")
                setRequestProperty("Connection", "close")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (currentBody != null && currentMethod in setOf("POST", "PUT", "PATCH", "DELETE")) {
                    doOutput = true
                    outputStream.use { it.write(currentBody) }
                }
            }

            try {
                val code = conn.responseCode
                if (code in 301..303 || code == 307 || code == 308) {
                    val location = conn.getHeaderField("Location")?.trim()
                    if (location.isNullOrEmpty()) {
                        if (throwOnNon2xx) throw ScriptingHttpStatusException(code, "重定向缺少 Location (HTTP $code)")
                        return buildResponse(conn, code, url.toString(), ByteArray(0), proxy != null)
                    }
                    currentUrl = URL(url, encodeUrlIfNeeded(location)).toString()
                    if (code == 303 || ((code == 301 || code == 302) && currentMethod == "POST")) {
                        currentMethod = "GET"
                        currentBody = null
                    }
                    continue
                }

                if (throwOnNon2xx && code !in 200..299) {
                    throw ScriptingHttpStatusException(code, "HTTP $code")
                }

                val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                val bytes = if (stream != null && currentMethod != "HEAD") {
                    readBounded(stream, maxBytes, failOnExceed = throwOnNon2xx)
                } else {
                    ByteArray(0)
                }
                return buildResponse(conn, code, conn.url?.toString() ?: currentUrl, bytes, proxy != null)
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("重定向次数过多（超过 $MAX_REDIRECTS 跳）")
    }

    private fun buildResponse(
        conn: HttpURLConnection,
        code: Int,
        finalUrl: String,
        bytes: ByteArray,
        usedProxy: Boolean,
    ): HttpResponseData {
        val respHeaders = linkedMapOf<String, String>()
        conn.headerFields?.forEach { (k, values) ->
            if (k != null && !values.isNullOrEmpty()) {
                respHeaders[k] = values.joinToString(", ")
            }
        }
        return HttpResponseData(
            status = code,
            statusText = conn.responseMessage ?: "",
            finalUrl = finalUrl,
            headers = respHeaders,
            bodyBytes = bytes,
            usedProxy = usedProxy,
        )
    }

    private fun openConnection(url: URL, proxy: Proxy?): HttpURLConnection {
        val raw = if (proxy != null && !isLoopbackHost(url.host)) {
            url.openConnection(proxy)
        } else {
            url.openConnection()
        }
        return raw as HttpURLConnection
    }

    private fun readBounded(
        input: java.io.InputStream,
        maxBytes: Int,
        failOnExceed: Boolean,
    ): ByteArray {
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = stream.read(buf)
                if (read <= 0) break
                if (total + read > maxBytes) {
                    if (failOnExceed) {
                        throw IOException("响应体超过大小上限 ($maxBytes bytes)")
                    }
                    val allowed = maxBytes - total
                    if (allowed > 0) out.write(buf, 0, allowed)
                    break
                }
                out.write(buf, 0, read)
                total += read
            }
            return out.toByteArray()
        }
    }

    internal fun encodeUrlIfNeeded(raw: String): String {
        var needsEncoding = false
        for (c in raw) {
            if (needsPercentEncoding(c)) {
                needsEncoding = true
                break
            }
        }
        if (!needsEncoding) return raw
        val out = StringBuilder(raw.length + 16)
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (charCount == 1 && !needsPercentEncoding(raw[i])) {
                out.append(raw[i])
            } else {
                val utf8 = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
                for (b in utf8) {
                    val v = b.toInt() and 0xFF
                    out.append('%')
                    out.append(HEX_DIGITS[v ushr 4])
                    out.append(HEX_DIGITS[v and 0x0F])
                }
            }
            i += charCount
        }
        return out.toString()
    }

    private fun needsPercentEncoding(c: Char): Boolean {
        val code = c.code
        if (code <= 0x20 || code >= 0x7F) return true
        return c == '"' || c == '<' || c == '>' || c == '\\' || c == '^' || c == '`' || c == '{' || c == '|' || c == '}'
    }

    private val HEX_DIGITS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'A', 'B', 'C', 'D', 'E', 'F')
}
