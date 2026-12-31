package io.concordsurge.data

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.concurrent.ConcurrentHashMap

data class AppVisualInfo(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
)

data class InstalledApp(val packageName: String, val label: String, val system: Boolean)

/**
 * Bounded LRU cache with concurrent in-flight deduplication for Android App display labels and
 * downscaled 48x48 icons. Always loads on [Dispatchers.IO] to keep Compose scrolling jank-free
 * and prevent main-process memory bloat or duplicate PackageManager IPC storms.
 */
class AppInfoCache private constructor(
    private val context: Context?,
    private val loader: suspend (String) -> AppVisualInfo,
    private val maxEntries: Int = 64,
) {
    constructor(context: Context) : this(
        context = context.applicationContext,
        loader = { pkg -> loadFromPackageManager(context.applicationContext, pkg) },
    )

    internal constructor(
        loader: suspend (String) -> AppVisualInfo,
        maxEntries: Int = 64,
    ) : this(context = null, loader = loader, maxEntries = maxEntries)

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, AppVisualInfo>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AppVisualInfo>?): Boolean =
            size > maxEntries
    }
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<AppVisualInfo>>()

    fun evictAll() {
        synchronized(cacheLock) {
            cache.clear()
        }
    }

    fun trimToSize(maxSize: Int) {
        val target = maxSize.coerceAtLeast(0)
        synchronized(cacheLock) {
            val it = cache.entries.iterator()
            while (cache.size > target && it.hasNext()) {
                it.next()
                it.remove()
            }
        }
    }

    fun getCached(packageName: String?): AppVisualInfo? {
        if (packageName.isNullOrBlank()) return null
        return synchronized(cacheLock) { cache[packageName] }
    }

    private fun putCached(packageName: String, info: AppVisualInfo) {
        synchronized(cacheLock) {
            cache[packageName] = info
        }
    }

    suspend fun load(packageName: String?): AppVisualInfo? {
        if (packageName.isNullOrBlank()) return null
        getCached(packageName)?.let { return it }

        val fresh = CompletableDeferred<AppVisualInfo>()
        val existing = inFlight.putIfAbsent(packageName, fresh)
        if (existing != null) return existing.await()

        return try {
            val loaded = getCached(packageName) ?: withContext(NonCancellable) {
                runCatching { loader(packageName) }.getOrElse {
                    AppVisualInfo(packageName = packageName, label = packageName, icon = null)
                }
            }.also { putCached(packageName, it) }
            fresh.complete(loaded)
            loaded
        } catch (ce: CancellationException) {
            fresh.cancel(ce)
            throw ce
        } finally {
            inFlight.remove(packageName, fresh)
        }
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
        private const val ICON_PX = 48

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
