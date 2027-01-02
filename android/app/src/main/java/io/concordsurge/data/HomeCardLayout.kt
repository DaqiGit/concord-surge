package io.concordsurge.data

import androidx.compose.runtime.Immutable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

enum class HomeCardId(
    val id: String,
    val label: String,
    val subtitle: String? = null,
    val halfWidth: Boolean = false,
) {
    TOTALS(id = "totals", label = "总量", subtitle = "请求 / 流量 / 连接"),
    OUTBOUND(id = "outbound", label = "出站模式"),
    MEMORY(id = "memory", label = "内存", halfWidth = true),
    DNS(id = "dns", label = "DNS", halfWidth = true),
    TAILSCALE(id = "tailscale", label = "Tailscale"),
    POLICY_STATS(id = "policy_stats", label = "策略命中"),
    ;

    companion object {
        private val byId = entries.associateBy { it.id }

        fun fromId(id: String): HomeCardId? = byId[id]
    }
}

@Immutable
data class HomeCardItem(
    val card: HomeCardId,
    val visible: Boolean = true,
)

@Immutable
data class HomeCardLayout(
    val items: List<HomeCardItem> = defaultItems(),
) {
    val isDefault: Boolean
        get() = items == defaultItems()

    fun setVisible(card: HomeCardId, visible: Boolean): HomeCardLayout =
        HomeCardLayout(items.map { if (it.card == card) it.copy(visible = visible) else it })

    fun moveUp(card: HomeCardId): HomeCardLayout {
        val index = items.indexOfFirst { it.card == card }
        if (index <= 0) return this
        val next = items.toMutableList()
        next.add(index - 1, next.removeAt(index))
        return HomeCardLayout(next)
    }

    fun moveDown(card: HomeCardId): HomeCardLayout {
        val index = items.indexOfFirst { it.card == card }
        if (index < 0 || index >= items.lastIndex) return this
        val next = items.toMutableList()
        next.add(index + 1, next.removeAt(index))
        return HomeCardLayout(next)
    }

    companion object {
        val Default: HomeCardLayout = HomeCardLayout(defaultItems())

        fun defaultItems(): List<HomeCardItem> =
            HomeCardId.entries.map { HomeCardItem(card = it, visible = true) }
    }
}

@Immutable
sealed class HomeCardRow {
    @Immutable
    data class Full(val card: HomeCardId) : HomeCardRow()
    @Immutable
    data class Pair(val first: HomeCardId, val second: HomeCardId) : HomeCardRow()
}

/**
 * Pure layout rule: adjacent visible half-width cards sit side by side; any lone half-width card
 * expands to full width.
 */
fun buildHomeCardRows(layout: HomeCardLayout): List<HomeCardRow> {
    val visible = layout.items.filter { it.visible }.map { it.card }
    val rows = ArrayList<HomeCardRow>(visible.size)
    var index = 0
    while (index < visible.size) {
        val current = visible[index]
        val next = visible.getOrNull(index + 1)
        if (current.halfWidth && next != null && next.halfWidth) {
            rows += HomeCardRow.Pair(current, next)
            index += 2
        } else {
            rows += HomeCardRow.Full(current)
            index += 1
        }
    }
    return rows
}

object HomeCardLayoutCodec {
    private const val KEY_ID = "id"
    private const val KEY_VISIBLE = "visible"

    fun encode(layout: HomeCardLayout): String = buildJsonArray {
        normalize(layout.items).forEach { item ->
            add(
                buildJsonObject {
                    put(KEY_ID, item.card.id)
                    put(KEY_VISIBLE, item.visible)
                },
            )
        }
    }.toString()

    fun decode(raw: String?): HomeCardLayout {
        if (raw.isNullOrBlank()) return HomeCardLayout.Default
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return HomeCardLayout.Default
        val array = root as? JsonArray ?: return HomeCardLayout.Default
        if (array.isEmpty()) return HomeCardLayout.Default

        val parsed = ArrayList<HomeCardItem>(HomeCardId.entries.size)
        val seen = HashSet<HomeCardId>(HomeCardId.entries.size)

        for (element in array) {
            val obj = element as? JsonObject ?: return HomeCardLayout.Default
            val idPrimitive = obj[KEY_ID] as? JsonPrimitive ?: return HomeCardLayout.Default
            if (!idPrimitive.isString) return HomeCardLayout.Default
            val idText = idPrimitive.contentOrNull ?: return HomeCardLayout.Default

            val visibleElement = obj[KEY_VISIBLE]
            val visible = when (visibleElement) {
                null -> true
                is JsonPrimitive -> {
                    if (visibleElement.isString) return HomeCardLayout.Default
                    visibleElement.booleanOrNull ?: return HomeCardLayout.Default
                }
                else -> return HomeCardLayout.Default
            }

            val card = HomeCardId.fromId(idText) ?: continue
            if (seen.add(card)) {
                parsed += HomeCardItem(card = card, visible = visible)
            }
        }

        return HomeCardLayout(normalize(parsed))
    }

    internal fun normalize(items: List<HomeCardItem>): List<HomeCardItem> {
        val result = ArrayList<HomeCardItem>(HomeCardId.entries.size)
        val seen = HashSet<HomeCardId>(HomeCardId.entries.size)
        for (item in items) {
            if (seen.add(item.card)) {
                result += item
            }
        }
        HomeCardId.entries.forEachIndexed { defaultIndex, card ->
            if (card !in seen) {
                result.add(defaultIndex.coerceAtMost(result.size), HomeCardItem(card = card, visible = true))
            }
        }
        return result
    }
}
