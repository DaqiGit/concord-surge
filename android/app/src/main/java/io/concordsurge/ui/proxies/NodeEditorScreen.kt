package io.concordsurge.ui.proxies

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.concordsurge.core.config.LosslessYamlNodeEditor
import io.concordsurge.shared.model.NodeEditData
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.SurgeCardSurface
import io.concordsurge.ui.SurgeCircleButton
import io.concordsurge.ui.SurgeFormActionRow
import io.concordsurge.ui.SurgeFormCheckRow
import io.concordsurge.ui.SurgeFormMultilineRow
import io.concordsurge.ui.SurgeFormNavRow
import io.concordsurge.ui.SurgeFormPickerRow
import io.concordsurge.ui.SurgeFormSwitchRow
import io.concordsurge.ui.SurgeFormTextRow
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgeModalFormPage
import io.concordsurge.ui.SurgeSearchBar
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.theme.ConcordShapes
import io.concordsurge.ui.theme.SurgeMotion
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

private enum class NodeEditorSubPage { MAIN, PROTOCOL, ADVANCED, GROUPS, DIALER_PROXY }

private data class IpVersionOption(val wire: String, val label: String)

private val IP_VERSION_OPTIONS = listOf(
    IpVersionOption("", "双栈（默认）"),
    IpVersionOption("dual", "双栈 (dual)"),
    IpVersionOption("ipv4", "仅 IPv4"),
    IpVersionOption("ipv6", "仅 IPv6"),
    IpVersionOption("ipv4-prefer", "IPv4 优先"),
    IpVersionOption("ipv6-prefer", "IPv6 优先"),
)

private val STANDARD_PROTOCOLS = listOf(ProxyProtocol.HTTP, ProxyProtocol.SOCKS5)
private val COMMUNITY_PROTOCOLS = listOf(
    ProxyProtocol.HYSTERIA2,
    ProxyProtocol.SS,
    ProxyProtocol.SNELL,
    ProxyProtocol.TROJAN,
    ProxyProtocol.ANYTLS,
    ProxyProtocol.TUIC,
    ProxyProtocol.VLESS,
    ProxyProtocol.VMESS,
    ProxyProtocol.NAIVE,
)
private val VPN_PROTOCOLS = listOf(ProxyProtocol.WIREGUARD)

private val SHADOW_TLS_VERSIONS = listOf("2", "3", "1")
private val XHTTP_MODES = listOf("", "auto", "packet-up", "stream-up", "stream-one")

private val SS_CIPHERS = listOf(
    "2022-blake3-aes-128-gcm",
    "2022-blake3-aes-256-gcm",
    "aes-256-gcm",
    "aes-128-gcm",
    "chacha20-ietf-poly1305",
)

/**
 * Surge 6 iOS style lossless proxy editor supporting 11 protocols + `表单 ↔ YAML` escape hatch:
 * - Floating `×` / centered `代理` / `</>` + ink-filled `✓` top bar
 * - Borderless iOS inset-grouped inline form rows (zero nested boxes)
 * - Categorized `代理类型` drill-down picker (`标准代理协议` / `社区代理协议` / `VPN 协议`)
 * - Direct `从分享链接导入` entry inside the card & dedicated `高级` / `所属策略组` sub-pages
 */
@Composable
fun NodeEditorScreen(
    originalName: String?,
    initialYamlMode: Boolean,
    editData: NodeEditData,
    loading: Boolean,
    saving: Boolean,
    saveError: String?,
    onBack: () -> Unit,
    onImportLinks: () -> Unit,
    onSavePatch: (originalName: String?, patchJson: String, removedKeys: List<String>, targetGroups: List<String>) -> Unit,
    onSaveYaml: (originalName: String?, nodeYaml: String, targetGroups: List<String>) -> Unit,
) {
    val isEditing = !originalName.isNullOrBlank()
    val json = remember { Json { ignoreUnknownKeys = true } }

    var yamlMode by remember(originalName, initialYamlMode) { mutableStateOf(initialYamlMode) }
    var subPage by remember(originalName) { mutableStateOf(NodeEditorSubPage.MAIN) }
    var protocol by remember { mutableStateOf(ProxyProtocol.SNELL) }

    val fields = remember { mutableStateMapOf<String, String>() }
    val boolFields = remember { mutableStateMapOf<String, Boolean>() }
    val touchedKeys = remember { mutableStateMapOf<String, Boolean>() }
    val form = remember { NodeForm(fields, boolFields, touchedKeys) }
    val selectedGroups = remember { mutableStateMapOf<String, Boolean>() }
    var rawYamlText by remember { mutableStateOf("") }
    var editedInYaml by remember { mutableStateOf(false) }
    var unsupportedType by remember { mutableStateOf<String?>(null) }
    var switchError by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = subPage != NodeEditorSubPage.MAIN) {
        subPage = NodeEditorSubPage.MAIN
    }

    LaunchedEffect(editData, loading) {
        if (loading) return@LaunchedEffect
        editedInYaml = false
        switchError = null
        unsupportedType = null
        selectedGroups.clear()
        editData.availableGroups.forEach { g ->
            selectedGroups[g] = g in editData.memberGroups
        }

        if (editData.found) {
            rawYamlText = editData.rawYaml
            val node = runCatching { json.parseToJsonElement(editData.jsonObject).jsonObject }.getOrNull()
            val known = ProxyProtocol.fromWire(node?.str("type"))
            if (node != null && known != null) {
                protocol = known
                form.load(node)
            } else {
                unsupportedType = node?.str("type") ?: "未知"
                yamlMode = true
            }
        } else {
            protocol = ProxyProtocol.SNELL
            form.startNew(protocol)
            rawYamlText = starterSingleNodeYaml(protocol)
        }
    }

    fun setField(key: String, value: String) = form.setField(key, value)
    fun setBool(key: String, value: Boolean) = form.setBool(key, value)

    fun currentTargetGroups(): List<String> =
        editData.availableGroups.filter { selectedGroups[it] == true }

    fun toggleYamlMode() {
        switchError = null
        if (!yamlMode) {
            val (patch, removed) = form.patch(isEditing || editedInYaml, protocol)
            runCatching {
                LosslessYamlNodeEditor.patchNodeYaml(
                    nodeYaml = if (isEditing || editedInYaml) rawYamlText else "",
                    patch = patch,
                    removedKeys = removed.toSet(),
                )
            }.onSuccess {
                rawYamlText = it
                yamlMode = true
            }.onFailure { switchError = it.message }
        } else {
            runCatching { LosslessYamlNodeEditor.nodeYamlToJson(rawYamlText) }
                .onSuccess { node ->
                    val type = node.str("type")
                    val known = ProxyProtocol.fromWire(type)
                    unsupportedType = if (known == null) type ?: "未知" else null
                    if (known == null) {
                        switchError = "表单不支持 ${type ?: "未指定的"} 协议，请继续用 YAML 编辑"
                    } else {
                        protocol = known
                        form.load(node)
                        editedInYaml = true
                        yamlMode = false
                    }
                }
                .onFailure { switchError = "YAML 无法解析，修正后才能切回表单：${it.message}" }
        }
    }

    fun handleSave() {
        val groups = currentTargetGroups()
        if (yamlMode) {
            onSaveYaml(originalName, rawYamlText, groups)
            return
        }
        if (editedInYaml) {
            val (patch, removed) = form.patch(isEditing = true, protocol = protocol)
            runCatching {
                LosslessYamlNodeEditor.patchNodeYaml(
                    rawYamlText,
                    patch,
                    removed.toSet(),
                )
            }.onSuccess { onSaveYaml(originalName, it, groups) }
                .onFailure { switchError = it.message }
            return
        }
        val (patch, removedKeys) = form.patch(isEditing, protocol)
        onSavePatch(originalName, patch.toString(), removedKeys, groups)
    }

    val canSave = !loading && !saving && editData.yamlParseError == null && (
        yamlMode || (fields["name"].orEmpty().isNotBlank() && fields["server"].orEmpty().isNotBlank())
        )

    AnimatedContent(
        targetState = subPage,
        transitionSpec = {
            SurgeMotion.pushPopTransition(push = targetState != NodeEditorSubPage.MAIN)
        },
        label = "nodeEditorSubPage",
    ) { page ->
        when (page) {
            NodeEditorSubPage.PROTOCOL -> ProtocolPickerSubPage(
                selected = protocol,
                onBack = { subPage = NodeEditorSubPage.MAIN },
                onSelect = { chosen ->
                    form.switchProtocol(from = protocol, to = chosen)
                    protocol = chosen
                    subPage = NodeEditorSubPage.MAIN
                },
            )

            NodeEditorSubPage.ADVANCED -> AdvancedOptionsSubPage(
                protocol = protocol,
                fields = fields,
                boolFields = boolFields,
                onFieldChange = ::setField,
                onBoolChange = ::setBool,
                onClearKey = form::clearKey,
                onBack = { subPage = NodeEditorSubPage.MAIN },
            )

            NodeEditorSubPage.GROUPS -> MemberGroupsSubPage(
                availableGroups = editData.availableGroups,
                selectedGroups = selectedGroups,
                onToggle = { g -> selectedGroups[g] = !(selectedGroups[g] == true) },
                onBack = { subPage = NodeEditorSubPage.MAIN },
            )

            NodeEditorSubPage.DIALER_PROXY -> DialerProxyPickerSubPage(
                current = fields["dialer-proxy"].orEmpty(),
                currentNodeName = fields["name"].orEmpty().trim().ifBlank { originalName.orEmpty() },
                availableGroups = editData.availableGroups,
                availableNodes = editData.availableNodes,
                onSelect = { chosen ->
                    setField("dialer-proxy", chosen)
                    subPage = NodeEditorSubPage.MAIN
                },
                onCustomChange = { setField("dialer-proxy", it) },
                onBack = { subPage = NodeEditorSubPage.MAIN },
            )

            NodeEditorSubPage.MAIN -> {
                SurgeModalFormPage(
                    title = if (isEditing) "编辑代理" else "代理",
                    onDismiss = onBack,
                    onConfirm = ::handleSave,
                    confirmEnabled = canSave,
                    confirmBusy = saving,
                    extraActions = {
                        SurgeCircleButton(
                            icon = if (yamlMode) Icons.Outlined.Tune else Icons.Outlined.Code,
                            contentDescription = if (yamlMode) "切换到表单模式" else "切换到 YAML 原文模式",
                            enabled = !loading && !saving,
                            onClick = ::toggleYamlMode,
                        )
                    },
                ) { innerPadding ->
                    if (loading) {
                        Box(Modifier.fillMaxSize().padding(innerPadding)) {
                            EmptyState("正在读取代理配置", loading = true)
                        }
                        return@SurgeModalFormPage
                    }

                    val selectedGroupCount = editData.availableGroups.count { selectedGroups[it] == true }
                    val selectedIpVersion = IP_VERSION_OPTIONS.firstOrNull {
                        it.wire.equals(fields["ip-version"].orEmpty(), ignoreCase = true)
                    } ?: IP_VERSION_OPTIONS.first()

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = innerPadding,
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        editData.yamlParseError?.let { error ->
                            item(key = "yaml_error") { YamlErrorBanner(error, onOpenEditor = null) }
                        }

                        val shownError = switchError ?: saveError
                        if (!shownError.isNullOrBlank()) {
                            item(key = "error") {
                                Surface(
                                    shape = ConcordShapes.tile,
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                                    border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.error),
                                ) {
                                    Text(
                                        text = shownError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    )
                                }
                            }
                        }

                        if (yamlMode) {
                            item(key = "yaml_editor") {
                                SurgeInsetGroup(
                                    title = "节点 YAML",
                                    footer = unsupportedType?.let {
                                        "协议「$it」暂无图形表单，可直接编辑 YAML 原文；保存前会自动校验语法与核心配置。"
                                    } ?: "支持自由编辑表单外的全部扩展字段，保存前会自动校验语法与核心配置。",
                                ) {
                                    SurgeFormMultilineRow(
                                        value = rawYamlText,
                                        onValueChange = { rawYamlText = it },
                                        placeholder = "name: My-Node\ntype: snell\nserver: example.com\nport: 443",
                                        minLines = 14,
                                        maxLines = 28,
                                    )
                                }
                            }
                        } else {
                            // 1. 名称
                            item(key = "name") {
                                SurgeInsetGroup(title = "名称") {
                                    SurgeFormTextRow(
                                        label = "名称",
                                        value = fields["name"].orEmpty(),
                                        placeholder = "必填",
                                        onValueChange = { setField("name", it) },
                                    )
                                }
                            }

                            // 2. 代理类型 + 从分享链接导入 (exact Surge 6 iOS card)
                            item(key = "type_and_import") {
                                SurgeCardSurface {
                                    SurgeFormNavRow(
                                        title = "代理类型",
                                        value = protocol.label,
                                        onClick = { subPage = NodeEditorSubPage.PROTOCOL },
                                    )
                                    if (!isEditing) {
                                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                        SurgeFormActionRow(
                                            label = "从分享链接导入",
                                            onClick = onImportLinks,
                                        )
                                    }
                                }
                            }

                            // 3. 服务器信息 (inline borderless key-value rows)
                            item(key = "server_info") {
                                SurgeInsetGroup(title = "服务器信息") {
                                    SurgeFormTextRow(
                                        label = "服务器地址",
                                        value = fields["server"].orEmpty(),
                                        placeholder = "必填",
                                        onValueChange = { setField("server", it) },
                                    )
                                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                    SurgeFormTextRow(
                                        label = "端口号",
                                        value = fields["port"].orEmpty(),
                                        placeholder = "必填",
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        onValueChange = { setField("port", it.filter(Char::isDigit).take(5)) },
                                    )

                                    when (protocol) {
                                        ProxyProtocol.SNELL -> {
                                            val snellVersion = snellVersionOf(fields["version"])
                                            val reuseSupported = isSnellReuseSupported(fields["version"])
                                            val udpSupported = isSnellUdpSupported(fields["version"])
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "PSK 密钥",
                                                value = fields["psk"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("psk", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormPickerRow(
                                                title = "Snell 版本",
                                                selected = fields["version"].orEmpty().ifBlank { "5" },
                                                options = listOf("1", "2", "3", "4", "5", "6"),
                                                optionLabel = { "v$it" },
                                                onSelect = { chosen ->
                                                    setField("version", chosen)
                                                    if (!isSnellReuseSupported(chosen)) {
                                                        form.clearKey("reuse")
                                                    }
                                                    if (!isSnellUdpSupported(chosen)) {
                                                        form.clearKey("udp")
                                                    }
                                                },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormSwitchRow(
                                                title = "UDP 转发",
                                                subtitle = if (udpSupported) null else "Snell v$snellVersion 不支持 UDP 转发",
                                                checked = udpSupported && (boolFields["udp"] == true),
                                                enabled = udpSupported,
                                                onCheckedChange = { setBool("udp", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormSwitchRow(
                                                title = "连接复用 (Reuse)",
                                                subtitle = if (reuseSupported) {
                                                    "复用底层 TCP 连接以降低握手延迟（支持 Snell v4 / v5 / v6）"
                                                } else {
                                                    "Snell v$snellVersion 不支持连接复用，请切换至 v4 及以上版本"
                                                },
                                                checked = reuseSupported && (boolFields["reuse"] == true),
                                                enabled = reuseSupported,
                                                onCheckedChange = { setBool("reuse", it) },
                                            )
                                        }

                                        ProxyProtocol.VLESS -> {
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "UUID",
                                                value = fields["uuid"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("uuid", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormSwitchRow(
                                                title = "启用 TLS",
                                                checked = boolFields["tls"] ?: false,
                                                onCheckedChange = { setBool("tls", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "SNI",
                                                value = fields["servername"].orEmpty(),
                                                placeholder = "可选",
                                                onValueChange = { setField("servername", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormPickerRow(
                                                title = "Flow",
                                                selected = fields["flow"].orEmpty().ifBlank { "无" },
                                                options = listOf("无", "xtls-rprx-vision"),
                                                optionLabel = { it },
                                                onSelect = { setField("flow", if (it == "无") "" else it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormPickerRow(
                                                title = "传输协议",
                                                selected = fields["network"].orEmpty().ifBlank { "tcp" },
                                                options = listOf("tcp", "ws", "grpc", "xhttp"),
                                                optionLabel = { it.uppercase() },
                                                onSelect = { setField("network", it) },
                                            )
                                        }

                                        ProxyProtocol.HYSTERIA2 -> {
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "密码",
                                                value = fields["password"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("password", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "SNI",
                                                value = fields["sni"].orEmpty(),
                                                placeholder = "可选",
                                                onValueChange = { setField("sni", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormSwitchRow(
                                                title = "跳过证书校验",
                                                checked = boolFields["skip-cert-verify"] ?: false,
                                                onCheckedChange = { setBool("skip-cert-verify", it) },
                                            )
                                        }

                                        ProxyProtocol.TROJAN -> {
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "密码",
                                                value = fields["password"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("password", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "SNI",
                                                value = fields["sni"].orEmpty(),
                                                placeholder = "可选",
                                                onValueChange = { setField("sni", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormSwitchRow(
                                                title = "跳过证书校验",
                                                checked = boolFields["skip-cert-verify"] ?: false,
                                                onCheckedChange = { setBool("skip-cert-verify", it) },
                                            )
                                        }

                                        ProxyProtocol.ANYTLS -> {
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "密码",
                                                value = fields["password"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("password", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "SNI",
                                                value = fields["sni"].orEmpty(),
                                                placeholder = "可选",
                                                onValueChange = { setField("sni", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormSwitchRow(
                                                title = "跳过证书校验",
                                                checked = boolFields["skip-cert-verify"] ?: false,
                                                onCheckedChange = { setBool("skip-cert-verify", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormSwitchRow(
                                                title = "UDP 转发",
                                                checked = boolFields["udp"] ?: false,
                                                onCheckedChange = { setBool("udp", it) },
                                            )
                                        }

                                        ProxyProtocol.SS -> {
                                            val currentCipher = fields["cipher"].orEmpty()
                                            val cipherChoices = remember(currentCipher) {
                                                (SS_CIPHERS + listOfNotNull(currentCipher.takeIf { it.isNotBlank() })).distinct()
                                            }
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormPickerRow(
                                                title = "加密算法",
                                                selected = currentCipher.ifBlank { SS_CIPHERS.first() },
                                                options = cipherChoices,
                                                optionLabel = { it },
                                                onSelect = { setField("cipher", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "密码",
                                                value = fields["password"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("password", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormSwitchRow(
                                                title = "UDP 转发",
                                                checked = boolFields["udp"] ?: false,
                                                onCheckedChange = { setBool("udp", it) },
                                            )
                                        }

                                        ProxyProtocol.VMESS -> {
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "UUID",
                                                value = fields["uuid"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("uuid", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "alterId",
                                                value = fields["alterId"].orEmpty().ifBlank { "0" },
                                                placeholder = "0",
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                onValueChange = { setField("alterId", it.filter(Char::isDigit)) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "加密算法",
                                                value = fields["cipher"].orEmpty().ifBlank { "auto" },
                                                placeholder = "auto",
                                                onValueChange = { setField("cipher", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormSwitchRow(
                                                title = "启用 TLS",
                                                checked = boolFields["tls"] ?: false,
                                                onCheckedChange = { setBool("tls", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "SNI",
                                                value = fields["servername"].orEmpty(),
                                                placeholder = "可选",
                                                onValueChange = { setField("servername", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormPickerRow(
                                                title = "传输协议",
                                                selected = fields["network"].orEmpty().ifBlank { "tcp" },
                                                options = listOf("tcp", "ws", "grpc"),
                                                optionLabel = { it.uppercase() },
                                                onSelect = { setField("network", it) },
                                            )
                                        }

                                        ProxyProtocol.TUIC -> {
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "UUID",
                                                value = fields["uuid"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("uuid", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "密码",
                                                value = fields["password"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("password", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "SNI",
                                                value = fields["sni"].orEmpty(),
                                                placeholder = "可选",
                                                onValueChange = { setField("sni", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormPickerRow(
                                                title = "拥塞控制",
                                                selected = fields["congestion-controller"].orEmpty().ifBlank { "bbr" },
                                                options = listOf("bbr", "cubic", "new_reno"),
                                                optionLabel = { it },
                                                onSelect = { setField("congestion-controller", it) },
                                            )
                                        }

                                        ProxyProtocol.WIREGUARD -> {
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "本地 IPv4",
                                                value = fields["ip"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("ip", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "Private Key",
                                                value = fields["private-key"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("private-key", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "Peer Public Key",
                                                value = fields["public-key"].orEmpty(),
                                                placeholder = "必填",
                                                onValueChange = { setField("public-key", it) },
                                            )
                                        }

                                        ProxyProtocol.NAIVE -> {
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "用户名",
                                                value = fields["username"].orEmpty(),
                                                placeholder = "用户名",
                                                onValueChange = { setField("username", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "密码",
                                                value = fields["password"].orEmpty(),
                                                placeholder = "密码",
                                                onValueChange = { setField("password", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "SNI",
                                                value = fields["sni"].orEmpty(),
                                                placeholder = "可选",
                                                onValueChange = { setField("sni", it) },
                                            )
                                        }

                                        ProxyProtocol.HTTP, ProxyProtocol.SOCKS5 -> {
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "用户名",
                                                value = fields["username"].orEmpty(),
                                                placeholder = "用户名",
                                                onValueChange = { setField("username", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormTextRow(
                                                label = "密码",
                                                value = fields["password"].orEmpty(),
                                                placeholder = "密码",
                                                onValueChange = { setField("password", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormSwitchRow(
                                                title = "启用 TLS",
                                                checked = boolFields["tls"] ?: false,
                                                onCheckedChange = { setBool("tls", it) },
                                            )
                                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                            SurgeFormSwitchRow(
                                                title = "跳过证书校验",
                                                checked = boolFields["skip-cert-verify"] ?: false,
                                                onCheckedChange = { setBool("skip-cert-verify", it) },
                                            )
                                        }
                                    }
                                }
                            }

                            // 4. 出口控制 (matching Surge 6 iOS: IPv4 & IPv6, 跳板代理, TFO)
                            item(key = "outbound_control") {
                                val dialerProxy = fields["dialer-proxy"].orEmpty()
                                SurgeInsetGroup(title = "出口控制") {
                                    SurgeFormPickerRow(
                                        title = "IPv4 & IPv6",
                                        subtitle = "仅影响与代理服务器之间的连接；配置跳板代理时由远端解析。",
                                        selected = selectedIpVersion,
                                        options = IP_VERSION_OPTIONS,
                                        optionLabel = { it.label },
                                        onSelect = { setField("ip-version", it.wire) },
                                    )
                                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                    SurgeFormNavRow(
                                        title = "通过另一代理连接",
                                        subtitle = "选择前置节点或策略组作为跳板代理（dialer-proxy）",
                                        value = dialerProxy.ifBlank { "未设置" },
                                        onClick = { subPage = NodeEditorSubPage.DIALER_PROXY },
                                    )
                                    if (supportsTfo(protocol)) {
                                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                        SurgeFormSwitchRow(
                                            title = "TCP Fast Open (TFO)",
                                            subtitle = tfoSubtitle(dialerProxy),
                                            checked = boolFields["tfo"] ?: false,
                                            onCheckedChange = { setBool("tfo", it) },
                                        )
                                    }
                                }
                            }
                        }

                        // 5. 所属策略组 (shared by Form & YAML modes)
                        if (editData.availableGroups.isNotEmpty()) {
                            item(key = "groups") {
                                SurgeCardSurface {
                                    SurgeFormNavRow(
                                        title = "所属策略组",
                                        subtitle = "保存后自动加入所选策略组",
                                        value = if (selectedGroupCount == 0) "未选择" else "$selectedGroupCount 个策略组",
                                        onClick = { subPage = NodeEditorSubPage.GROUPS },
                                    )
                                }
                            }
                        }

                        // 6. 高级 (drill-down card matching Surge 6 iOS)
                        if (!yamlMode) {
                            item(key = "advanced") {
                                SurgeCardSurface {
                                    SurgeFormNavRow(
                                        title = "高级",
                                        subtitle = advancedSummaryFor(protocol),
                                        onClick = { subPage = NodeEditorSubPage.ADVANCED },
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

@Composable
private fun ProtocolPickerSubPage(
    selected: ProxyProtocol,
    onBack: () -> Unit,
    onSelect: (ProxyProtocol) -> Unit,
) {
    SurgeModalFormPage(
        title = "代理类型",
        isSubPage = true,
        onDismiss = onBack,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "standard") {
                SurgeInsetGroup(title = "标准代理协议") {
                    STANDARD_PROTOCOLS.forEachIndexed { idx, p ->
                        SurgeFormCheckRow(
                            title = p.label,
                            selected = selected == p,
                            onClick = { onSelect(p) },
                        )
                        if (idx < STANDARD_PROTOCOLS.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    }
                }
            }

            item(key = "community") {
                SurgeInsetGroup(title = "社区代理协议") {
                    COMMUNITY_PROTOCOLS.forEachIndexed { idx, p ->
                        SurgeFormCheckRow(
                            title = p.label,
                            selected = selected == p,
                            onClick = { onSelect(p) },
                        )
                        if (idx < COMMUNITY_PROTOCOLS.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    }
                }
            }

            item(key = "vpn") {
                SurgeInsetGroup(title = "VPN 协议") {
                    VPN_PROTOCOLS.forEachIndexed { idx, p ->
                        SurgeFormCheckRow(
                            title = p.label,
                            selected = selected == p,
                            onClick = { onSelect(p) },
                        )
                        if (idx < VPN_PROTOCOLS.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun AdvancedOptionsSubPage(
    protocol: ProxyProtocol,
    fields: Map<String, String>,
    boolFields: Map<String, Boolean>,
    onFieldChange: (String, String) -> Unit,
    onBoolChange: (String, Boolean) -> Unit,
    onClearKey: (String) -> Unit,
    onBack: () -> Unit,
) {
    SurgeModalFormPage(
        title = "高级",
        isSubPage = true,
        onDismiss = onBack,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "protocol_advanced") {
                SurgeInsetGroup(title = "${protocol.label} 扩展参数") {
                    when (protocol) {
                        ProxyProtocol.SNELL -> {
                            val obfsMode = fields["obfs-opts.mode"].orEmpty()
                            val showShadowTls = obfsMode.equals("shadow-tls", ignoreCase = true) ||
                                !fields["obfs-opts.password"].isNullOrBlank() ||
                                !fields["obfs-opts.version"].isNullOrBlank()
                            SurgeFormPickerRow(
                                title = "混淆模式",
                                selected = obfsMode.ifBlank { "无" },
                                options = listOf("无", "tls", "http", "shadow-tls", "jls"),
                                optionLabel = { it },
                                onSelect = { chosen ->
                                    val next = if (chosen == "无") "" else chosen
                                    onFieldChange("obfs-opts.mode", next)
                                    if (next != "shadow-tls") {
                                        onClearKey("obfs-opts.password")
                                        onClearKey("obfs-opts.version")
                                    }
                                },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "混淆 Host",
                                value = fields["obfs-opts.host"].orEmpty(),
                                placeholder = "obfs-opts.host",
                                onValueChange = { onFieldChange("obfs-opts.host", it) },
                            )
                            if (showShadowTls) {
                                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                SurgeFormTextRow(
                                    label = "Shadow-TLS 密码",
                                    value = fields["obfs-opts.password"].orEmpty(),
                                    placeholder = "obfs-opts.password",
                                    onValueChange = { onFieldChange("obfs-opts.password", it) },
                                )
                                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                SurgeFormPickerRow(
                                    title = "Shadow-TLS 版本",
                                    selected = fields["obfs-opts.version"].orEmpty().ifBlank { "2" },
                                    options = SHADOW_TLS_VERSIONS,
                                    optionLabel = { "v$it" },
                                    onSelect = { onFieldChange("obfs-opts.version", it) },
                                )
                            }
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "Mode",
                                subtitle = "仅 Snell v6",
                                value = fields["mode"].orEmpty(),
                                placeholder = "仅 Snell v6",
                                onValueChange = { onFieldChange("mode", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "Userkey",
                                subtitle = "仅 Snell v6",
                                value = fields["userkey"].orEmpty(),
                                placeholder = "仅 Snell v6",
                                onValueChange = { onFieldChange("userkey", it) },
                            )
                        }

                        ProxyProtocol.VLESS -> {
                            SurgeFormTextRow(
                                label = "Client Fingerprint",
                                value = fields["client-fingerprint"].orEmpty(),
                                placeholder = "如 chrome",
                                onValueChange = { onFieldChange("client-fingerprint", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "Reality Public Key",
                                value = fields["reality-opts.public-key"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("reality-opts.public-key", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "Reality Short ID",
                                value = fields["reality-opts.short-id"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("reality-opts.short-id", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "WS Path",
                                value = fields["ws-opts.path"].orEmpty(),
                                placeholder = "/",
                                onValueChange = { onFieldChange("ws-opts.path", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "WS Host",
                                value = fields["ws-opts.headers.Host"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("ws-opts.headers.Host", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "gRPC Service",
                                value = fields["grpc-opts.grpc-service-name"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("grpc-opts.grpc-service-name", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "XHTTP Host",
                                value = fields["xhttp-opts.host"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("xhttp-opts.host", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "XHTTP Path",
                                value = fields["xhttp-opts.path"].orEmpty(),
                                placeholder = "/",
                                onValueChange = { onFieldChange("xhttp-opts.path", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormPickerRow(
                                title = "XHTTP Mode",
                                selected = fields["xhttp-opts.mode"].orEmpty(),
                                options = XHTTP_MODES,
                                optionLabel = { it.ifBlank { "默认 (auto)" } },
                                onSelect = { onFieldChange("xhttp-opts.mode", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormSwitchRow(
                                title = "跳过证书校验",
                                checked = boolFields["skip-cert-verify"] ?: false,
                                onCheckedChange = { onBoolChange("skip-cert-verify", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormSwitchRow(
                                title = "UDP 转发",
                                checked = boolFields["udp"] ?: false,
                                onCheckedChange = { onBoolChange("udp", it) },
                            )
                        }

                        ProxyProtocol.HYSTERIA2 -> {
                            SurgeFormTextRow(
                                label = "Obfs",
                                value = fields["obfs"].orEmpty(),
                                placeholder = "如 salamander",
                                onValueChange = { onFieldChange("obfs", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "Obfs 密码",
                                value = fields["obfs-password"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("obfs-password", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "上行带宽 (up)",
                                value = fields["up"].orEmpty(),
                                placeholder = "如 50 Mbps",
                                onValueChange = { onFieldChange("up", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "下行带宽 (down)",
                                value = fields["down"].orEmpty(),
                                placeholder = "如 200 Mbps",
                                onValueChange = { onFieldChange("down", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "端口跳跃 (ports)",
                                value = fields["ports"].orEmpty(),
                                placeholder = "如 20000-40000",
                                onValueChange = { onFieldChange("ports", it) },
                            )
                        }

                        ProxyProtocol.TROJAN -> {
                            SurgeFormPickerRow(
                                title = "传输协议",
                                selected = fields["network"].orEmpty().ifBlank { "tcp" },
                                options = listOf("tcp", "ws", "grpc"),
                                optionLabel = { it.uppercase() },
                                onSelect = { onFieldChange("network", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "Client Fingerprint",
                                value = fields["client-fingerprint"].orEmpty(),
                                placeholder = "如 chrome",
                                onValueChange = { onFieldChange("client-fingerprint", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "WS Path",
                                value = fields["ws-opts.path"].orEmpty(),
                                placeholder = "/",
                                onValueChange = { onFieldChange("ws-opts.path", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "gRPC Service",
                                value = fields["grpc-opts.grpc-service-name"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("grpc-opts.grpc-service-name", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormSwitchRow(
                                title = "UDP 转发",
                                checked = boolFields["udp"] ?: false,
                                onCheckedChange = { onBoolChange("udp", it) },
                            )
                        }

                        ProxyProtocol.ANYTLS -> {
                            SurgeFormTextRow(
                                label = "Client Fingerprint",
                                value = fields["client-fingerprint"].orEmpty(),
                                placeholder = "如 chrome",
                                onValueChange = { onFieldChange("client-fingerprint", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormSwitchRow(
                                title = "禁用会话复用",
                                subtitle = "关闭 AnyTLS 内置连接池（disable-reuse）",
                                checked = boolFields["disable-reuse"] ?: false,
                                onCheckedChange = { onBoolChange("disable-reuse", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "最小空闲会话",
                                value = fields["min-idle-session"].orEmpty(),
                                placeholder = "0",
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                onValueChange = { onFieldChange("min-idle-session", it.filter(Char::isDigit).take(4)) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "空闲检测间隔 (秒)",
                                value = fields["idle-session-check-interval"].orEmpty(),
                                placeholder = "30",
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                onValueChange = { onFieldChange("idle-session-check-interval", it.filter(Char::isDigit).take(5)) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "空闲超时 (秒)",
                                value = fields["idle-session-timeout"].orEmpty(),
                                placeholder = "30",
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                onValueChange = { onFieldChange("idle-session-timeout", it.filter(Char::isDigit).take(5)) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "Client Metadata",
                                value = fields["client-metadata"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("client-metadata", it) },
                            )
                        }

                        ProxyProtocol.SS -> {
                            val plugin = fields["plugin"].orEmpty()
                            val showShadowTls = plugin.equals("shadow-tls", ignoreCase = true) ||
                                !fields["plugin-opts.password"].isNullOrBlank() ||
                                !fields["plugin-opts.version"].isNullOrBlank()
                            SurgeFormTextRow(
                                label = "自定义 Cipher",
                                value = fields["cipher"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("cipher", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "Plugin",
                                value = plugin,
                                placeholder = "obfs / v2ray-plugin / shadow-tls",
                                onValueChange = { next ->
                                    onFieldChange("plugin", next)
                                    if (!next.trim().equals("shadow-tls", ignoreCase = true)) {
                                        onClearKey("plugin-opts.password")
                                        onClearKey("plugin-opts.version")
                                    }
                                },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "Plugin Mode",
                                value = fields["plugin-opts.mode"].orEmpty(),
                                placeholder = "plugin-opts.mode",
                                onValueChange = { onFieldChange("plugin-opts.mode", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "Plugin Host",
                                value = fields["plugin-opts.host"].orEmpty(),
                                placeholder = "plugin-opts.host",
                                onValueChange = { onFieldChange("plugin-opts.host", it) },
                            )
                            if (showShadowTls) {
                                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                SurgeFormTextRow(
                                    label = "Shadow-TLS 密码",
                                    value = fields["plugin-opts.password"].orEmpty(),
                                    placeholder = "plugin-opts.password",
                                    onValueChange = { onFieldChange("plugin-opts.password", it) },
                                )
                                SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                                SurgeFormPickerRow(
                                    title = "Shadow-TLS 版本",
                                    selected = fields["plugin-opts.version"].orEmpty().ifBlank { "2" },
                                    options = SHADOW_TLS_VERSIONS,
                                    optionLabel = { "v$it" },
                                    onSelect = { onFieldChange("plugin-opts.version", it) },
                                )
                            }
                        }

                        ProxyProtocol.VMESS -> {
                            SurgeFormTextRow(
                                label = "WS Path",
                                value = fields["ws-opts.path"].orEmpty(),
                                placeholder = "/",
                                onValueChange = { onFieldChange("ws-opts.path", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "WS Host",
                                value = fields["ws-opts.headers.Host"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("ws-opts.headers.Host", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "gRPC Service",
                                value = fields["grpc-opts.grpc-service-name"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("grpc-opts.grpc-service-name", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormSwitchRow(
                                title = "跳过证书校验",
                                checked = boolFields["skip-cert-verify"] ?: false,
                                onCheckedChange = { onBoolChange("skip-cert-verify", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormSwitchRow(
                                title = "UDP 转发",
                                checked = boolFields["udp"] ?: false,
                                onCheckedChange = { onBoolChange("udp", it) },
                            )
                        }

                        ProxyProtocol.TUIC -> {
                            SurgeFormPickerRow(
                                title = "UDP 中继模式",
                                selected = fields["udp-relay-mode"].orEmpty().ifBlank { "native" },
                                options = listOf("native", "quic"),
                                optionLabel = { it },
                                onSelect = { onFieldChange("udp-relay-mode", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormSwitchRow(
                                title = "跳过证书校验",
                                checked = boolFields["skip-cert-verify"] ?: false,
                                onCheckedChange = { onBoolChange("skip-cert-verify", it) },
                            )
                        }

                        ProxyProtocol.WIREGUARD -> {
                            SurgeFormTextRow(
                                label = "IPv6 地址",
                                value = fields["ipv6"].orEmpty(),
                                placeholder = "可选",
                                onValueChange = { onFieldChange("ipv6", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "MTU",
                                value = fields["mtu"].orEmpty(),
                                placeholder = "1280",
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                onValueChange = { onFieldChange("mtu", it.filter(Char::isDigit)) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormTextRow(
                                label = "Reserved",
                                value = fields["reserved"].orEmpty(),
                                placeholder = "如 1,2,3",
                                onValueChange = { onFieldChange("reserved", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormSwitchRow(
                                title = "UDP 转发",
                                checked = boolFields["udp"] ?: false,
                                onCheckedChange = { onBoolChange("udp", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormSwitchRow(
                                title = "远端 DNS 解析",
                                checked = boolFields["remote-dns-resolve"] ?: false,
                                onCheckedChange = { onBoolChange("remote-dns-resolve", it) },
                            )
                        }

                        ProxyProtocol.NAIVE -> {
                            SurgeFormSwitchRow(
                                title = "跳过证书校验",
                                checked = boolFields["skip-cert-verify"] ?: false,
                                onCheckedChange = { onBoolChange("skip-cert-verify", it) },
                            )
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                            SurgeFormSwitchRow(
                                title = "UDP 转发",
                                checked = boolFields["udp"] ?: false,
                                onCheckedChange = { onBoolChange("udp", it) },
                            )
                        }

                        ProxyProtocol.HTTP, ProxyProtocol.SOCKS5 -> {
                            SurgeFormSwitchRow(
                                title = "UDP 转发",
                                checked = boolFields["udp"] ?: false,
                                onCheckedChange = { onBoolChange("udp", it) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemberGroupsSubPage(
    availableGroups: List<String>,
    selectedGroups: Map<String, Boolean>,
    onToggle: (String) -> Unit,
    onBack: () -> Unit,
) {
    SurgeModalFormPage(
        title = "所属策略组",
        isSubPage = true,
        onDismiss = onBack,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item(key = "groups_list") {
                SurgeInsetGroup(
                    title = "选择要加入的策略组",
                    footer = "保存代理节点后，会自动同步到以上勾选的策略组中。",
                ) {
                    availableGroups.forEachIndexed { idx, g ->
                        SurgeFormCheckRow(
                            title = g,
                            selected = selectedGroups[g] == true,
                            onClick = { onToggle(g) },
                        )
                        if (idx < availableGroups.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun DialerProxyPickerSubPage(
    current: String,
    currentNodeName: String,
    availableGroups: List<String>,
    availableNodes: List<String>,
    onSelect: (String) -> Unit,
    onCustomChange: (String) -> Unit,
    onBack: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val needle = search.trim()
    val candidateNodes = remember(availableNodes, currentNodeName) {
        availableNodes.filterNot { it == currentNodeName }
    }
    val filteredGroups = remember(availableGroups, needle) {
        availableGroups.filter { needle.isEmpty() || it.contains(needle, ignoreCase = true) }
    }
    val filteredNodes = remember(candidateNodes, needle) {
        candidateNodes.filter { needle.isEmpty() || it.contains(needle, ignoreCase = true) }
    }

    SurgeModalFormPage(
        title = "通过另一代理连接",
        isSubPage = true,
        onDismiss = onBack,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "dialer_clear_and_custom") {
                SurgeInsetGroup(
                    title = "跳板代理 (dialer-proxy)",
                    footer = "可选现有策略组或节点作为前置跳板，也可直接输入外部订阅集节点名；清空则直连目标代理服务器。",
                ) {
                    SurgeFormCheckRow(
                        title = "不使用跳板代理（直连）",
                        selected = current.isBlank(),
                        onClick = { onSelect("") },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormTextRow(
                        label = "自定义名称",
                        value = current,
                        placeholder = "输入节点或策略组名",
                        onValueChange = onCustomChange,
                    )
                }
            }

            if (availableGroups.size + candidateNodes.size > 6) {
                item(key = "dialer_search") {
                    SurgeSearchBar(
                        query = search,
                        placeholder = "搜索节点或策略组",
                        onChange = { search = it },
                    )
                }
            }

            if (filteredGroups.isNotEmpty()) {
                item(key = "dialer_groups") {
                    SurgeInsetGroup(title = "策略组 (${filteredGroups.size})") {
                        filteredGroups.forEachIndexed { idx, g ->
                            SurgeFormCheckRow(
                                title = g,
                                selected = current == g,
                                onClick = { onSelect(g) },
                            )
                            if (idx < filteredGroups.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                }
            }

            if (filteredNodes.isNotEmpty()) {
                item(key = "dialer_nodes") {
                    SurgeInsetGroup(title = "代理节点 (${filteredNodes.size})") {
                        filteredNodes.forEachIndexed { idx, n ->
                            SurgeFormCheckRow(
                                title = n,
                                selected = current == n,
                                onClick = { onSelect(n) },
                            )
                            if (idx < filteredNodes.lastIndex) SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                }
            }
        }
    }
}

private fun advancedSummaryFor(protocol: ProxyProtocol): String = when (protocol) {
    ProxyProtocol.SNELL -> "混淆模式 / Shadow-TLS、Host、Mode / Userkey（仅 v6）"
    ProxyProtocol.VLESS -> "Reality、Fingerprint、WS / gRPC / XHTTP、UDP"
    ProxyProtocol.HYSTERIA2 -> "Obfs、上下行带宽、端口跳跃"
    ProxyProtocol.TROJAN -> "传输协议、Fingerprint、WS / gRPC、UDP"
    ProxyProtocol.ANYTLS -> "Fingerprint、会话池参数、Metadata"
    ProxyProtocol.SS -> "自定义 Cipher、Plugin / Shadow-TLS 参数"
    ProxyProtocol.VMESS -> "WS / gRPC 参数、证书校验、UDP"
    ProxyProtocol.TUIC -> "UDP 中继模式、证书校验"
    ProxyProtocol.WIREGUARD -> "IPv6、MTU、Reserved、远端 DNS"
    ProxyProtocol.NAIVE -> "证书校验、UDP 转发"
    ProxyProtocol.HTTP, ProxyProtocol.SOCKS5 -> "UDP 转发"
}

private fun starterSingleNodeYaml(protocol: ProxyProtocol): String = when (protocol) {
    ProxyProtocol.SNELL -> """
        name: Snell-Node
        type: snell
        server: example.com
        port: 443
        psk: your-psk-here
        version: 5
        udp: true
    """.trimIndent() + "\n"

    ProxyProtocol.VLESS -> """
        name: VLESS-Reality
        type: vless
        server: example.com
        port: 443
        uuid: 00000000-0000-0000-0000-000000000000
        tls: true
        udp: true
        flow: xtls-rprx-vision
        servername: www.microsoft.com
        client-fingerprint: chrome
        reality-opts:
          public-key: your-public-key
          short-id: ""
    """.trimIndent() + "\n"

    ProxyProtocol.HYSTERIA2 -> """
        name: Hysteria2-Node
        type: hysteria2
        server: example.com
        port: 443
        password: your-password
        sni: example.com
    """.trimIndent() + "\n"

    ProxyProtocol.ANYTLS -> """
        name: AnyTLS-Node
        type: anytls
        server: example.com
        port: 443
        password: your-password
        sni: example.com
        udp: true
    """.trimIndent() + "\n"

    else -> """
        name: ${protocol.label}-Node
        type: ${protocol.wireType}
        server: example.com
        port: ${protocol.defaultPort}
    """.trimIndent() + "\n"
}
