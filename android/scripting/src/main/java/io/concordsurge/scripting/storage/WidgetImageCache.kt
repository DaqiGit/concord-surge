package io.concordsurge.scripting.storage

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import io.concordsurge.scripting.host.ConcordScriptingHost
import io.concordsurge.scripting.host.ScriptingHostRegistry
import io.concordsurge.scripting.net.ScriptingHttpClient
import java.io.File

/**
 * Bounded memory LRU + disk cache for remote widget images.
 *
 * Uses [ScriptingHttpClient] (proxy-aware with direct fallback & manual redirects),
 * strictly downsamples images to at most [maxDimensionPx] (default 256px), and caps raw download
 * bytes so `RemoteViews` Binder IPC payloads stay tiny and never trigger `TransactionTooLargeException`.
 */
class WidgetImageCache(
    cacheRootDir: File,
    private val host: ConcordScriptingHost = ScriptingHostRegistry.get(),
    private val maxDimensionPx: Int = 256,
    private val maxDownloadBytes: Int = 1024 * 1024,
) {
    private val diskDir = File(cacheRootDir, "widget_images").apply { mkdirs() }

    private val memoryCache = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun loadBitmap(url: String, timeoutMs: Int = 6000): Bitmap? {
        val trimmed = url.trim()
        // Support inline raster data URIs (e.g. data:image/png;base64,...)
        if (trimmed.startsWith("data:image/", ignoreCase = true) && trimmed.contains(";base64,", ignoreCase = true)) {
            val b64 = trimmed.substringAfter(";base64,", "")
            val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return null
            return decodeSampled(bytes)
        }
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return null
        val key = ScriptRepository.sha256Hex(trimmed)

        memoryCache.get(key)?.let { if (!it.isRecycled) return it }

        val diskFile = File(diskDir, "$key.bin")
        if (diskFile.exists() && diskFile.length() in 1..maxDownloadBytes) {
            decodeSampled(diskFile.readBytes())?.let { bmp ->
                memoryCache.put(key, bmp)
                return bmp
            }
        }

        val bytes = runCatching {
            ScriptingHttpClient.downloadBytes(
                url = trimmed,
                host = host,
                maxBytes = maxDownloadBytes,
                timeoutMs = timeoutMs,
            ).bodyBytes
        }.getOrNull() ?: return null

        val bitmap = decodeSampled(bytes) ?: return null
        runCatching {
            pruneDiskCacheIfNeeded()
            diskFile.writeBytes(bytes)
        }
        memoryCache.put(key, bitmap)
        return bitmap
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
