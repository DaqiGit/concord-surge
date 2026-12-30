package io.concordsurge.data.dns

import java.io.ByteArrayOutputStream
import java.net.InetAddress

/**
 * Minimal RFC 1035 DNS wire-format query builder and response parser used to send real
 * per-upstream connectivity probes over UDP, TCP, DoT, and DoH without relying on the
 * global Concord resolver.
 */
object DnsWireCodec {

    const val DEFAULT_PROBE_DOMAIN = "example.com"
    const val QTYPE_A = 1
    const val QTYPE_AAAA = 28
    private const val QCLASS_IN = 1
    private const val HEADER_SIZE = 12
    private const val MAX_POINTER_JUMPS = 16

    data class Response(
        val txId: Int,
        val rcode: Int,
        val answers: List<String>,
        val answerCount: Int,
    ) {
        val isNoError: Boolean get() = rcode == 0

        fun rcodeName(): String = when (rcode) {
            0 -> "NOERROR"
            1 -> "FORMERR"
            2 -> "SERVFAIL"
            3 -> "NXDOMAIN"
            4 -> "NOTIMPL"
            5 -> "REFUSED"
            else -> "RCODE$rcode"
        }
    }

    sealed interface ParseResult {
        data class Valid(val response: Response) : ParseResult
        data class TxIdMismatch(val actualTxId: Int) : ParseResult
        data class Malformed(val reason: String) : ParseResult
    }

    /** Encodes a standard recursive DNS query (`RD = 1`, `QDCOUNT = 1`). */
    fun buildQuery(
        domain: String = DEFAULT_PROBE_DOMAIN,
        qtype: Int = QTYPE_A,
        txId: Int,
    ): ByteArray {
        val clean = domain.trim().trimEnd('.')
        require(clean.isNotEmpty()) { "DNS query domain must not be empty" }
        val labels = clean.split('.')
        require(labels.all { it.isNotEmpty() && it.length <= 63 }) { "Invalid DNS domain label: $domain" }

        val out = ByteArrayOutputStream(64)
        // Transaction ID
        out.write((txId ushr 8) and 0xFF)
        out.write(txId and 0xFF)
        // Flags: standard query, RD = 1 (0x0100)
        out.write(0x01)
        out.write(0x00)
        // QDCOUNT = 1, ANCOUNT = 0, NSCOUNT = 0, ARCOUNT = 0
        out.write(0x00)
        out.write(0x01)
        repeat(6) { out.write(0x00) }

        for (label in labels) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            require(bytes.size <= 63) { "DNS label too long: $label" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0x00) // Root terminator

        // QTYPE
        out.write((qtype ushr 8) and 0xFF)
        out.write(qtype and 0xFF)
        // QCLASS = IN
        out.write((QCLASS_IN ushr 8) and 0xFF)
        out.write(QCLASS_IN and 0xFF)
        return out.toByteArray()
    }

    /**
     * Parses and validates a DNS wire response against [expectedTxId].
     * Returns [ParseResult.TxIdMismatch] when the packet is a response for a different transaction,
     * allowing UDP callers to keep waiting for the matching packet.
     */
    fun parseResponse(packet: ByteArray, length: Int = packet.size, expectedTxId: Int): ParseResult {
        if (length < HEADER_SIZE || length > packet.size) {
            return ParseResult.Malformed("DNS 响应过短 ($length 字节)")
        }
        val txId = readU16(packet, 0)
        val flags = readU16(packet, 2)
        val isResponse = (flags and 0x8000) != 0
        if (!isResponse) {
            return ParseResult.Malformed("收到非 DNS 应答报文")
        }
        if (txId != (expectedTxId and 0xFFFF)) {
            return ParseResult.TxIdMismatch(txId)
        }

        val rcode = flags and 0x000F
        val qdCount = readU16(packet, 4)
        val anCount = readU16(packet, 6)

        var offset = HEADER_SIZE
        repeat(qdCount) {
            offset = skipName(packet, length, offset)
                ?: return ParseResult.Malformed("DNS 应答 Question 段损坏")
            if (offset + 4 > length) {
                return ParseResult.Malformed("DNS 应答 Question 段截断")
            }
            offset += 4 // QTYPE + QCLASS
        }

        val answers = ArrayList<String>(minOf(anCount, 8))
        repeat(anCount) {
            offset = skipName(packet, length, offset)
                ?: return ParseResult.Malformed("DNS 应答 Answer 名称损坏")
            if (offset + 10 > length) {
                return ParseResult.Malformed("DNS 应答 Answer 头截断")
            }
            val rtype = readU16(packet, offset)
            val rdLength = readU16(packet, offset + 8)
            offset += 10
            if (offset + rdLength > length) {
                return ParseResult.Malformed("DNS 应答 RDATA 截断")
            }
            when {
                rtype == QTYPE_A && rdLength == 4 -> {
                    val ip = InetAddress.getByAddress(packet.copyOfRange(offset, offset + 4)).hostAddress
                    if (!ip.isNullOrBlank()) answers.add(ip)
                }
                rtype == QTYPE_AAAA && rdLength == 16 -> {
                    val ip = InetAddress.getByAddress(packet.copyOfRange(offset, offset + 16)).hostAddress
                    if (!ip.isNullOrBlank()) answers.add(ip)
                }
            }
            offset += rdLength
        }

        return ParseResult.Valid(
            Response(
                txId = txId,
                rcode = rcode,
                answers = answers,
                answerCount = anCount,
            ),
        )
    }

    private fun readU16(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)

    /** Skips a DNS name (labels and/or compression pointer) and returns the next byte offset, or null if invalid. */
    private fun skipName(buf: ByteArray, length: Int, startOffset: Int): Int? {
        var pos = startOffset
        var jumps = 0
        var endAfterFirstPointer: Int? = null
        while (true) {
            if (pos >= length) return null
            val len = buf[pos].toInt() and 0xFF
            when {
                len == 0 -> return endAfterFirstPointer ?: (pos + 1)
                (len and 0xC0) == 0xC0 -> {
                    if (pos + 1 >= length) return null
                    val ptr = ((len and 0x3F) shl 8) or (buf[pos + 1].toInt() and 0xFF)
                    if (ptr >= length) return null
                    if (endAfterFirstPointer == null) endAfterFirstPointer = pos + 2
                    pos = ptr
                    if (++jumps > MAX_POINTER_JUMPS) return null
                }
                (len and 0xC0) != 0 -> return null // Reserved label type
                else -> {
                    pos += 1 + len
                    if (pos > length) return null
                }
            }
        }
    }
}
