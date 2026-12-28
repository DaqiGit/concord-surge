package io.concordsurge.core.config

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

    fun download(urlString: String): String {
        val url = URL(urlString.trim())
        val scheme = url.protocol.lowercase()
        require(scheme == "http" || scheme == "https") { "仅支持 http/https 订阅地址" }

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "clash.meta/ConcordSurge-0.1.0")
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
            return buffer.toString(Charsets.UTF_8.name())
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Heuristic check: returns true if [raw] looks like a full Clash YAML config rather than
     * a Base64 blob or newline-separated proxy share links (`vless://`, `ss://`, etc.).
     */
    fun looksLikeFullClashYaml(raw: String): Boolean {
        val trimmed = raw.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (trimmed.isEmpty()) return false
        val lines = trimmed.lineSequence().take(60).toList()
        val hasTopKey = lines.any { line ->
            !line.startsWith(" ") && !line.startsWith("\t") && (
                line.startsWith("proxies:") ||
                    line.startsWith("proxy-groups:") ||
                    line.startsWith("proxy-providers:") ||
                    line.startsWith("rules:")
                )
        }
        return hasTopKey
    }
}
