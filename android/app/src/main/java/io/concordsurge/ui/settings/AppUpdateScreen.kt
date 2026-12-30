package io.concordsurge.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.concordsurge.BuildConfig
import io.concordsurge.data.update.AppUpdateUiState
import io.concordsurge.data.update.UpdateCheckState
import io.concordsurge.data.update.UpdateConfig
import io.concordsurge.data.update.UpdateDownloadState
import io.concordsurge.data.update.UpdateReleaseInfo
import io.concordsurge.data.update.UpdateSourceType
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.MiniTag
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFormNavRow
import io.concordsurge.ui.SurgeFormSwitchRow
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgePillSegments
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.theme.SurgeHaptics.tick
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class UpdateEditDialog {
    GITHUB_REPO,
    GITHUB_TOKEN,
    CUSTOM_URL,
    CUSTOM_TOKEN,
}

@Composable
fun AppUpdateScreen(
    updateState: AppUpdateUiState,
    onBack: () -> Unit,
    onCheckNow: () -> Unit,
    onDownloadRelease: (UpdateReleaseInfo) -> Unit,
    onCancelDownload: () -> Unit,
    onInstallReady: (String) -> Unit,
    onOpenInstallPermission: () -> Unit,
    onSaveConfig: (UpdateConfig) -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var editDialog by remember { mutableStateOf<UpdateEditDialog?>(null) }

    val config = updateState.config
    val checking = updateState.checkState is UpdateCheckState.Checking
    val busyDownload = updateState.downloadState is UpdateDownloadState.Downloading ||
        updateState.downloadState is UpdateDownloadState.Verifying

    SurgeSecondaryPage(
        title = "应用更新",
        subtitle = "当前版本 v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
        onBack = onBack,
        actions = {
            SurgeCircleButton(
                icon = Icons.Outlined.Refresh,
                contentDescription = "检查更新",
                enabled = !checking && !busyDownload,
                onClick = onCheckNow,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            if (updateState.needsInstallPermission) {
                item(key = "install_perm") {
                    SurgeInsetGroup(title = "需要安装权限") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    Icons.Outlined.Security,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = "尚未允许 Concord Surge 安装应用",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(
                                text = "请在系统设置中开启「允许来自此来源的应用」，授权后返回即可直接调起安装器覆盖升级。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SurgePillButton(
                                text = "前往开启安装权限",
                                filled = true,
                                onClick = onOpenInstallPermission,
                            )
                        }
                    }
                }
            }

            // 1. Update status / download card
            item(key = "status") {
                UpdateStatusCard(
                    updateState = updateState,
                    onCheckNow = onCheckNow,
                    onDownloadRelease = onDownloadRelease,
                    onCancelDownload = onCancelDownload,
                    onInstallReady = onInstallReady,
                    onOpenUrl = { url ->
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    },
                )
            }

            // 2. Source configuration
            item(key = "source") {
                val footer = when (config.sourceType) {
                    UpdateSourceType.GITHUB_RELEASE ->
                        "默认读取 GitHub Releases 最新版本；如果是私有仓库或遇到 API 限流，可填入带 Contents/Metadata 只读权限的 GitHub Token。"
                    UpdateSourceType.CUSTOM_URL ->
                        "支持自建服务器、Cloudflare R2 或 Mac 局域网/Tailscale（可运行仓库内 scripts/serve-local-update.sh 一键托管 latest.json 与 APK）。"
                }
                SurgeInsetGroup(title = "更新源", footer = footer) {
                    Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        SurgePillSegments(
                            options = UpdateSourceType.entries,
                            selected = config.sourceType,
                            label = UpdateSourceType::label,
                            onSelect = {
                                haptics.tick()
                                onSaveConfig(config.copy(sourceType = it))
                            },
                        )
                    }
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)

                    when (config.sourceType) {
                        UpdateSourceType.GITHUB_RELEASE -> {
                            SurgeFormNavRow(
                                title = "GitHub 仓库",
                                value = config.githubRepo,
                                onClick = { editDialog = UpdateEditDialog.GITHUB_REPO },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormNavRow(
                                title = "GitHub Token",
                                value = maskSecret(config.githubToken),
                                onClick = { editDialog = UpdateEditDialog.GITHUB_TOKEN },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormSwitchRow(
                                title = "接收预发布版本 (Pre-release)",
                                subtitle = "包含 beta / rc 测试版 Release",
                                checked = config.includePrerelease,
                                onCheckedChange = { onSaveConfig(config.copy(includePrerelease = it)) },
                            )
                        }

                        UpdateSourceType.CUSTOM_URL -> {
                            SurgeFormNavRow(
                                title = "清单 URL (latest.json)",
                                value = config.customManifestUrl.ifBlank { "未填写" },
                                onClick = { editDialog = UpdateEditDialog.CUSTOM_URL },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormNavRow(
                                title = "Bearer Token（可选）",
                                value = maskSecret(config.customToken),
                                onClick = { editDialog = UpdateEditDialog.CUSTOM_TOKEN },
                            )
                        }
                    }
                }
            }

            // 3. Automation & behavior
            item(key = "behavior") {
                SurgeInsetGroup(
                    title = "检查策略",
                    footer = "覆盖安装要求新旧 APK 使用相同签名 keystore，配置、订阅与规则都会完整保留。",
                ) {
                    SurgeFormSwitchRow(
                        title = "启动时自动检查更新",
                        subtitle = "静默检查（6 小时冷却），无网时静默跳过不弹窗打扰",
                        checked = config.autoCheckOnLaunch,
                        onCheckedChange = { onSaveConfig(config.copy(autoCheckOnLaunch = it)) },
                    )
                }
            }
        }
    }

    editDialog?.let { kind ->
        val (title, label, placeholder, initial, hint) = when (kind) {
            UpdateEditDialog.GITHUB_REPO -> DialogSpec(
                title = "修改 GitHub 仓库",
                label = "owner/repo",
                placeholder = UpdateConfig.DEFAULT_GITHUB_REPO,
                initial = config.githubRepo,
                hint = "格式为 用户名/仓库名，例如 DaqiGit/concord-surge。",
            )
            UpdateEditDialog.GITHUB_TOKEN -> DialogSpec(
                title = "GitHub Token（可选）",
                label = "Personal Access Token",
                placeholder = "github_pat_... 或 ghp_...",
                initial = config.githubToken,
                hint = "私有仓库需填写具备 Contents 只读权限的 Token；留空则按公开仓库访问。",
            )
            UpdateEditDialog.CUSTOM_URL -> DialogSpec(
                title = "自定义更新清单 URL",
                label = "latest.json 地址",
                placeholder = "http://100.x.x.x:8787/latest.json",
                initial = config.customManifestUrl,
                hint = "需返回含 versionName、apkUrl（可选 versionCode、sha256、releaseNotes）的 JSON。",
            )
            UpdateEditDialog.CUSTOM_TOKEN -> DialogSpec(
                title = "自定义源 Bearer Token（可选）",
                label = "Authorization Bearer Token",
                placeholder = "留空表示无需鉴权",
                initial = config.customToken,
                hint = "请求清单与同域名 APK 下载时自动附加 Authorization: Bearer。",
            )
        }
        var value by remember(kind, initial) { mutableStateOf(initial) }
        ConcordDialog(
            title = title,
            onDismiss = { editDialog = null },
            confirmButton = {
                SurgePillButton(
                    text = "保存",
                    filled = true,
                    onClick = {
                        val trimmed = value.trim()
                        val updated = when (kind) {
                            UpdateEditDialog.GITHUB_REPO -> config.copy(githubRepo = trimmed.ifEmpty { BuildConfig.GITHUB_REPO })
                            UpdateEditDialog.GITHUB_TOKEN -> config.copy(githubToken = trimmed)
                            UpdateEditDialog.CUSTOM_URL -> config.copy(customManifestUrl = trimmed)
                            UpdateEditDialog.CUSTOM_TOKEN -> config.copy(customToken = trimmed)
                        }
                        editDialog = null
                        onSaveConfig(updated)
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { editDialog = null }) { Text("取消") }
            },
        ) {
            SurgeTextField(
                value = value,
                onValueChange = { value = it },
                label = label,
                placeholder = placeholder,
                monospace = true,
                supportingText = hint,
            )
        }
    }
}

private data class DialogSpec(
    val title: String,
    val label: String,
    val placeholder: String,
    val initial: String,
    val hint: String,
)

@Composable
private fun UpdateStatusCard(
    updateState: AppUpdateUiState,
    onCheckNow: () -> Unit,
    onDownloadRelease: (UpdateReleaseInfo) -> Unit,
    onCancelDownload: () -> Unit,
    onInstallReady: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val check = updateState.checkState
    val download = updateState.downloadState

    SurgeInsetGroup(title = "版本状态") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (check) {
                UpdateCheckState.Idle -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Outlined.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text("当前版本 v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            val last = updateState.config.lastCheckedMs
                            Text(
                                text = if (last > 0L) "上次检查：${formatDateTime(last)}" else "尚未检查更新",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    SurgePillButton(text = "立即检查更新", filled = true, onClick = onCheckNow)
                }

                UpdateCheckState.Checking -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Outlined.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("正在检查新版本…", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                is UpdateCheckState.UpToDate -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text("已是最新版本", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "当前 v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) · 检查于 ${formatDateTime(check.checkedAtMs)}",
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    SurgePillButton(text = "重新检查", filled = false, onClick = onCheckNow)
                }

                is UpdateCheckState.Error -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Column(modifier = Modifier.weight(1f)) {
                            Text("检查更新失败", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                            Text(check.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    SurgePillButton(text = "重试检查", filled = true, onClick = onCheckNow)
                }

                is UpdateCheckState.UpdateAvailable -> {
                    val rel = check.release
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "发现新版本 v${rel.versionName}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                if (rel.isPrerelease) {
                                    MiniTag("预发布", MaterialTheme.colorScheme.tertiary)
                                }
                            }
                            val meta = buildString {
                                rel.versionCode?.let { append("Build $it") }
                                if (rel.apkSizeBytes > 0L) {
                                    if (isNotEmpty()) append(" · ")
                                    append(Formatters.formatBytes(rel.apkSizeBytes))
                                }
                                if (rel.sha256 != null) {
                                    if (isNotEmpty()) append(" · ")
                                    append("含 SHA-256 校验")
                                }
                                if (rel.sourceLabel.isNotBlank()) {
                                    if (isNotEmpty()) append(" · ")
                                    append(rel.sourceLabel)
                                }
                            }
                            if (meta.isNotEmpty()) {
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (rel.releaseNotes.isNotBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text("更新说明", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = rel.releaseNotes.trim(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    DownloadActionSection(
                        release = rel,
                        downloadState = download,
                        onDownload = { onDownloadRelease(rel) },
                        onCancel = onCancelDownload,
                        onInstall = onInstallReady,
                        onOpenUrl = onOpenUrl,
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadActionSection(
    release: UpdateReleaseInfo,
    downloadState: UpdateDownloadState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onInstall: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    when (downloadState) {
        UpdateDownloadState.Idle -> {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SurgePillButton(
                    text = "下载并安装",
                    icon = Icons.Outlined.Download,
                    filled = true,
                    onClick = onDownload,
                )
                release.htmlUrl?.takeIf { it.isNotBlank() }?.let { url ->
                    SurgePillButton(
                        text = "查看发布页",
                        icon = Icons.AutoMirrored.Outlined.OpenInNew,
                        filled = false,
                        onClick = { onOpenUrl(url) },
                    )
                }
            }
        }

        is UpdateDownloadState.Downloading -> {
            val pct = downloadState.progress
            if (pct != null) {
                LinearProgressIndicator(
                    progress = { pct },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val label = if (downloadState.totalBytes > 0L) {
                    val percent = ((downloadState.bytesRead * 100L) / downloadState.totalBytes).coerceIn(0L, 100L)
                    "正在下载：${Formatters.formatBytes(downloadState.bytesRead)} / ${Formatters.formatBytes(downloadState.totalBytes)} ($percent%)"
                } else {
                    "正在下载：${Formatters.formatBytes(downloadState.bytesRead)}"
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onCancel) {
                    Text("取消", color = MaterialTheme.colorScheme.error)
                }
            }
        }

        is UpdateDownloadState.Verifying -> {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                text = "正在校验 SHA-256、包名与签名…",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        is UpdateDownloadState.ReadyToInstall -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                Text(
                    text = if (downloadState.sha256Verified) {
                        "安装包已通过 SHA-256 与包名校验"
                    } else {
                        "安装包已下载并校验包名（SHA-256: ${downloadState.sha256Computed.take(12)}…）"
                    },
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
            if (downloadState.signatureMatches == false) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.tertiary.copy(alpha = 0.12f))
                        .padding(10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(18.dp))
                    Text(
                        text = "新包签名与当前已安装版本不同（例如从本地 Debug 切换到正式 Release 签名）。如果系统提示「无法安装」，请先导出配置后卸载旧版再安装。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SurgePillButton(
                    text = "立即安装",
                    icon = Icons.Outlined.SystemUpdate,
                    filled = true,
                    onClick = { onInstall(downloadState.filePath) },
                )
                SurgePillButton(
                    text = "重新下载",
                    filled = false,
                    onClick = onDownload,
                )
            }
        }

        is UpdateDownloadState.Error -> {
            Text(
                text = downloadState.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            SurgePillButton(text = "重新下载", filled = true, onClick = onDownload)
        }
    }
}

private fun maskSecret(secret: String): String = when {
    secret.isBlank() -> "未配置"
    secret.length <= 6 -> "••••••"
    else -> "••••${secret.takeLast(4)}"
}

private fun formatDateTime(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
