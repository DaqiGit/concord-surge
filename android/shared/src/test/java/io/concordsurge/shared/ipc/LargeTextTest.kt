package io.concordsurge.shared.ipc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class LargeTextTest {

    /** Simulates a pipe returning small arbitrary chunks per `read()` call. */
    private class ChunkedInputStream(
        private val data: ByteArray,
        private val maxChunk: Int,
    ) : InputStream() {
        private var pos = 0

        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val toRead = minOf(len, maxChunk, data.size - pos)
            System.arraycopy(data, pos, b, off, toRead)
            pos += toRead
            return toRead
        }
    }

    @Test
    fun readExactlyHandlesEmptySingleAndChunkedPayloads() {
        assertArrayEquals(ByteArray(0), LargeText.readExactly(ByteArrayInputStream(ByteArray(0)), 0))

        val payload = ByteArray(256 * 1024) { i -> (i * 31).toByte() }
        val single = LargeText.readExactly(ByteArrayInputStream(payload), payload.size)
        assertArrayEquals(payload, single)

        val chunked = LargeText.readExactly(ChunkedInputStream(payload, maxChunk = 137), payload.size)
        assertArrayEquals(payload, chunked)
    }

    @Test
    fun readExactlyRejectsTruncatedOversizedAndNegativeLengths() {
        val truncated = runCatching {
            LargeText.readExactly(ChunkedInputStream(ByteArray(100), maxChunk = 17), 128)
        }.exceptionOrNull()
        assertTrue(truncated is IllegalStateException)
        assertEquals("truncated IPC payload: 100/128", truncated?.message)

        val oversized = runCatching {
            LargeText.readExactly(ByteArrayInputStream(ByteArray(101)), 100)
        }.exceptionOrNull()
        assertTrue(oversized is IllegalStateException)

        val negative = runCatching {
            LargeText.readExactly(ByteArrayInputStream(ByteArray(0)), -1)
        }.exceptionOrNull()
        assertTrue(negative is IllegalArgumentException)
    }
}
