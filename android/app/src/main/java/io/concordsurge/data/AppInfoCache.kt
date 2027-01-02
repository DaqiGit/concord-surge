package io.concordsurge.data

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.concurrent.ConcurrentHashMap

@Immutable
data class AppVisualInfo(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
)

@Immutable
data class InstalledApp(val packageName: String, val label: String, val system: Boolean)

/**
 * Pure-Kotlin, thread-safe LRU cache bounded by both byte budget and entry count.
 * Works identically on Android ART and in JVM unit tests without Android framework stubs.
 */
internal class ByteLruCache<K : Any, V : Any>(
    val maxBytes: Int,
    val maxEntries: Int = Int.MAX_VALUE,
    private val sizeOfValue: (V) -> Int,
) {
    private val lock = Any()
    private val map = LinkedHashMap<K, V>(32, 0.75f, true)
    private var currentBytes = 0

    val byteSize: Int
        get() = synchronized(lock) { currentBytes }

    val entryCount: Int
        get() = synchronized(lock) { map.size }

    fun get(key: K): V? = synchronized(lock) { map[key] }

    fun put(key: K, value: V): V? {
        val itemBytes = sizeOfValue(value).coerceAtLeast(1)
        return synchronized(lock) {
            val previous = map.put(key, value)
            if (previous != null) {
                currentBytes -= sizeOfValue(previous).coerceAtLeast(1)
            }
            currentBytes += itemBytes
            evictToLocked(maxBytes, maxEntries)
            previous
        }
    }

    fun remove(key: K): V? = synchronized(lock) {
        val removed = map.remove(key)
        if (removed != null) {
            currentBytes -= sizeOfValue(removed).coerceAtLeast(1)
            if (map.isEmpty()) currentBytes = 0
        }
        removed
    }

    fun evictAll() {
        synchronized(lock) {
            map.clear()
            currentBytes = 0
        }
    }

    fun trimToEntries(targetEntries: Int) {
        synchronized(lock) {
            evictToLocked(maxBytes, targetEntries.coerceAtLeast(0))
        }
    }

    fun trimToBytes(targetBytes: Int) {
        synchronized(lock) {
            evictToLocked(targetBytes.coerceAtLeast(0), maxEntries)
        }
    }

    fun containsKey(key: K): Boolean = synchronized(lock) { key in map }

    private fun evictToLocked(byteLimit: Int, entryLimit: Int) {
        val it = map.entries.iterator()
        while (it.hasNext() && (currentBytes > byteLimit || map.size > entryLimit)) {
            val eldest = it.next()
            currentBytes -= sizeOfValue(eldest.value).coerceAtLeast(1)
            it.remove()
        }
        if (map.isEmpty()) currentBytes = 0
    }
}

/**
 * Coalesces concurrent loads for the same [key] into a single execution while safely promoting
 * a live waiter if the leading caller's coroutine is cancelled mid-flight.
 */
internal class InFlightCoalescer<K : Any, V> {
    private sealed interface Outcome<out V> {
        data class Done<V>(val value: V?) : Outcome<V>
        data object Cancelled : Outcome<Nothing>
    }

    private val inFlight = ConcurrentHashMap<K, CompletableDeferred<Outcome<V>>>()

    suspend fun getOrLoad(key: K, fastPath: () -> V?, load: suspend () -> V?): V? {
        fastPath()?.let { return it }
        while (true) {
            val fresh = CompletableDeferred<Outcome<V>>()
            val existing = inFlight.putIfAbsent(key, fresh)
            if (existing != null) {
                when (val outcome = existing.await()) {
                    is Outcome.Done -> return outcome.value
                    Outcome.Cancelled -> {
                        fastPath()?.let { return it }
                        continue
                    }
                }
            }
            var outcome: Outcome<V> = Outcome.Cancelled
            try {
                val loaded = load()
                outcome = Outcome.Done(loaded)
                return loaded
            } catch (c: CancellationException) {
                outcome = Outcome.Cancelled
                throw c
            } catch (_: Throwable) {
                outcome = Outcome.Done(null)
                return null
            } finally {
                inFlight.remove(key, fresh)
                fresh.complete(outcome)
            }
        }
    }
}

/**
 * Byte-budgeted LRU cache for Android App display labels and crisp downscaled 96x96 icons.
 * Coalesces concurrent loads per package name so simultaneous list rows share one PackageManager
 * IPC, and always runs on [Dispatchers.IO] to keep Compose scrolling jank-free.
 */
@Stable
class AppInfoCache private constructor(
    private val context: Context?,
    private val loader: suspend (String) -> AppVisualInfo,
    maxEntries: Int = Int.MAX_VALUE,
) {
    constructor(context: Context) : this(
        context = context.applicationContext,
        loader = { pkg -> loadFromPackageManager(context.applicationContext, pkg) },
    )

    internal constructor(
        loader: suspend (String) -> AppVisualInfo,
        maxEntries: Int = 64,
    ) : this(context = null, loader = loader, maxEntries = maxEntries)

    private val cache = ByteLruCache<String, AppVisualInfo>(
        maxBytes = MAX_CACHE_BYTES,
        maxEntries = maxEntries,
        sizeOfValue = ::estimateBytes,
    )
    private val coalescer = InFlightCoalescer<String, AppVisualInfo>()

    fun evictAll() {
        cache.evictAll()
    }

    fun trimToSize(maxSize: Int) {
        cache.trimToEntries(maxSize.coerceAtLeast(0))
    }

    fun trimToBytes(maxBytes: Int = BACKGROUND_TRIM_BYTES) {
        cache.trimToBytes(maxBytes.coerceAtLeast(0))
    }

    fun getCached(packageName: String?): AppVisualInfo? {
        if (packageName.isNullOrBlank()) return null
        return cache.get(packageName)
    }

    suspend fun load(packageName: String?): AppVisualInfo? {
        if (packageName.isNullOrBlank()) return null
        return coalescer.getOrLoad(
            key = packageName,
            fastPath = { cache.get(packageName) },
            load = {
                val loaded = try {
                    loader(packageName)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    AppVisualInfo(packageName = packageName, label = packageName, icon = null)
                }
                cache.put(packageName, loaded)
                loaded
            },
        )
    }

    /** Every installed app that can reach the network, without icons (those load as rows appear). */
    suspend fun listInstalled(): List<InstalledApp> = withContext(Dispatchers.IO) {
        val ctx = checkNotNull(context) { "listInstalled requires an Android Context" }
        val pm = ctx.packageManager
        pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
            .asSequence()
            .filter { it.packageName != ctx.packageName }
            .filter { Manifest.permission.INTERNET in it.requestedPermissions.orEmpty() }
            .mapNotNull { pkg ->
                val app = pkg.applicationInfo ?: return@mapNotNull null
                InstalledApp(
                    packageName = pkg.packageName,
                    label = app.loadLabel(pm).toString().ifBlank { pkg.packageName },
                    system = app.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                )
            }
            .sortedWith(compareBy(Collator.getInstance(), InstalledApp::label))
            .toList()
    }

    companion object {
        internal const val ICON_PX = 96
        internal const val MAX_CACHE_BYTES = 2 * 1024 * 1024
        internal const val BACKGROUND_TRIM_BYTES = 512 * 1024

        private fun estimateBytes(info: AppVisualInfo): Int {
            val bmp = info.icon ?: return 256
            return (bmp.width * bmp.height * 4).coerceAtLeast(256)
        }

        private suspend fun loadFromPackageManager(context: Context, packageName: String): AppVisualInfo =
            withContext(Dispatchers.IO) {
                runCatching {
                    val pm = context.packageManager
                    val appInfo = pm.getApplicationInfo(packageName, 0)
                    val label = pm.getApplicationLabel(appInfo)?.toString()?.takeIf { it.isNotBlank() }
                        ?: packageName
                    val iconBitmap = drawableToSmallImageBitmap(pm.getApplicationIcon(appInfo), ICON_PX)
                    AppVisualInfo(packageName = packageName, label = label, icon = iconBitmap)
                }.getOrElse {
                    AppVisualInfo(packageName = packageName, label = packageName, icon = null)
                }
            }

        private fun drawableToSmallImageBitmap(drawable: Drawable, sizePx: Int): ImageBitmap? {
            return runCatching {
                if (drawable is BitmapDrawable && drawable.bitmap != null) {
                    val src = drawable.bitmap
                    val scaled = if (src.width > sizePx || src.height > sizePx) {
                        Bitmap.createScaledBitmap(src, sizePx, sizePx, true)
                    } else {
                        src
                    }
                    return scaled.asImageBitmap()
                }
                val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, sizePx, sizePx)
                drawable.draw(canvas)
                bitmap.asImageBitmap()
            }.getOrNull()
        }
    }
}
