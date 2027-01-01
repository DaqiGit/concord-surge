package io.concordsurge.scripting.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.RemoteViews
import io.concordsurge.scripting.R
import io.concordsurge.scripting.model.SfSymbolMapper
import io.concordsurge.scripting.model.WidgetColor
import io.concordsurge.scripting.model.WidgetNode
import io.concordsurge.scripting.storage.WidgetImageCache
import kotlin.math.roundToInt

/**
 * Pure native Android [RemoteViews] renderer for [WidgetNode] trees (zero WebView).
 *
 * Enforces strict recursion depth and node count limits and downsamples bitmaps so
 * Launcher Binder IPC stays fast and never hits `TransactionTooLargeException`.
 */
class RemoteViewsRenderer(
    private val context: Context,
    private val imageCache: WidgetImageCache? = null,
) {
    private val density: Float = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private var renderedNodeCount = 0

    fun render(
        root: WidgetNode,
        appWidgetId: Int,
        isDark: Boolean = isSystemDark(context),
    ): RemoteViews {
        renderedNodeCount = 0
        val rootViews = RemoteViews(context.packageName, R.layout.widget_root)
        rootViews.removeAllViews(R.id.widget_content_container)

        val bgArgb = root.widgetBackground?.resolveArgb(isDark)
            ?: root.backgroundColor?.resolveArgb(isDark)
            ?: defaultCardBg(isDark)

        // Draw crisp rounded card background
        val cornerPx = dpToPx(root.cornerRadius ?: 20f).toFloat()
        val bgBitmap = createRoundedRectBitmap(160, 160, bgArgb, cornerPx / 2f)
        rootViews.setImageViewBitmap(R.id.widget_bg_image, bgBitmap)

        // Attach root click intent: widgetUrl if present, otherwise refresh widget
        val rootUrl = root.widgetUrl ?: root.url
        val rootIntent = if (!rootUrl.isNullOrBlank()) {
            createUrlPendingIntent(rootUrl, appWidgetId * 100 + 1)
        } else {
            createRefreshPendingIntent(appWidgetId)
        }
        rootViews.setOnClickPendingIntent(R.id.widget_root_frame, rootIntent)

        // Apply root padding if container
        val pad = root.padding
        if (pad != null) {
            rootViews.setViewPadding(
                R.id.widget_content_container,
                dpToPx(pad.leading),
                dpToPx(pad.top),
                dpToPx(pad.trailing),
                dpToPx(pad.bottom),
            )
        }

        if (root.type in setOf("vstack", "hstack", "zstack", "fragment")) {
            val childView = renderNode(root.copy(padding = null, widgetBackground = null), appWidgetId, isDark, 0)
            if (childView != null) {
                rootViews.addView(R.id.widget_content_container, childView)
            }
        } else {
            val childView = renderNode(root, appWidgetId, isDark, 0)
            if (childView != null) {
                rootViews.addView(R.id.widget_content_container, childView)
            }
        }

        return rootViews
    }

    fun renderStatusCard(
        title: String,
        subtitle: String,
        appWidgetId: Int,
        isError: Boolean = false,
        isDark: Boolean = isSystemDark(context),
    ): RemoteViews {
        val node = WidgetNode(
            type = "vstack",
            alignment = "leading",
            spacing = 6f,
            padding = io.concordsurge.scripting.model.WidgetPadding(14f, 14f, 14f, 14f),
            children = listOf(
                WidgetNode(
                    type = "text",
                    text = title,
                    font = io.concordsurge.scripting.model.WidgetFont(style = "headline"),
                    fontWeight = "semibold",
                    foregroundColor = WidgetColor(value = if (isError) "systemRed" else "label"),
                    lineLimit = 1,
                ),
                WidgetNode(
                    type = "text",
                    text = subtitle,
                    font = io.concordsurge.scripting.model.WidgetFont(style = "caption"),
                    foregroundColor = WidgetColor(value = "secondaryLabel"),
                    lineLimit = 4,
                ),
            ),
        )
        return render(node, appWidgetId, isDark)
    }

    private fun renderNode(
        node: WidgetNode,
        appWidgetId: Int,
        isDark: Boolean,
        depth: Int,
    ): RemoteViews? {
        if (depth > MAX_DEPTH || renderedNodeCount >= MAX_NODES) return null
        renderedNodeCount++

        return when (node.type.lowercase()) {
            "vstack", "fragment" -> renderStack(R.layout.widget_vstack, R.id.widget_vstack, node, appWidgetId, isDark, depth, vertical = true)
            "hstack" -> renderStack(R.layout.widget_hstack, R.id.widget_hstack, node, appWidgetId, isDark, depth, vertical = false)
            "zstack" -> renderZStack(node, appWidgetId, isDark, depth)
            "text" -> renderText(node, isDark)
            "image" -> renderImage(node, isDark)
            "spacer" -> RemoteViews(context.packageName, R.layout.widget_spacer)
            "divider" -> renderDivider(node, isDark)
            "progress", "gauge" -> renderProgress(node, isDark)
            "rectangle", "roundedrectangle", "circle" -> renderShape(node, isDark)
            "link", "button" -> renderActionContainer(node, appWidgetId, isDark, depth)
            else -> null
        }
    }

    private fun renderStack(
        layoutRes: Int,
        containerId: Int,
        node: WidgetNode,
        appWidgetId: Int,
        isDark: Boolean,
        depth: Int,
        vertical: Boolean,
    ): RemoteViews {
        val rv = RemoteViews(context.packageName, layoutRes)
        applyPadding(rv, containerId, node)
        applyBackground(rv, containerId, node, isDark)
        applyGravity(rv, containerId, node.alignment, vertical)

        val spacingPx = dpToPx(node.spacing ?: 0f)
        node.children.forEachIndexed { idx, child ->
            val childRv = renderNode(child, appWidgetId, isDark, depth + 1) ?: return@forEachIndexed
            if (spacingPx > 0 && idx > 0 && child.type != "spacer") {
                val padView = RemoteViews(context.packageName, R.layout.widget_vstack)
                if (vertical) {
                    padView.setViewPadding(R.id.widget_vstack, 0, spacingPx, 0, 0)
                } else {
                    padView.setViewPadding(R.id.widget_vstack, spacingPx, 0, 0, 0)
                }
                padView.addView(R.id.widget_vstack, childRv)
                rv.addView(containerId, padView)
            } else {
                rv.addView(containerId, childRv)
            }
        }
        return rv
    }

    private fun renderZStack(
        node: WidgetNode,
        appWidgetId: Int,
        isDark: Boolean,
        depth: Int,
    ): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_zstack)
        applyPadding(rv, R.id.widget_zstack, node)
        applyBackground(rv, R.id.widget_zstack, node, isDark)
        for (child in node.children) {
            val childRv = renderNode(child, appWidgetId, isDark, depth + 1) ?: continue
            rv.addView(R.id.widget_zstack, childRv)
        }
        return rv
    }

    private fun renderText(node: WidgetNode, isDark: Boolean): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_text)
        val rawText = node.text ?: node.title ?: ""
        val weight = (node.fontWeight ?: node.font?.weight)?.lowercase()
        val isBold = weight in setOf("bold", "semibold", "heavy", "black", "medium")
        if (isBold && rawText.isNotEmpty()) {
            val span = SpannableString(rawText).apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, rawText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            rv.setTextViewText(R.id.widget_text, span)
        } else {
            rv.setTextViewText(R.id.widget_text, rawText)
        }

        val sp = node.font?.resolveSp() ?: 14f
        rv.setTextViewTextSize(R.id.widget_text, TypedValue.COMPLEX_UNIT_SP, sp)

        val fgArgb = node.foregroundColor?.resolveArgb(isDark) ?: defaultTextColor(isDark)
        rv.setTextColor(R.id.widget_text, fgArgb)

        node.lineLimit?.takeIf { it > 0 }?.let { limit ->
            rv.setInt(R.id.widget_text, "setMaxLines", limit)
        }
        when (node.multilineTextAlignment?.lowercase()) {
            "center" -> rv.setInt(R.id.widget_text, "setGravity", Gravity.CENTER_HORIZONTAL)
            "trailing", "right" -> rv.setInt(R.id.widget_text, "setGravity", Gravity.END)
            else -> rv.setInt(R.id.widget_text, "setGravity", Gravity.START)
        }

        applyPadding(rv, R.id.widget_text, node)
        applyBackground(rv, R.id.widget_text, node, isDark)
        return rv
    }

    private fun renderImage(node: WidgetNode, isDark: Boolean): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_image)
        val tint = node.foregroundColor?.resolveArgb(isDark) ?: defaultTextColor(isDark)
        val targetDp = (node.frame?.width ?: node.frame?.height ?: 20f).coerceIn(12f, 128f)
        val targetPx = dpToPx(targetDp).coerceIn(24, 256)

        val remoteUrl = node.imageUrl
        val bitmap: Bitmap? = if (!remoteUrl.isNullOrBlank() && imageCache != null) {
            imageCache.loadBitmap(remoteUrl)
        } else if (!node.systemName.isNullOrBlank()) {
            val mapped = SfSymbolMapper.resolve(node.systemName)
            createGlyphBitmap(mapped.glyph, targetPx, tint)
        } else {
            null
        }

        if (bitmap != null) {
            rv.setImageViewBitmap(R.id.widget_image, bitmap)
        } else {
            rv.setViewVisibility(R.id.widget_image, View.GONE)
        }
        return rv
    }

    private fun renderDivider(node: WidgetNode, isDark: Boolean): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_divider)
        val color = node.foregroundColor?.resolveArgb(isDark)
            ?: if (isDark) 0x33ECF1F1 else 0x260F1C1D
        rv.setInt(R.id.widget_divider, "setBackgroundColor", color)
        return rv
    }

    private fun renderProgress(node: WidgetNode, isDark: Boolean): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_progress)
        val minVal = node.min ?: 0.0
        val maxVal = node.max ?: node.total ?: 1.0
        val current = node.value ?: 0.0
        val span = (maxVal - minVal).takeIf { it > 0.0 } ?: 1.0
        val ratio = ((current - minVal) / span).coerceIn(0.0, 1.0)
        rv.setProgressBar(R.id.widget_progress_bar, 1000, (ratio * 1000.0).roundToInt(), false)

        val label = node.title ?: node.currentValueLabel
        if (!label.isNullOrBlank()) {
            rv.setViewVisibility(R.id.widget_progress_title, View.VISIBLE)
            rv.setTextViewText(R.id.widget_progress_title, label)
            rv.setTextColor(R.id.widget_progress_title, defaultSecondaryColor(isDark))
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val tint = node.foregroundColor?.resolveArgb(isDark)
            if (tint != null) {
                rv.setColorStateList(R.id.widget_progress_bar, "setProgressTintList", ColorStateList.valueOf(tint))
            }
        }
        applyPadding(rv, R.id.widget_progress_container, node)
        return rv
    }

    private fun renderShape(node: WidgetNode, isDark: Boolean): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_image)
        val fill = node.foregroundColor?.resolveArgb(isDark)
            ?: node.backgroundColor?.resolveArgb(isDark)
            ?: WidgetColor.parseColorToken("systemTeal", isDark)!!
        val wPx = dpToPx((node.frame?.width ?: 36f).coerceIn(8f, 160f))
        val hPx = dpToPx((node.frame?.height ?: 16f).coerceIn(8f, 160f))
        val radius = when (node.type.lowercase()) {
            "circle" -> minOf(wPx, hPx) / 2f
            "roundedrectangle" -> dpToPx(node.cornerRadius ?: 8f).toFloat()
            else -> dpToPx(node.cornerRadius ?: 0f).toFloat()
        }
        rv.setImageViewBitmap(R.id.widget_image, createRoundedRectBitmap(wPx, hPx, fill, radius))
        return rv
    }

    private fun renderActionContainer(
        node: WidgetNode,
        appWidgetId: Int,
        isDark: Boolean,
        depth: Int,
    ): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_hstack)
        applyPadding(rv, R.id.widget_hstack, node)
        applyBackground(rv, R.id.widget_hstack, node, isDark)

        if (node.children.isEmpty() && !node.title.isNullOrBlank()) {
            val labelRv = renderText(
                WidgetNode(
                    type = "text",
                    text = node.title,
                    font = node.font ?: io.concordsurge.scripting.model.WidgetFont(style = "subheadline"),
                    fontWeight = node.fontWeight ?: "semibold",
                    foregroundColor = node.foregroundColor ?: WidgetColor(value = "systemTeal"),
                ),
                isDark,
            )
            rv.addView(R.id.widget_hstack, labelRv)
        } else {
            for (child in node.children) {
                val childRv = renderNode(child, appWidgetId, isDark, depth + 1) ?: continue
                rv.addView(R.id.widget_hstack, childRv)
            }
        }

        val url = node.url ?: node.widgetUrl
        val pi = when {
            node.action.equals("refresh", ignoreCase = true) -> createRefreshPendingIntent(appWidgetId)
            !url.isNullOrBlank() -> createUrlPendingIntent(url, appWidgetId * 100 + renderedNodeCount)
            else -> createRefreshPendingIntent(appWidgetId)
        }
        rv.setOnClickPendingIntent(R.id.widget_hstack, pi)
        return rv
    }

    private fun applyPadding(rv: RemoteViews, viewId: Int, node: WidgetNode) {
        val pad = node.padding ?: return
        rv.setViewPadding(
            viewId,
            dpToPx(pad.leading),
            dpToPx(pad.top),
            dpToPx(pad.trailing),
            dpToPx(pad.bottom),
        )
    }

    private fun applyBackground(rv: RemoteViews, viewId: Int, node: WidgetNode, isDark: Boolean) {
        val bg = node.backgroundColor?.resolveArgb(isDark) ?: return
        rv.setInt(viewId, "setBackgroundColor", bg)
    }

    private fun applyGravity(rv: RemoteViews, viewId: Int, alignment: String?, vertical: Boolean) {
        val gravity = when (alignment?.lowercase()) {
            "center" -> Gravity.CENTER
            "trailing", "right" -> if (vertical) Gravity.END else Gravity.CENTER_VERTICAL or Gravity.END
            "top" -> Gravity.TOP
            "bottom" -> Gravity.BOTTOM
            else -> if (vertical) Gravity.START else Gravity.CENTER_VERTICAL or Gravity.START
        }
        rv.setInt(viewId, "setGravity", gravity)
    }

    private fun createUrlPendingIntent(url: String, requestCode: Int): PendingIntent {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createRefreshPendingIntent(appWidgetId: Int): PendingIntent {
        val intent = Intent(context, ScriptWidgetActionReceiver::class.java).apply {
            action = ScriptWidgetProvider.ACTION_REFRESH_WIDGET
            putExtra(ScriptWidgetProvider.EXTRA_WIDGET_ID, appWidgetId)
        }
        return PendingIntent.getBroadcast(
            context,
            appWidgetId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun dpToPx(dp: Float): Int = (dp * density).roundToInt()

    private fun createRoundedRectBitmap(widthPx: Int, heightPx: Int, argb: Int, radiusPx: Float): Bitmap {
        val w = widthPx.coerceIn(4, 256)
        val h = heightPx.coerceIn(4, 256)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argb
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radiusPx, radiusPx, paint)
        return bmp
    }

    private fun createGlyphBitmap(glyph: String, sizePx: Int, argb: Int): Bitmap {
        val s = sizePx.coerceIn(24, 128)
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argb
            textSize = s * 0.72f
            textAlign = Paint.Align.CENTER
        }
        val fm = paint.fontMetrics
        val y = s / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(glyph, s / 2f, y, paint)
        return bmp
    }

    companion object {
        private const val MAX_DEPTH = 8
        private const val MAX_NODES = 64

        fun isSystemDark(context: Context): Boolean =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        private fun defaultCardBg(isDark: Boolean): Int =
            if (isDark) 0xFF16201F.toInt() else 0xFFFCFEFE.toInt()

        private fun defaultTextColor(isDark: Boolean): Int =
            if (isDark) 0xFFECF1F1.toInt() else 0xFF0F1C1D.toInt()

        private fun defaultSecondaryColor(isDark: Boolean): Int =
            if (isDark) 0xFFA0ACAB.toInt() else 0xFF556262.toInt()
    }
}
