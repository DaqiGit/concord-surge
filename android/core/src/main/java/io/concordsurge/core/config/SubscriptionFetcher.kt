package io.concordsurge.core.config

import io.concordsurge.shared.model.SubscriptionUsage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/**
 * Pure-JVM HTTP downloader (zero extra native or OkHttp dependency) for subscriptions and
 * MITM modules.
 *
 * Supports routing through Concord's local loopback proxy when the VPN/engine is running (since
 * Android excludes this app from its own TUN), manual redirect following across `http <-> https`,
 * and automatic fallback to direct connections when a proxy attempt fails at the transport layer.
 */
object SubscriptionFetcher {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 25_000
    private const val MAX_REDIRECTS = 10
    private const val MAX_SUBSCRIPTION_BYTES = 10 * 1024 * 1024 // 10 MiB cap

    data class Download(
        val body: String,
        val usage: SubscriptionUsage?,
        val updateIntervalHours: Int? = null,
        val webPageUrl: String? = null,
    )

    data class BinaryDownload(
        val bytes: ByteArray,
        val contentType: String?,
        val usage: SubscriptionUsage?,
        val updateIntervalHours: Int? = null,
        val webPageUrl: String? = null,
    )

    class HttpStatusException(val code: Int, message: String = "拉取失败: HTTP $code") : IOException(message)

    /** Providers choose the format by client: `clash-verge` gets a full profile with rules. */
    fun userAgent(appVersion: String): String = "ConcordSurge/${appVersion.ifBlank { "dev" }} clash-verge/v2"

    fun download(
        urlString: String,
        userAgent: String,
        proxies: List<Proxy> = emptyList(),
    ): Download {
        val binary = downloadBytes(
            urlString = urlString,
            userAgent = userAgent,
            proxies = proxies,
            maxBytes = MAX_SUBSCRIPTION_BYTES,
        )
        return Download(
            body = binary.bytes.toString(Charsets.UTF_8),
            usage = binary.usage,
            updateIntervalHours = binary.updateIntervalHours,
            webPageUrl = binary.webPageUrl,
        )
    }

    fun downloadBytes(
        urlString: String,
        userAgent: String,
        proxies: List<Proxy> = emptyList(),
        maxBytes: Int = MAX_SUBSCRIPTION_BYTES,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
        accept: String = "*/*",
    ): BinaryDownload {
        val normalized = encodeUrlIfNeeded(urlString.trim())
        val initial = URL(normalized)
        val scheme = initial.protocol.lowercase()
        require(scheme == "http" || scheme == "https") { "仅支持 http/https 链接" }

        val candidates: List<Proxy?> = if (proxies.isEmpty() || isLoopbackHost(initial.host)) {
            listOf(null)
        } else {
            buildList {
                proxies.forEach { if (it != Proxy.NO_PROXY && it !in this) add(it) }
                add(null) // Always fall back to direct / system route if local proxy cannot complete.
            }
        }

        var firstError: Throwable? = null
        for (proxy in candidates) {
            try {
                return downloadBytesOnce(
                    initialUrl = normalized,
                    userAgent = userAgent,
                    proxy = proxy,
                    maxBytes = maxBytes,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                    accept = accept,
                )
            } catch (err: HttpStatusException) {
                if (firstError == null) firstError = err
                // Only fall back on proxy-level errors (407/502/503/504); real 4xx/5xx from origin stand.
                val retryableProxyError = proxy != null && (err.code == 407 || err.code in 502..504)
                if (!retryableProxyError) throw err
            } catch (err: IOException) {
                if (firstError == null) firstError = err
            }
        }
        throw firstError ?: IOException("下载失败")
    }

    private fun downloadBytesOnce(
        initialUrl: String,
        userAgent: String,
        proxy: Proxy?,
        maxBytes: Int,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        accept: String,
    ): BinaryDownload {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            val url = URL(encodeUrlIfNeeded(currentUrl))
            val scheme = url.protocol.lowercase()
            require(scheme == "http" || scheme == "https") { "不支持的重定向协议: $scheme" }

            val conn = openConnection(url, proxy).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", accept)
                setRequestProperty("Connection", "close")
            }
            try {
                val code = conn.responseCode
                if (code in 301..303 || code == 307 || code == 308) {
                    val location = conn.getHeaderField("Location")?.trim()
                    if (location.isNullOrEmpty()) {
                        throw HttpStatusException(code, "重定向缺少 Location (HTTP $code)")
                    }
                    currentUrl = URL(url, encodeUrlIfNeeded(location)).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw HttpStatusException(code, "拉取失败: HTTP $code")
                }
                val contentLength = conn.contentLengthLong
                if (contentLength > maxBytes) {
                    throw IllegalStateException("内容超过大小上限")
                }
                val buffer = ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val chunk = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(chunk)
                        if (read <= 0) break
                        total += read
                        if (total > maxBytes) {
                            throw IllegalStateException("内容超过大小上限")
                        }
                        buffer.write(chunk, 0, read)
                    }
                }
                return BinaryDownload(
                    bytes = buffer.toByteArray(),
                    contentType = conn.contentType,
                    usage = parseUserInfo(conn.getHeaderField("Subscription-Userinfo")),
                    updateIntervalHours = parseUpdateIntervalHours(conn.getHeaderField("profile-update-interval")),
                    webPageUrl = parseWebPageUrl(conn.getHeaderField("profile-web-page-url")),
                )
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("重定向次数过多")
    }

    /**
     * Percent-encodes raw spaces and non-ASCII characters (common in GitHub raw icon paths such as
     * `Apple Music.png` or Chinese filenames) without double-encoding existing `%XX` sequences.
     */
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

    private fun openConnection(url: URL, proxy: Proxy?): HttpURLConnection {
        val raw = if (proxy != null && !isLoopbackHost(url.host)) {
            url.openConnection(proxy)
        } else {
            url.openConnection()
        }
        return raw as HttpURLConnection
    }

    internal fun isLoopbackHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return false
        return h == "localhost" || h == "::1" || h == "0:0:0:0:0:0:0:1" || h == "127.0.0.1" || h.startsWith("127.")
    }

    /**
     * Heuristic check: returns true if [raw] looks like a full Clash YAML config rather than
     * a Base64 blob or newline-separated proxy share links (`vless://`, `ss://`, etc.). Every line
     * counts: long `dns:` sections and comments often come before the first of these keys.
     */
    fun looksLikeFullClashYaml(raw: String): Boolean {
        return raw.removePrefix("\uFEFF").lineSequence().any(TOP_LEVEL_KEY::containsMatchIn)
    }

    /** `upload=1; download=2; total=3; expire=4`, where any part may be missing, empty or a float. */
    fun parseUserInfo(header: String?): SubscriptionUsage? {
        val fields = header.orEmpty().split(';', ',').mapNotNull { part ->
            val number = part.substringAfter('=', "").trim().toDoubleOrNull() ?: return@mapNotNull null
            part.substringBefore('=').trim().lowercase() to number.toLong()
        }.toMap()
        val usage = SubscriptionUsage(
            upload = fields["upload"],
            download = fields["download"],
            total = fields["total"],
            // Zero stands for "never expires".
            expireAtSec = fields["expire"]?.takeIf { it > 0 },
        )
        return usage.takeIf { it != SubscriptionUsage() }
    }

    /** Parses `profile-update-interval` header (hours). Returns positive hours or null if invalid/absent. */
    fun parseUpdateIntervalHours(header: String?): Int? {
        val raw = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val numeric = raw.toDoubleOrNull() ?: return null
        if (!numeric.isFinite()) return null
        val hours = numeric.toInt()
        return hours.takeIf { it in 1..8760 }
    }

    /** Parses `profile-web-page-url` header, allowing only valid `http://` or `https://` URLs. */
    fun parseWebPageUrl(header: String?): String? {
        val raw = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parsed = runCatching { URL(encodeUrlIfNeeded(raw)) }.getOrNull() ?: return null
        val scheme = parsed.protocol.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (parsed.host.isNullOrBlank()) return null
        return raw
    }

    private val TOP_LEVEL_KEY = Regex("^[\"']?(proxies|proxy-groups|proxy-providers|rules)[\"']?\\s*:(\\s|$)")
}
