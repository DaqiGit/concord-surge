package io.concordsurge.shared.ipc

import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import java.io.IOException
import kotlin.concurrent.thread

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
        thread(name = "ipc-large-text", isDaemon = true) {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { it.write(bytes) }
            } catch (_: IOException) {
                // The peer went away or dropped the transaction.
            }
        }
    }

    companion object {
        const val INLINE_LIMIT_BYTES = 64 * 1024
        private const val KIND_INLINE = 0
        private const val KIND_PIPE = 1

        @JvmField
        val CREATOR: Parcelable.Creator<LargeText> = object : Parcelable.Creator<LargeText> {
            override fun createFromParcel(source: Parcel): LargeText {
                if (source.readInt() == KIND_INLINE) {
                    return LargeText((source.createByteArray() ?: ByteArray(0)).toString(Charsets.UTF_8))
                }
                val expected = source.readInt()
                val pfd = checkNotNull(source.readFileDescriptor()) { "missing pipe" }
                val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
                check(bytes.size == expected) { "truncated IPC payload: ${bytes.size}/$expected" }
                return LargeText(bytes.toString(Charsets.UTF_8))
            }

            override fun newArray(size: Int): Array<LargeText?> = arrayOfNulls(size)
        }
    }
}
