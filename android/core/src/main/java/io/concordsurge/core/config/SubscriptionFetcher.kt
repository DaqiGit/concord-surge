package io.concordsurge.core.config

import io.concordsurge.shared.model.SubscriptionUsage
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Pure-JVM HTTP subscription downloader (zero extra native or OkHttp dependency).
 */
object SubscriptionFetcher {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 25_000
    private const val MAX_SUBSCRIPTION_BYTES = 10 * 1024 * 1024 // 10 MiB cap

    data class Download(val body: String, val usage: SubscriptionUsage?)

    /** Providers choose the format by client: `clash-verge` gets a full profile with rules. */
    fun userAgent(appVersion: String): String = "ConcordSurge/${appVersion.ifBlank { "dev" }} clash-verge/v2"

    fun download(urlString: String, userAgent: String): Download {
        val url = URL(urlString.trim())
        val scheme = url.protocol.lowercase()
        require(scheme == "http" || scheme == "https") { "仅支持 http/https 订阅地址" }

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "*/*")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("订阅拉取失败: HTTP $code")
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
                        throw IllegalStateException("订阅内容超过 10 MiB 上限")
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
