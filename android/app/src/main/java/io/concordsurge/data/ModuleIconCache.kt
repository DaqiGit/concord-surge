package io.concordsurge.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.concordsurge.core.config.SubscriptionFetcher
import io.concordsurge.core.mitm.MitmModuleIconStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Proxy
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Canonical single-entry-per-asset byte-budgeted LRU cache with lightweight alias resolution.
 * Multiple lookup aliases (file path, remote URL) point to one canonical entry so each unique
 * bitmap consumes only one cache slot and one byte charge.
 */
internal class CanonicalAliasByteCache<V : Any>(
    maxBytes: Int,
    maxEntries: Int,
    sizeOfValue: (V) -> Int,
) {
    private val canonical = ByteLruCache<String, V>(
        maxBytes = maxBytes,
        maxEntries = maxEntries,
        sizeOfValue = sizeOfValue,
    )
    private val aliases = ConcurrentHashMap<String, String>()

    val entryCount: Int
        get() = canonical.entryCount

    val byteSize: Int
        get() = canonical.byteSize

    fun getByCanonical(canonicalKey: String): V? = canonical.get(canonicalKey)

    fun getByAlias(alias: String): V? {
        val target = aliases[alias] ?: return null
        val value = canonical.get(target)
        if (value == null) {
            aliases.remove(alias, target)
        }
        return value
    }

    fun put(canonicalKey: String, aliasKeys: List<String>, value: V) {
        canonical.put(canonicalKey, value)
        for (alias in aliasKeys) {
            if (alias.isNotEmpty()) aliases[alias] = canonicalKey
        }
        if (aliases.size > canonical.entryCount * 4 + 32) {
            pruneDanglingAliases()
        }
    }

    fun registerAliases(canonicalKey: String, aliasKeys: List<String>) {
        if (!canonical.containsKey(canonicalKey)) return
        for (alias in aliasKeys) {
            if (alias.isNotEmpty()) aliases[alias] = canonicalKey
        }
    }

    fun invalidateAliases(aliasKeys: List<String>) {
        val evictedCanonicals = HashSet<String>()
        for (alias in aliasKeys) {
            if (alias.isEmpty()) continue
            aliases.remove(alias)?.let { canonicalKey ->
                evictedCanonicals.add(canonicalKey)
                canonical.remove(canonicalKey)
            }
        }
        if (evictedCanonicals.isNotEmpty()) {
            val it = aliases.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value in evictedCanonicals) it.remove()
            }
        }
    }

    fun evictAll() {
        canonical.evictAll()
        aliases.clear()
    }

    fun trimToEntries(maxEntries: Int) {
        canonical.trimToEntries(maxEntries)
        pruneDanglingAliases()
    }

    fun trimToBytes(maxBytes: Int) {
        canonical.trimToBytes(maxBytes)
        pruneDanglingAliases()
    }

    private fun pruneDanglingAliases() {
        val it = aliases.entries.iterator()
        while (it.hasNext()) {
            if (!canonical.containsKey(it.next().value)) {
                it.remove()
            }
        }
    }
}

/**
 * Byte-budgeted canonical LRU memory cache + shared disk cache loader for MITM module icons.
 *
 * Stores one canonical [ImageBitmap] per unique icon file/URL (mapped via lightweight aliases so
 * the full cache capacity holds unique icons instead of 3x duplicate entries), decodes disk files
 * directly without loading raw bytes onto the Java heap, and supports per-key invalidation so
 * refreshing one module does not recompose every other module row.
 */
@Stable
class ModuleIconCache(
    context: Context,
    private val proxiesProvider: () -> List<Proxy> = { emptyList() },
) {
    private val iconsDir: File = MitmModuleIconStore.iconsDirIn(context.applicationContext.filesDir)
    private val memoryCache = CanonicalAliasByteCache<ImageBitmap>(
        maxBytes = MAX_CACHE_BYTES,
        maxEntries = MAX_ENTRIES,
        sizeOfValue = { bmp -> (bmp.width * bmp.height * 4).coerceAtLeast(1024) },
    )
    private val coalescer = InFlightCoalescer<String, ImageBitmap>()
    private val keyVersions = mutableStateMapOf<String, Int>()

    /** Legacy global revision kept for backward compatibility; prefer [versionFor] per item. */
    var revision by mutableIntStateOf(0)
        private set

    /** Per-module invalidation counter so invalidating one module only recomposes that module. */
    fun versionFor(iconPath: String, iconUrl: String): Int {
        val p = if (iconPath.isNotBlank()) keyVersions[pathAlias(iconPath.trim())] ?: 0 else 0
        val u = if (iconUrl.isNotBlank()) keyVersions[urlAlias(iconUrl.trim())] ?: 0 else 0
        return p + u
    }

    fun evictAll() {
        memoryCache.evictAll()
    }

    fun trimToSize(maxSize: Int) {
        memoryCache.trimToEntries(maxSize.coerceAtLeast(0))
    }

    fun trimToBytes(maxBytes: Int = BACKGROUND_TRIM_BYTES) {
        memoryCache.trimToBytes(maxBytes.coerceAtLeast(0))
    }

    fun invalidate(iconPath: String, iconUrl: String) {
        val cleanPath = iconPath.trim()
        val cleanUrl = iconUrl.trim()
        val aliasesToDrop = buildList(2) {
            if (cleanPath.isNotEmpty()) add(pathAlias(cleanPath))
            if (cleanUrl.isNotEmpty()) add(urlAlias(cleanUrl))
        }
        if (aliasesToDrop.isNotEmpty()) {
            memoryCache.invalidateAliases(aliasesToDrop)
            for (alias in aliasesToDrop) {
                keyVersions[alias] = (keyVersions[alias] ?: 0) + 1
            }
        }
        revision++
    }

    /** Fast O(1) memory-only lookup safe to invoke during composition. */
    fun getCached(iconPath: String, iconUrl: String): ImageBitmap? {
        val cleanPath = iconPath.trim()
        if (cleanPath.isNotEmpty()) {
            memoryCache.getByAlias(pathAlias(cleanPath))?.let { return it }
        }
        val cleanUrl = iconUrl.trim()
        if (cleanUrl.isNotEmpty()) {
            memoryCache.getByAlias(urlAlias(cleanUrl))?.let { return it }
        }
        return null
    }

    suspend fun load(iconPath: String, iconUrl: String): ImageBitmap? {
        val cleanPath = iconPath.trim()
        val cleanUrl = iconUrl.trim()
        if (cleanPath.isEmpty() && cleanUrl.isEmpty()) return null

        val aliasList = buildList(2) {
            if (cleanPath.isNotEmpty()) add(pathAlias(cleanPath))
            if (cleanUrl.isNotEmpty()) add(urlAlias(cleanUrl))
        }

        val fromDisk = withContext(Dispatchers.IO) {
            val diskFile = resolveExistingFile(cleanPath, cleanUrl) ?: return@withContext null
            val versionKey = fileVersionKey(diskFile)
            memoryCache.getByCanonical(versionKey)?.let { cached ->
                memoryCache.registerAliases(versionKey, aliasList)
                return@withContext cached
            }
            val decoded = decodeScaledImageBitmap(diskFile)
            if (decoded != null) {
                memoryCache.put(versionKey, aliasList, decoded)
                decoded
            } else {
                // Remove unreadable/corrupt file so a remote fetch can replace it.
                runCatching { diskFile.delete() }
                null
            }
        }
        if (fromDisk != null) return fromDisk

        if (!MitmModuleIconStore.isHttpUrl(cleanUrl)) return null

        return coalescer.getOrLoad(
            key = cleanUrl,
            fastPath = { getCached(cleanPath, cleanUrl) },
            load = {
                withContext(Dispatchers.IO) {
                    fetchAndCacheRemote(cleanPath, cleanUrl, aliasList)
                }
            },
        )
    }

    private fun fetchAndCacheRemote(
        cleanPath: String,
        cleanUrl: String,
        aliasList: List<String>,
    ): ImageBitmap? {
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
        val canonicalKey = saved?.let(::fileVersionKey) ?: urlAlias(cleanUrl)
        val allAliases = if (saved != null && cleanPath.isEmpty()) {
            aliasList + pathAlias(saved.absolutePath)
        } else {
            aliasList
        }
        memoryCache.put(canonicalKey, allAliases, decoded)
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

    private fun pathAlias(path: String) = "path:$path"

    private fun urlAlias(url: String) = "url:$url"

    private fun fileVersionKey(file: File) = "file:${file.absolutePath}:${file.lastModified()}:${file.length()}"

    /** Decodes directly from [file] on disk without allocating a full-file intermediate [ByteArray]. */
    private fun decodeScaledImageBitmap(file: File): ImageBitmap? {
        val len = runCatching { file.length() }.getOrDefault(0L)
        if (len <= 0L || len > MitmModuleIconStore.MAX_ICON_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, MAX_ICON_PX)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }.getOrNull()
            if (raw != null) {
                return scaleDownIfNeeded(raw, MAX_ICON_PX).asImageBitmap()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return runCatching {
                val source = ImageDecoder.createSource(file)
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
        private const val MAX_ENTRIES = 48
        internal const val MAX_CACHE_BYTES = 4 * 1024 * 1024
        internal const val BACKGROUND_TRIM_BYTES = 1024 * 1024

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
