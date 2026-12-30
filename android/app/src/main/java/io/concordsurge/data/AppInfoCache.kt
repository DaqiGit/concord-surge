package io.concordsurge.data

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator

data class AppVisualInfo(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
)

data class InstalledApp(val packageName: String, val label: String, val system: Boolean)

/**
 * Bounded LRU cache for Android App display labels and downscaled 48x48 icons.
 * Always loads on [Dispatchers.IO] to keep Compose scrolling completely jank-free
 * and prevent main-process memory bloat.
 */
class AppInfoCache(private val context: Context) {
    private val cache = object : LruCache<String, AppVisualInfo>(64) {}

    fun evictAll() {
        cache.evictAll()
    }

    fun trimToSize(maxSize: Int) {
        cache.trimToSize(maxSize.coerceAtLeast(0))
    }

    fun getCached(packageName: String?): AppVisualInfo? {
        if (packageName.isNullOrBlank()) return null
        return cache.get(packageName)
    }

    suspend fun load(packageName: String?): AppVisualInfo? {
        if (packageName.isNullOrBlank()) return null
        cache.get(packageName)?.let { return it }
        val loaded = withContext(Dispatchers.IO) {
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
        cache.put(packageName, loaded)
        return loaded
    }

    /** Every installed app that can reach the network, without icons (those load as rows appear). */
    suspend fun listInstalled(): List<InstalledApp> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
            .asSequence()
            .filter { it.packageName != context.packageName }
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

    companion object {
        private const val ICON_PX = 48
    }
}
