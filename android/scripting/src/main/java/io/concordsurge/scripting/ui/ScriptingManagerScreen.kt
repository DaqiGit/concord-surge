package io.concordsurge.scripting.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.scripting.host.ConcordScriptingHost
import io.concordsurge.scripting.host.DefaultConcordScriptingHost
import io.concordsurge.scripting.host.ScriptingHostRegistry
import io.concordsurge.scripting.model.ScriptRecord
import io.concordsurge.scripting.model.ScriptType
import io.concordsurge.scripting.storage.ScriptingPaths
import io.concordsurge.scripting.widget.ScriptWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Top-level Compose screen exposed by `:scripting` so Phase S2 can open it directly
 * from the「配置」tab with a single call: `ScriptingManagerScreen(host, onBack)`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScriptingManagerScreen(
    host: ConcordScriptingHost = DefaultConcordScriptingHost,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme

    LaunchedEffect(host) {
        ScriptingHostRegistry.register(host)
    }

    val repository = remember(context) { ScriptingPaths.repository(context) }
    val widgetStore = remember(context) { ScriptingPaths.widgetInstances(context) }

    var scripts by remember { mutableStateOf(repository.listScripts()) }
    var selectedScript by remember { mutableStateOf<ScriptRecord?>(null) }
    var showCreateSheet by remember { mutableStateOf(false) }
    var showPasteDialog by remember { mutableStateOf(false) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<ScriptRecord?>(null) }

    fun reloadList() {
        scripts = repository.listScripts()
    }

    val openFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
                runCatching {
                    val content = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: return@runCatching null
                    val rawName = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "Imported Script"
                    val isJs = uri.lastPathSegment?.endsWith(".js", ignoreCase = true) == true
                    repository.createScript(
                        name = rawName,
                        type = if (isJs) ScriptType.EGERN_JS else ScriptType.SCRIPTING_TSX,
                        source = content,
                        description = "从本地文件导入",
                    )
                }.getOrNull()
            }
            if (imported != null) {
                reloadList()
                selectedScript = imported
            } else {
                Toast.makeText(context, "读取脚本文件失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val activeDetail = selectedScript
    if (activeDetail != null) {
        ScriptDetailScreen(
            script = activeDetail,
            repository = repository,
            host = host,
            onBack = {
                selectedScript = null
                reloadList()
            },
            onSaved = { updated ->
                selectedScript = updated
                reloadList()
            },
            onDuplicated = { copy ->
                reloadList()
                selectedScript = copy
            },
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding(),
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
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
                    text = "Scripting 与桌面小部件",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
                Text(
                    text = "QuickJS-NG 原生沙箱 · 零 WebView · 16 MB / 5s 护栏",
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                )
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = colors.primary,
                modifier = Modifier
                    .padding(end = 8.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .clickable { showCreateSheet = true },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        tint = colors.onPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "新建",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onPrimary,
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(scripts, key = { it.id }) { script ->
                val boundCount = remember(scripts, script.id) { widgetStore.countForScript(script.id) }
                ScriptCardItem(
                    script = script,
                    boundWidgetCount = boundCount,
                    onClick = { selectedScript = script },
                    onToggleEnabled = { enabled ->
                        repository.setEnabled(script.id, enabled)
                        reloadList()
                    },
                    onPinWidget = {
                        val ok = ScriptWidgetProvider.requestPinWidget(
                            context = context,
                            scriptId = script.id,
                            parameter = script.defaultParameter,
                        )
                        Toast.makeText(
                            context,
                            if (ok) "已请求添加桌面小部件" else "请在系统桌面小部件列表中添加 Concord Script Widget",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    onDelete = { deleteCandidate = script },
                )
            }
        }
    }

    if (showCreateSheet) {
        ModalBottomSheet(
            onDismissRequest = { showCreateSheet = false },
            containerColor = colors.surfaceContainer,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "新建或导入脚本",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
                Spacer(modifier = Modifier.height(4.dp))
                CreateOptionRow(
                    icon = Icons.Outlined.Code,
                    title = "新建 Scripting TSX 小部件",
                    subtitle = "现代 TypeScript + TSX 声明式组件树模板",
                    onClick = {
                        showCreateSheet = false
                        val created = repository.createScript(
                            name = "New Widget",
                            type = ScriptType.SCRIPTING_TSX,
                            source = NEW_TSX_TEMPLATE,
                            description = "自定义 Scripting TSX 小部件",
                        )
                        reloadList()
                        selectedScript = created
                    },
                )
                CreateOptionRow(
                    icon = Icons.Outlined.Code,
                    title = "新建 Egern / Surge 兼容脚本",
                    subtitle = "使用 \$httpClient / \$persistentStore / \$done",
                    onClick = {
                        showCreateSheet = false
                        val created = repository.createScript(
                            name = "New Egern Script",
                            type = ScriptType.EGERN_JS,
                            source = NEW_EGERN_TEMPLATE,
                            description = "Egern / Surge 兼容脚本",
                        )
                        reloadList()
                        selectedScript = created
                    },
                )
                CreateOptionRow(
                    icon = Icons.Outlined.ContentPaste,
                    title = "粘贴代码导入",
                    subtitle = "直接粘贴 TSX / TS / JS 脚本源码",
                    onClick = {
                        showCreateSheet = false
                        showPasteDialog = true
                    },
                )
                CreateOptionRow(
                    icon = Icons.Outlined.FolderOpen,
                    title = "从本地文件导入",
                    subtitle = "读取 .tsx / .ts / .js 并固化到本地目录",
                    onClick = {
                        showCreateSheet = false
                        openFileLauncher.launch(arrayOf("text/*", "application/javascript", "*/*"))
                    },
                )
                CreateOptionRow(
                    icon = Icons.Outlined.Link,
                    title = "从 URL 一次性下载导入",
                    subtitle = "下载后本地固化保存，绝不未经确认后台自动更新",
                    onClick = {
                        showCreateSheet = false
                        showUrlDialog = true
                    },
                )
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    if (showPasteDialog) {
        PasteImportDialog(
            onDismiss = { showPasteDialog = false },
            onConfirm = { title, type, code ->
                showPasteDialog = false
                val created = repository.createScript(
                    name = title,
                    type = type,
                    source = code,
                    description = "粘贴导入",
                )
                reloadList()
                selectedScript = created
            },
        )
    }

    if (showUrlDialog) {
        UrlImportDialog(
            onDismiss = { showUrlDialog = false },
            onImport = { title, url ->
                showUrlDialog = false
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        downloadScriptOnce(url)
                    }
                    result.onSuccess { code ->
                        val isJs = url.substringBefore('?').endsWith(".js", ignoreCase = true)
                        val derivedName = title.ifBlank {
                            url.substringBefore('?').substringAfterLast('/').substringBeforeLast('.').ifBlank { "URL Script" }
                        }
                        val created = repository.createScript(
                            name = derivedName,
                            type = if (isJs) ScriptType.EGERN_JS else ScriptType.SCRIPTING_TSX,
                            source = code,
                            description = "固定导入自 URL（无自动更新）",
                            sourceUrl = url,
                        )
                        reloadList()
                        selectedScript = created
                    }.onFailure { err ->
                        Toast.makeText(context, "下载失败：${err.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }

    deleteCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("删除脚本？") },
            text = { Text("确定要删除「${target.name}」及其本地存储和编译缓存吗？此操作不可撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        repository.deleteScript(target.id)
                        deleteCandidate = null
                        reloadList()
                    },
                ) {
                    Text("删除", color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun ScriptCardItem(
    script: ScriptRecord,
    boundWidgetCount: Int,
    onClick: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onPinWidget: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainer,
        shadowElevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = script.name,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // Neutral monochrome category tag per DESIGN.md
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = colors.surfaceContainerHigh,
                        ) {
                            Text(
                                text = script.type.label,
                                fontSize = 11.sp,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (script.description.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = script.description,
                            fontSize = 13.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Outlined.ChevronRight,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Metrics & quick actions row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val stats = script.stats
                val statsText = buildString {
                    append("桌面小部件 $boundWidgetCount")
                    if (stats.lastRunAtMs > 0L) {
                        append(" · ")
                        append(String.format(Locale.US, "%.1f ms", stats.lastRunMs))
                        append(" · ")
                        append(formatMemoryBytes(stats.lastPeakMemoryBytes))
                    }
                }
                Text(
                    text = statsText,
                    fontSize = 12.sp,
                    color = if (stats.lastRunAtMs > 0L && !stats.lastOk) colors.error else colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )

                IconButton(onClick = onPinWidget, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.PushPin,
                        contentDescription = "钉选到桌面",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "删除",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Switch(
                    checked = script.enabled,
                    onCheckedChange = onToggleEnabled,
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = colors.secondary,
                        checkedThumbColor = colors.surfaceContainer,
                    ),
                )
            }
        }
    }
}

@Composable
private fun CreateOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(20.dp))
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            Text(text = subtitle, fontSize = 12.sp, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun PasteImportDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, ScriptType, String) -> Unit,
) {
    var title by remember { mutableStateOf("Pasted Script") }
    var type by remember { mutableStateOf(ScriptType.SCRIPTING_TSX) }
    var code by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("粘贴导入脚本") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("脚本名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScriptType.entries.forEach { t ->
                        val selected = t == type
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) colors.primary else colors.surfaceContainerHigh,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { type = t },
                        ) {
                            Text(
                                text = t.label,
                                fontSize = 12.sp,
                                color = if (selected) colors.onPrimary else colors.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
                TextField(
                    value = code,
                    onValueChange = { code = it },
                    label = { Text("脚本代码") },
                    minLines = 5,
                    maxLines = 10,
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    shape = RoundedCornerShape(10.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (code.isNotBlank()) onConfirm(title, type, code) },
                enabled = code.isNotBlank(),
            ) {
                Text("导入")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun UrlImportDialog(
    onDismiss: () -> Unit,
    onImport: (title: String, url: String) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("从 URL 导入脚本") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "脚本会一次性下载并固化到本地，不会在后台自动更新。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("脚本 URL (https://...)") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
                TextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("名称（可选）") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onImport(title.trim(), url.trim()) },
                enabled = url.trim().startsWith("http://") || url.trim().startsWith("https://"),
            ) {
                Text("下载并固化")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun downloadScriptOnce(urlStr: String): Result<String> = runCatching {
    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000
        readTimeout = 8000
        instanceFollowRedirects = true
        requestMethod = "GET"
    }
    try {
        if (conn.responseCode !in 200..299) {
            error("HTTP ${conn.responseCode}")
        }
        val bytes = conn.inputStream.use { it.readBytes() }
        if (bytes.size > 1024 * 1024) error("Script exceeds 1 MiB limit")
        bytes.toString(Charsets.UTF_8)
    } finally {
        conn.disconnect()
    }
}

private val NEW_TSX_TEMPLATE = """
import { VStack, HStack, Text, Image, Widget, Device } from "scripting";

const now = new Date().toLocaleTimeString();

Widget.present(
  <VStack alignment="leading" spacing={8} padding={14}>
    <HStack spacing={6} alignment="center">
      <Image systemName="sparkles" foregroundStyle="systemTeal" frame={{ width: 16, height: 16 }} />
      <Text font="headline" fontWeight="semibold">Hello Concord</Text>
    </HStack>
    <Text font="subheadline" foregroundStyle="secondaryLabel">
      更新于 {now} · {Device.networkType}
    </Text>
  </VStack>
);
""".trimIndent()

private val NEW_EGERN_TEMPLATE = """
// Egern / Surge 兼容脚本模板
${'$'}done({
  title: "我的 Egern 小部件",
  content: "当前运行在 Concord Surge 原生 QuickJS-NG 引擎中",
  icon: "bolt.fill",
  iconColor: "systemTeal",
  refreshAfter: 1800
});
""".trimIndent()
