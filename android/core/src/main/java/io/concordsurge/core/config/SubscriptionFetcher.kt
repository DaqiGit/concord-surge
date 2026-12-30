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

    data class Download(val body: String, val usage: SubscriptionUsage?)

    class HttpStatusException(val code: Int, message: String = "拉取失败: HTTP $code") : IOException(message)

    /** Providers choose the format by client: `clash-verge` gets a full profile with rules. */
    fun userAgent(appVersion: String): String = "ConcordSurge/${appVersion.ifBlank { "dev" }} clash-verge/v2"

    fun download(
        urlString: String,
        userAgent: String,
        proxies: List<Proxy> = emptyList(),
    ): Download {
        val trimmed = urlString.trim()
        val initial = URL(trimmed)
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
                return downloadOnce(trimmed, userAgent, proxy)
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

    private fun downloadOnce(
        initialUrl: String,
        userAgent: String,
        proxy: Proxy?,
    ): Download {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            val url = URL(currentUrl)
            val scheme = url.protocol.lowercase()
            require(scheme == "http" || scheme == "https") { "不支持的重定向协议: $scheme" }

            val conn = openConnection(url, proxy).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", "*/*")
                setRequestProperty("Connection", "close")
            }
            try {
                val code = conn.responseCode
                if (code in 301..303 || code == 307 || code == 308) {
                    val location = conn.getHeaderField("Location")?.trim()
                    if (location.isNullOrEmpty()) {
                        throw HttpStatusException(code, "重定向缺少 Location (HTTP $code)")
                    }
                    currentUrl = URL(url, location).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw HttpStatusException(code, "拉取失败: HTTP $code")
                }
                val buffer = ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val chunk = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(chunk)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_SUBSCRIPTION_BYTES) {
                            throw IllegalStateException("内容超过 10 MiB 上限")
                        }
                        buffer.write(chunk, 0, read)
                    }
                }
                return Download(
                    body = buffer.toString(Charsets.UTF_8.name()),
                    usage = parseUserInfo(conn.getHeaderField("Subscription-Userinfo")),
                )
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("重定向次数过多")
    }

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

    private val TOP_LEVEL_KEY = Regex("^[\"']?(proxies|proxy-groups|proxy-providers|rules)[\"']?\\s*:(\\s|$)")
}
