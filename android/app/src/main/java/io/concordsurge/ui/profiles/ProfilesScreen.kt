package io.concordsurge.ui.profiles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.rounded.Add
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.SubscriptionAutoUpdateConfig
import io.concordsurge.shared.model.SubscriptionAutoUpdateMode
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
import io.concordsurge.ui.SurgeCheckRow
import io.concordsurge.ui.SurgeCircleActionButton
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeGroupedRow
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeRowBadgeIcon
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeSectionLabel
import io.concordsurge.ui.SurgeSwitch
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.theme.SurgeHaptics.tick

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
    onOpenHistory: (profileId: String, name: String) -> Unit,
    onRenameProfile: (profileId: String, newName: String) -> Unit,
    onDuplicateProfile: (profileId: String) -> Unit,
    onDeleteProfile: (profileId: String) -> Unit,
    // --- Package D ---
    autoUpdateConfig: SubscriptionAutoUpdateConfig = SubscriptionAutoUpdateConfig(),
    onSetAutoUpdate: (enabled: Boolean, mode: SubscriptionAutoUpdateMode) -> Unit = { _, _ -> },
    onExportProfileYaml: (profileId: String, name: String) -> Unit = { _, _ -> },
    onShareProfileYaml: (profileId: String, name: String) -> Unit = { _, _ -> },
    onOpenWebPage: (url: String) -> Unit = {},
) {
    val haptics = LocalHapticFeedback.current
    var addSheetOpen by remember { mutableStateOf(false) }
    var autoUpdateSheetOpen by remember { mutableStateOf(false) }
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
            val hasRemoteSubscription = remember(profiles) { profiles.any { !it.sourceUrl.isNullOrBlank() } }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // --- Package D ---
                if (hasRemoteSubscription) {
                    item(key = "auto_update_settings") {
                        val lastRunFooter = buildString {
                            if (autoUpdateConfig.lastRunAtMs > 0L) {
                                append("上次自动更新：${Formatters.formatDateTime(autoUpdateConfig.lastRunAtMs)}")
                                if (autoUpdateConfig.lastResultSummary.isNotBlank()) {
                                    append(" · ${autoUpdateConfig.lastResultSummary}")
                                }
                            } else {
                                append("仅在联网且电量充足时安全三方合并更新，不会覆盖手工编辑。")
                            }
                        }
                        SurgeInsetGroup(title = "订阅定时更新", footer = lastRunFooter) {
                            val enabled = autoUpdateConfig.enabled && autoUpdateConfig.mode != SubscriptionAutoUpdateMode.OFF
                            SurgeGroupedRow(
                                title = "后台自动更新订阅",
                                icon = Icons.Outlined.Sync,
                                subtitle = if (enabled) autoUpdateConfig.mode.label else "已关闭",
                                showChevron = false,
                                divider = enabled,
                                onClick = {
                                    haptics.tick()
                                    val nextMode = if (!enabled) {
                                        if (autoUpdateConfig.mode == SubscriptionAutoUpdateMode.OFF) {
                                            SubscriptionAutoUpdateMode.FOLLOW_HEADER
                                        } else {
                                            autoUpdateConfig.mode
                                        }
                                    } else {
                                        SubscriptionAutoUpdateMode.OFF
                                    }
                                    onSetAutoUpdate(!enabled, nextMode)
                                },
                                trailing = {
                                    SurgeSwitch(
                                        checked = enabled,
                                        onCheckedChange = null,
                                        enabled = !busy,
                                    )
                                },
                            )
                            if (enabled) {
                                SurgeGroupedRow(
                                    title = "更新周期",
                                    icon = Icons.Outlined.Schedule,
                                    value = autoUpdateConfig.mode.label,
                                    divider = false,
                                    onClick = { autoUpdateSheetOpen = true },
                                )
                            }
                        }
                    }
                }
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
                            onHistory = { onOpenHistory(profile.id, profile.name) },
                            onRename = { renameTarget = profile },
                            onDuplicate = { onDuplicateProfile(profile.id) },
                            onDelete = { deleteTarget = profile },
                            onExportYaml = { onExportProfileYaml(profile.id, profile.name) },
                            onShareYaml = { onShareProfileYaml(profile.id, profile.name) },
                            onOpenWebPage = profile.webPageUrl?.let { url -> { onOpenWebPage(url) } },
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
                            onHistory = { onOpenHistory(profile.id, profile.name) },
                            onRename = { renameTarget = profile },
                            onDuplicate = { onDuplicateProfile(profile.id) },
                            onDelete = { deleteTarget = profile },
                            onExportYaml = { onExportProfileYaml(profile.id, profile.name) },
                            onShareYaml = { onShareProfileYaml(profile.id, profile.name) },
                            onOpenWebPage = profile.webPageUrl?.let { url -> { onOpenWebPage(url) } },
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
            ) { choose { subDialogOpen = true } }
            SheetRow(
                icon = Icons.Outlined.FileOpen,
                title = "导入本地 YAML 文件",
                summary = "从系统文件管理器选择 .yaml 或 .yml",
            ) { choose(onImportLocalFile) }
            SheetRow(
                icon = Icons.Outlined.ContentPaste,
                title = "粘贴完整 YAML",
                summary = "导入前先校验语法",
            ) { choose { pasteDialogOpen = true } }
            SheetRow(
                icon = Icons.Outlined.Description,
                title = "新建空白配置",
                summary = "自带策略组和国内直连规则，加入节点就能用",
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

    // --- Package D ---
    if (autoUpdateSheetOpen) {
        ConcordSheet(
            title = "订阅自动更新周期",
            onDismiss = { autoUpdateSheetOpen = false },
            skipPartiallyExpanded = true,
        ) {
            SurgeInsetGroup(modifier = Modifier.padding(horizontal = 16.dp)) {
                SubscriptionAutoUpdateMode.entries.forEachIndexed { index, mode ->
                    val selected = if (mode == SubscriptionAutoUpdateMode.OFF) {
                        !autoUpdateConfig.enabled || autoUpdateConfig.mode == SubscriptionAutoUpdateMode.OFF
                    } else {
                        autoUpdateConfig.enabled && autoUpdateConfig.mode == mode
                    }
                    SurgeCheckRow(
                        title = mode.label,
                        summary = mode.summary,
                        selected = selected,
                        enabled = !busy,
                    ) {
                        haptics.tick()
                        autoUpdateSheetOpen = false
                        onSetAutoUpdate(mode != SubscriptionAutoUpdateMode.OFF, mode)
                    }
                    if (index < SubscriptionAutoUpdateMode.entries.lastIndex) {
                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    }
                }
            }
        }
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
    onHistory: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onExportYaml: () -> Unit,
    onShareYaml: () -> Unit,
    onOpenWebPage: (() -> Unit)?,
) {
    val remote = !profile.sourceUrl.isNullOrBlank()
    SurgeCardSurface(
        onClick = if (!profile.active && !busy) onSwitch else null,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SurgeRowBadgeIcon(
                icon = if (remote) Icons.Outlined.Cloud else Icons.Outlined.Description,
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
                    if (profile.active) MiniTag("当前启用", MaterialTheme.colorScheme.secondary)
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
                val intervalHint = profile.updateIntervalHours?.takeIf { it > 0 }?.let { " · 建议每 ${it}h 更新" }.orEmpty()
                Text(
                    text = "更新于 ${Formatters.formatDateTime(profile.updatedAtMs)} · ${Formatters.formatBytes(profile.sizeBytes)}$intervalHint",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (remote) {
                SurgeCircleActionButton(Icons.Outlined.Refresh, "更新订阅", onUpdate, enabled = !busy)
            }
            ProfileMenu(
                active = profile.active,
                deletable = deletable,
                onSwitch = onSwitch,
                onEdit = onEdit,
                onHistory = onHistory,
                onRename = onRename,
                onDuplicate = onDuplicate,
                onDelete = onDelete,
                onExportYaml = onExportYaml,
                onShareYaml = onShareYaml,
                onOpenWebPage = onOpenWebPage,
            )
        }
    }
}

@Composable
private fun ProfileMenu(
    active: Boolean,
    deletable: Boolean,
    onSwitch: () -> Unit,
    onEdit: () -> Unit,
    onHistory: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onExportYaml: () -> Unit,
    onShareYaml: () -> Unit,
    onOpenWebPage: (() -> Unit)?,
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
            entry("历史版本", Icons.Outlined.History, action = onHistory)
            // --- Package D ---
            entry("导出 YAML 文件", Icons.Outlined.SaveAlt, action = onExportYaml)
            entry("分享 YAML", Icons.Outlined.Share, action = onShareYaml)
            if (onOpenWebPage != null) {
                entry("打开订阅官网", Icons.Outlined.OpenInBrowser, action = onOpenWebPage)
            }
            entry("重命名", Icons.Outlined.DriveFileRenameOutline, action = onRename)
            entry("复制配置", Icons.Outlined.ContentCopy, action = onDuplicate)
            if (deletable) entry("删除配置", Icons.Outlined.Delete, MaterialTheme.colorScheme.error, onDelete)
        }
    }
}
