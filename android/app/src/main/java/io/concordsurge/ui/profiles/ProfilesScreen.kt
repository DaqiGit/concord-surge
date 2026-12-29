package io.concordsurge.ui.profiles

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConcordMenu
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SheetRow
import io.concordsurge.ui.SubscriptionUsageView
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeCircleActionButton
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeRowBadgeIcon
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeSectionLabel
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.SurgeTints
import io.concordsurge.ui.theme.SurgePalette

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

    SurgeSecondaryPage(
        title = "配置与订阅",
        subtitle = if (profiles.isNotEmpty()) "共 ${profiles.size} 份配置" else null,
        onBack = onBack,
        actions = { SurgeCircleButton(Icons.Rounded.Add, "新增配置", { addSheetOpen = true }, isPrimary = true) },
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (profiles.isEmpty()) {
                EmptyState("正在读取配置", loading = true)
                return@Column
            }
            val activeProfiles = remember(profiles) { profiles.filter { it.active } }
            val otherProfiles = remember(profiles) { profiles.filterNot { it.active } }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (activeProfiles.isNotEmpty()) {
                    item(key = "active_label") { SurgeSectionLabel("当前使用") }
                    items(activeProfiles, key = { it.id }) { profile ->
                        ProfileCard(
                            profile = profile,
                            busy = busy,
                            deletable = profiles.size > 1,
                            onSwitch = { onSwitchProfile(profile.id) },
                            onUpdate = { onUpdateSubscription(profile.id) },
                            onEdit = { onEditFullYaml(profile.id, profile.name) },
                            onRename = { renameTarget = profile },
                            onDuplicate = { onDuplicateProfile(profile.id) },
                            onDelete = { deleteTarget = profile },
                        )
                    }
                }
                if (otherProfiles.isNotEmpty()) {
                    item(key = "other_label") {
                        SurgeSectionLabel("其他配置 (${otherProfiles.size})", Modifier.padding(top = 8.dp))
                    }
                    items(otherProfiles, key = { it.id }) { profile ->
                        ProfileCard(
                            profile = profile,
                            busy = busy,
                            deletable = profiles.size > 1,
                            onSwitch = { onSwitchProfile(profile.id) },
                            onUpdate = { onUpdateSubscription(profile.id) },
                            onEdit = { onEditFullYaml(profile.id, profile.name) },
                            onRename = { renameTarget = profile },
                            onDuplicate = { onDuplicateProfile(profile.id) },
                            onDelete = { deleteTarget = profile },
                        )
                    }
                }
            }
        }
    }

    if (addSheetOpen) {
        fun choose(action: () -> Unit) {
            addSheetOpen = false
            action()
        }
        ConcordSheet(title = "新增配置", onDismiss = { addSheetOpen = false }) {
            SheetRow(
                icon = Icons.Outlined.CloudDownload,
                title = "导入远程订阅",
                summary = "Clash YAML、Base64 或分享链接订阅，后两种会自动转换",
                iconColor = SurgePalette.blue,
            ) { choose { subDialogOpen = true } }
            SheetRow(
                icon = Icons.Outlined.FileOpen,
                title = "导入本地 YAML 文件",
                summary = "从系统文件管理器选择 .yaml 或 .yml",
                iconColor = SurgePalette.indigo,
            ) { choose(onImportLocalFile) }
            SheetRow(
                icon = Icons.Outlined.ContentPaste,
                title = "粘贴完整 YAML",
                summary = "导入前先校验语法",
                iconColor = SurgePalette.purple,
            ) { choose { pasteDialogOpen = true } }
            SheetRow(
                icon = Icons.Outlined.Description,
                title = "新建空白配置",
                summary = "自带策略组和国内直连规则，加入节点就能用",
                iconColor = SurgePalette.green,
            ) { choose { blankDialogOpen = true } }
        }
    }

    if (blankDialogOpen) {
        var name by remember { mutableStateOf("手动节点配置.yaml") }
        ConcordDialog(
            title = "新建空白配置",
            onDismiss = { blankDialogOpen = false },
            dismissOnClickOutside = false,
            confirmButton = {
                SurgePillButton(
                    text = "创建并启用",
                    filled = true,
                    enabled = name.isNotBlank(),
                    onClick = {
                        blankDialogOpen = false
                        onCreateBlank(name.trim())
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { blankDialogOpen = false }) { Text("取消") }
            },
        ) {
            SurgeTextField(
                value = name,
                onValueChange = { name = it },
                label = "配置名称",
                placeholder = "手动节点配置.yaml",
            )
        }
    }

    if (subDialogOpen) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        ConcordDialog(
            title = "导入远程订阅",
            onDismiss = { subDialogOpen = false },
            dismissOnClickOutside = false,
            confirmButton = {
                SurgePillButton(
                    text = "拉取并应用",
                    filled = true,
                    enabled = url.isNotBlank(),
                    onClick = {
                        subDialogOpen = false
                        onImportSubscription(name.trim(), url.trim())
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { subDialogOpen = false }) { Text("取消") }
            },
        ) {
            SurgeTextField(
                value = name,
                onValueChange = { name = it },
                label = "配置名称（可选）",
                placeholder = "留空自动取订阅域名",
            )
            SurgeTextField(
                value = url,
                onValueChange = { url = it },
                label = "订阅链接",
                placeholder = "https://...",
                monospace = true,
            )
        }
    }

    if (pasteDialogOpen) {
        var name by remember { mutableStateOf("粘贴配置.yaml") }
        var yaml by remember { mutableStateOf("") }
        ConcordDialog(
            title = "粘贴完整 Clash YAML",
            onDismiss = { pasteDialogOpen = false },
            dismissOnClickOutside = false,
            confirmButton = {
                SurgePillButton(
                    text = "校验并导入",
                    filled = true,
                    enabled = yaml.isNotBlank(),
                    onClick = {
                        pasteDialogOpen = false
                        onImportPastedYaml(name.trim(), yaml)
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { pasteDialogOpen = false }) { Text("取消") }
            },
        ) {
            SurgeTextField(
                value = name,
                onValueChange = { name = it },
                label = "配置名称",
                placeholder = "粘贴配置.yaml",
            )
            SurgeTextField(
                value = yaml,
                onValueChange = { yaml = it },
                label = "YAML 正文",
                placeholder = "proxies:\n  - ...",
                singleLine = false,
                minLines = 8,
                maxLines = 14,
                monospace = true,
            )
        }
    }

    renameTarget?.let { target ->
        var newName by remember(target.id) { mutableStateOf(target.name) }
        ConcordDialog(
            title = "重命名配置",
            onDismiss = { renameTarget = null },
            dismissOnClickOutside = false,
            confirmButton = {
                SurgePillButton(
                    text = "保存",
                    filled = true,
                    enabled = newName.isNotBlank(),
                    onClick = {
                        renameTarget = null
                        onRenameProfile(target.id, newName.trim())
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            },
        ) {
            SurgeTextField(
                value = newName,
                onValueChange = { newName = it },
                label = "新名称",
            )
        }
    }

    deleteTarget?.let { target ->
        ConfirmDialog(
            title = "删除配置",
            text = "确定删除「${target.name}」？此操作不可撤销。",
            confirm = "删除",
            onDismiss = { deleteTarget = null },
            onConfirm = { onDeleteProfile(target.id) },
        )
    }
}

@Composable
private fun ProfileCard(
    profile: ProfileItem,
    busy: Boolean,
    deletable: Boolean,
    onSwitch: () -> Unit,
    onUpdate: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    val remote = !profile.sourceUrl.isNullOrBlank()
    SurgeCardSurface(
        glow = if (profile.active) MaterialTheme.colorScheme.primary else null,
        onClick = if (!profile.active && !busy) onSwitch else null,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SurgeRowBadgeIcon(
                icon = if (remote) Icons.Rounded.Cloud else Icons.Rounded.Description,
                tint = if (remote) SurgeTints.Blue else SurgeTints.Indigo,
                modifier = Modifier.align(Alignment.Top),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = profile.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (profile.active) MiniTag("当前启用", MaterialTheme.colorScheme.primary)
                    MiniTag(if (remote) "订阅" else "本地", MaterialTheme.colorScheme.onSurfaceVariant)
                    if (remote) {
                        // Scheme and host only: the rest of the address holds the access token.
                        Text(
                            text = profile.maskedSourceUrl,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                profile.subscription?.let { SubscriptionUsageView(it, Modifier.padding(vertical = 2.dp)) }
                val error = profile.yamlParseError
                Text(
                    text = error ?: "${profile.proxyCount} 节点 · ${profile.groupCount} 策略组 · ${profile.ruleCount} 规则",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "更新于 ${Formatters.formatDateTime(profile.updatedAtMs)} · ${Formatters.formatBytes(profile.sizeBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (remote) {
                SurgeCircleActionButton(Icons.Outlined.Refresh, "更新订阅", onUpdate, enabled = !busy)
            }
            ProfileMenu(profile.active, deletable, onSwitch, onEdit, onRename, onDuplicate, onDelete)
        }
    }
}

@Composable
private fun ProfileMenu(
    active: Boolean,
    deletable: Boolean,
    onSwitch: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        SurgeCircleActionButton(Icons.Outlined.MoreHoriz, "更多操作", { open = true })
        ConcordMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun entry(text: String, icon: ImageVector, color: Color = MaterialTheme.colorScheme.onSurface, action: () -> Unit) =
                DropdownMenuItem(
                    text = { Text(text, color = color) },
                    leadingIcon = { Icon(icon, contentDescription = null, tint = color) },
                    onClick = {
                        open = false
                        action()
                    },
                )
            if (!active) entry("切换并应用", Icons.Outlined.Check, action = onSwitch)
            entry("编辑完整 YAML", Icons.Outlined.EditNote, action = onEdit)
            entry("重命名", Icons.Outlined.DriveFileRenameOutline, action = onRename)
            entry("复制配置", Icons.Outlined.ContentCopy, action = onDuplicate)
            if (deletable) entry("删除配置", Icons.Outlined.Delete, MaterialTheme.colorScheme.error, onDelete)
        }
    }
}
