package io.concordsurge.data.dns

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsWireCodecTest {

    @Test
    fun buildsValidStandardAQuery() {
        val query = DnsWireCodec.buildQuery(domain = "example.com", qtype = DnsWireCodec.QTYPE_A, txId = 0x1A2B)
        assertEquals(29, query.size)
        // TXID
        assertEquals(0x1A, query[0].toInt() and 0xFF)
        assertEquals(0x2B, query[1].toInt() and 0xFF)
        // Flags: RD = 1
        assertEquals(0x01, query[2].toInt() and 0xFF)
        assertEquals(0x00, query[3].toInt() and 0xFF)
        // QDCOUNT = 1
        assertEquals(0x00, query[4].toInt() and 0xFF)
        assertEquals(0x01, query[5].toInt() and 0xFF)
        // QNAME: 7 example 3 com 0
        assertEquals(7, query[12].toInt() and 0xFF)
        assertEquals("example", String(query, 13, 7, Charsets.US_ASCII))
        assertEquals(3, query[20].toInt() and 0xFF)
        assertEquals("com", String(query, 21, 3, Charsets.US_ASCII))
        assertEquals(0, query[24].toInt() and 0xFF)
        // QTYPE = A (1), QCLASS = IN (1)
        assertEquals(1, query[26].toInt() and 0xFF)
        assertEquals(1, query[28].toInt() and 0xFF)
    }

    @Test
    fun parsesValidCompressedAResponse() {
        val query = DnsWireCodec.buildQuery("example.com", DnsWireCodec.QTYPE_A, txId = 0x4242)
        val resp = buildMockAResponse(query, rcode = 0, ipv4 = byteArrayOf(93, 184.toByte(), 216.toByte(), 34))

        val parsed = DnsWireCodec.parseResponse(resp, expectedTxId = 0x4242)
        assertTrue(parsed is DnsWireCodec.ParseResult.Valid)
        val valid = (parsed as DnsWireCodec.ParseResult.Valid).response
        assertEquals(0x4242, valid.txId)
        assertEquals(0, valid.rcode)
        assertTrue(valid.isNoError)
        assertEquals(listOf("93.184.216.34"), valid.answers)
    }

    @Test
    fun detectsTxIdMismatchAndNonZeroRcode() {
        val query = DnsWireCodec.buildQuery("example.com", txId = 0x1111)
        val wrongTx = buildMockAResponse(query, rcode = 0, ipv4 = byteArrayOf(1, 2, 3, 4), overrideTxId = 0x2222)
        val mismatch = DnsWireCodec.parseResponse(wrongTx, expectedTxId = 0x1111)
        assertEquals(DnsWireCodec.ParseResult.TxIdMismatch(0x2222), mismatch)

        val servfail = buildMockAResponse(query, rcode = 2, ipv4 = null)
        val parsed = DnsWireCodec.parseResponse(servfail, expectedTxId = 0x1111) as DnsWireCodec.ParseResult.Valid
        assertEquals(2, parsed.response.rcode)
        assertEquals("SERVFAIL", parsed.response.rcodeName())
    }

    @Test
    fun rejectsMalformedPacketsAndPointerCycles() {
        // Echoed query (QR = 0)
        val query = DnsWireCodec.buildQuery("example.com", txId = 0x3333)
        assertTrue(DnsWireCodec.parseResponse(query, expectedTxId = 0x3333) is DnsWireCodec.ParseResult.Malformed)

        // Too short
        assertTrue(DnsWireCodec.parseResponse(ByteArray(6), expectedTxId = 1) is DnsWireCodec.ParseResult.Malformed)

        // Cyclic compression pointer at offset 12 pointing to offset 12
        val cyclic = byteArrayOf(
            0x00, 0x01, // TXID = 1
            0x81.toByte(), 0x80.toByte(), // QR = 1, NOERROR
            0x00, 0x01, // QDCOUNT = 1
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0xC0.toByte(), 0x0C, // pointer -> offset 12 (self cycle!)
            0x00, 0x01, 0x00, 0x01,
        )
        assertTrue(DnsWireCodec.parseResponse(cyclic, expectedTxId = 1) is DnsWireCodec.ParseResult.Malformed)
    }

    companion object {
        fun buildMockAResponse(
            query: ByteArray,
            rcode: Int,
            ipv4: ByteArray?,
            overrideTxId: Int? = null,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            val txId = overrideTxId ?: (((query[0].toInt() and 0xFF) shl 8) or (query[1].toInt() and 0xFF))
            out.write((txId ushr 8) and 0xFF)
            out.write(txId and 0xFF)
            // QR=1, RD=1, RA=1, RCODE
            out.write(0x81)
            out.write(0x80 or (rcode and 0x0F))
            // QDCOUNT = 1
            out.write(0x00)
            out.write(0x01)
            // ANCOUNT = 1 if ipv4 != null else 0
            out.write(0x00)
            out.write(if (ipv4 != null) 0x01 else 0x00)
            // NSCOUNT = 0, ARCOUNT = 0
            repeat(4) { out.write(0x00) }
            // Echo Question section from query[12..]
            out.write(query, 12, query.size - 12)
            if (ipv4 != null) {
                // Pointer to QNAME at offset 12
                out.write(0xC0)
                out.write(0x0C)
                // TYPE A, CLASS IN
                out.write(0x00); out.write(0x01)
                out.write(0x00); out.write(0x01)
                // TTL = 60
                out.write(0x00); out.write(0x00); out.write(0x00); out.write(0x3C)
                // RDLENGTH = 4
                out.write(0x00); out.write(0x04)
                out.write(ipv4)
            }
            return out.toByteArray()
        }
    }
}
