package io.concordsurge.ui.dns

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import io.concordsurge.data.dns.DnsUpstreamTestController
import io.concordsurge.data.dns.DnsUpstreamTestState
import io.concordsurge.shared.model.DnsConfigState
import io.concordsurge.shared.model.DnsPolicyEntry
import io.concordsurge.ui.ConcordCard
import io.concordsurge.ui.ConcordDialog
import io.concordsurge.ui.ConcordSheet
import io.concordsurge.ui.EmptyState
import io.concordsurge.ui.ListBottomPadding
import io.concordsurge.ui.NoticeCard
import io.concordsurge.ui.SurgeBottomBar
import io.concordsurge.ui.SurgeFormActionRow
import io.concordsurge.ui.SurgeFormNavRow
import io.concordsurge.ui.SurgeFormPickerRow
import io.concordsurge.ui.SurgeFormSwitchRow
import io.concordsurge.ui.SurgeIndentedDivider
import io.concordsurge.ui.SurgeInsetGroup
import io.concordsurge.ui.SurgePillButton
import io.concordsurge.ui.SurgeQuietAction
import io.concordsurge.ui.SurgeTextField
import io.concordsurge.ui.YamlErrorBanner
import io.concordsurge.ui.pressScale
import io.concordsurge.ui.theme.SurgeAlpha
import io.concordsurge.ui.theme.SurgeHaptics.tick
import io.concordsurge.ui.theme.extraColors

private val ENHANCED_MODE_OPTIONS = listOf(
    "fake-ip" to "Fake-IP",
    "redir-host" to "Redir-Host",
    "normal" to "Normal",
)

private val FILTER_MODE_OPTIONS = listOf(
    "blacklist" to "黑名单 (blacklist)",
    "whitelist" to "白名单 (whitelist)",
    "rule" to "规则模式 (rule)",
)

private val CACHE_ALGO_OPTIONS = listOf(
    "lru" to "LRU",
    "arc" to "ARC",
)

internal data class DnsPresetOption(
    val value: String,
    val label: String = value,
)

internal val PURE_IP_DNS_PRESETS = listOf(
    DnsPresetOption("223.5.5.5", "阿里 223.5.5.5"),
    DnsPresetOption("119.29.29.29", "腾讯 119.29.29.29"),
    DnsPresetOption("114.114.114.114", "114 DNS"),
    DnsPresetOption("1.1.1.1", "Cloudflare 1.1.1.1"),
    DnsPresetOption("8.8.8.8", "Google 8.8.8.8"),
    DnsPresetOption("system", "system"),
)

internal val GENERAL_DNS_PRESETS = listOf(
    DnsPresetOption("https://dns.alidns.com/dns-query", "阿里 DoH"),
    DnsPresetOption("quic://223.5.5.5", "阿里 DoQ"),
    DnsPresetOption("https://doh.pub/dns-query", "腾讯 DoH"),
    DnsPresetOption("https://1.1.1.1/dns-query", "Cloudflare DoH"),
    DnsPresetOption("https://dns.google/dns-query", "Google DoH"),
    DnsPresetOption("tls://8.8.8.8", "Google DoT"),
    DnsPresetOption("223.5.5.5", "223.5.5.5"),
    DnsPresetOption("119.29.29.29", "119.29.29.29"),
    DnsPresetOption("system", "system"),
)

private val FAKE_IP_FILTER_PRESETS = listOf(
    "*.lan",
    "*.local",
    "localhost.ptlogin2.qq.com",
    "+.stun.*.*",
    "+.stun.*.*.*",
    "time.*.com",
    "ntp.*.com",
).map { DnsPresetOption(it) }

private enum class DnsListField(
    val title: String,
    val placeholder: String,
    val hint: String?,
    val presets: List<DnsPresetOption>,
    val isUpstream: Boolean,
) {
    NAMESERVER(
        title = "默认 DNS",
        placeholder = "udp://IP:53 或 https://...",
        hint = null,
        presets = GENERAL_DNS_PRESETS,
        isUpstream = true,
    ),
    DEFAULT_NAMESERVER(
        title = "引导 DNS",
        placeholder = "223.5.5.5",
        hint = "仅支持纯 IP 或 system",
        presets = PURE_IP_DNS_PRESETS,
        isUpstream = true,
    ),
    FALLBACK(
        title = "Fallback DNS",
        placeholder = "https://1.1.1.1/dns-query",
        hint = null,
        presets = GENERAL_DNS_PRESETS,
        isUpstream = true,
    ),
    PROXY_SERVER_NAMESERVER(
        title = "代理节点 DNS",
        placeholder = "https://doh.pub/dns-query",
        hint = "解析代理节点域名",
        presets = GENERAL_DNS_PRESETS,
        isUpstream = true,
    ),
    DIRECT_NAMESERVER(
        title = "直连 DNS",
        placeholder = "223.5.5.5",
        hint = null,
        presets = GENERAL_DNS_PRESETS,
        isUpstream = true,
    ),
    FAKE_IP_FILTER(
        title = "Fake-IP 过滤列表",
        placeholder = "*.lan",
        hint = "黑名单模式返回真实 IP；规则模式用 DOMAIN-SUFFIX,xxx,real-ip",
        presets = FAKE_IP_FILTER_PRESETS,
        isUpstream = false,
    ),
    FALLBACK_GEOSITE(
        title = "Fallback Filter · GeoSite",
        placeholder = "gfw",
        hint = "命中分类的域名改用 Fallback DNS",
        presets = listOf("gfw", "geolocation-!cn").map { DnsPresetOption(it) },
        isUpstream = false,
    ),
    FALLBACK_IPCIDR(
        title = "Fallback Filter · IP-CIDR",
        placeholder = "240.0.0.0/4",
        hint = "命中这些网段时改用 Fallback DNS",
        presets = listOf("240.0.0.0/4", "0.0.0.0/32", "127.0.0.1/32").map { DnsPresetOption(it) },
        isUpstream = false,
    ),
    FALLBACK_DOMAIN(
        title = "Fallback Filter · 域名",
        placeholder = "+.google.com",
        hint = "匹配域名强制使用 Fallback DNS",
        presets = listOf("+.google.com", "+.facebook.com", "+.youtube.com", "+.github.com").map { DnsPresetOption(it) },
        isUpstream = false,
    ),
}

private enum class DnsTextField(
    val title: String,
    val label: String,
    val placeholder: String,
    val hint: String,
    val numeric: Boolean = false,
) {
    LISTEN("本地 DNS 监听地址", "监听地址", "0.0.0.0:1053", "留空不额外开启 DNS 监听端口，支持 ip:port。"),
    FAKE_IP_RANGE("Fake-IP IPv4 地址池", "CIDR 网段", "198.18.0.1/16", "例如 198.18.0.1/16。"),
    FAKE_IP_RANGE6("Fake-IP IPv6 地址池", "IPv6 CIDR（可选）", "fc00::/18", "开启 IPv6 且需要 IPv6 Fake-IP 时填写，留空则不分配。"),
    FAKE_IP_TTL("Fake-IP TTL", "秒数（可选）", "1", "留空使用核心默认值。填写正整数秒数。", numeric = true),
    GEOIP_CODE("Fallback Filter · GeoIP 国家码", "国家码", "CN", "非该国家码的解析结果将改用 Fallback DNS，通常为 CN。"),
}

private enum class DnsPolicyField(val title: String, val hint: String) {
    NAMESERVER_POLICY(
        title = "域名指定 DNS (nameserver-policy)",
        hint = "键可写域名、通配符、geosite:cn 或 rule-set:name；值可填多个 DNS（逗号或换行分隔）。",
    ),
    PROXY_SERVER_POLICY(
        title = "节点域名指定 DNS",
        hint = "针对代理服务器域名的分流 DNS 策略，需同时配置 proxy-server-nameserver。",
    ),
}

@Composable
internal fun DnsConfigEditorPane(
    saved: DnsConfigState,
    draft: DnsConfigState,
    loading: Boolean,
    saving: Boolean,
    error: String?,
    onDraftChange: (DnsConfigState) -> Unit,
    onSave: (DnsConfigState) -> Unit,
    onReset: () -> Unit,
    onTestUpstream: suspend (String) -> DnsUpstreamTestState,
    onOpenYamlEditor: () -> Unit,
) {
    var editingList by remember { mutableStateOf<DnsListField?>(null) }
    var editingText by remember { mutableStateOf<DnsTextField?>(null) }
    var editingPolicy by remember { mutableStateOf<DnsPolicyField?>(null) }
    val dirty = draft != saved

    if (loading && !saved.hasDnsSection && saved.yamlParseError == null) {
        EmptyState("正在读取 DNS 配置", loading = true)
        return
    }

    val yamlParseError = saved.yamlParseError
    if (yamlParseError != null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            YamlErrorBanner(error = yamlParseError, onOpenEditor = onOpenYamlEditor)
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (saving) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = if (dirty) 20.dp else ListBottomPadding),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            if (!error.isNullOrBlank()) {
                item(key = "dns_err") {
                    NoticeCard(
                        icon = Icons.Outlined.ErrorOutline,
                        title = "保存失败",
                        color = MaterialTheme.colorScheme.error,
                    ) {
                        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            item(key = "basic") {
                SurgeInsetGroup(
                    title = "基础设置",
                    footer = if (saved.hasDnsSection) {
                        "修改仅更新当前配置文件的 dns 区块，保留其他区块与注释，保存前会通过 Concord 校验。"
                    } else {
                        "当前配置尚未包含 dns 区块；保存后会写入此处的 DNS 设置。"
                    },
                ) {
                    SurgeFormSwitchRow(
                        title = "启用内置 DNS",
                        checked = draft.enable,
                        enabled = !saving,
                        onCheckedChange = { onDraftChange(draft.copy(enable = it)) },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    val selectedMode = ENHANCED_MODE_OPTIONS.firstOrNull { it.first == draft.enhancedMode }
                        ?: ENHANCED_MODE_OPTIONS.first()
                    SurgeFormPickerRow(
                        title = "增强模式",
                        selected = selectedMode,
                        options = ENHANCED_MODE_OPTIONS,
                        optionLabel = { it.second },
                        enabled = !saving,
                        onSelect = { onDraftChange(draft.copy(enhancedMode = it.first)) },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormSwitchRow(
                        title = "解析 IPv6 (AAAA)",
                        checked = draft.ipv6,
                        enabled = !saving,
                        onCheckedChange = { onDraftChange(draft.copy(ipv6 = it)) },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormSwitchRow(
                        title = "遵循分流规则 (respect-rules)",
                        subtitle = "DNS 请求按分流规则路由；开启时必须配置节点域名 DNS。",
                        checked = draft.respectRules,
                        enabled = !saving,
                        onCheckedChange = { onDraftChange(draft.copy(respectRules = it)) },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormSwitchRow(
                        title = "优先 HTTP/3 (DoH3)",
                        checked = draft.preferH3,
                        enabled = !saving,
                        onCheckedChange = { onDraftChange(draft.copy(preferH3 = it)) },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormSwitchRow(
                        title = "使用配置 Hosts",
                        checked = draft.useHosts,
                        enabled = !saving,
                        onCheckedChange = { onDraftChange(draft.copy(useHosts = it)) },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormSwitchRow(
                        title = "使用系统 Hosts",
                        checked = draft.useSystemHosts,
                        enabled = !saving,
                        onCheckedChange = { onDraftChange(draft.copy(useSystemHosts = it)) },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    val selectedAlgo = CACHE_ALGO_OPTIONS.firstOrNull { it.first == draft.cacheAlgorithm }
                        ?: CACHE_ALGO_OPTIONS.first()
                    SurgeFormPickerRow(
                        title = "缓存算法",
                        selected = selectedAlgo,
                        options = CACHE_ALGO_OPTIONS,
                        optionLabel = { it.second },
                        enabled = !saving,
                        onSelect = { onDraftChange(draft.copy(cacheAlgorithm = it.first)) },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormNavRow(
                        title = "本地 DNS 监听",
                        value = draft.listen.ifBlank { "未开启" },
                        enabled = !saving,
                        onClick = { editingText = DnsTextField.LISTEN },
                    )
                }
            }

            item(key = "upstreams") {
                SurgeInsetGroup(
                    title = "上游 DNS 服务器",
                    footer = "支持纯 IP、https:// (DoH)、tls:// (DoT)、quic:// (DoQ)、system 及 #代理名 后缀。",
                ) {
                    SurgeFormNavRow(
                        title = "默认 DNS",
                        subtitle = summarizeList(draft.nameserver, "未设置（启用 DNS 时必填）"),
                        value = "${draft.nameserver.size} 项",
                        enabled = !saving,
                        onClick = { editingList = DnsListField.NAMESERVER },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormNavRow(
                        title = "引导 DNS (default-nameserver)",
                        subtitle = summarizeList(draft.defaultNameserver, "解析 DoH/DoT 域名的纯 IP DNS"),
                        value = "${draft.defaultNameserver.size} 项",
                        enabled = !saving,
                        onClick = { editingList = DnsListField.DEFAULT_NAMESERVER },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormNavRow(
                        title = "Fallback DNS",
                        subtitle = summarizeList(draft.fallback, "可选，配合 Fallback 过滤使用"),
                        value = if (draft.fallback.isEmpty()) "未设置" else "${draft.fallback.size} 项",
                        enabled = !saving,
                        onClick = { editingList = DnsListField.FALLBACK },
                    )
                    if (draft.fallback.isNotEmpty()) {
                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        SurgeFormSwitchRow(
                            title = "Fallback 延迟查询",
                            subtitle = "仅当默认 DNS 命中过滤条件时再发起 Fallback 查询。",
                            checked = draft.fallbackLazyQuery,
                            enabled = !saving,
                            onCheckedChange = { onDraftChange(draft.copy(fallbackLazyQuery = it)) },
                        )
                    }
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormNavRow(
                        title = "代理节点 DNS",
                        subtitle = summarizeList(draft.proxyServerNameserver, "解析代理服务器域名"),
                        value = if (draft.proxyServerNameserver.isEmpty()) "未设置" else "${draft.proxyServerNameserver.size} 项",
                        enabled = !saving,
                        onClick = { editingList = DnsListField.PROXY_SERVER_NAMESERVER },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormNavRow(
                        title = "直连 DNS",
                        subtitle = summarizeList(draft.directNameserver, "解析直连规则域名"),
                        value = if (draft.directNameserver.isEmpty()) "未设置" else "${draft.directNameserver.size} 项",
                        enabled = !saving,
                        onClick = { editingList = DnsListField.DIRECT_NAMESERVER },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormSwitchRow(
                        title = "直连 DNS 遵循分流策略",
                        checked = draft.directNameserverFollowPolicy,
                        enabled = !saving,
                        onCheckedChange = { onDraftChange(draft.copy(directNameserverFollowPolicy = it)) },
                    )
                }
            }

            item(key = "policies") {
                SurgeInsetGroup(title = "域名分流策略 (Policy)") {
                    SurgeFormNavRow(
                        title = "nameserver-policy",
                        subtitle = summarizePolicies(draft.nameserverPolicy, "为指定域名 / geosite 指定专用 DNS"),
                        value = if (draft.nameserverPolicy.isEmpty()) "未设置" else "${draft.nameserverPolicy.size} 条",
                        enabled = !saving,
                        onClick = { editingPolicy = DnsPolicyField.NAMESERVER_POLICY },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormNavRow(
                        title = "proxy-server-nameserver-policy",
                        subtitle = summarizePolicies(draft.proxyServerNameserverPolicy, "为代理节点域名指定专用 DNS"),
                        value = if (draft.proxyServerNameserverPolicy.isEmpty()) "未设置" else "${draft.proxyServerNameserverPolicy.size} 条",
                        enabled = !saving,
                        onClick = { editingPolicy = DnsPolicyField.PROXY_SERVER_POLICY },
                    )
                }
            }

            item(key = "fake_ip") {
                SurgeInsetGroup(
                    title = "Fake-IP 设置",
                    footer = if (draft.enhancedMode == "fake-ip") {
                        "Fake-IP 模式下，未命过滤列表的域名将即时分配虚拟地址。"
                    } else {
                        "当前模式为 ${draft.enhancedMode}，切换到 Fake-IP 后生效。"
                    },
                ) {
                    SurgeFormNavRow(
                        title = "IPv4 地址池",
                        value = draft.fakeIpRange.ifBlank { "198.18.0.1/16" },
                        enabled = !saving,
                        onClick = { editingText = DnsTextField.FAKE_IP_RANGE },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormNavRow(
                        title = "IPv6 地址池",
                        value = draft.fakeIpRange6.ifBlank { "未设置" },
                        enabled = !saving,
                        onClick = { editingText = DnsTextField.FAKE_IP_RANGE6 },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    val selectedFilterMode = FILTER_MODE_OPTIONS.firstOrNull { it.first == draft.fakeIpFilterMode }
                        ?: FILTER_MODE_OPTIONS.first()
                    SurgeFormPickerRow(
                        title = "过滤模式",
                        selected = selectedFilterMode,
                        options = FILTER_MODE_OPTIONS,
                        optionLabel = { it.second },
                        enabled = !saving,
                        onSelect = { onDraftChange(draft.copy(fakeIpFilterMode = it.first)) },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormNavRow(
                        title = "过滤列表 (fake-ip-filter)",
                        subtitle = summarizeList(draft.fakeIpFilter, "例如 *.lan、+.stun.*.*"),
                        value = "${draft.fakeIpFilter.size} 项",
                        enabled = !saving,
                        onClick = { editingList = DnsListField.FAKE_IP_FILTER },
                    )
                    SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                    SurgeFormNavRow(
                        title = "Fake-IP TTL",
                        value = draft.fakeIpTtl?.let { "${it}s" } ?: "默认",
                        enabled = !saving,
                        onClick = { editingText = DnsTextField.FAKE_IP_TTL },
                    )
                }
            }

            if (draft.fallback.isNotEmpty()) {
                item(key = "fallback_filter") {
                    val ff = draft.fallbackFilter
                    SurgeInsetGroup(title = "Fallback 过滤器") {
                        SurgeFormSwitchRow(
                            title = "启用 GeoIP 过滤",
                            checked = ff.geoip,
                            enabled = !saving,
                            onCheckedChange = { onDraftChange(draft.copy(fallbackFilter = ff.copy(geoip = it))) },
                        )
                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        SurgeFormNavRow(
                            title = "GeoIP 国家码",
                            value = ff.geoipCode.ifBlank { "CN" },
                            enabled = !saving,
                            onClick = { editingText = DnsTextField.GEOIP_CODE },
                        )
                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        SurgeFormNavRow(
                            title = "GeoSite",
                            subtitle = summarizeList(ff.geosite, "未设置"),
                            value = "${ff.geosite.size} 项",
                            enabled = !saving,
                            onClick = { editingList = DnsListField.FALLBACK_GEOSITE },
                        )
                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        SurgeFormNavRow(
                            title = "IP-CIDR",
                            subtitle = summarizeList(ff.ipcidr, "未设置"),
                            value = "${ff.ipcidr.size} 项",
                            enabled = !saving,
                            onClick = { editingList = DnsListField.FALLBACK_IPCIDR },
                        )
                        SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        SurgeFormNavRow(
                            title = "域名",
                            subtitle = summarizeList(ff.domain, "未设置"),
                            value = "${ff.domain.size} 项",
                            enabled = !saving,
                            onClick = { editingList = DnsListField.FALLBACK_DOMAIN },
                        )
                    }
                }
            }

            item(key = "yaml_shortcut") {
                SurgeInsetGroup {
                    SurgeFormActionRow(
                        label = "在全屏 YAML 编辑器中查看完整配置",
                        onClick = onOpenYamlEditor,
                    )
                }
            }
        }

        if (dirty) {
            SurgeBottomBar {
                TextButton(enabled = !saving, onClick = onReset) {
                    Text("撤销修改")
                }
                Spacer(Modifier.weight(1f))
                SurgePillButton(
                    text = if (saving) "正在保存…" else "保存并应用",
                    filled = true,
                    enabled = !saving,
                    onClick = { onSave(draft) },
                )
            }
        }
    }

    editingList?.let { field ->
        val currentItems = when (field) {
            DnsListField.NAMESERVER -> draft.nameserver
            DnsListField.DEFAULT_NAMESERVER -> draft.defaultNameserver
            DnsListField.FALLBACK -> draft.fallback
            DnsListField.PROXY_SERVER_NAMESERVER -> draft.proxyServerNameserver
            DnsListField.DIRECT_NAMESERVER -> draft.directNameserver
            DnsListField.FAKE_IP_FILTER -> draft.fakeIpFilter
            DnsListField.FALLBACK_GEOSITE -> draft.fallbackFilter.geosite
            DnsListField.FALLBACK_IPCIDR -> draft.fallbackFilter.ipcidr
            DnsListField.FALLBACK_DOMAIN -> draft.fallbackFilter.domain
        }
        DnsListEditorSheet(
            field = field,
            initialItems = currentItems,
            onTestUpstream = onTestUpstream,
            onDismiss = { editingList = null },
            onSave = { updated ->
                val next = when (field) {
                    DnsListField.NAMESERVER -> draft.copy(nameserver = updated)
                    DnsListField.DEFAULT_NAMESERVER -> draft.copy(defaultNameserver = updated)
                    DnsListField.FALLBACK -> draft.copy(fallback = updated)
                    DnsListField.PROXY_SERVER_NAMESERVER -> draft.copy(proxyServerNameserver = updated)
                    DnsListField.DIRECT_NAMESERVER -> draft.copy(directNameserver = updated)
                    DnsListField.FAKE_IP_FILTER -> draft.copy(fakeIpFilter = updated)
                    DnsListField.FALLBACK_GEOSITE -> draft.copy(fallbackFilter = draft.fallbackFilter.copy(geosite = updated))
                    DnsListField.FALLBACK_IPCIDR -> draft.copy(fallbackFilter = draft.fallbackFilter.copy(ipcidr = updated))
                    DnsListField.FALLBACK_DOMAIN -> draft.copy(fallbackFilter = draft.fallbackFilter.copy(domain = updated))
                }
                onDraftChange(next)
                editingList = null
            },
        )
    }

    editingText?.let { field ->
        val initial = when (field) {
            DnsTextField.LISTEN -> draft.listen
            DnsTextField.FAKE_IP_RANGE -> draft.fakeIpRange
            DnsTextField.FAKE_IP_RANGE6 -> draft.fakeIpRange6
            DnsTextField.FAKE_IP_TTL -> draft.fakeIpTtl?.toString().orEmpty()
            DnsTextField.GEOIP_CODE -> draft.fallbackFilter.geoipCode
        }
        var text by remember(field, initial) { mutableStateOf(initial) }
        ConcordDialog(
            title = field.title,
            onDismiss = { editingText = null },
            confirmButton = {
                SurgePillButton(
                    text = "确定",
                    filled = true,
                    onClick = {
                        val clean = text.trim()
                        val next = when (field) {
                            DnsTextField.LISTEN -> draft.copy(listen = clean)
                            DnsTextField.FAKE_IP_RANGE -> draft.copy(fakeIpRange = clean)
                            DnsTextField.FAKE_IP_RANGE6 -> draft.copy(fakeIpRange6 = clean)
                            DnsTextField.FAKE_IP_TTL -> draft.copy(fakeIpTtl = clean.toIntOrNull()?.takeIf { it > 0 })
                            DnsTextField.GEOIP_CODE -> draft.copy(
                                fallbackFilter = draft.fallbackFilter.copy(geoipCode = clean.uppercase().ifBlank { "CN" }),
                            )
                        }
                        onDraftChange(next)
                        editingText = null
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { editingText = null }) { Text("取消") }
            },
        ) {
            SurgeTextField(
                value = text,
                onValueChange = { raw ->
                    text = if (field.numeric) raw.filter(Char::isDigit).take(6) else raw
                },
                label = field.label,
                placeholder = field.placeholder,
                monospace = true,
                keyboardOptions = if (field.numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
                supportingText = field.hint,
            )
        }
    }

    editingPolicy?.let { field ->
        val current = when (field) {
            DnsPolicyField.NAMESERVER_POLICY -> draft.nameserverPolicy
            DnsPolicyField.PROXY_SERVER_POLICY -> draft.proxyServerNameserverPolicy
        }
        DnsPolicyEditorSheet(
            field = field,
            initialEntries = current,
            onDismiss = { editingPolicy = null },
            onSave = { updated ->
                val next = when (field) {
                    DnsPolicyField.NAMESERVER_POLICY -> draft.copy(nameserverPolicy = updated)
                    DnsPolicyField.PROXY_SERVER_POLICY -> draft.copy(proxyServerNameserverPolicy = updated)
                }
                onDraftChange(next)
                editingPolicy = null
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DnsListEditorSheet(
    field: DnsListField,
    initialItems: List<String>,
    onTestUpstream: suspend (String) -> DnsUpstreamTestState,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    // Key strictly by field so background refreshes never wipe in-progress edits.
    var items by remember(field) { mutableStateOf(initialItems) }
    var input by remember(field) { mutableStateOf("") }
    val haptics = LocalHapticFeedback.current
    val testScope = rememberCoroutineScope()
    val latestTester by rememberUpdatedState(onTestUpstream)
    val testController = remember(field) {
        DnsUpstreamTestController(
            scope = testScope,
            runner = { upstream -> latestTester(upstream) },
        )
    }
    val testStates by testController.states.collectAsStateWithLifecycle()

    LaunchedEffect(field, items) {
        if (field.isUpstream) {
            testController.syncItems(items)
        }
    }
    DisposableEffect(field, testController) {
        onDispose { testController.cancelAll() }
    }

    fun updateItems(next: List<String>) {
        items = next
        if (field.isUpstream) {
            testController.syncItems(next)
        }
    }

    fun addInput() {
        val added = input.split('\n', ',').map(String::trim).filter(String::isNotEmpty)
        if (added.isNotEmpty()) {
            updateItems((items + added).distinct())
            input = ""
        }
    }

    fun dismissSheet() {
        testController.cancelAll()
        onDismiss()
    }

    ConcordSheet(title = field.title, skipPartiallyExpanded = true, onDismiss = ::dismissSheet) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!field.hint.isNullOrBlank()) {
                    Text(
                        text = field.hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SurgeTextField(
                        value = input,
                        onValueChange = { input = it },
                        placeholder = field.placeholder,
                        monospace = true,
                        modifier = Modifier.weight(1f),
                    )
                    SurgePillButton(
                        text = "添加",
                        icon = Icons.Outlined.Add,
                        filled = true,
                        enabled = input.isNotBlank(),
                        onClick = {
                            haptics.tick()
                            addInput()
                        },
                    )
                }

                // Show configured items right above presets so quick-adding gives immediate visual confirmation.
                if (items.isEmpty()) {
                    Text(
                        text = if (field.isUpstream) "暂无上游，可手输或点选预设" else "暂无配置项，可手输或点选预设",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                } else if (field.isUpstream) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "已配置 (${items.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (items.size > 1) {
                                val anyTesting = items.any { testStates[it.trim()] is DnsUpstreamTestState.Testing }
                                SurgeQuietAction(
                                    text = if (anyTesting) "停止测试" else "全部测试",
                                    tint = if (anyTesting) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    onClick = {
                                        haptics.tick()
                                        if (anyTesting) testController.cancelAll() else testController.testAll(items)
                                    },
                                )
                            }
                        }
                        ConcordCard {
                            items.forEachIndexed { idx, value ->
                                val state = testStates[value.trim()]
                                DnsUpstreamConfiguredRow(
                                    value = value,
                                    testState = state,
                                    onTestClick = {
                                        haptics.tick()
                                        if (state is DnsUpstreamTestState.Testing) {
                                            testController.cancel(value)
                                        } else {
                                            testController.test(value)
                                        }
                                    },
                                    onDeleteClick = {
                                        haptics.tick()
                                        updateItems(items.filterIndexed { i, _ -> i != idx })
                                    },
                                )
                                if (idx < items.lastIndex) SurgeIndentedDivider(start = 14.dp, end = 14.dp)
                            }
                        }
                    }
                } else {
                    SurgeInsetGroup(title = "已配置 (${items.size})") {
                        items.forEachIndexed { idx, value ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = value,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = {
                                        haptics.tick()
                                        updateItems(items.filterIndexed { i, _ -> i != idx })
                                    },
                                ) {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = "删除",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                            }
                            if (idx < items.lastIndex) SurgeIndentedDivider(start = 14.dp, end = 14.dp)
                        }
                    }
                }

                if (field.presets.isNotEmpty()) {
                    Text(
                        text = "常用预设",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        field.presets.forEach { preset ->
                            val active = preset.value in items
                            DnsPresetChip(
                                text = preset.label,
                                selected = active,
                                monospace = !field.isUpstream,
                                onClick = {
                                    haptics.tick()
                                    updateItems(
                                        if (active) items - preset.value else (items + preset.value).distinct(),
                                    )
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
            }

            // Pinned action bar so "完成" is always visible without scrolling past long lists.
            HorizontalDivider(
                modifier = Modifier.padding(top = 8.dp),
                thickness = 0.6.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = ::dismissSheet) { Text("取消") }
                SurgePillButton(
                    text = "完成 (${items.size})",
                    filled = true,
                    onClick = {
                        testController.cancelAll()
                        val pending = input.split('\n', ',').map(String::trim).filter(String::isNotEmpty)
                        onSave((items + pending).distinct())
                    },
                )
            }
        }
    }
}

internal fun formatUpstreamLatencyLabel(latencyMs: Long): String =
    if (latencyMs < 1L) "<1 ms" else "$latencyMs ms"

internal fun formatUpstreamTimeoutDetail(timeoutMs: Long): String =
    if (timeoutMs % 1000L == 0L) {
        "超过 ${timeoutMs / 1000L}s 未响应"
    } else {
        "超过 ${String.format(Locale.US, "%.1f", timeoutMs / 1000.0)}s 未响应"
    }

@Composable
private fun DnsUpstreamConfiguredRow(
    value: String,
    testState: DnsUpstreamTestState?,
    onTestClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val detailText = when (testState) {
        is DnsUpstreamTestState.Success -> testState.detail.takeIf(String::isNotBlank)
        is DnsUpstreamTestState.Timeout -> testState.detail.takeIf(String::isNotBlank)
            ?: formatUpstreamTimeoutDetail(testState.timeoutMs)
        is DnsUpstreamTestState.Failed -> testState.message.takeIf(String::isNotBlank)
        is DnsUpstreamTestState.Unsupported -> testState.message.takeIf(String::isNotBlank)
        DnsUpstreamTestState.Testing, null -> null
    }
    val detailColor = when (testState) {
        is DnsUpstreamTestState.Failed, is DnsUpstreamTestState.Timeout -> MaterialTheme.colorScheme.error
        is DnsUpstreamTestState.Unsupported -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (detailText != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = detailText,
                    style = MaterialTheme.typography.labelSmall,
                    color = detailColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        DnsUpstreamTestBadge(state = testState, onClick = onTestClick)
        IconButton(
            onClick = onDeleteClick,
            modifier = Modifier.size(40.dp),
        ) {
            Icon(
                Icons.Outlined.DeleteOutline,
                contentDescription = "删除",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
private fun DnsUpstreamTestBadge(
    state: DnsUpstreamTestState?,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val testing = state is DnsUpstreamTestState.Testing
    val (bg, fg, label) = when (state) {
        null -> Triple(
            MaterialTheme.colorScheme.primary.copy(alpha = SurgeAlpha.Tint),
            MaterialTheme.colorScheme.primary,
            "测试",
        )
        DnsUpstreamTestState.Testing -> Triple(
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant,
            "测速中",
        )
        is DnsUpstreamTestState.Success -> when {
            state.latencyMs < 150L -> Triple(
                MaterialTheme.colorScheme.surfaceContainerHighest,
                MaterialTheme.colorScheme.onSurfaceVariant,
                formatUpstreamLatencyLabel(state.latencyMs),
            )
            state.latencyMs <= 400L -> Triple(
                MaterialTheme.colorScheme.tertiary.copy(alpha = SurgeAlpha.Tint),
                MaterialTheme.colorScheme.tertiary,
                formatUpstreamLatencyLabel(state.latencyMs),
            )
            else -> Triple(
                MaterialTheme.colorScheme.error.copy(alpha = SurgeAlpha.Tint),
                MaterialTheme.colorScheme.error,
                formatUpstreamLatencyLabel(state.latencyMs),
            )
        }
        is DnsUpstreamTestState.Timeout -> Triple(
            MaterialTheme.colorScheme.error.copy(alpha = SurgeAlpha.Tint),
            MaterialTheme.colorScheme.error,
            "超时",
        )
        is DnsUpstreamTestState.Failed -> Triple(
            MaterialTheme.colorScheme.error.copy(alpha = SurgeAlpha.Tint),
            MaterialTheme.colorScheme.error,
            "失败",
        )
        is DnsUpstreamTestState.Unsupported -> Triple(
            MaterialTheme.colorScheme.tertiary.copy(alpha = SurgeAlpha.Tint),
            MaterialTheme.colorScheme.tertiary,
            "不支持",
        )
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 40.dp)
            .pressScale(interaction, pressedScale = 0.94f)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClickLabel = if (testing) "取消测试" else "测试 DNS 上游连接",
                onClick = onClick,
            )
            .padding(vertical = 5.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .clip(CircleShape)
                .background(bg)
                .padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            if (testing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(11.dp),
                    strokeWidth = 1.6.dp,
                    color = fg,
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun DnsPresetChip(
    text: String,
    selected: Boolean,
    monospace: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(10.dp)
    val bg by animateColorAsState(
        if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "dnsPresetBg",
    )
    val borderColor by animateColorAsState(
        if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.48f)
        } else {
            MaterialTheme.extraColors.cardBorder
        },
        label = "dnsPresetBorder",
    )
    val fg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        label = "dnsPresetFg",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .pressScale(interaction, pressedScale = 0.96f)
            .clip(shape)
            .background(bg)
            .border(BorderStroke(0.5.dp, borderColor), shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClickLabel = if (selected) "移除 $text" else "添加 $text",
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Icon(
            imageVector = if (selected) Icons.Rounded.Check else Icons.Rounded.Add,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DnsPolicyEditorSheet(
    field: DnsPolicyField,
    initialEntries: List<DnsPolicyEntry>,
    onDismiss: () -> Unit,
    onSave: (List<DnsPolicyEntry>) -> Unit,
) {
    var entries by remember(field) { mutableStateOf(initialEntries) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var addDialogOpen by remember { mutableStateOf(false) }

    ConcordSheet(title = field.title, skipPartiallyExpanded = true, onDismiss = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = field.hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                SurgeInsetGroup {
                    if (entries.isNotEmpty()) {
                        entries.forEachIndexed { idx, entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { editingIndex = idx }
                                    .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.match,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = entry.servers.joinToString(", "),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(onClick = { entries = entries.filterIndexed { i, _ -> i != idx } }) {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = "删除",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                            }
                            SurgeIndentedDivider(start = 16.dp, end = 16.dp)
                        }
                    }
                    SurgeFormActionRow(
                        label = "添加分流策略…",
                        plusBadgeColor = MaterialTheme.colorScheme.secondary,
                        onClick = { addDialogOpen = true },
                    )
                }
                Spacer(Modifier.height(4.dp))
            }

            HorizontalDivider(
                modifier = Modifier.padding(top = 8.dp),
                thickness = 0.6.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                TextButton(onClick = onDismiss) { Text("取消") }
                SurgePillButton(
                    text = "完成",
                    filled = true,
                    onClick = { onSave(entries) },
                )
            }
        }
    }

    val editTarget = editingIndex?.let { entries.getOrNull(it) }
    if (addDialogOpen || editTarget != null) {
        var matchText by remember(addDialogOpen, editingIndex) { mutableStateOf(editTarget?.match.orEmpty()) }
        var serversText by remember(addDialogOpen, editingIndex) {
            mutableStateOf(editTarget?.servers?.joinToString("\n").orEmpty())
        }
        val parsedServers = serversText.split('\n', ',').map(String::trim).filter(String::isNotEmpty).distinct()
        val canSave = matchText.isNotBlank() && parsedServers.isNotEmpty()

        ConcordDialog(
            title = if (editTarget == null) "添加 DNS 策略" else "编辑 DNS 策略",
            onDismiss = {
                addDialogOpen = false
                editingIndex = null
            },
            confirmButton = {
                SurgePillButton(
                    text = "保存",
                    filled = true,
                    enabled = canSave,
                    onClick = {
                        val item = DnsPolicyEntry(matchText.trim(), parsedServers)
                        entries = if (editingIndex != null) {
                            entries.mapIndexed { i, cur -> if (i == editingIndex) item else cur }
                        } else {
                            entries + item
                        }
                        addDialogOpen = false
                        editingIndex = null
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = {
                    addDialogOpen = false
                    editingIndex = null
                }) { Text("取消") }
            },
        ) {
            SurgeTextField(
                value = matchText,
                onValueChange = { matchText = it },
                label = "匹配模式",
                placeholder = "geosite:cn 或 +.example.com",
                monospace = true,
            )
            Spacer(Modifier.height(8.dp))
            SurgeTextField(
                value = serversText,
                onValueChange = { serversText = it },
                label = "DNS 服务器（每行或逗号分隔）",
                placeholder = "https://dns.alidns.com/dns-query",
                monospace = true,
                singleLine = false,
                minLines = 2,
                maxLines = 5,
            )
        }
    }
}

private fun summarizeList(items: List<String>, emptyText: String): String = when {
    items.isEmpty() -> emptyText
    items.size == 1 -> items.first()
    else -> "${items.first()} 等 ${items.size} 项"
}

private fun summarizePolicies(entries: List<DnsPolicyEntry>, emptyText: String): String = when {
    entries.isEmpty() -> emptyText
    entries.size == 1 -> "${entries.first().match} → ${entries.first().servers.firstOrNull().orEmpty()}"
    else -> "${entries.first().match} 等 ${entries.size} 条策略"
}
