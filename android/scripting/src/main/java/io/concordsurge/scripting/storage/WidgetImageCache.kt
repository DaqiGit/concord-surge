package io.concordsurge.scripting.storage

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Bounded memory LRU + disk cache for remote widget images.
 *
 * Strictly downsamples images to at most [maxDimensionPx] (default 256px) and caps raw download
 * bytes so `RemoteViews` Binder IPC payloads stay tiny and never trigger `TransactionTooLargeException`.
 */
class WidgetImageCache(
    cacheRootDir: File,
    private val maxDimensionPx: Int = 256,
    private val maxDownloadBytes: Int = 1024 * 1024,
) {
    private val diskDir = File(cacheRootDir, "widget_images").apply { mkdirs() }

    private val memoryCache = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun loadBitmap(url: String, timeoutMs: Int = 4000): Bitmap? {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val key = ScriptRepository.sha256Hex(url)

        memoryCache.get(key)?.let { if (!it.isRecycled) return it }

        val diskFile = File(diskDir, "$key.bin")
        if (diskFile.exists() && diskFile.length() in 1..maxDownloadBytes) {
            decodeSampled(diskFile.readBytes())?.let { bmp ->
                memoryCache.put(key, bmp)
                return bmp
            }
        }

        val bytes = downloadBounded(url, timeoutMs) ?: return null
        val bitmap = decodeSampled(bytes) ?: return null
        runCatching {
            pruneDiskCacheIfNeeded()
            diskFile.writeBytes(bytes)
        }
        memoryCache.put(key, bitmap)
        return bitmap
    }

    private fun downloadBounded(urlStr: String, timeoutMs: Int): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                requestMethod = "GET"
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > maxDownloadBytes) return null
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun decodeSampled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > maxDimensionPx || bounds.outHeight / sampleSize > maxDimensionPx) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }

    private fun pruneDiskCacheIfNeeded() {
        val files = diskDir.listFiles() ?: return
        if (files.size <= 32) return
        files.sortedBy { it.lastModified() }
            .take(files.size - 24)
            .forEach { it.delete() }
    }
}
