package io.concordsurge.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.concordsurge.core.config.SubscriptionFetcher
import io.concordsurge.core.mitm.MitmModuleIconStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Proxy
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bounded LRU memory cache + shared disk cache loader for MITM module icons.
 *
 * Reads icons already cached by `:core` on install/update, and lazily fetches remote icons
 * (routed through Concord's active local proxy when VPN/core is running) for previously
 * imported modules or modules whose icon failed while offline.
 */
class ModuleIconCache(
    context: Context,
    private val proxiesProvider: () -> List<Proxy> = { emptyList() },
) {
    private val iconsDir: File = MitmModuleIconStore.iconsDirIn(context.applicationContext.filesDir)
    private val memoryCache = object : LruCache<String, ImageBitmap>(48) {}
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ImageBitmap?>>()

    var revision by mutableIntStateOf(0)
        private set

    fun evictAll() {
        memoryCache.evictAll()
    }

    fun trimToSize(maxSize: Int) {
        memoryCache.trimToSize(maxSize.coerceAtLeast(0))
    }

    fun invalidate(iconPath: String, iconUrl: String) {
        if (iconPath.isNotBlank()) memoryCache.remove(pathAlias(iconPath))
        if (iconUrl.isNotBlank()) memoryCache.remove(urlAlias(iconUrl))
        revision++
    }

    /** Fast O(1) memory-only lookup safe to invoke during composition. */
    fun getCached(iconPath: String, iconUrl: String): ImageBitmap? {
        if (iconPath.isNotBlank()) {
            memoryCache.get(pathAlias(iconPath))?.let { return it }
        }
        if (iconUrl.isNotBlank()) {
            memoryCache.get(urlAlias(iconUrl))?.let { return it }
        }
        return null
    }

    suspend fun load(iconPath: String, iconUrl: String): ImageBitmap? {
        val cleanPath = iconPath.trim()
        val cleanUrl = iconUrl.trim()
        if (cleanPath.isEmpty() && cleanUrl.isEmpty()) return null

        val fromDisk = withContext(Dispatchers.IO) {
            val diskFile = resolveExistingFile(cleanPath, cleanUrl) ?: return@withContext null
            val versionKey = fileVersionKey(diskFile)
            memoryCache.get(versionKey)?.let { cached ->
                putAliases(cleanPath, cleanUrl, cached)
                return@withContext cached
            }
            val decoded = decodeScaledImageBitmap(diskFile)
            if (decoded != null) {
                memoryCache.put(versionKey, decoded)
                putAliases(cleanPath, cleanUrl, decoded)
                decoded
            } else {
                // Remove unreadable/corrupt file so a remote fetch can replace it.
                runCatching { diskFile.delete() }
                null
            }
        }
        if (fromDisk != null) return fromDisk

        if (!MitmModuleIconStore.isHttpUrl(cleanUrl)) return null

        val fresh = CompletableDeferred<ImageBitmap?>()
        val existing = inFlight.putIfAbsent(cleanUrl, fresh)
        if (existing != null) return existing.await()

        return try {
            val downloaded = withContext(Dispatchers.IO) {
                fetchAndCacheRemote(cleanPath, cleanUrl)
            }
            fresh.complete(downloaded)
            downloaded
        } catch (_: Throwable) {
            fresh.complete(null)
            null
        } finally {
            inFlight.remove(cleanUrl, fresh)
        }
    }

    private fun fetchAndCacheRemote(cleanPath: String, cleanUrl: String): ImageBitmap? {
        val download = runCatching {
            SubscriptionFetcher.downloadBytes(
                urlString = cleanUrl,
                userAgent = "Surge/5",
                proxies = proxiesProvider(),
                maxBytes = MitmModuleIconStore.MAX_ICON_BYTES,
                connectTimeoutMs = MitmModuleIconStore.ICON_CONNECT_TIMEOUT_MS,
                readTimeoutMs = MitmModuleIconStore.ICON_READ_TIMEOUT_MS,
                accept = "image/*,*/*;q=0.8",
            )
        }.getOrNull() ?: return null

        val bytes = download.bytes
        if (!MitmModuleIconStore.looksLikeSupportedRasterImage(bytes)) return null
        val decoded = decodeScaledImageBitmap(bytes) ?: return null
        val saved = runCatching { MitmModuleIconStore.saveIfValid(iconsDir, cleanUrl, bytes) }.getOrNull()
        if (saved != null) {
            memoryCache.put(fileVersionKey(saved), decoded)
        }
        putAliases(cleanPath, cleanUrl, decoded)
        return decoded
    }

    private fun resolveExistingFile(cleanPath: String, cleanUrl: String): File? {
        if (cleanPath.isNotEmpty()) {
            val direct = File(cleanPath)
            if (direct.isFile && direct.length() > 0L) return direct
        }
        if (cleanUrl.isNotEmpty()) {
            val byUrl = MitmModuleIconStore.iconFileForSource(iconsDir, cleanUrl)
            if (byUrl.isFile && byUrl.length() > 0L) return byUrl
        }
        return null
    }

    private fun putAliases(cleanPath: String, cleanUrl: String, bitmap: ImageBitmap) {
        if (cleanPath.isNotEmpty()) memoryCache.put(pathAlias(cleanPath), bitmap)
        if (cleanUrl.isNotEmpty()) memoryCache.put(urlAlias(cleanUrl), bitmap)
    }

    private fun pathAlias(path: String) = "path:$path"

    private fun urlAlias(url: String) = "url:$url"

    private fun fileVersionKey(file: File) = "file:${file.absolutePath}:${file.lastModified()}:${file.length()}"

    private fun decodeScaledImageBitmap(file: File): ImageBitmap? {
        val bytes = runCatching {
            if (file.length() <= 0L || file.length() > MitmModuleIconStore.MAX_ICON_BYTES) return null
            file.readBytes()
        }.getOrNull() ?: return null
        return decodeScaledImageBitmap(bytes)
    }

    private fun decodeScaledImageBitmap(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty() || bytes.size > MitmModuleIconStore.MAX_ICON_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, MAX_ICON_PX)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
            if (raw != null) {
                return scaleDownIfNeeded(raw, MAX_ICON_PX).asImageBitmap()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return runCatching {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val (w, h) = scaledDimensions(info.size.width, info.size.height, MAX_ICON_PX)
                    if (w > 0 && h > 0) decoder.setTargetSize(w, h)
                }
                decoded.asImageBitmap()
            }.getOrNull()
        }
        return null
    }

    private fun scaleDownIfNeeded(src: Bitmap, maxPx: Int): Bitmap {
        val (targetW, targetH) = scaledDimensions(src.width, src.height, maxPx)
        if (targetW >= src.width && targetH >= src.height) return src
        val scaled = Bitmap.createScaledBitmap(src, targetW, targetH, true)
        if (scaled !== src) src.recycle()
        return scaled
    }

    companion object {
        private const val MAX_ICON_PX = 144

        internal fun computeSampleSize(width: Int, height: Int, maxPx: Int): Int {
            var sample = 1
            while ((width / (sample * 2)) >= maxPx && (height / (sample * 2)) >= maxPx) {
                sample *= 2
            }
            return sample
        }

        internal fun scaledDimensions(width: Int, height: Int, maxPx: Int): Pair<Int, Int> {
            if (width <= 0 || height <= 0) return 0 to 0
            val largest = max(width, height)
            if (largest <= maxPx) return width to height
            val ratio = maxPx.toFloat() / largest.toFloat()
            return max(1, (width * ratio).roundToInt()) to max(1, (height * ratio).roundToInt())
        }
    }
}
