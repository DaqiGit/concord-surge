package io.concordsurge.data.dns

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** UI-facing connectivity test state for a single DNS upstream entry. */
sealed interface DnsUpstreamTestState {
    data object Testing : DnsUpstreamTestState
    data class Success(val latencyMs: Long, val detail: String = "") : DnsUpstreamTestState
    data class Timeout(val timeoutMs: Long, val detail: String = "") : DnsUpstreamTestState
    data class Failed(val message: String) : DnsUpstreamTestState
    data class Unsupported(val message: String) : DnsUpstreamTestState
}

/** Result returned by Concord's `probe.http` when testing DoH through an explicit `#proxy`. */
data class ProxyDohProbeResponse(
    val rpcOk: Boolean,
    val rpcErrorKind: String? = null,
    val rpcErrorMessage: String? = null,
    val status: Int? = null,
    val delayMs: Long? = null,
    val contentType: String? = null,
    val bodyNotEmpty: Boolean = false,
    val chains: List<String> = emptyList(),
    val errorKind: String? = null,
    val error: String? = null,
)

fun interface SystemDnsResolver {
    fun resolveSystemDnsServers(): List<InetSocketAddress>
}

fun interface ProxyDohProber {
    suspend fun probe(url: String, proxyName: String, timeoutMs: Int): ProxyDohProbeResponse
}

interface DnsUpstreamProbeRunner {
    suspend fun test(
        upstream: String,
        timeoutMs: Long = DefaultDnsUpstreamTester.DEFAULT_TIMEOUT_MS,
    ): DnsUpstreamTestState
}

/**
 * Resolves the device's physical (non-VPN) system DNS servers so testing `system` queries
 * real upstream DNS servers instead of Concord's local TUN DNS (`172.19.0.2`).
 */
class AndroidSystemDnsResolver(private val context: Context) : SystemDnsResolver {
    @Suppress("DEPRECATION")
    override fun resolveSystemDnsServers(): List<InetSocketAddress> {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val candidates = ArrayList<Pair<Network, NetworkCapabilities>>()
        val active = cm.activeNetwork
        if (active != null) {
            val caps = cm.getNetworkCapabilities(active)
            if (caps != null && isUsablePhysicalNetwork(caps)) {
                candidates += active to caps
            }
        }
        if (candidates.isEmpty()) {
            cm.allNetworks.forEach { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@forEach
                if (isUsablePhysicalNetwork(caps)) {
                    candidates += net to caps
                }
            }
            candidates.sortWith(
                compareByDescending<Pair<Network, NetworkCapabilities>> {
                    it.second.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                }.thenBy { transportRank(it.second) },
            )
        }

        val out = LinkedHashSet<InetSocketAddress>()
        for ((net, _) in candidates) {
            val dnsList = cm.getLinkProperties(net)?.dnsServers.orEmpty()
            for (addr in dnsList) {
                val host = addr.hostAddress?.substringBefore('%') ?: continue
                if (host == CONCORD_TUN_DNS_IPV4) continue
                out.add(InetSocketAddress(addr, 53))
            }
            if (out.isNotEmpty()) break
        }
        return out.toList()
    }

    private fun isUsablePhysicalNetwork(caps: NetworkCapabilities): Boolean =
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)

    private fun transportRank(caps: NetworkCapabilities): Int = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 0
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 3
        else -> 2
    }

    private companion object {
        const val CONCORD_TUN_DNS_IPV4 = "172.19.0.2"
    }
}

/**
 * Executes real per-upstream DNS queries directly against the target server (or via Concord's
 * `probe.http` when DoH specifies `#proxyName`). Never falls back to global `dns.query` and
 * never bypasses an explicitly requested `#proxyName`.
 */
class DefaultDnsUpstreamTester internal constructor(
    private val systemDnsResolver: SystemDnsResolver,
    private val proxyDohProber: ProxyDohProber?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val probeDomain: String = DnsWireCodec.DEFAULT_PROBE_DOMAIN,
    private val txIdGenerator: () -> Int = { RANDOM.nextInt(0xFFFF) + 1 },
    private val dohConnectionOpener: (URL) -> HttpURLConnection = { url ->
        url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
    },
    private val dotSocketOpener: (host: String, port: Int, timeoutMs: Int, onCreated: (Closeable) -> Unit) -> Socket =
        ::openVerifiedDotSocket,
) : DnsUpstreamProbeRunner {

    constructor(
        systemDnsResolver: SystemDnsResolver,
        proxyDohProber: ProxyDohProber?,
    ) : this(
        systemDnsResolver = systemDnsResolver,
        proxyDohProber = proxyDohProber,
        ioDispatcher = Dispatchers.IO,
    )

    override suspend fun test(upstream: String, timeoutMs: Long): DnsUpstreamTestState {
        val safeTimeout = timeoutMs.coerceIn(500L, MAX_TIMEOUT_MS)
        return when (val target = DnsUpstreamSpec.parse(upstream)) {
            is DnsUpstreamTarget.Invalid -> DnsUpstreamTestState.Failed(target.reason)
            is DnsUpstreamTarget.Unsupported -> DnsUpstreamTestState.Unsupported(target.reason)

            is DnsUpstreamTarget.Udp -> {
                if (target.proxyName != null) {
                    DnsUpstreamTestState.Unsupported("暂不支持经由代理 #${target.proxyName} 测试 UDP 上游")
                } else {
                    probeWithDeadline(safeTimeout) {
                        probeUdp(target.host, target.port, safeTimeout)
                    }
                }
            }

            is DnsUpstreamTarget.Tcp -> {
                if (target.proxyName != null) {
                    DnsUpstreamTestState.Unsupported("暂不支持经由代理 #${target.proxyName} 测试 TCP 上游")
                } else {
                    probeWithDeadline(safeTimeout) {
                        probeTcp(target.host, target.port, safeTimeout)
                    }
                }
            }

            is DnsUpstreamTarget.Dot -> {
                if (target.proxyName != null) {
                    DnsUpstreamTestState.Unsupported("暂不支持经由代理 #${target.proxyName} 测试 DoT 上游")
                } else {
                    probeWithDeadline(safeTimeout) {
                        probeDot(target.host, target.port, safeTimeout)
                    }
                }
            }

            is DnsUpstreamTarget.Doh -> {
                if (target.proxyName != null) {
                    probeDohViaProxy(target, safeTimeout)
                } else {
                    probeWithDeadline(safeTimeout) {
                        probeDohDirect(target, safeTimeout)
                    }
                }
            }

            DnsUpstreamTarget.SystemDns -> probeSystemDns(safeTimeout)
        }
    }

    private suspend fun probeWithDeadline(
        timeoutMs: Long,
        block: suspend () -> DnsUpstreamTestState,
    ): DnsUpstreamTestState {
        // `withTimeoutOrNull` returns null only on its own deadline and rethrows external cancellation.
        return withTimeoutOrNull(timeoutMs) {
            block()
        } ?: DnsUpstreamTestState.Timeout(timeoutMs)
    }

    private suspend fun probeUdp(host: String, port: Int, timeoutMs: Long): DnsUpstreamTestState {
        val txId = txIdGenerator() and 0xFFFF
        val query = DnsWireCodec.buildQuery(probeDomain, DnsWireCodec.QTYPE_A, txId)
        val startedNs = System.nanoTime()
        val deadlineNs = startedNs + timeoutMs * 1_000_000L

        return runNetworkOp(timeoutMs) {
            withCancellableIo { bag ->
                val address = InetAddress.getByName(host)
                val socket = DatagramSocket()
                bag.register { socket.close() }
                socket.connect(InetSocketAddress(address, port))
                socket.send(DatagramPacket(query, query.size))

                val buf = ByteArray(UDP_BUFFER_SIZE)
                while (!bag.cancelled) {
                    val remainingMs = remainingMillis(deadlineNs)
                    if (remainingMs <= 0L) return@withCancellableIo DnsUpstreamTestState.Timeout(timeoutMs)
                    socket.soTimeout = remainingMs.toInt()
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    when (val parsed = DnsWireCodec.parseResponse(packet.data, packet.length, txId)) {
                        is DnsWireCodec.ParseResult.TxIdMismatch -> continue
                        is DnsWireCodec.ParseResult.Malformed -> {
                            return@withCancellableIo DnsUpstreamTestState.Failed(parsed.reason)
                        }
                        is DnsWireCodec.ParseResult.Valid -> {
                            val elapsedMs = elapsedMillis(startedNs)
                            return@withCancellableIo toState(parsed.response, elapsedMs)
                        }
                    }
                }
                throw CancellationException("UDP probe cancelled")
            }
        }
    }

    private suspend fun probeTcp(host: String, port: Int, timeoutMs: Long): DnsUpstreamTestState {
        val txId = txIdGenerator() and 0xFFFF
        val query = DnsWireCodec.buildQuery(probeDomain, DnsWireCodec.QTYPE_A, txId)
        val startedNs = System.nanoTime()
        val deadlineNs = startedNs + timeoutMs * 1_000_000L

        return runNetworkOp(timeoutMs) {
            withCancellableIo { bag ->
                val address = InetAddress.getByName(host)
                val socket = Socket()
                bag.register { socket.close() }
                val connectTimeout = remainingMillis(deadlineNs).toInt().coerceAtLeast(1)
                socket.connect(InetSocketAddress(address, port), connectTimeout)
                socket.soTimeout = remainingMillis(deadlineNs).toInt().coerceAtLeast(1)
                exchangeLengthPrefixedDns(socket, query, txId, startedNs)
            }
        }
    }

    private suspend fun probeDot(host: String, port: Int, timeoutMs: Long): DnsUpstreamTestState {
        val txId = txIdGenerator() and 0xFFFF
        val query = DnsWireCodec.buildQuery(probeDomain, DnsWireCodec.QTYPE_A, txId)
        val startedNs = System.nanoTime()
        val deadlineNs = startedNs + timeoutMs * 1_000_000L

        return runNetworkOp(timeoutMs) {
            withCancellableIo { bag ->
                val remaining = remainingMillis(deadlineNs).toInt().coerceAtLeast(1)
                val socket = dotSocketOpener(host, port, remaining) { res ->
                    bag.register { res.close() }
                }
                bag.register { socket.close() }
                socket.soTimeout = remainingMillis(deadlineNs).toInt().coerceAtLeast(1)
                exchangeLengthPrefixedDns(socket, query, txId, startedNs)
            }
        }
    }

    private fun exchangeLengthPrefixedDns(
        socket: Socket,
        query: ByteArray,
        txId: Int,
        startedNs: Long,
    ): DnsUpstreamTestState {
        val framed = ByteArray(2 + query.size)
        framed[0] = ((query.size ushr 8) and 0xFF).toByte()
        framed[1] = (query.size and 0xFF).toByte()
        System.arraycopy(query, 0, framed, 2, query.size)

        val out = socket.getOutputStream()
        out.write(framed)
        out.flush()

        val input = DataInputStream(socket.getInputStream())
        val respLen = input.readUnsignedShort()
        if (respLen < 12) {
            return DnsUpstreamTestState.Failed("DNS 响应长度无效 ($respLen)")
        }
        val respBytes = ByteArray(respLen)
        input.readFully(respBytes)

        return when (val parsed = DnsWireCodec.parseResponse(respBytes, respLen, txId)) {
            is DnsWireCodec.ParseResult.TxIdMismatch -> DnsUpstreamTestState.Failed("DNS 响应事务 ID 不匹配")
            is DnsWireCodec.ParseResult.Malformed -> DnsUpstreamTestState.Failed(parsed.reason)
            is DnsWireCodec.ParseResult.Valid -> toState(parsed.response, elapsedMillis(startedNs))
        }
    }

    private suspend fun probeDohDirect(target: DnsUpstreamTarget.Doh, timeoutMs: Long): DnsUpstreamTestState {
        val txId = txIdGenerator() and 0xFFFF
        val query = DnsWireCodec.buildQuery(probeDomain, DnsWireCodec.QTYPE_A, txId)
        val startedNs = System.nanoTime()
        val deadlineNs = startedNs + timeoutMs * 1_000_000L

        return runNetworkOp(timeoutMs) {
            withCancellableIo { bag ->
                val conn = dohConnectionOpener(URL(target.url))
                bag.register { conn.disconnect() }
                val timeout = remainingMillis(deadlineNs).toInt().coerceAtLeast(1)
                conn.requestMethod = "POST"
                conn.connectTimeout = timeout
                conn.readTimeout = timeout
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", DOH_MIME_TYPE)
                conn.setRequestProperty("Accept", DOH_MIME_TYPE)
                conn.setFixedLengthStreamingMode(query.size)

                conn.outputStream.use { it.write(query) }

                val status = conn.responseCode
                if (status != HttpURLConnection.HTTP_OK) {
                    return@withCancellableIo DnsUpstreamTestState.Failed("HTTP $status")
                }
                val contentType = conn.contentType.orEmpty()
                val body = conn.inputStream.use { readBounded(it, MAX_DOH_RESPONSE_BYTES) }
                if (body == null) {
                    return@withCancellableIo DnsUpstreamTestState.Failed("DoH 响应过大")
                }
                when (val parsed = DnsWireCodec.parseResponse(body, body.size, txId)) {
                    is DnsWireCodec.ParseResult.Valid -> toState(parsed.response, elapsedMillis(startedNs))
                    is DnsWireCodec.ParseResult.TxIdMismatch -> DnsUpstreamTestState.Failed("DNS 响应事务 ID 不匹配")
                    is DnsWireCodec.ParseResult.Malformed -> {
                        val hint = if (contentType.isNotBlank() && !contentType.startsWith(DOH_MIME_TYPE, ignoreCase = true)) {
                            "响应非 DoH 格式 ($contentType)"
                        } else {
                            parsed.reason
                        }
                        DnsUpstreamTestState.Failed(hint)
                    }
                }
            }
        }
    }

    private suspend fun <T> withCancellableIo(block: (CancellableCloseables) -> T): T = coroutineScope {
        val bag = CancellableCloseables()
        val work = async(ioDispatcher) {
            try {
                block(bag)
            } catch (t: Throwable) {
                if (bag.cancelled) throw CancellationException("DNS probe cancelled", t)
                throw t
            } finally {
                bag.closeAll()
            }
        }
        try {
            work.await()
        } catch (e: CancellationException) {
            bag.cancelAndCloseAll()
            work.cancel()
            throw e
        }
    }

    private class CancellableCloseables {
        private val lock = Any()
        private val closers = ArrayList<() -> Unit>(2)

        @Volatile
        var cancelled: Boolean = false
            private set

        fun register(close: () -> Unit) {
            val closeNow = synchronized(lock) {
                if (cancelled) {
                    true
                } else {
                    closers.add(close)
                    false
                }
            }
            if (closeNow) runCatching(close)
        }

        fun cancelAndCloseAll() {
            val toClose = synchronized(lock) {
                cancelled = true
                val copy = closers.toList()
                closers.clear()
                copy
            }
            toClose.forEach { runCatching(it) }
        }

        fun closeAll() {
            val toClose = synchronized(lock) {
                val copy = closers.toList()
                closers.clear()
                copy
            }
            toClose.forEach { runCatching(it) }
        }
    }

    private suspend fun probeDohViaProxy(target: DnsUpstreamTarget.Doh, timeoutMs: Long): DnsUpstreamTestState {
        val proxyName = target.proxyName ?: return DnsUpstreamTestState.Failed("缺少代理名称")
        val prober = proxyDohProber
            ?: return DnsUpstreamTestState.Unsupported("暂不支持经由代理 #$proxyName 测试 DoH 上游")

        val txId = txIdGenerator() and 0xFFFF
        val query = DnsWireCodec.buildQuery(probeDomain, DnsWireCodec.QTYPE_A, txId)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(query)
        val sep = if ('?' in target.url) '&' else '?'
        val probeUrl = "${target.url}${sep}dns=$encoded"

        val startedNs = System.nanoTime()
        val res = withTimeoutOrNull(timeoutMs + PROXY_RPC_GRACE_MS) {
            prober.probe(probeUrl, proxyName, timeoutMs.toInt())
        } ?: return DnsUpstreamTestState.Timeout(timeoutMs, detail = "经由 $proxyName")

        if (!res.rpcOk) {
            val rawMsg = res.rpcErrorMessage.orEmpty()
            return when {
                res.rpcErrorKind == "disconnected" -> DnsUpstreamTestState.Failed("核心服务未连接，无法经由 #$proxyName 测试")
                rawMsg.contains("not part of the applied config", ignoreCase = true) ->
                    DnsUpstreamTestState.Failed("代理「$proxyName」不在当前配置中")
                rawMsg.isNotBlank() -> DnsUpstreamTestState.Failed(rawMsg)
                else -> DnsUpstreamTestState.Failed("经由 #$proxyName 探测失败")
            }
        }

        if (res.errorKind.equals("timeout", ignoreCase = true)) {
            return DnsUpstreamTestState.Timeout(timeoutMs, detail = "经由 $proxyName")
        }
        if (!res.error.isNullOrBlank()) {
            return DnsUpstreamTestState.Failed(res.error)
        }
        val status = res.status
        if (status != HttpURLConnection.HTTP_OK) {
            return DnsUpstreamTestState.Failed(if (status != null) "HTTP $status" else "代理 DoH 无应答")
        }
        val contentType = res.contentType.orEmpty()
        if (!contentType.startsWith(DOH_MIME_TYPE, ignoreCase = true)) {
            val ctLabel = contentType.substringBefore(';').ifBlank { "未知" }
            return DnsUpstreamTestState.Failed("响应非 DoH 格式 ($ctLabel)")
        }
        if (!res.bodyNotEmpty) {
            return DnsUpstreamTestState.Failed("DoH 响应为空")
        }
        val delayMs = res.delayMs ?: elapsedMillis(startedNs)
        val via = res.chains.firstOrNull()?.takeIf(String::isNotBlank) ?: proxyName
        return DnsUpstreamTestState.Success(
            latencyMs = delayMs,
            detail = "经由 $via · HTTP 200",
        )
    }

    private suspend fun probeSystemDns(timeoutMs: Long): DnsUpstreamTestState {
        val servers = withContext(ioDispatcher) {
            runCatching { systemDnsResolver.resolveSystemDnsServers() }.getOrDefault(emptyList())
        }
        if (servers.isEmpty()) {
            return DnsUpstreamTestState.Failed("未检测到系统 DNS 服务器")
        }
        val candidates = servers.take(MAX_SYSTEM_DNS_CANDIDATES)
        if (candidates.size == 1) {
            val server = candidates.first()
            return probeSystemServer(server, timeoutMs)
        }

        // Race up to 3 physical system DNS servers in parallel so a blackholed IPv6 resolver does not
        // mask a fast IPv4 resolver. Cancel losers as soon as the first valid response arrives.
        return coroutineScope {
            val jobs = candidates.map { server ->
                async { probeSystemServer(server, timeoutMs) }
            }
            val remaining = jobs.toMutableList()
            var firstTimeout: DnsUpstreamTestState.Timeout? = null
            var firstFailure: DnsUpstreamTestState.Failed? = null

            while (remaining.isNotEmpty()) {
                val (completedJob, outcome) = select {
                    remaining.forEach { deferred ->
                        deferred.onAwait { result -> deferred to result }
                    }
                }
                remaining.remove(completedJob)
                when (outcome) {
                    is DnsUpstreamTestState.Success -> {
                        coroutineContext.cancelChildren()
                        return@coroutineScope outcome
                    }
                    is DnsUpstreamTestState.Timeout -> if (firstTimeout == null) firstTimeout = outcome
                    is DnsUpstreamTestState.Failed -> if (firstFailure == null) firstFailure = outcome
                    else -> Unit
                }
            }
            firstTimeout ?: firstFailure ?: DnsUpstreamTestState.Failed("系统 DNS 无应答")
        }
    }

    private suspend fun probeSystemServer(server: InetSocketAddress, timeoutMs: Long): DnsUpstreamTestState {
        val host = server.address?.hostAddress?.substringBefore('%') ?: server.hostString
        val res = probeWithDeadline(timeoutMs) {
            probeUdp(host, server.port, timeoutMs)
        }
        return when (res) {
            is DnsUpstreamTestState.Success -> {
                val suffix = if (res.detail.isNotBlank()) " · ${res.detail}" else ""
                res.copy(detail = "系统 $host$suffix")
            }
            else -> res
        }
    }

    private suspend inline fun runNetworkOp(
        timeoutMs: Long,
        block: () -> DnsUpstreamTestState,
    ): DnsUpstreamTestState {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: SocketTimeoutException) {
            DnsUpstreamTestState.Timeout(timeoutMs)
        } catch (_: PortUnreachableException) {
            DnsUpstreamTestState.Failed("端口不可达")
        } catch (_: UnknownHostException) {
            DnsUpstreamTestState.Failed("无法解析服务器域名")
        } catch (_: ConnectException) {
            DnsUpstreamTestState.Failed("连接被拒绝")
        } catch (_: NoRouteToHostException) {
            DnsUpstreamTestState.Failed("无法路由到服务器")
        } catch (_: EOFException) {
            DnsUpstreamTestState.Failed("服务器提前关闭连接")
        } catch (e: SSLHandshakeException) {
            currentCoroutineContext().ensureActive()
            DnsUpstreamTestState.Failed("TLS 握手失败")
        } catch (e: SSLException) {
            currentCoroutineContext().ensureActive()
            DnsUpstreamTestState.Failed("TLS 连接失败")
        } catch (e: IOException) {
            // Socket close triggered by coroutine cancellation raises SocketException; rethrow cancellation.
            currentCoroutineContext().ensureActive()
            DnsUpstreamTestState.Failed(e.message?.takeIf(String::isNotBlank)?.take(64) ?: "网络错误")
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            DnsUpstreamTestState.Failed(t.message?.takeIf(String::isNotBlank)?.take(64) ?: t.javaClass.simpleName)
        }
    }

    private fun toState(response: DnsWireCodec.Response, elapsedMs: Long): DnsUpstreamTestState {
        if (!response.isNoError) {
            val detail = when (response.rcode) {
                2 -> "解析失败 (SERVFAIL)"
                3 -> "返回 NXDOMAIN"
                5 -> "服务器拒绝查询 (REFUSED)"
                else -> "返回 ${response.rcodeName()}"
            }
            return DnsUpstreamTestState.Failed(detail)
        }
        val firstAnswer = response.answers.firstOrNull()
        val detail = if (firstAnswer != null) "NOERROR · $firstAnswer" else "NOERROR"
        return DnsUpstreamTestState.Success(latencyMs = elapsedMs, detail = detail)
    }

    private fun remainingMillis(deadlineNs: Long): Long =
        (deadlineNs - System.nanoTime()) / 1_000_000L

    private fun elapsedMillis(startedNs: Long): Long =
        ((System.nanoTime() - startedNs).coerceAtLeast(0L) + 500_000L) / 1_000_000L

    companion object {
        const val DEFAULT_TIMEOUT_MS = 4_000L
        private const val MAX_TIMEOUT_MS = 15_000L
        private const val PROXY_RPC_GRACE_MS = 1_500L
        private const val UDP_BUFFER_SIZE = 4096
        private const val MAX_DOH_RESPONSE_BYTES = 65_536
        private const val MAX_SYSTEM_DNS_CANDIDATES = 3
        private const val DOH_MIME_TYPE = "application/dns-message"
        private val RANDOM = SecureRandom()

        private fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun openVerifiedDotSocket(
            host: String,
            port: Int,
            timeoutMs: Int,
            onCreated: (Closeable) -> Unit,
        ): Socket {
            val address = InetAddress.getByName(host)
            val raw = Socket()
            onCreated(raw)
            raw.connect(InetSocketAddress(address, port), timeoutMs)
            raw.soTimeout = timeoutMs

            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(raw, host, port, true) as SSLSocket
            onCreated(ssl)
            ssl.soTimeout = timeoutMs
            val params = ssl.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { params.applicationProtocols = arrayOf("dot") }
            }
            ssl.sslParameters = params
            ssl.startHandshake()
            return ssl
        }
    }
}
