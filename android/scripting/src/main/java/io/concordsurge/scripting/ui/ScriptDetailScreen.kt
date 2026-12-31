package io.concordsurge.scripting.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.scripting.host.ConcordScriptingHost
import io.concordsurge.scripting.jni.ScriptExecutionEngine
import io.concordsurge.scripting.model.ScriptExecutionResult
import io.concordsurge.scripting.model.ScriptRecord
import io.concordsurge.scripting.model.WidgetFamily
import io.concordsurge.scripting.storage.ScriptRepository
import io.concordsurge.scripting.widget.ScriptWidgetProvider
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScriptDetailScreen(
    script: ScriptRecord,
    repository: ScriptRepository,
    host: ConcordScriptingHost,
    onBack: () -> Unit,
    onSaved: (ScriptRecord) -> Unit,
    onDuplicated: (ScriptRecord) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme

    var name by remember(script.id) { mutableStateOf(script.name) }
    var source by remember(script.id) { mutableStateOf(repository.readSource(script.id)) }
    var parameter by remember(script.id) { mutableStateOf(script.defaultParameter) }
    var envMap by remember(script.id) {
        val merged = linkedMapOf<String, String>()
        script.envSchema.forEach { f -> merged[f.key] = f.defaultValue }
        merged.putAll(script.envValues)
        mutableStateOf<Map<String, String>>(merged)
    }
    var selectedFamily by remember(script.id) { mutableStateOf(WidgetFamily.MEDIUM) }
    var isRunning by remember(script.id) { mutableStateOf(false) }
    var lastResult by remember(script.id) { mutableStateOf<ScriptExecutionResult?>(null) }
    var dirty by remember(script.id) { mutableStateOf(false) }

    val engine = remember(repository, host) {
        ScriptExecutionEngine(
            context = context.applicationContext,
            repository = repository,
            concordHost = host,
            onReloadAllWidgets = { ScriptWidgetProvider.reloadAllWidgets(context.applicationContext) },
        )
    }

    fun executeNow(family: WidgetFamily = selectedFamily) {
        scope.launch {
            isRunning = true
            val res = engine.runSource(
                scriptId = script.id,
                scriptName = name,
                source = source,
                type = script.type,
                parameter = parameter.trim(),
                env = envMap,
                family = family,
                persistStats = true,
            )
            lastResult = res
            isRunning = false
        }
    }

    // Auto-run once on open for immediate live preview
    LaunchedEffect(script.id) {
        executeNow(selectedFamily)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding(),
    ) {
        // Header Bar (Tide ink style)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "返回",
                    tint = colors.onSurface,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${script.type.label}${if (dirty) " · 未保存" else ""}",
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = {
                    val saved = repository.saveScript(
                        script.copy(
                            name = name.trim().ifBlank { script.name },
                            defaultParameter = parameter.trim(),
                            envValues = envMap,
                        ),
                        source,
                    )
                    dirty = false
                    onSaved(saved)
                    Toast.makeText(context, "已保存脚本", Toast.LENGTH_SHORT).show()
                },
            ) {
                Icon(Icons.Outlined.Save, contentDescription = "保存", tint = colors.onSurface)
            }
            IconButton(
                onClick = {
                    repository.duplicateScript(script.id)?.let { copy ->
                        onDuplicated(copy)
                        Toast.makeText(context, "已复制为 ${copy.name}", Toast.LENGTH_SHORT).show()
                    }
                },
            ) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = "复制", tint = colors.onSurface)
            }
            IconButton(
                onClick = {
                    val ok = ScriptWidgetProvider.requestPinWidget(
                        context = context,
                        scriptId = script.id,
                        parameter = parameter.trim(),
                    )
                    Toast.makeText(
                        context,
                        if (ok) "已向桌面发起添加小部件请求" else "当前桌面不支持直接钉选，请在桌面小部件列表中添加 Concord Script Widget",
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            ) {
                Icon(Icons.Outlined.PushPin, contentDescription = "添加到桌面", tint = colors.onSurface)
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = colors.primary,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(enabled = !isRunning) { executeNow(selectedFamily) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        tint = colors.onPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = if (isRunning) "运行中" else "运行",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onPrimary,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Family segmented selector (Small / Medium / Large)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceContainerHigh)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(
                    WidgetFamily.SMALL to "Small",
                    WidgetFamily.MEDIUM to "Medium",
                    WidgetFamily.LARGE to "Large",
                ).forEach { (fam, label) ->
                    val selected = fam == selectedFamily
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) colors.primary else Color.Transparent)
                            .clickable {
                                selectedFamily = fam
                                executeNow(fam)
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                        )
                    }
                }
            }

            // Live Compose Widget Preview
            WidgetPreviewFrame(
                node = lastResult?.widgetTree,
                family = selectedFamily,
                errorText = lastResult?.takeIf { !it.ok }?.let { formatErrorBanner(it) },
                isRunning = isRunning,
                onOpenUrl = { url ->
                    if (!host.openAppUrl(url)) {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    }
                },
            )

            // Telemetry bar: Compile ms, Run ms, Peak JS memory
            lastResult?.let { res ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainer,
                    shadowElevation = 3.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        MetricCell(
                            label = if (res.cacheHit) "转译（缓存命中）" else "转译耗时",
                            value = String.format(Locale.US, "%.2f ms", res.compileMs),
                        )
                        MetricCell(
                            label = "沙箱运行",
                            value = String.format(Locale.US, "%.2f ms", res.runMs),
                        )
                        MetricCell(
                            label = "JS 峰值内存",
                            value = formatMemoryBytes(res.peakMemoryBytes),
                        )
                    }
                }
            }

            // Inline error location banner
            lastResult?.takeIf { !it.ok && !it.error.isNullOrBlank() }?.let { res ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.error.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        val loc = if (res.errorLine != null) {
                            "第 ${res.errorLine} 行" + (res.errorColumn?.let { " 第 $it 列" } ?: "")
                        } else {
                            "运行时错误"
                        }
                        Text(
                            text = loc,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.error,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = res.error.orEmpty(),
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.error,
                        )
                    }
                }
            }

            // Widget.parameter / $argument input
            TextField(
                value = parameter,
                onValueChange = {
                    parameter = it
                    dirty = true
                },
                label = { Text("调试参数（Widget.parameter / \$argument）", fontSize = 12.sp) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = colors.surfaceContainerHigh,
                    unfocusedContainerColor = colors.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            // Editable Env Variables (Egern env_schema / env)
            if (script.envSchema.isNotEmpty() || envMap.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainer,
                    shadowElevation = 3.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "环境变量 (ctx.env)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                        )
                        val schemaByKey = remember(script.envSchema) { script.envSchema.associateBy { it.key } }
                        val orderedKeys = remember(script.envSchema, envMap.keys) {
                            (script.envSchema.map { it.key } + envMap.keys).distinct()
                        }
                        for (key in orderedKeys) {
                            val field = schemaByKey[key]
                            val curVal = envMap[key].orEmpty()
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = field?.label?.takeIf { it.isNotBlank() && it != key }?.let { "$it ($key)" } ?: key,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.onSurface,
                                )
                                if (!field?.description.isNullOrBlank()) {
                                    Text(
                                        text = field!!.description,
                                        fontSize = 11.sp,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                                if (!field?.options.isNullOrEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        for (opt in field!!.options) {
                                            val selected = curVal.equals(opt, ignoreCase = true)
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (selected) colors.primary else colors.surfaceContainerHigh,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .clickable {
                                                        envMap = envMap.toMutableMap().apply { put(key, opt) }
                                                        dirty = true
                                                    },
                                            ) {
                                                Text(
                                                    text = opt,
                                                    fontSize = 12.sp,
                                                    color = if (selected) colors.onPrimary else colors.onSurface,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    TextField(
                                        value = curVal,
                                        onValueChange = { next ->
                                            envMap = envMap.toMutableMap().apply { put(key, next) }
                                            dirty = true
                                        },
                                        placeholder = { Text(field?.defaultValue?.ifBlank { "输入 $key" } ?: "输入 $key", fontSize = 12.sp) },
                                        singleLine = true,
                                        shape = RoundedCornerShape(10.dp),
                                        colors = TextFieldDefaults.colors(
                                            focusedContainerColor = colors.surfaceContainerHigh,
                                            unfocusedContainerColor = colors.surfaceContainerHigh,
                                            focusedIndicatorColor = Color.Transparent,
                                            unfocusedIndicatorColor = Color.Transparent,
                                        ),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Console logs
            val logs = lastResult?.logs.orEmpty()
            if (logs.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainer,
                    shadowElevation = 3.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Console 输出 (${logs.size})",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        logs.takeLast(30).forEach { entry ->
                            val logColor = when (entry.level) {
                                "error" -> colors.error
                                "warn" -> colors.tertiary
                                else -> colors.onSurface
                            }
                            Text(
                                text = "[${entry.level.uppercase(Locale.US)}] ${entry.message}",
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = logColor,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            // Code Editor with line numbers
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = colors.surfaceContainer,
                shadowElevation = 3.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "源代码编辑器",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val lineCount = remember(source) { source.count { it == '\n' } + 1 }
                    val errorLine = lastResult?.takeIf { !it.ok }?.errorLine
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 240.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceContainerHigh)
                            .padding(10.dp),
                    ) {
                        Column(
                            modifier = Modifier.width(34.dp),
                            horizontalAlignment = Alignment.End,
                        ) {
                            for (lineNo in 1..lineCount) {
                                Text(
                                    text = lineNo.toString(),
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (lineNo == errorLine) colors.error else colors.onSurfaceVariant.copy(alpha = 0.6f),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        BasicTextField(
                            value = source,
                            onValueChange = {
                                source = it
                                dirty = true
                            },
                            textStyle = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = colors.onSurface,
                            ),
                            cursorBrush = SolidColor(colors.secondary),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun MetricCell(label: String, value: String) {
    Column {
        Text(
            text = label,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun formatErrorBanner(res: ScriptExecutionResult): String {
    val loc = if (res.errorLine != null) "L${res.errorLine}:${res.errorColumn ?: 1} · " else ""
    return loc + (res.error ?: "Unknown error")
}

internal fun formatMemoryBytes(bytes: Long): String {
    if (bytes <= 0L) return "—"
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    return if (kb < 1024.0) {
        String.format(Locale.US, "%.0f KB", kb)
    } else {
        String.format(Locale.US, "%.2f MB", kb / 1024.0)
    }
}
