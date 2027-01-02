package io.concordsurge.shared.ipc

import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Text of any size as an AIDL argument or return value.
 *
 * All transactions of a process share one Binder buffer of about 1 MiB, so a long node list or a
 * large profile sent as a `String` fails with `TransactionTooLargeException`. Small values travel
 * inline; larger ones are streamed through a pipe whose read end is what the parcel carries.
 */
class LargeText(val value: String) : Parcelable {

    override fun describeContents(): Int = Parcelable.CONTENTS_FILE_DESCRIPTOR

    override fun writeToParcel(dest: Parcel, flags: Int) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size <= INLINE_LIMIT_BYTES) {
            dest.writeInt(KIND_INLINE)
            dest.writeByteArray(bytes)
            return
        }
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        dest.writeInt(KIND_PIPE)
        dest.writeInt(bytes.size)
        // The parcel keeps its own duplicate of the read end.
        readEnd.use { dest.writeFileDescriptor(it.fileDescriptor) }
        try {
            submitPipeWrite {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { it.write(bytes) }
                } catch (_: IOException) {
                    // The peer went away or dropped the transaction.
                }
            }
        } catch (t: Throwable) {
            runCatching { writeEnd.close() }
            throw t
        }
    }

    companion object {
        const val INLINE_LIMIT_BYTES = 64 * 1024
        internal const val MAX_PIPE_WRITER_THREADS = 8
        private const val PIPE_WRITER_KEEP_ALIVE_SECONDS = 15L
        private const val KIND_INLINE = 0
        private const val KIND_PIPE = 1

        private val threadCounter = AtomicInteger(1)

        /**
         * Shared bounded daemon pool for pipe writes: scales up to [MAX_PIPE_WRITER_THREADS]
         * on demand and automatically tears down idle threads after 15 seconds so background
         * processes retain zero idle stacks while eliminating thread-per-call OS churn.
         */
        internal val pipeExecutor: ThreadPoolExecutor = ThreadPoolExecutor(
            MAX_PIPE_WRITER_THREADS,
            MAX_PIPE_WRITER_THREADS,
            PIPE_WRITER_KEEP_ALIVE_SECONDS,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            ThreadFactory { task ->
                Thread(task, "ipc-large-text-${threadCounter.getAndIncrement()}").apply {
                    isDaemon = true
                }
            },
        ).apply {
            allowCoreThreadTimeOut(true)
        }

        internal fun submitPipeWrite(task: () -> Unit) {
            pipeExecutor.execute(task)
        }

        /**
         * Reads [expected] bytes from [input] into a single pre-sized buffer without intermediate
         * `ByteArrayOutputStream` growth copies, failing cleanly if the stream hits EOF early.
         */
        internal fun readFully(input: InputStream, expected: Int): ByteArray {
            require(expected >= 0) { "invalid IPC payload length: $expected" }
            if (expected == 0) return ByteArray(0)
            val bytes = ByteArray(expected)
            var offset = 0
            while (offset < expected) {
                val read = input.read(bytes, offset, expected - offset)
                if (read < 0) {
                    throw IllegalStateException("truncated IPC payload: $offset/$expected")
                }
                offset += read
            }
            return bytes
        }

        /**
         * Reads exactly [expected] bytes into a single pre-sized buffer and verifies the stream
         * reaches EOF immediately afterwards (catching both truncated and oversized pipes).
         */
        internal fun readExactly(input: InputStream, expected: Int): ByteArray {
            val buffer = readFully(input, expected)
            val extra = input.read()
            check(extra < 0) { "oversized IPC payload: expected $expected bytes" }
            return buffer
        }

        @JvmField
        val CREATOR: Parcelable.Creator<LargeText> = object : Parcelable.Creator<LargeText> {
            override fun createFromParcel(source: Parcel): LargeText {
                if (source.readInt() == KIND_INLINE) {
                    return LargeText((source.createByteArray() ?: ByteArray(0)).toString(Charsets.UTF_8))
                }
                val expected = source.readInt()
                val pfd = checkNotNull(source.readFileDescriptor()) { "missing pipe" }
                val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { readExactly(it, expected) }
                return LargeText(bytes.toString(Charsets.UTF_8))
            }

            override fun newArray(size: Int): Array<LargeText?> = arrayOfNulls(size)
        }
    }
}
