package io.concordsurge.shared.model

enum class TimingPhaseKey(val label: String) {
    DNS("DNS 解析"),
    ROUTE("规则路由"),
    TCP("TCP 建连"),
    TLS_HANDSHAKE("TLS & 握手"),
    MITM_DECRYPT("MITM 解密"),
}

data class TimingSegment(
    val phase: TimingPhaseKey,
    val startUs: Long,
    val endUs: Long,
) {
    val durationUs: Long
        get() = (endUs - startUs).coerceAtLeast(0L)
}

data class TimingMilestone(
    val key: String,
    val label: String,
    val offsetUs: Long,
)

data class TimingWaterfallData(
    val acceptedMs: Long,
    val totalSetupUs: Long,
    val segments: List<TimingSegment>,
    val milestones: List<TimingMilestone>,
)

/**
 * Converts Concord's 10-stage microsecond [ConnectionTiming] into:
 * - Up to 5 intuitive color-coded waterfall segments (`DNS`, `路由`, `TCP 建连`, `TLS & 握手`, `MITM 解密`)
 * - Complete raw 10-stage microsecond milestone list for expandable diagnostics.
 */
object TimingWaterfall {
    fun build(timing: ConnectionTiming?): TimingWaterfallData? {
        if (timing == null) return null

        val milestones = buildList {
            timing.dnsStart?.let { add(TimingMilestone("dnsStart", "DNS 开始", it.coerceAtLeast(0L))) }
            timing.dnsEnd?.let { add(TimingMilestone("dnsEnd", "DNS 完成", it.coerceAtLeast(0L))) }
            timing.routed?.let { add(TimingMilestone("routed", "路由决策", it.coerceAtLeast(0L))) }
            timing.dialStart?.let { add(TimingMilestone("dialStart", "拨号开始", it.coerceAtLeast(0L))) }
            timing.connected?.let { add(TimingMilestone("connected", "TCP 建连", it.coerceAtLeast(0L))) }
            timing.tls?.let { add(TimingMilestone("tls", "出站 TLS/QUIC", it.coerceAtLeast(0L))) }
            timing.dialEnd?.let { add(TimingMilestone("dialEnd", "出站就绪", it.coerceAtLeast(0L))) }
            timing.targetTls?.let { add(TimingMilestone("targetTls", "目标 TLS 握手", it.coerceAtLeast(0L))) }
            timing.decrypted?.let { add(TimingMilestone("decrypted", "MITM 客户端解密", it.coerceAtLeast(0L))) }
        }.sortedBy { it.offsetUs }

        val segments = mutableListOf<TimingSegment>()
        var cursor = 0L

        fun addSegment(phase: TimingPhaseKey, explicitStart: Long?, explicitEnd: Long?) {
            val rawEnd = explicitEnd ?: return
            val start = (explicitStart ?: cursor).coerceAtLeast(0L)
            val end = rawEnd.coerceAtLeast(start)
            segments.add(TimingSegment(phase = phase, startUs = start, endUs = end))
            cursor = maxOf(cursor, end)
        }

        // 1. DNS and routing. A rule may need the address, or only the dial after the decision does.
        val dnsEnd = timing.dnsEnd
        val dialDns = timing.routed != null && dnsEnd != null && (timing.dnsStart ?: 0L) >= timing.routed
        if (dialDns) {
            addSegment(TimingPhaseKey.ROUTE, 0L, timing.routed)
            addSegment(TimingPhaseKey.DNS, timing.dnsStart, dnsEnd)
        } else {
            addSegment(TimingPhaseKey.DNS, timing.dnsStart ?: 0L, dnsEnd)
            addSegment(TimingPhaseKey.ROUTE, dnsEnd ?: 0L, timing.routed)
        }

        // 2. TCP connect, which can only start once the address is known
        val dialStart = timing.dialStart ?: timing.routed ?: cursor
        val tcpStart = if (dialDns && dnsEnd != null && dnsEnd <= (timing.connected ?: 0L)) maxOf(dialStart, dnsEnd) else dialStart
        if (timing.connected != null) {
            addSegment(TimingPhaseKey.TCP, tcpStart, timing.connected)
        }

        // 3. Outbound TLS / protocol handshake
        val handshakeStart = timing.connected ?: timing.dialStart ?: cursor
        val handshakeEnd = maxNullable(timing.dialEnd, timing.tls)
        if (handshakeEnd != null) {
            if (timing.connected == null || handshakeEnd >= handshakeStart) {
                addSegment(TimingPhaseKey.TLS_HANDSHAKE, handshakeStart, handshakeEnd)
            }
        }

        // 4. MITM target TLS + client decrypt
        val mitmStart = timing.dialEnd ?: timing.tls ?: timing.connected ?: cursor
        val mitmEnd = maxNullable(timing.decrypted, timing.targetTls)
        if (mitmEnd != null) {
            addSegment(TimingPhaseKey.MITM_DECRYPT, mitmStart, mitmEnd)
        }

        val maxMilestone = milestones.maxOfOrNull { it.offsetUs } ?: 0L
        val maxSegment = segments.maxOfOrNull { it.endUs } ?: 0L
        val totalUs = maxOf(maxMilestone, maxSegment)

        return TimingWaterfallData(
            acceptedMs = timing.accepted,
            totalSetupUs = totalUs,
            segments = segments,
            milestones = milestones,
        )
    }

    fun formatDurationUs(us: Long): String {
        val safe = us.coerceAtLeast(0L)
        return when {
            safe < 1_000L -> "${safe} µs"
            safe < 10_000L -> "%.2f ms".format(java.util.Locale.US, safe / 1_000.0)
            safe < 1_000_000L -> "%.1f ms".format(java.util.Locale.US, safe / 1_000.0)
            else -> "%.2f s".format(java.util.Locale.US, safe / 1_000_000.0)
        }
    }

    private fun maxNullable(a: Long?, b: Long?): Long? = when {
        a == null -> b
        b == null -> a
        else -> maxOf(a, b)
    }
}
