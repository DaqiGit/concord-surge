package io.concordsurge.scripting.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.scripting.model.SfSymbolMapper
import io.concordsurge.scripting.model.WidgetFamily
import io.concordsurge.scripting.model.WidgetNode
import io.concordsurge.scripting.storage.ScriptingPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * In-app Jetpack Compose live preview rendering the exact same [WidgetNode] JSON tree
 * used by the native home screen `RemoteViews` renderer.
 */
@Composable
fun WidgetPreviewFrame(
    node: WidgetNode?,
    family: WidgetFamily,
    errorText: String? = null,
    isRunning: Boolean = false,
    onOpenUrl: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val isDark = isSystemInDarkTheme()
    val colors = MaterialTheme.colorScheme
    val (widthDp, heightDp) = when (family) {
        WidgetFamily.SMALL -> 168.dp to 168.dp
        WidgetFamily.MEDIUM -> 336.dp to 168.dp
        WidgetFamily.LARGE -> 336.dp to 316.dp
    }

    val cardBg = node?.widgetBackground?.resolveArgb(isDark)?.let { Color(it) }
        ?: node?.backgroundColor?.resolveArgb(isDark)?.let { Color(it) }
        ?: colors.surfaceContainer

    val corner = (node?.cornerRadius ?: 20f).dp

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(corner),
            color = cardBg,
            shadowElevation = 6.dp,
            modifier = Modifier
                .width(widthDp)
                .height(heightDp)
                .clip(RoundedCornerShape(corner))
                .let { mod ->
                    val targetUrl = node?.widgetUrl ?: node?.url
                    if (!targetUrl.isNullOrBlank()) mod.clickable { onOpenUrl(targetUrl) } else mod
                },
        ) {
            when {
                isRunning -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "执行沙箱中…",
                            fontSize = 13.sp,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                !errorText.isNullOrBlank() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = "运行异常",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.error,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = errorText,
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                node != null -> {
                    Box(modifier = Modifier.fillMaxSize()) {
                        RenderComposeNode(
                            node = node.copy(widgetBackground = null),
                            isDark = isDark,
                            onOpenUrl = onOpenUrl,
                            depth = 0,
                        )
                    }
                }
                else -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "点击「运行」实时预览小部件",
                            fontSize = 13.sp,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderComposeNode(
    node: WidgetNode,
    isDark: Boolean,
    onOpenUrl: (String) -> Unit,
    depth: Int,
) {
    if (depth > 10) return

    var mod: Modifier = Modifier
    node.opacity?.let { mod = mod.alpha(it.coerceIn(0f, 1f)) }
    node.backgroundColor?.resolveArgb(isDark)?.let { argb ->
        val shape = when (node.clipShape?.lowercase()) {
            "circle" -> CircleShape
            else -> RoundedCornerShape((node.cornerRadius ?: 0f).dp)
        }
        mod = mod.clip(shape).background(Color(argb))
    }
    node.padding?.let { pad ->
        mod = mod.padding(
            start = pad.leading.dp,
            top = pad.top.dp,
            end = pad.trailing.dp,
            bottom = pad.bottom.dp,
        )
    }
    node.frame?.let { f ->
        if (f.maxWidthInfinity) mod = mod.fillMaxWidth()
        if (f.maxHeightInfinity) mod = mod.fillMaxHeight()
        if (f.width != null) mod = mod.width(f.width.dp)
        if (f.height != null) mod = mod.height(f.height.dp)
    }

    when (node.type.lowercase()) {
        "vstack", "fragment" -> {
            val hAlign = when (node.alignment?.lowercase()) {
                "center" -> Alignment.CenterHorizontally
                "trailing", "right" -> Alignment.End
                else -> Alignment.Start
            }
            Column(
                modifier = mod.fillMaxWidth(),
                horizontalAlignment = hAlign,
                verticalArrangement = Arrangement.spacedBy((node.spacing ?: 0f).dp),
            ) {
                for (child in node.children) {
                    if (child.type.equals("spacer", ignoreCase = true)) {
                        Spacer(modifier = Modifier.weight(1f, fill = true))
                    } else {
                        RenderComposeNode(child, isDark, onOpenUrl, depth + 1)
                    }
                }
            }
        }

        "hstack" -> {
            val vAlign = when (node.alignment?.lowercase()) {
                "top" -> Alignment.Top
                "bottom" -> Alignment.Bottom
                else -> Alignment.CenterVertically
            }
            Row(
                modifier = mod.fillMaxWidth(),
                verticalAlignment = vAlign,
                horizontalArrangement = Arrangement.spacedBy((node.spacing ?: 0f).dp),
            ) {
                for (child in node.children) {
                    if (child.type.equals("spacer", ignoreCase = true)) {
                        Spacer(modifier = Modifier.weight(1f, fill = true))
                    } else {
                        RenderComposeNode(child, isDark, onOpenUrl, depth + 1)
                    }
                }
            }
        }

        "zstack" -> {
            val align = when (node.alignment?.lowercase()) {
                "topleading" -> Alignment.TopStart
                "toptrailing" -> Alignment.TopEnd
                "bottomleading" -> Alignment.BottomStart
                "bottomtrailing" -> Alignment.BottomEnd
                else -> Alignment.Center
            }
            Box(modifier = mod, contentAlignment = align) {
                for (child in node.children) {
                    RenderComposeNode(child, isDark, onOpenUrl, depth + 1)
                }
            }
        }

        "text" -> {
            val fg = node.foregroundColor?.resolveArgb(isDark)?.let { Color(it) }
                ?: MaterialTheme.colorScheme.onSurface
            val weight = when ((node.fontWeight ?: node.font?.weight)?.lowercase()) {
                "bold", "heavy", "black" -> FontWeight.Bold
                "semibold" -> FontWeight.SemiBold
                "medium" -> FontWeight.Medium
                "light", "thin" -> FontWeight.Light
                else -> FontWeight.Normal
            }
            val family = when (node.font?.design?.lowercase()) {
                "monospaced", "mono" -> FontFamily.Monospace
                "serif" -> FontFamily.Serif
                else -> FontFamily.Default
            }
            val align = when (node.multilineTextAlignment?.lowercase()) {
                "center" -> TextAlign.Center
                "trailing", "right" -> TextAlign.End
                else -> TextAlign.Start
            }
            Text(
                text = node.text ?: node.title.orEmpty(),
                color = fg,
                fontSize = (node.font?.resolveSp() ?: 14f).sp,
                fontWeight = weight,
                fontFamily = family,
                textAlign = align,
                maxLines = node.lineLimit ?: Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
                modifier = mod,
            )
        }

        "image" -> {
            val sizeDp = (node.frame?.width ?: node.frame?.height ?: 18f).coerceIn(12f, 128f).dp
            val tint = node.foregroundColor?.resolveArgb(isDark)?.let { Color(it) }
                ?: MaterialTheme.colorScheme.onSurface

            if (!node.imageUrl.isNullOrBlank()) {
                val context = LocalContext.current
                var bitmap by remember(node.imageUrl) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(node.imageUrl) {
                    bitmap = withContext(Dispatchers.IO) {
                        ScriptingPaths.imageCache(context).loadBitmap(node.imageUrl)
                    }
                }
                val bmp = bitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = if (node.contentMode == "fill") ContentScale.Crop else ContentScale.Fit,
                        modifier = mod
                            .size(sizeDp)
                            .clip(
                                if (node.clipShape.equals("circle", ignoreCase = true)) CircleShape
                                else RoundedCornerShape((node.cornerRadius ?: 6f).dp),
                            ),
                    )
                } else {
                    Icon(
                        imageVector = SfSymbolMapper.resolve("globe").icon,
                        contentDescription = null,
                        tint = tint,
                        modifier = mod.size(sizeDp),
                    )
                }
            } else {
                val mapped = SfSymbolMapper.resolve(node.systemName)
                Icon(
                    imageVector = mapped.icon,
                    contentDescription = mapped.label,
                    tint = tint,
                    modifier = mod.size(sizeDp),
                )
            }
        }

        "spacer" -> {
            Spacer(modifier = Modifier.size((node.minLength ?: 6f).dp))
        }

        "divider" -> {
            val color = node.foregroundColor?.resolveArgb(isDark)?.let { Color(it) }
                ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
            HorizontalDivider(
                modifier = mod.fillMaxWidth(),
                thickness = (node.thickness ?: 0.5f).dp,
                color = color,
            )
        }

        "progress", "gauge" -> {
            val minV = node.min ?: 0.0
            val maxV = node.max ?: node.total ?: 1.0
            val current = node.value ?: 0.0
            val ratio = (((current - minV) / (maxV - minV).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)).toFloat()
            val tint = node.foregroundColor?.resolveArgb(isDark)?.let { Color(it) }
                ?: MaterialTheme.colorScheme.secondary
            Column(modifier = mod.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val label = node.title ?: node.currentValueLabel
                if (!label.isNullOrBlank()) {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                LinearProgressIndicator(
                    progress = { ratio },
                    color = tint,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(RoundedCornerShape(4.dp)),
                )
            }
        }

        "rectangle", "roundedrectangle", "circle" -> {
            val fill = node.foregroundColor?.resolveArgb(isDark)?.let { Color(it) }
                ?: node.backgroundColor?.resolveArgb(isDark)?.let { Color(it) }
                ?: MaterialTheme.colorScheme.secondary
            val shape = when (node.type.lowercase()) {
                "circle" -> CircleShape
                "roundedrectangle" -> RoundedCornerShape((node.cornerRadius ?: 8f).dp)
                else -> RoundedCornerShape((node.cornerRadius ?: 0f).dp)
            }
            Box(
                modifier = mod
                    .size(
                        width = (node.frame?.width ?: 32f).dp,
                        height = (node.frame?.height ?: 16f).dp,
                    )
                    .clip(shape)
                    .background(fill),
            )
        }

        "link", "button" -> {
            val url = node.url ?: node.widgetUrl
            Row(
                modifier = mod
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !url.isNullOrBlank()) {
                        if (!url.isNullOrBlank()) onOpenUrl(url)
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (node.children.isEmpty() && !node.title.isNullOrBlank()) {
                    Text(
                        text = node.title,
                        color = node.foregroundColor?.resolveArgb(isDark)?.let { Color(it) }
                            ?: MaterialTheme.colorScheme.secondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                } else {
                    for (child in node.children) {
                        RenderComposeNode(child, isDark, onOpenUrl, depth + 1)
                    }
                }
            }
        }
    }
}
