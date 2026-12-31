package io.concordsurge.core.config

/** The last check before an edited profile is accepted. */
internal object YamlEditGuard {

    /**
     * Returns [updated] when it still reads and nothing but [changedKeys] differs from [original].
     *
     * Sections are replaced as text, which can go wrong in ways no single edit can foresee: an
     * anchor defined in the replaced section and used elsewhere, or a key written as `"rules":`.
     */
    fun verify(original: String, updated: String, changedKeys: Set<String>): String {
        val before = LosslessYamlNodeEditor.parseRootMapReadOnly(original)
        val after = try {
            LosslessYamlNodeEditor.parseRootMapReadOnly(updated)
        } catch (e: YamlParseException) {
            throw IllegalStateException("修改会破坏配置的 YAML 结构，已取消保存。请用文本编辑器修改。${e.message}", e)
        }
        val damaged = (before.keys + after.keys)
            .filter { it !in changedKeys && (before[it] != after[it] || it !in before || it !in after) }
        check(damaged.isEmpty()) {
            "修改会影响配置的其他部分（${damaged.joinToString("、")}），已取消保存。请用文本编辑器修改。"
        }
        return updated
    }
}
