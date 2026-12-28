package io.concordsurge.shared.model

import kotlinx.serialization.Serializable

@Serializable
enum class WarningLevel(val label: String) {
    ERROR("错误"),
    WARN("警告"),
    INFO("提示"),
    ;

    companion object {
        /** Concord says `info` and `warning`. An unknown level must not be played down. */
        fun fromWire(raw: String?): WarningLevel = when (raw?.trim()?.lowercase()) {
            "info", "debug" -> INFO
            "error", "fatal" -> ERROR
            else -> WARN
        }
    }
}

/** One warning of `config.apply`. */
@Serializable
data class CoreWarning(
    val code: String = "",
    val message: String = "",
    val path: String = "",
    val level: WarningLevel = WarningLevel.WARN,
    /** The node or listener it is about. */
    val subject: String = "",
) {
    /** The field, node or listener it is about; blank when the core did not say. */
    val location: String
        get() = path.ifBlank { subject }

    /** In Chinese when the code is known, otherwise the core's own words. */
    val explanation: String
        get() {
            val explained = EXPLANATIONS[code] ?: return message.ifBlank { code.ifBlank { "未知告警" } }
            // Codes that stand for one fact need no more words; the others keep the core's detail.
            return if (code in SELF_EXPLANATORY || message.isBlank()) explained else "$explained（$message）"
        }

    companion object {
        private val SELF_EXPLANATORY = setOf("host_owned_key")

        private val EXPLANATIONS = mapOf(
            "host_owned_key" to "由客户端接管，已忽略配置中的值",
            "unknown_key" to "内核不认识这个字段，已忽略",
            "unsupported_key" to "内核不支持这个字段，已忽略",
            "not_applied" to "这项设置在当前系统上不生效",
            "out_of_range" to "数值超出范围，已忽略",
            "proxy_quarantined" to "节点无法加载，已单独停用",
            "proxy_option" to "节点的这个选项不生效",
            "listener_option" to "监听的这个选项不生效",
            "listener_skipped" to "监听没有启动，已跳过",
            "group_members_dropped" to "策略组里有不存在的成员，已移除",
            "group_refused" to "策略组无法加载",
            "group_default_ignored" to "策略组的默认选项无效，已忽略",
            "provider_emptied" to "Provider 没有可用内容",
            "rule_unknown_script" to "规则引用了不存在的脚本",
            "rule_never_matches" to "这条规则永远不会命中",
            "invalid_host" to "hosts 条目无效，已忽略",
            "dhcp_as_system" to "DHCP DNS 已改用系统 DNS",
            "mitm_section" to "MITM 配置段无效",
            "mitm_line" to "MITM 规则行无效，已忽略",
            "last_good" to "当前配置无法加载，已改用上次成功的配置",
        )
    }
}
