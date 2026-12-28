package io.concordsurge.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AppVisualInfo(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
)

/**
 * Bounded LRU cache for Android App display labels and downscaled 48x48 icons.
 * Always loads on [Dispatchers.IO] to keep Compose scrolling completely jank-free
 * and prevent main-process memory bloat.
 */
class AppInfoCache(private val context: Context) {
    private val cache = object : LruCache<String, AppVisualInfo>(128) {}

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
        private const val ICON_PX = 64
    }
}
