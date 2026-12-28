package io.concordsurge.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Exports Concord's MITM Root CA PEM to the public `Downloads/ConcordSurge-CA.crt` path
 * so users can easily install it from Android System Security Settings.
 */
object CaExporter {
    const val FILE_NAME = "ConcordSurge-CA.crt"

    suspend fun exportToDownloads(context: Context, pemContent: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(pemContent.isNotBlank()) { "CA 证书内容为空" }
                val bytes = pemContent.toByteArray(Charsets.UTF_8)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    // Remove any previous copy with the same display name so filename stays clean.
                    runCatching {
                        resolver.delete(
                            collection,
                            "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                            arrayOf(FILE_NAME),
                        )
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME)
                        put(MediaStore.Downloads.MIME_TYPE, "application/x-x509-ca-cert")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(collection, values)
                        ?: error("无法写入 Downloads 目录")
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: error("无法打开目标输出流")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    "Downloads/$FILE_NAME"
                } else {
                    @Suppress("DEPRECATION")
                    val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    downloads.mkdirs()
                    val outFile = File(downloads, FILE_NAME)
                    outFile.writeBytes(bytes)
                    outFile.absolutePath
                }
            }
        }
}
