package io.concordsurge.ui.profiles

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.requests.MiniTag

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfilesScreen(
    profiles: List<ProfileItem>,
    busy: Boolean,
    onBack: () -> Unit,
    onCreateBlank: (name: String) -> Unit,
    onImportSubscription: (name: String, url: String) -> Unit,
    onUpdateSubscription: (profileId: String) -> Unit,
    onImportLocalFile: () -> Unit,
    onImportPastedYaml: (name: String, yaml: String) -> Unit,
    onSwitchProfile: (profileId: String) -> Unit,
    onEditFullYaml: (profileId: String, name: String) -> Unit,
    onRenameProfile: (profileId: String, newName: String) -> Unit,
    onDuplicateProfile: (profileId: String) -> Unit,
    onDeleteProfile: (profileId: String) -> Unit,
) {
    var addSheetOpen by remember { mutableStateOf(false) }
    var blankDialogOpen by remember { mutableStateOf(false) }
    var subDialogOpen by remember { mutableStateOf(false) }
    var pasteDialogOpen by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ProfileItem?>(null) }
    var deleteTarget by remember { mutableStateOf<ProfileItem?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("配置与订阅", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { addSheetOpen = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "新增配置")
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(profiles, key = { it.id }) { profile ->
                    var menuOpen by remember { mutableStateOf(false) }
                    val borderColor = if (profile.active) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                    }

                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (profile.active) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                        ),
                        border = BorderStroke(if (profile.active) 1.5.dp else 1.dp, borderColor),
                        modifier = Modifier.clickable(enabled = !profile.active && !busy) {
                            onSwitchProfile(profile.id)
                        },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = profile.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (profile.active) {
                                        Spacer(Modifier.width(6.dp))
                                        MiniTag(text = "当前启用", color = MaterialTheme.colorScheme.primary)
                                    }
                                    if (!profile.sourceUrl.isNullOrBlank()) {
                                        Spacer(Modifier.width(6.dp))
                                        MiniTag(text = "订阅", color = MaterialTheme.colorScheme.secondary)
                                    }
                                }
                                if (!profile.sourceUrl.isNullOrBlank()) {
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = profile.maskedSourceUrl,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                profile.subscription?.let(Formatters::formatUsage)?.let { usage ->
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = usage,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                profile.yamlParseError?.let { error ->
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = error,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.height(5.dp))
                                val counts = if (profile.yamlParseError == null) {
                                    "${profile.proxyCount} 节点 · ${profile.groupCount} 策略组 · ${profile.ruleCount} 规则 · "
                                } else {
                                    ""
                                }
                                Text(
                                    text = "$counts${Formatters.formatBytes(profile.sizeBytes)} · ${Formatters.formatClock(profile.updatedAtMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            if (!profile.sourceUrl.isNullOrBlank()) {
                                IconButton(
                                    onClick = { onUpdateSubscription(profile.id) },
                                    enabled = !busy,
                                ) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = "更新订阅")
                                }
                            }

                            Box {
                                IconButton(onClick = { menuOpen = true }) {
                                    Icon(Icons.Outlined.MoreVert, contentDescription = "更多操作")
                                }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    if (!profile.active) {
                                        DropdownMenuItem(
                                            text = { Text("切换并应用") },
                                            onClick = {
                                                menuOpen = false
                                                onSwitchProfile(profile.id)
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("编辑完整 YAML") },
                                        leadingIcon = { Icon(Icons.Outlined.EditNote, null) },
                                        onClick = {
                                            menuOpen = false
                                            onEditFullYaml(profile.id, profile.name)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("重命名") },
                                        leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, null) },
                                        onClick = {
                                            menuOpen = false
                                            renameTarget = profile
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("复制配置") },
                                        leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                                        onClick = {
                                            menuOpen = false
                                            onDuplicateProfile(profile.id)
                                        },
                                    )
                                    if (profiles.size > 1) {
                                        DropdownMenuItem(
                                            text = { Text("删除配置", color = MaterialTheme.colorScheme.error) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.Delete,
                                                    null,
                                                    tint = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                            onClick = {
                                                menuOpen = false
                                                deleteTarget = profile
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (addSheetOpen) {
        ModalBottomSheet(onDismissRequest = { addSheetOpen = false }) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                Text(
                    text = "新增配置",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                ListItem(
                    headlineContent = { Text("导入远程订阅 URL") },
                    supportingContent = { Text("支持 Clash YAML 及 Base64 / 分享链接订阅（自动转换并套用基础规则）") },
                    leadingContent = { Icon(Icons.Outlined.CloudDownload, null, tint = MaterialTheme.colorScheme.primary) },
                    modifier = Modifier.clickable {
                        addSheetOpen = false
                        subDialogOpen = true
                    },
                )
                ListItem(
                    headlineContent = { Text("新建空白配置") },
                    supportingContent = { Text("自带 PROXY / Auto 策略组与基础国内直连规则，手动加节点即刻可用") },
                    leadingContent = { Icon(Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.secondary) },
                    modifier = Modifier.clickable {
                        addSheetOpen = false
                        blankDialogOpen = true
                    },
                )
                ListItem(
                    headlineContent = { Text("导入本地 YAML 文件") },
                    supportingContent = { Text("从系统文件管理器选择 .yaml / .yml") },
                    leadingContent = { Icon(Icons.Outlined.FileOpen, null, tint = MaterialTheme.colorScheme.tertiary) },
                    modifier = Modifier.clickable {
                        addSheetOpen = false
                        onImportLocalFile()
                    },
                )
                ListItem(
                    headlineContent = { Text("粘贴完整 YAML") },
                    supportingContent = { Text("直接粘贴 Clash 配置正文并预校验") },
                    leadingContent = { Icon(Icons.Outlined.ContentPaste, null) },
                    modifier = Modifier.clickable {
                        addSheetOpen = false
                        pasteDialogOpen = true
                    },
                )
            }
        }
    }

    if (blankDialogOpen) {
        var name by remember { mutableStateOf("手动节点配置.yaml") }
        AlertDialog(
            onDismissRequest = { blankDialogOpen = false },
            title = { Text("新建空白配置") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("配置名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank(),
                    onClick = {
                        blankDialogOpen = false
                        onCreateBlank(name.trim())
                    },
                ) { Text("创建并启用") }
            },
            dismissButton = {
                TextButton(onClick = { blankDialogOpen = false }) { Text("取消") }
            },
        )
    }

    if (subDialogOpen) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { subDialogOpen = false },
            title = { Text("导入远程订阅") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("配置名称（留空自动取域名）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("订阅链接 (https://...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = url.isNotBlank(),
                    onClick = {
                        subDialogOpen = false
                        onImportSubscription(name.trim(), url.trim())
                    },
                ) { Text("拉取并应用") }
            },
            dismissButton = {
                TextButton(onClick = { subDialogOpen = false }) { Text("取消") }
            },
        )
    }

    if (pasteDialogOpen) {
        var name by remember { mutableStateOf("粘贴配置.yaml") }
        var yaml by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pasteDialogOpen = false },
            title = { Text("粘贴完整 Clash YAML") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("配置名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = yaml,
                        onValueChange = { yaml = it },
                        label = { Text("YAML 正文") },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = yaml.isNotBlank(),
                    onClick = {
                        pasteDialogOpen = false
                        onImportPastedYaml(name.trim(), yaml)
                    },
                ) { Text("校验并导入") }
            },
            dismissButton = {
                TextButton(onClick = { pasteDialogOpen = false }) { Text("取消") }
            },
        )
    }

    renameTarget?.let { target ->
        var newName by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名配置") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("新名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        renameTarget = null
                        onRenameProfile(target.id, newName.trim())
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除配置") },
            text = { Text("确定删除「${target.name}」？此操作不可撤销。") },
            confirmButton = {
                Button(
                    onClick = {
                        deleteTarget = null
                        onDeleteProfile(target.id)
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }
}
