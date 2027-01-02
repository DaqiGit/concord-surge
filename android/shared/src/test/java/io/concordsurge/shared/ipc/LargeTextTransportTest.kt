package io.concordsurge.shared.ipc

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LargeTextTransportTest {

    /** Simulates chunked kernel pipe reads returning small slices per call. */
    private class FragmentedInputStream(
        private val data: ByteArray,
        private val maxChunk: Int = 7,
    ) : InputStream() {
        private var pos = 0

        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val count = minOf(len, maxChunk, data.size - pos)
            System.arraycopy(data, pos, b, off, count)
            pos += count
            return count
        }
    }

    @Test
    fun readFullyHandlesEmptyFragmentedAndLargeUtf8Payloads() {
        assertArrayEquals(ByteArray(0), LargeText.readFully(ByteArrayInputStream(ByteArray(0)), 0))

        val utf8Payload = ("你好 Concord Surge — 潮汐 🚀\n".repeat(4_000)).toByteArray(Charsets.UTF_8)
        assertTrue(utf8Payload.size > LargeText.INLINE_LIMIT_BYTES)

        val direct = LargeText.readFully(ByteArrayInputStream(utf8Payload), utf8Payload.size)
        assertArrayEquals(utf8Payload, direct)

        val fragmented = LargeText.readFully(FragmentedInputStream(utf8Payload, maxChunk = 13), utf8Payload.size)
        assertArrayEquals(utf8Payload, fragmented)
    }

    @Test
    fun readFullyRejectsTruncatedAndNegativeLengths() {
        val truncated = ByteArray(100) { it.toByte() }
        try {
            LargeText.readFully(FragmentedInputStream(truncated, maxChunk = 11), 256)
            fail("Expected IllegalStateException on truncated payload")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("100/256"))
        }

        try {
            LargeText.readFully(ByteArrayInputStream(ByteArray(0)), -1)
            fail("Expected IllegalArgumentException on negative expected size")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun pooledPipeExecutorHandles200ConcurrentLargeTransfersWithBoundedDaemonThreads() {
        val readerThreadCount = 16
        val transfersPerReader = 13 // 208 >64 KiB concurrent pipe transfers total
        val payloadBase = ("payload-chunk-0123456789abcdef\n".repeat(2_200)).toByteArray(Charsets.UTF_8)
        assertTrue(payloadBase.size > LargeText.INLINE_LIMIT_BYTES)

        val errors = CopyOnWriteArrayList<Throwable>()
        val completed = AtomicInteger(0)
        val observedThreadNames = CopyOnWriteArrayList<String>()
        val latch = CountDownLatch(readerThreadCount)

        val readers = List(readerThreadCount) { workerIdx ->
            Thread {
                try {
                    for (iter in 0 until transfersPerReader) {
                        val marker = ((workerIdx shl 4) xor iter).toByte()
                        val payload = payloadBase.copyOf()
                        payload[0] = marker
                        payload[payload.lastIndex] = marker

                        val pipeIn = PipedInputStream(64 * 1024)
                        val pipeOut = PipedOutputStream(pipeIn)
                        LargeText.submitPipeWrite {
                            val current = Thread.currentThread()
                            if (!current.isDaemon || !current.name.startsWith("ipc-large-text-")) {
                                errors.add(AssertionError("Unexpected pipe writer thread: ${current.name} daemon=${current.isDaemon}"))
                            }
                            if (observedThreadNames.size < 32) observedThreadNames.add(current.name)
                            pipeOut.use { it.write(payload) }
                        }
                        val readBack = pipeIn.use { LargeText.readFully(it, payload.size) }
                        assertArrayEquals(payload, readBack)
                        completed.incrementAndGet()
                    }
                } catch (t: Throwable) {
                    errors.add(t)
                } finally {
                    latch.countDown()
                }
            }.apply { start() }
        }

        assertTrue("Pipe transfers timed out", latch.await(15, TimeUnit.SECONDS))
        readers.forEach { it.join(2_000L) }

        assertTrue("Unexpected transfer errors: $errors", errors.isEmpty())
        assertEquals(readerThreadCount * transfersPerReader, completed.get())
        assertTrue(
            "Expected bounded pool <= ${LargeText.MAX_PIPE_WRITER_THREADS}, got ${LargeText.pipeExecutor.largestPoolSize}",
            LargeText.pipeExecutor.largestPoolSize in 1..LargeText.MAX_PIPE_WRITER_THREADS,
        )
        assertTrue(observedThreadNames.isNotEmpty())
    }
}
