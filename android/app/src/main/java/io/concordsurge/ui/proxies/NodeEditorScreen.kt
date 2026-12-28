package io.concordsurge.ui.proxies

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.concordsurge.core.config.LosslessYamlNodeEditor
import io.concordsurge.shared.model.NodeEditData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private enum class ProxyProtocol(val wireType: String, val label: String, val defaultPort: Int) {
    SNELL("snell", "Snell", 443),
    VLESS("vless", "VLESS", 443),
    HYSTERIA2("hysteria2", "Hysteria2", 443),
    TROJAN("trojan", "Trojan", 443),
    SS("ss", "Shadowsocks", 8388),
    VMESS("vmess", "VMess", 443),
    TUIC("tuic", "TUIC", 443),
    WIREGUARD("wireguard", "WireGuard", 51820),
    NAIVE("naive", "NaiveProxy", 443),
    HTTP("http", "HTTP", 8080),
    SOCKS5("socks5", "SOCKS5", 1080),
    ;

    companion object {
        fun fromWire(raw: String?): ProxyProtocol =
            entries.firstOrNull { it.wireType.equals(raw?.trim(), ignoreCase = true) }
                ?: if (raw.equals("shadowsocks", true)) SS else SNELL
    }
}

/**
 * Lossless node editor supporting 11 protocols + `表单 ↔ YAML` escape hatch.
 *
 * When editing an existing node in Form mode, only touched fields are emitted in the JSON patch
 * so every untouched or unknown key (`reality-opts`, `dialer-proxy`, `smux`, `amnezia-wg-option`,
 * custom extensions) is preserved verbatim by `:core`'s `LosslessYamlNodeEditor`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NodeEditorScreen(
    originalName: String?,
    initialYamlMode: Boolean,
    editData: NodeEditData,
    loading: Boolean,
    saving: Boolean,
    saveError: String?,
    onBack: () -> Unit,
    onSavePatch: (originalName: String?, patchJson: String, removedKeys: List<String>, targetGroups: List<String>) -> Unit,
    onSaveYaml: (originalName: String?, nodeYaml: String, targetGroups: List<String>) -> Unit,
) {
    val isEditing = !originalName.isNullOrBlank()
    val json = remember { Json { ignoreUnknownKeys = true } }

    var yamlMode by remember(originalName, initialYamlMode) { mutableStateOf(initialYamlMode) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var protocol by remember { mutableStateOf(ProxyProtocol.SNELL) }

    // Form fields stored by flat dotted key (e.g. "server", "reality-opts.public-key", "obfs-opts.mode").
    val fields = remember { mutableStateMapOf<String, String>() }
    val boolFields = remember { mutableStateMapOf<String, Boolean>() }
    val touchedKeys = remember { mutableStateMapOf<String, Boolean>() }
    val selectedGroups = remember { mutableStateMapOf<String, Boolean>() }
    var rawYamlText by remember { mutableStateOf("") }
    var editedInYaml by remember { mutableStateOf(false) }
    var switchError by remember { mutableStateOf<String?>(null) }

    // Seed editor state when NodeEditData finishes loading.
    LaunchedEffect(editData, loading) {
        if (loading) return@LaunchedEffect
        editedInYaml = false
        switchError = null
        fields.clear()
        boolFields.clear()
        touchedKeys.clear()
        selectedGroups.clear()
        editData.availableGroups.forEach { g ->
            selectedGroups[g] = g in editData.memberGroups
        }

        if (editData.found) {
            rawYamlText = editData.rawYaml
            val obj = runCatching { json.parseToJsonElement(editData.jsonObject).jsonObject }.getOrNull()
            if (obj != null) {
                protocol = ProxyProtocol.fromWire(obj.str("type"))
                seedFormFromJsonObject(obj, fields, boolFields)
            }
        } else {
            protocol = ProxyProtocol.SNELL
            fields["name"] = ""
            fields["server"] = ""
            fields["port"] = protocol.defaultPort.toString()
            fields["version"] = "5"
            boolFields["udp"] = true
            rawYamlText = starterSingleNodeYaml(protocol)
        }
    }

    fun setField(key: String, value: String) {
        fields[key] = value
        touchedKeys[key] = true
    }

    fun setBool(key: String, value: Boolean) {
        boolFields[key] = value
        touchedKeys[key] = true
    }

    fun currentTargetGroups(): List<String> =
        editData.availableGroups.filter { selectedGroups[it] == true }

    fun handleSave() {
        val groups = currentTargetGroups()
        if (yamlMode) {
            onSaveYaml(originalName, rawYamlText, groups)
            return
        }
        if (editedInYaml) {
            // The stored node lacks what was typed as YAML, so save the text plus the form's edits.
            val (patch, removed) = buildLosslessPatch(true, protocol, fields, boolFields, touchedKeys.keys)
            runCatching {
                LosslessYamlNodeEditor.patchNodeYaml(
                    rawYamlText,
                    json.parseToJsonElement(patch).jsonObject,
                    removed.toSet(),
                )
            }.onSuccess { onSaveYaml(originalName, it, groups) }
                .onFailure { switchError = it.message }
            return
        }
        val (patchJson, removedKeys) = buildLosslessPatch(
            isEditing = isEditing,
            protocol = protocol,
            fields = fields,
            boolFields = boolFields,
            touchedKeys = touchedKeys.keys,
        )
        onSavePatch(originalName, patchJson, removedKeys, groups)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isEditing) "编辑节点" else "添加节点", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            switchError = null
                            if (!yamlMode) {
                                // Take the form's edits along; unknown fields stay in the text.
                                val (patch, removed) = buildLosslessPatch(
                                    isEditing = isEditing || editedInYaml,
                                    protocol = protocol,
                                    fields = fields,
                                    boolFields = boolFields,
                                    touchedKeys = touchedKeys.keys,
                                )
                                runCatching {
                                    LosslessYamlNodeEditor.patchNodeYaml(
                                        nodeYaml = if (isEditing || editedInYaml) rawYamlText else "",
                                        patch = json.parseToJsonElement(patch).jsonObject,
                                        removedKeys = removed.toSet(),
                                    )
                                }.onSuccess {
                                    rawYamlText = it
                                    yamlMode = true
                                }.onFailure { switchError = it.message }
                            } else {
                                runCatching { LosslessYamlNodeEditor.nodeYamlToJson(rawYamlText) }
                                    .onSuccess { node ->
                                        fields.clear()
                                        boolFields.clear()
                                        touchedKeys.clear()
                                        protocol = ProxyProtocol.fromWire(node.str("type"))
                                        seedFormFromJsonObject(node, fields, boolFields)
                                        editedInYaml = true
                                        yamlMode = false
                                    }
                                    .onFailure { switchError = "YAML 无法解析，修正后才能切回表单：${it.message}" }
                            }
                        },
                    ) {
                        Icon(
                            imageVector = if (yamlMode) Icons.Outlined.Tune else Icons.Outlined.Code,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (yamlMode) "表单" else "YAML")
                    }
                    Button(
                        onClick = ::handleSave,
                        enabled = !loading && !saving,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Text(if (saving) "校验中…" else "保存")
                    }
                },
            )
        },
    ) { innerPadding ->
        if (loading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val shownError = switchError ?: saveError
            if (!shownError.isNullOrBlank()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                    ) {
                        Text(
                            text = shownError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                        )
                    }
                }
            }

            if (yamlMode) {
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "节点 YAML",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "可以修改表单里没有的字段，保存前会先校验。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = rawYamlText,
                                onValueChange = { rawYamlText = it },
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(340.dp),
                            )
                        }
                    }
                }
            } else {
                // 1. Protocol selector
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "协议类型",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ProxyProtocol.entries.forEach { p ->
                                FilterChip(
                                    selected = protocol == p,
                                    onClick = {
                                        protocol = p
                                        touchedKeys["type"] = true
                                        if (!isEditing) {
                                            fields["port"] = p.defaultPort.toString()
                                            if (p == ProxyProtocol.SNELL && fields["version"].isNullOrBlank()) {
                                                fields["version"] = "5"
                                            }
                                            if (p == ProxyProtocol.SS && fields["cipher"].isNullOrBlank()) {
                                                fields["cipher"] = "2022-blake3-aes-128-gcm"
                                            }
                                            if (p == ProxyProtocol.VMESS) {
                                                if (fields["alterId"].isNullOrBlank()) fields["alterId"] = "0"
                                                if (fields["cipher"].isNullOrBlank()) fields["cipher"] = "auto"
                                            }
                                            if (p == ProxyProtocol.TUIC && fields["congestion-controller"].isNullOrBlank()) {
                                                fields["congestion-controller"] = "bbr"
                                            }
                                            rawYamlText = starterSingleNodeYaml(p)
                                        }
                                    },
                                    label = { Text(p.label) },
                                )
                            }
                        }
                    }
                }

                // 2. Core fields card (6-8 fields)
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("基本配置", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                            EditorTextField("节点名称", fields["name"].orEmpty()) { setField("name", it) }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                EditorTextField(
                                    label = "服务器地址",
                                    value = fields["server"].orEmpty(),
                                    onValueChange = { setField("server", it) },
                                    modifier = Modifier.weight(2f),
                                )
                                EditorTextField(
                                    label = "端口",
                                    value = fields["port"].orEmpty(),
                                    onValueChange = { setField("port", it.filter(Char::isDigit)) },
                                    keyboardType = KeyboardType.Number,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            when (protocol) {
                                ProxyProtocol.SNELL -> {
                                    EditorTextField("PSK 密钥", fields["psk"].orEmpty()) { setField("psk", it) }
                                    OptionChipsRow(
                                        label = "Snell 版本",
                                        options = listOf("1", "2", "3", "4", "5", "6"),
                                        selected = fields["version"].orEmpty().ifBlank { "5" },
                                        onSelect = { setField("version", it) },
                                    )
                                    EditorSwitchRow("UDP 转发", boolFields["udp"] ?: true) { setBool("udp", it) }
                                }

                                ProxyProtocol.VLESS -> {
                                    EditorTextField("UUID", fields["uuid"].orEmpty()) { setField("uuid", it) }
                                    EditorSwitchRow("启用 TLS", boolFields["tls"] ?: true) { setBool("tls", it) }
                                    EditorTextField("SNI / Servername", fields["servername"].orEmpty()) { setField("servername", it) }
                                    OptionChipsRow(
                                        label = "Flow",
                                        options = listOf("无", "xtls-rprx-vision"),
                                        selected = fields["flow"].orEmpty().ifBlank { "无" },
                                        onSelect = { setField("flow", if (it == "无") "" else it) },
                                    )
                                    OptionChipsRow(
                                        label = "传输协议 (network)",
                                        options = listOf("tcp", "ws", "grpc", "xhttp"),
                                        selected = fields["network"].orEmpty().ifBlank { "tcp" },
                                        onSelect = { setField("network", it) },
                                    )
                                }

                                ProxyProtocol.HYSTERIA2 -> {
                                    EditorTextField("Password", fields["password"].orEmpty()) { setField("password", it) }
                                    EditorTextField("SNI", fields["sni"].orEmpty()) { setField("sni", it) }
                                    EditorSwitchRow("跳过证书校验 (skip-cert-verify)", boolFields["skip-cert-verify"] ?: false) {
                                        setBool("skip-cert-verify", it)
                                    }
                                }

                                ProxyProtocol.TROJAN -> {
                                    EditorTextField("Password", fields["password"].orEmpty()) { setField("password", it) }
                                    EditorTextField("SNI", fields["sni"].orEmpty()) { setField("sni", it) }
                                    EditorSwitchRow("跳过证书校验 (skip-cert-verify)", boolFields["skip-cert-verify"] ?: false) {
                                        setBool("skip-cert-verify", it)
                                    }
                                }

                                ProxyProtocol.SS -> {
                                    OptionChipsRow(
                                        label = "加密算法 (cipher)",
                                        options = listOf(
                                            "2022-blake3-aes-128-gcm",
                                            "2022-blake3-aes-256-gcm",
                                            "aes-256-gcm",
                                            "aes-128-gcm",
                                            "chacha20-ietf-poly1305",
                                        ),
                                        selected = fields["cipher"].orEmpty(),
                                        onSelect = { setField("cipher", it) },
                                    )
                                    EditorTextField("自定义 Cipher（可选）", fields["cipher"].orEmpty()) { setField("cipher", it) }
                                    EditorTextField("Password", fields["password"].orEmpty()) { setField("password", it) }
                                    EditorSwitchRow("UDP 转发", boolFields["udp"] ?: true) { setBool("udp", it) }
                                }

                                ProxyProtocol.VMESS -> {
                                    EditorTextField("UUID", fields["uuid"].orEmpty()) { setField("uuid", it) }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        EditorTextField(
                                            label = "alterId",
                                            value = fields["alterId"].orEmpty().ifBlank { "0" },
                                            onValueChange = { setField("alterId", it.filter(Char::isDigit)) },
                                            keyboardType = KeyboardType.Number,
                                            modifier = Modifier.weight(1f),
                                        )
                                        EditorTextField(
                                            label = "Cipher",
                                            value = fields["cipher"].orEmpty().ifBlank { "auto" },
                                            onValueChange = { setField("cipher", it) },
                                            modifier = Modifier.weight(1.5f),
                                        )
                                    }
                                    EditorSwitchRow("启用 TLS", boolFields["tls"] ?: false) { setBool("tls", it) }
                                    EditorTextField("SNI / Servername", fields["servername"].orEmpty()) { setField("servername", it) }
                                    OptionChipsRow(
                                        label = "传输协议 (network)",
                                        options = listOf("tcp", "ws", "grpc"),
                                        selected = fields["network"].orEmpty().ifBlank { "tcp" },
                                        onSelect = { setField("network", it) },
                                    )
                                }

                                ProxyProtocol.TUIC -> {
                                    EditorTextField("UUID", fields["uuid"].orEmpty()) { setField("uuid", it) }
                                    EditorTextField("Password", fields["password"].orEmpty()) { setField("password", it) }
                                    EditorTextField("SNI", fields["sni"].orEmpty()) { setField("sni", it) }
                                    OptionChipsRow(
                                        label = "拥塞控制 (congestion-controller)",
                                        options = listOf("bbr", "cubic", "new_reno"),
                                        selected = fields["congestion-controller"].orEmpty().ifBlank { "bbr" },
                                        onSelect = { setField("congestion-controller", it) },
                                    )
                                }

                                ProxyProtocol.WIREGUARD -> {
                                    EditorTextField("本地 IPv4 (ip)", fields["ip"].orEmpty()) { setField("ip", it) }
                                    EditorTextField("Private Key", fields["private-key"].orEmpty()) { setField("private-key", it) }
                                    EditorTextField("Peer Public Key", fields["public-key"].orEmpty()) { setField("public-key", it) }
                                }

                                ProxyProtocol.NAIVE -> {
                                    EditorTextField("Username", fields["username"].orEmpty()) { setField("username", it) }
                                    EditorTextField("Password", fields["password"].orEmpty()) { setField("password", it) }
                                    EditorTextField("SNI", fields["sni"].orEmpty()) { setField("sni", it) }
                                }

                                ProxyProtocol.HTTP, ProxyProtocol.SOCKS5 -> {
                                    EditorTextField("Username（可选）", fields["username"].orEmpty()) { setField("username", it) }
                                    EditorTextField("Password（可选）", fields["password"].orEmpty()) { setField("password", it) }
                                    EditorSwitchRow("启用 TLS", boolFields["tls"] ?: false) { setBool("tls", it) }
                                    EditorSwitchRow("跳过证书校验", boolFields["skip-cert-verify"] ?: false) {
                                        setBool("skip-cert-verify", it)
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Collapsible Advanced Options Card
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { advancedExpanded = !advancedExpanded },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "高级选项",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Icon(
                                    if (advancedExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                    contentDescription = null,
                                )
                            }

                            AnimatedVisibility(visible = advancedExpanded) {
                                Column(
                                    modifier = Modifier.padding(top = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    when (protocol) {
                                        ProxyProtocol.SNELL -> {
                                            OptionChipsRow(
                                                label = "混淆模式 (obfs-opts.mode)",
                                                options = listOf("无", "tls", "http", "shadow-tls", "jls"),
                                                selected = fields["obfs-opts.mode"].orEmpty().ifBlank { "无" },
                                                onSelect = { setField("obfs-opts.mode", if (it == "无") "" else it) },
                                            )
                                            EditorTextField("混淆 Host (obfs-opts.host)", fields["obfs-opts.host"].orEmpty()) {
                                                setField("obfs-opts.host", it)
                                            }
                                            EditorTextField("Mode（可选）", fields["mode"].orEmpty()) { setField("mode", it) }
                                            EditorTextField("Userkey（可选）", fields["userkey"].orEmpty()) { setField("userkey", it) }
                                        }

                                        ProxyProtocol.VLESS -> {
                                            EditorTextField("Client Fingerprint (如 chrome)", fields["client-fingerprint"].orEmpty()) {
                                                setField("client-fingerprint", it)
                                            }
                                            EditorTextField("Reality Public Key", fields["reality-opts.public-key"].orEmpty()) {
                                                setField("reality-opts.public-key", it)
                                            }
                                            EditorTextField("Reality Short ID", fields["reality-opts.short-id"].orEmpty()) {
                                                setField("reality-opts.short-id", it)
                                            }
                                            EditorTextField("WS Path (ws-opts.path)", fields["ws-opts.path"].orEmpty()) {
                                                setField("ws-opts.path", it)
                                            }
                                            EditorTextField("WS Host (ws-opts.headers.Host)", fields["ws-opts.headers.Host"].orEmpty()) {
                                                setField("ws-opts.headers.Host", it)
                                            }
                                            EditorTextField("gRPC Service Name", fields["grpc-opts.grpc-service-name"].orEmpty()) {
                                                setField("grpc-opts.grpc-service-name", it)
                                            }
                                            EditorSwitchRow("跳过证书校验", boolFields["skip-cert-verify"] ?: false) {
                                                setBool("skip-cert-verify", it)
                                            }
                                            EditorSwitchRow("UDP 转发", boolFields["udp"] ?: true) { setBool("udp", it) }
                                        }

                                        ProxyProtocol.HYSTERIA2 -> {
                                            EditorTextField("Obfs（如 salamander）", fields["obfs"].orEmpty()) { setField("obfs", it) }
                                            EditorTextField("Obfs Password", fields["obfs-password"].orEmpty()) { setField("obfs-password", it) }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                EditorTextField("上行带宽 (up)", fields["up"].orEmpty(), Modifier.weight(1f)) { setField("up", it) }
                                                EditorTextField("下行带宽 (down)", fields["down"].orEmpty(), Modifier.weight(1f)) { setField("down", it) }
                                            }
                                            EditorTextField("端口跳跃 (ports，如 20000-40000)", fields["ports"].orEmpty()) {
                                                setField("ports", it)
                                            }
                                        }

                                        ProxyProtocol.TROJAN -> {
                                            OptionChipsRow(
                                                label = "传输协议 (network)",
                                                options = listOf("tcp", "ws", "grpc"),
                                                selected = fields["network"].orEmpty().ifBlank { "tcp" },
                                                onSelect = { setField("network", it) },
                                            )
                                            EditorTextField("Client Fingerprint", fields["client-fingerprint"].orEmpty()) {
                                                setField("client-fingerprint", it)
                                            }
                                            EditorTextField("WS Path", fields["ws-opts.path"].orEmpty()) { setField("ws-opts.path", it) }
                                            EditorTextField("gRPC Service Name", fields["grpc-opts.grpc-service-name"].orEmpty()) {
                                                setField("grpc-opts.grpc-service-name", it)
                                            }
                                            EditorSwitchRow("UDP 转发", boolFields["udp"] ?: true) { setBool("udp", it) }
                                        }

                                        ProxyProtocol.SS -> {
                                            EditorTextField("Plugin（如 obfs / v2ray-plugin）", fields["plugin"].orEmpty()) {
                                                setField("plugin", it)
                                            }
                                            EditorTextField("plugin-opts.mode", fields["plugin-opts.mode"].orEmpty()) {
                                                setField("plugin-opts.mode", it)
                                            }
                                            EditorTextField("plugin-opts.host", fields["plugin-opts.host"].orEmpty()) {
                                                setField("plugin-opts.host", it)
                                            }
                                        }

                                        ProxyProtocol.VMESS -> {
                                            EditorTextField("WS Path", fields["ws-opts.path"].orEmpty()) { setField("ws-opts.path", it) }
                                            EditorTextField("WS Host", fields["ws-opts.headers.Host"].orEmpty()) {
                                                setField("ws-opts.headers.Host", it)
                                            }
                                            EditorTextField("gRPC Service Name", fields["grpc-opts.grpc-service-name"].orEmpty()) {
                                                setField("grpc-opts.grpc-service-name", it)
                                            }
                                            EditorSwitchRow("跳过证书校验", boolFields["skip-cert-verify"] ?: false) {
                                                setBool("skip-cert-verify", it)
                                            }
                                            EditorSwitchRow("UDP 转发", boolFields["udp"] ?: true) { setBool("udp", it) }
                                        }

                                        ProxyProtocol.TUIC -> {
                                            OptionChipsRow(
                                                label = "UDP 中继模式 (udp-relay-mode)",
                                                options = listOf("native", "quic"),
                                                selected = fields["udp-relay-mode"].orEmpty().ifBlank { "native" },
                                                onSelect = { setField("udp-relay-mode", it) },
                                            )
                                            EditorSwitchRow("跳过证书校验", boolFields["skip-cert-verify"] ?: false) {
                                                setBool("skip-cert-verify", it)
                                            }
                                        }

                                        ProxyProtocol.WIREGUARD -> {
                                            EditorTextField("IPv6 地址 (ipv6)", fields["ipv6"].orEmpty()) { setField("ipv6", it) }
                                            EditorTextField(
                                                label = "MTU (如 1280)",
                                                value = fields["mtu"].orEmpty(),
                                                onValueChange = { setField("mtu", it.filter(Char::isDigit)) },
                                                keyboardType = KeyboardType.Number,
                                            )
                                            EditorTextField("Reserved（逗号分隔 3 字节，如 1,2,3）", fields["reserved"].orEmpty()) {
                                                setField("reserved", it)
                                            }
                                            EditorSwitchRow("UDP 转发", boolFields["udp"] ?: true) { setBool("udp", it) }
                                            EditorSwitchRow("远端 DNS 解析 (remote-dns-resolve)", boolFields["remote-dns-resolve"] ?: true) {
                                                setBool("remote-dns-resolve", it)
                                            }
                                        }

                                        ProxyProtocol.NAIVE -> {
                                            EditorSwitchRow("跳过证书校验", boolFields["skip-cert-verify"] ?: false) {
                                                setBool("skip-cert-verify", it)
                                            }
                                            EditorSwitchRow("UDP 转发", boolFields["udp"] ?: false) { setBool("udp", it) }
                                        }

                                        ProxyProtocol.HTTP, ProxyProtocol.SOCKS5 -> {
                                            EditorSwitchRow("UDP 转发", boolFields["udp"] ?: true) { setBool("udp", it) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Member Policy Groups multi-select chips (shared by Form & YAML modes)
            if (editData.availableGroups.isNotEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("所属策略组", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                editData.availableGroups.forEach { g ->
                                    FilterChip(
                                        selected = selectedGroups[g] == true,
                                        onClick = { selectedGroups[g] = !(selectedGroups[g] == true) },
                                        label = { Text(g) },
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
private fun EditorTextField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun EditorSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun OptionChipsRow(
    label: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            options.forEach { opt ->
                FilterChip(
                    selected = selected.equals(opt, ignoreCase = true),
                    onClick = { onSelect(opt) },
                    label = { Text(opt) },
                )
            }
        }
    }
}

private fun seedFormFromJsonObject(
    obj: JsonObject,
    fields: MutableMap<String, String>,
    boolFields: MutableMap<String, Boolean>,
) {
    val stringKeys = listOf(
        "name", "server", "port", "psk", "version", "mode", "userkey",
        "uuid", "servername", "flow", "network", "client-fingerprint",
        "password", "sni", "obfs", "obfs-password", "up", "down", "ports",
        "cipher", "plugin", "alterId", "congestion-controller", "udp-relay-mode",
        "ip", "ipv6", "private-key", "public-key", "mtu", "username",
    )
    stringKeys.forEach { k ->
        obj.str(k)?.let { fields[k] = it }
    }
    listOf("udp", "tls", "skip-cert-verify", "remote-dns-resolve").forEach { k ->
        obj[k]?.jsonPrimitive?.booleanOrNull?.let { boolFields[k] = it }
    }
    (obj["reserved"] as? JsonArray)?.let { arr ->
        fields["reserved"] = arr.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }.joinToString(",")
    }
    (obj["obfs-opts"] as? JsonObject)?.let { sub ->
        sub.str("mode")?.let { fields["obfs-opts.mode"] = it }
        sub.str("host")?.let { fields["obfs-opts.host"] = it }
    }
    (obj["reality-opts"] as? JsonObject)?.let { sub ->
        sub.str("public-key")?.let { fields["reality-opts.public-key"] = it }
        sub.str("short-id")?.let { fields["reality-opts.short-id"] = it }
    }
    (obj["ws-opts"] as? JsonObject)?.let { sub ->
        sub.str("path")?.let { fields["ws-opts.path"] = it }
        (sub["headers"] as? JsonObject)?.str("Host")?.let { fields["ws-opts.headers.Host"] = it }
    }
    (obj["grpc-opts"] as? JsonObject)?.let { sub ->
        sub.str("grpc-service-name")?.let { fields["grpc-opts.grpc-service-name"] = it }
    }
    (obj["plugin-opts"] as? JsonObject)?.let { sub ->
        sub.str("mode")?.let { fields["plugin-opts.mode"] = it }
        sub.str("host")?.let { fields["plugin-opts.host"] = it }
    }
}

private val INT_KEYS = setOf("port", "version", "alterId", "mtu")

private fun buildLosslessPatch(
    isEditing: Boolean,
    protocol: ProxyProtocol,
    fields: Map<String, String>,
    boolFields: Map<String, Boolean>,
    touchedKeys: Set<String>,
): Pair<String, List<String>> {
    val root = LinkedHashMap<String, Any>()
    val removed = mutableListOf<String>()

    fun putNested(path: String, value: Any) {
        val parts = path.split('.')
        if (parts.size == 1) {
            root[parts[0]] = value
            return
        }
        var cur: MutableMap<String, Any> = root
        for (i in 0 until parts.lastIndex) {
            @Suppress("UNCHECKED_CAST")
            val next = cur.getOrPut(parts[i]) { LinkedHashMap<String, Any>() } as MutableMap<String, Any>
            cur = next
        }
        cur[parts.last()] = value
    }

    if (!isEditing) {
        root["type"] = protocol.wireType
        fields.forEach { (k, raw) ->
            val v = raw.trim()
            if (v.isEmpty()) return@forEach
            putTypedValue(k, v, ::putNested)
        }
        boolFields.forEach { (k, v) -> putNested(k, v) }
    } else {
        if ("type" in touchedKeys) {
            root["type"] = protocol.wireType
        }
        for (k in touchedKeys) {
            if (k == "type") continue
            if (k in boolFields) {
                putNested(k, boolFields[k] == true)
            } else {
                val v = fields[k]?.trim().orEmpty()
                if (v.isEmpty()) {
                    removed.add(k)
                } else {
                    putTypedValue(k, v, ::putNested)
                }
            }
        }
    }

    return toJsonElement(root).toString() to removed
}

private fun putTypedValue(key: String, value: String, putNested: (String, Any) -> Unit) {
    if (key in INT_KEYS) {
        putNested(key, value.toIntOrNull() ?: value)
    } else if (key == "reserved") {
        val ints = value.split(",").mapNotNull { it.trim().toIntOrNull() }
        if (ints.isNotEmpty()) putNested(key, ints)
    } else {
        putNested(key, value)
    }
}

@Suppress("UNCHECKED_CAST")
private fun toJsonElement(v: Any): JsonElement = when (v) {
    is Boolean -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is String -> JsonPrimitive(v)
    is List<*> -> JsonArray(v.mapNotNull { it?.let(::toJsonElement) })
    is Map<*, *> -> JsonObject(
        buildMap {
            for ((k, item) in v) {
                if (k != null && item != null) put(k.toString(), toJsonElement(item))
            }
        },
    )

    else -> JsonPrimitive(v.toString())
}

private fun JsonObject.str(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()?.takeIf { it != "null" }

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

    else -> """
        name: ${protocol.label}-Node
        type: ${protocol.wireType}
        server: example.com
        port: ${protocol.defaultPort}
    """.trimIndent() + "\n"
}
