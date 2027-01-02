package io.concordsurge.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Restore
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConfirmDialog
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.SurgeGroupedRow
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeSecondaryPage
import io.concordsurge.ui.SurgeSwitch
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.SurgeSpacing

/**
 * Full-device encrypted/plaintext ZIP backup & restore page (`DESIGN.md` Tide secondary page).
 *
 * Export parameters are frozen in `MainViewModel` memory via [onPrepareExportBackup] BEFORE
 * launching the SAF document creator, and consumed by [onCompleteExportBackup]. If the Activity
 * is recreated during SAF selection and the in-memory request is lost, export aborts cleanly
 * instead of silently downgrading an encrypted backup to plaintext.
 */
@Composable
fun BackupRestoreScreen(
    busy: Boolean,
    ipcConnected: Boolean,
    lastMessage: String?,
    onBack: () -> Unit,
    onPrepareExportBackup: (encrypt: Boolean, password: String?, includeCaKey: Boolean) -> String?,
    onCompleteExportBackup: (uri: Uri?) -> Unit,
    onInspectBackupEncrypted: (uri: Uri, onResult: (encrypted: Boolean, error: String?) -> Unit) -> Unit,
    onRestoreBackup: (uri: Uri, password: String?, restoreCaKey: Boolean) -> Unit,
    onToast: (String) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var encryptEnabled by remember { mutableStateOf(true) }
    var includeCaKey by remember { mutableStateOf(false) }
    var exportPassword by remember { mutableStateOf("") }
    var exportPasswordConfirm by remember { mutableStateOf("") }

    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var pendingRestoreEncrypted by remember { mutableStateOf(false) }
    var restoreCaKeyOptIn by remember { mutableStateOf(false) }
    var restorePasswordDialogOpen by remember { mutableStateOf(false) }
    var restorePasswordInput by remember { mutableStateOf("") }
    var restoreConfirmOpen by remember { mutableStateOf(false) }

    val passwordMismatch = encryptEnabled && exportPasswordConfirm.isNotEmpty() && exportPassword != exportPasswordConfirm
    val passwordRequiredMissing = (encryptEnabled || includeCaKey) && exportPassword.isEmpty()
    val exportReady = ipcConnected && !busy && !passwordMismatch && !passwordRequiredMissing &&
        (!encryptEnabled || exportPassword == exportPasswordConfirm)

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        onCompleteExportBackup(uri)
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onInspectBackupEncrypted(uri) { encrypted, error ->
                if (error != null) {
                    onToast(error)
                } else {
                    pendingRestoreUri = uri
                    pendingRestoreEncrypted = encrypted
                    restoreCaKeyOptIn = false
                    restorePasswordInput = ""
                    if (encrypted) {
                        restorePasswordDialogOpen = true
                    } else {
                        restoreConfirmOpen = true
                    }
                }
            }
        }
    }

    SurgeSecondaryPage(
        title = "备份与恢复",
        onBack = onBack,
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = ListBottomPadding),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                item(key = "export") {
                    SurgeInsetGroup(
                        title = "导出整机备份",
                        footer = "备份包含全部配置、策略选择、订阅基准、MITM 模块与资源、脚本及应用设置。" +
                            "加密格式采用 PBKDF2-HMAC-SHA256 + AES-256-GCM 认证加密；忘记密码将无法恢复。",
                    ) {
                        SurgeGroupedRow(
                            title = "密码加密备份",
                            icon = Icons.Outlined.Lock,
                            subtitle = if (encryptEnabled) "使用 AES-256-GCM 加密保护订阅链接与凭据" else "标准明文 ZIP（不建议含敏感订阅链接）",
                            enabled = !includeCaKey && !busy,
                            showChevron = false,
                            onClick = if (!includeCaKey && !busy) {
                                {
                                    haptics.tick()
                                    encryptEnabled = !encryptEnabled
                                }
                            } else {
                                null
                            },
                            trailing = {
                                SurgeSwitch(
                                    checked = encryptEnabled,
                                    onCheckedChange = null,
                                    enabled = !includeCaKey && !busy,
                                )
                            },
                        )
                        SurgeGroupedRow(
                            title = "包含 MITM CA 私钥",
                            icon = Icons.Outlined.Key,
                            subtitle = if (includeCaKey) "已包含 CA 私钥，已强制开启密码加密" else "默认不包含 CA 私钥（推荐）",
                            enabled = !busy,
                            showChevron = false,
                            divider = encryptEnabled || includeCaKey,
                            onClick = if (!busy) {
                                {
                                    haptics.tick()
                                    val next = !includeCaKey
                                    includeCaKey = next
                                    if (next) encryptEnabled = true
                                }
                            } else {
                                null
                            },
                            trailing = {
                                SurgeSwitch(
                                    checked = includeCaKey,
                                    onCheckedChange = null,
                                    enabled = !busy,
                                )
                            },
                        )
                        if (encryptEnabled || includeCaKey) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = SurgeSpacing.cardPadding, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                SurgeTextField(
                                    value = exportPassword,
                                    onValueChange = { exportPassword = it },
                                    label = "备份密码",
                                    placeholder = "请输入加密密码",
                                    visualTransformation = PasswordVisualTransformation(),
                                    isError = passwordRequiredMissing,
                                    supportingText = if (includeCaKey && exportPassword.isEmpty()) {
                                        "包含 CA 私钥时必须设置密码"
                                    } else {
                                        null
                                    },
                                )
                                SurgeTextField(
                                    value = exportPasswordConfirm,
                                    onValueChange = { exportPasswordConfirm = it },
                                    label = "确认密码",
                                    placeholder = "再次输入密码",
                                    visualTransformation = PasswordVisualTransformation(),
                                    isError = passwordMismatch,
                                    supportingText = if (passwordMismatch) "两次输入的密码不一致" else null,
                                )
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = SurgeSpacing.cardPadding, vertical = 12.dp),
                        ) {
                            SurgePillButton(
                                text = if (encryptEnabled || includeCaKey) "导出加密备份" else "导出 ZIP 备份",
                                filled = true,
                                enabled = exportReady,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val effectiveEncrypt = encryptEnabled || includeCaKey
                                    val pwd = if (effectiveEncrypt) exportPassword else null
                                    val suggestedName = onPrepareExportBackup(effectiveEncrypt, pwd, includeCaKey)
                                        ?: return@SurgePillButton
                                    runCatching {
                                        createBackupLauncher.launch(suggestedName)
                                    }.onFailure {
                                        onCompleteExportBackup(null)
                                        onToast("系统没有提供文件保存器")
                                    }
                                },
                            )
                        }
                    }
                }

                item(key = "restore") {
                    SurgeInsetGroup(
                        title = "从备份恢复",
                        footer = "恢复前会自动校验完整性与路径安全，并在本机留存一份恢复前快照；恢复后将立即重新加载配置。默认不覆盖本机 MITM CA 私钥。",
                    ) {
                        SurgeGroupedRow(
                            title = "选择备份文件恢复",
                            icon = Icons.Outlined.Restore,
                            subtitle = "自动识别加密（.csbk）或明文（.zip）整机备份（上限 50 MiB）",
                            enabled = ipcConnected && !busy,
                            divider = !lastMessage.isNullOrBlank(),
                            onClick = {
                                runCatching {
                                    openBackupLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*"))
                                }.onFailure { onToast("系统没有提供文件选择器") }
                            },
                        )
                        if (!lastMessage.isNullOrBlank()) {
                            SurgeGroupedRow(
                                title = "最近一次结果",
                                icon = Icons.Outlined.Backup,
                                subtitle = lastMessage,
                                divider = false,
                                showChevron = false,
                                onClick = null,
                            )
                        }
                    }
                }
            }
        }
    }

    if (restorePasswordDialogOpen && pendingRestoreUri != null) {
        ConcordDialog(
            title = "输入备份密码",
            onDismiss = {
                restorePasswordDialogOpen = false
                pendingRestoreUri = null
                restorePasswordInput = ""
                restoreCaKeyOptIn = false
            },
            dismissOnClickOutside = false,
            confirmButton = {
                SurgePillButton(
                    text = "下一步",
                    filled = true,
                    enabled = restorePasswordInput.isNotEmpty(),
                    onClick = {
                        restorePasswordDialogOpen = false
                        restoreConfirmOpen = true
                    },
                )
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        restorePasswordDialogOpen = false
                        pendingRestoreUri = null
                        restorePasswordInput = ""
                        restoreCaKeyOptIn = false
                    },
                ) { Text("取消") }
            },
        ) {
            Text(
                text = "检测到该备份文件已加密，请输入导出时设置的密码。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SurgeTextField(
                value = restorePasswordInput,
                onValueChange = { restorePasswordInput = it },
                label = "解密密码",
                placeholder = "输入密码",
                visualTransformation = PasswordVisualTransformation(),
            )
        }
    }

    if (restoreConfirmOpen && pendingRestoreUri != null) {
        val targetUri = pendingRestoreUri
        val targetPwd = restorePasswordInput.takeIf { it.isNotEmpty() }
        val isEncrypted = pendingRestoreEncrypted
        if (isEncrypted) {
            ConcordDialog(
                title = "确认从加密备份恢复？",
                onDismiss = {
                    restoreConfirmOpen = false
                    pendingRestoreUri = null
                    restorePasswordInput = ""
                    restoreCaKeyOptIn = false
                },
                dismissOnClickOutside = false,
                confirmButton = {
                    SurgePillButton(
                        text = "确认恢复",
                        filled = true,
                        onClick = {
                            val optInCa = restoreCaKeyOptIn
                            restoreConfirmOpen = false
                            pendingRestoreUri = null
                            restorePasswordInput = ""
                            restoreCaKeyOptIn = false
                            if (targetUri != null) {
                                onRestoreBackup(targetUri, targetPwd, optInCa)
                            }
                        },
                    )
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            restoreConfirmOpen = false
                            pendingRestoreUri = null
                            restorePasswordInput = ""
                            restoreCaKeyOptIn = false
                        },
                    ) { Text("取消") }
                },
            ) {
                Text(
                    text = "此操作将用备份中的配置、策略选择、模块、脚本和应用设置替换当前数据。\n\n恢复前会自动在本机保存完整安全快照；若重载失败将自动回滚。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "同时恢复 MITM CA 私钥",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "默认关闭；仅当备份含成对 CA 证书/私钥且需跨设备复用信任时开启",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SurgeSwitch(
                        checked = restoreCaKeyOptIn,
                        onCheckedChange = {
                            haptics.tick()
                            restoreCaKeyOptIn = it
                        },
                    )
                }
            }
        } else {
            ConfirmDialog(
                title = "确认从备份恢复？",
                text = "此操作将用备份中的配置、策略选择、模块、脚本和应用设置替换当前数据（明文备份不会恢复 MITM CA 私钥）。\n\n恢复前会自动在本机保存完整安全快照；若重载失败将自动回滚。",
                confirm = "确认恢复",
                destructive = true,
                onDismiss = {
                    restoreConfirmOpen = false
                    pendingRestoreUri = null
                    restorePasswordInput = ""
                    restoreCaKeyOptIn = false
                },
                onConfirm = {
                    restoreConfirmOpen = false
                    pendingRestoreUri = null
                    restorePasswordInput = ""
                    restoreCaKeyOptIn = false
                    if (targetUri != null) {
                        onRestoreBackup(targetUri, null, false)
                    }
                },
            )
        }
    }
}
