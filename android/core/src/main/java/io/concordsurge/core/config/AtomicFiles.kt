package io.concordsurge.core.config

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Replaces the file's content in one step, so a killed process never leaves a half-written file. */
internal fun File.writeAtomically(bytes: ByteArray) {
    val tmp = File(parentFile, "$name.tmp")
    FileOutputStream(tmp).use { out ->
        out.write(bytes)
        out.fd.sync()
    }
    if (!tmp.renameTo(this)) {
        tmp.delete()
        throw IOException("无法写入 $name")
    }
}
