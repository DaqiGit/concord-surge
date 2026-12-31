package io.concordsurge.scripting.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Serializable
enum class WidgetFamily(val wireName: String) {
    SMALL("systemSmall"),
    MEDIUM("systemMedium"),
    LARGE("systemLarge");

    companion object {
        fun fromWireName(raw: String?): WidgetFamily = when (raw?.lowercase()) {
            "systemsmall", "small" -> SMALL
            "systemlarge", "large" -> LARGE
            else -> MEDIUM
        }

        fun fromWidgetDp(minWidthDp: Int, minHeightDp: Int): WidgetFamily = when {
            minHeightDp >= 220 -> LARGE
            minWidthDp >= 220 -> MEDIUM
            else -> SMALL
        }
    }
}

/**
 * Flexible color representation supporting:
 * - Hex strings (`#RRGGBB`, `#AARRGGBB`)
 * - Semantic color tokens (`label`, `secondaryLabel`, `systemBlue`, `systemGreen`, `systemRed`, `systemOrange`, `systemTeal`, `clear`, ...)
 * - Adaptive `{ "light": "...", "dark": "..." }` objects
 */
@Serializable(with = WidgetColorSerializer::class)
data class WidgetColor(
    val value: String? = null,
    val light: String? = null,
    val dark: String? = null,
) {
    fun resolveArgb(isDark: Boolean): Int? {
        val raw = if (isDark) (dark ?: value ?: light) else (light ?: value ?: dark)
        return parseColorToken(raw, isDark)
    }

    companion object {
        fun parseColorToken(raw: String?, isDark: Boolean): Int? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            if (trimmed.startsWith("#")) {
                return parseHexArgb(trimmed)
            }
            if (trimmed.startsWith("rgb", ignoreCase = true)) {
                return parseRgbaArgb(trimmed)
            }
            return when (trimmed.lowercase()) {
                "clear", "transparent" -> 0x00000000
                "label", "primary" -> if (isDark) 0xFFECF1F1.toInt() else 0xFF0F1C1D.toInt()
                "secondarylabel", "secondary" -> if (isDark) 0xFFA0ACAB.toInt() else 0xFF556262.toInt()
                "tertiarylabel" -> if (isDark) 0xFF72807F.toInt() else 0xFF7C8A8A.toInt()
                "systembackground", "background" -> if (isDark) 0xFF16201F.toInt() else 0xFFFCFEFE.toInt()
                "secondarysystembackground" -> if (isDark) 0xFF222D2C.toInt() else 0xFFE4EBEB.toInt()
                "systemblue", "blue" -> if (isDark) 0xFF5AC8FA.toInt() else 0xFF007AFF.toInt()
                "systemgreen", "green" -> if (isDark) 0xFF34D399.toInt() else 0xFF15803D.toInt()
                "systemteal", "teal", "tide", "accent" -> if (isDark) 0xFF63D4C6.toInt() else 0xFF00736C.toInt()
                "systemred", "red", "error" -> if (isDark) 0xFFF67A6E.toInt() else 0xFFBA312A.toInt()
                "systemorange", "orange", "amber", "warning" -> if (isDark) 0xFFF0B758.toInt() else 0xFF955B0E.toInt()
                "systemyellow", "yellow" -> if (isDark) 0xFFFACC15.toInt() else 0xFFB45309.toInt()
                "systempurple", "purple" -> if (isDark) 0xFFC084FC.toInt() else 0xFF7E22CE.toInt()
                "systempink", "pink" -> if (isDark) 0xFFF472B6.toInt() else 0xFFDB2777.toInt()
                "systemgray", "gray", "grey" -> if (isDark) 0xFF8E9B9A.toInt() else 0xFF6B7878.toInt()
                "white" -> 0xFFFFFFFF.toInt()
                "black" -> 0xFF000000.toInt()
                "sea" -> if (isDark) 0xFF003634.toInt() else 0xFF004746.toInt()
                else -> null
            }
        }

        fun parseHexArgb(hex: String): Int? {
            val digits = hex.removePrefix("#").trim()
            return when (digits.length) {
                3 -> {
                    val r = digits[0].digitToIntOrNull(16) ?: return null
                    val g = digits[1].digitToIntOrNull(16) ?: return null
                    val b = digits[2].digitToIntOrNull(16) ?: return null
                    (0xFF shl 24) or ((r * 17) shl 16) or ((g * 17) shl 8) or (b * 17)
                }
                6 -> {
                    val rgb = digits.toLongOrNull(16) ?: return null
                    (0xFF000000L or rgb).toInt()
                }
                8 -> {
                    digits.toLongOrNull(16)?.toInt()
                }
                else -> null
            }
        }

        private val RGBA_REGEX = Regex("""^rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)(?:\s*,\s*([\d.]+))?\s*\)$""", RegexOption.IGNORE_CASE)

        fun parseRgbaArgb(raw: String): Int? {
            val m = RGBA_REGEX.matchEntire(raw.trim()) ?: return null
            val r = m.groupValues[1].toDoubleOrNull()?.toInt()?.coerceIn(0, 255) ?: return null
            val g = m.groupValues[2].toDoubleOrNull()?.toInt()?.coerceIn(0, 255) ?: return null
            val b = m.groupValues[3].toDoubleOrNull()?.toInt()?.coerceIn(0, 255) ?: return null
            val a = if (m.groupValues[4].isNotEmpty()) {
                ((m.groupValues[4].toDoubleOrNull() ?: 1.0) * 255.0).toInt().coerceIn(0, 255)
            } else {
                255
            }
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}

object WidgetColorSerializer : KSerializer<WidgetColor> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("WidgetColor")

    override fun deserialize(decoder: Decoder): WidgetColor {
        val jsonDecoder = decoder as? JsonDecoder
            ?: return WidgetColor(value = decoder.decodeString())
        return when (val el = jsonDecoder.decodeJsonElement()) {
            is JsonPrimitive -> WidgetColor(value = el.contentOrNull)
            is JsonObject -> WidgetColor(
                value = el["value"]?.jsonPrimitive?.contentOrNull,
                light = el["light"]?.jsonPrimitive?.contentOrNull,
                dark = el["dark"]?.jsonPrimitive?.contentOrNull,
            )
            else -> WidgetColor()
        }
    }

    override fun serialize(encoder: Encoder, value: WidgetColor) {
        val jsonEncoder = encoder as? JsonEncoder
        if (jsonEncoder == null) {
            encoder.encodeString(value.value ?: value.light ?: value.dark ?: "")
            return
        }
        if (value.light != null || value.dark != null) {
            jsonEncoder.encodeJsonElement(
                buildJsonObject {
                    value.light?.let { put("light", it) }
                    value.dark?.let { put("dark", it) }
                },
            )
        } else {
            jsonEncoder.encodeJsonElement(JsonPrimitive(value.value ?: ""))
        }
    }
}

@Serializable
data class WidgetPadding(
    val top: Float = 0f,
    val bottom: Float = 0f,
    val leading: Float = 0f,
    val trailing: Float = 0f,
)

@Serializable
data class WidgetFrame(
    val width: Float? = null,
    val height: Float? = null,
    val minWidth: Float? = null,
    val minHeight: Float? = null,
    val maxWidth: Float? = null,
    val maxHeight: Float? = null,
    val maxWidthInfinity: Boolean = false,
    val maxHeightInfinity: Boolean = false,
    val alignment: String? = null,
)

@Serializable
data class WidgetFont(
    val style: String? = null,
    val size: Float? = null,
    val weight: String? = null,
    val design: String? = null,
) {
    fun resolveSp(): Float {
        if (size != null && size > 0f) return size.coerceIn(8f, 64f)
        return when (style?.lowercase()) {
            "largetitle" -> 28f
            "title", "title1" -> 22f
            "title2" -> 20f
            "title3" -> 18f
            "headline" -> 16f
            "subheadline" -> 14f
            "body" -> 15f
            "callout" -> 14f
            "footnote" -> 12f
            "caption", "caption1" -> 12f
            "caption2" -> 11f
            else -> 14f
        }
    }
}

@Serializable
data class WidgetReloadPolicy(
    val policy: String = "after",
    val date: String? = null,
)

/**
 * Canonical declarative UI tree produced by both Scripting TSX widgets and Egern `$done` widgets.
 * Rendered natively to Android `RemoteViews` (home screen) and Jetpack Compose (in-app live preview).
 */
@Serializable
data class WidgetNode(
    val type: String,
    val text: String? = null,
    val title: String? = null,
    val currentValueLabel: String? = null,
    val systemName: String? = null,
    val imageUrl: String? = null,
    val resizable: Boolean? = null,
    val contentMode: String? = null,
    val value: Double? = null,
    val total: Double? = null,
    val min: Double? = null,
    val max: Double? = null,
    val minLength: Float? = null,
    val thickness: Float? = null,
    val spacing: Float? = null,
    val alignment: String? = null,
    val padding: WidgetPadding? = null,
    val frame: WidgetFrame? = null,
    val foregroundColor: WidgetColor? = null,
    val backgroundColor: WidgetColor? = null,
    val widgetBackground: WidgetColor? = null,
    val cornerRadius: Float? = null,
    val opacity: Float? = null,
    val clipShape: String? = null,
    val widgetUrl: String? = null,
    val url: String? = null,
    val action: String? = null,
    val font: WidgetFont? = null,
    val fontWeight: String? = null,
    val lineLimit: Int? = null,
    val multilineTextAlignment: String? = null,
    val children: List<WidgetNode> = emptyList(),
)

@Serializable
data class ScriptLogEntry(
    val level: String = "info",
    val message: String = "",
    val timestampMs: Long = 0L,
)

@Serializable
data class TranspileResponse(
    val ok: Boolean,
    val code: String? = null,
    val error: String? = null,
    val errorLine: Int? = null,
    val errorColumn: Int? = null,
    val compileMs: Double = 0.0,
)

@Serializable
data class ScriptExecutionResult(
    val ok: Boolean,
    val widgetTree: WidgetNode? = null,
    val output: JsonElement? = null,
    val reloadPolicy: WidgetReloadPolicy? = null,
    val logs: List<ScriptLogEntry> = emptyList(),
    val error: String? = null,
    val errorLine: Int? = null,
    val errorColumn: Int? = null,
    val compileMs: Double = 0.0,
    val runMs: Double = 0.0,
    val peakMemoryBytes: Long = 0L,
    val cacheHit: Boolean = false,
)

/**
 * Kotlin-side adapter for converting Egern/Surge `$done(...)` JSON payloads into canonical [WidgetNode] trees.
 */
object EgernWidgetAdapter {
    private val json = Json { ignoreUnknownKeys = true }

    fun fromDoneJson(element: JsonElement?): Pair<WidgetNode?, WidgetReloadPolicy?> {
        if (element == null) return null to null
        if (element is JsonPrimitive) {
            val content = element.contentOrNull ?: return null to null
            val node = WidgetNode(
                type = "vstack",
                alignment = "leading",
                padding = WidgetPadding(14f, 14f, 14f, 14f),
                children = listOf(WidgetNode(type = "text", text = content, font = WidgetFont(style = "body"))),
            )
            return node to null
        }
        if (element !is JsonObject) return null to null

        // Already a declarative WidgetNode?
        val typeField = element["type"]?.jsonPrimitive?.contentOrNull
        if (typeField != null && typeField in KNOWN_TYPES) {
            val parsed = runCatching { json.decodeFromJsonElement(WidgetNode.serializer(), element) }.getOrNull()
            return parsed to null
        }

        val title = element["title"]?.jsonPrimitive?.contentOrNull
        val subtitle = element["subtitle"]?.jsonPrimitive?.contentOrNull
        val content = element["content"]?.jsonPrimitive?.contentOrNull
            ?: element["body"]?.jsonPrimitive?.contentOrNull
        val icon = element["icon"]?.jsonPrimitive?.contentOrNull
        val iconColor = element["iconColor"]?.jsonPrimitive?.contentOrNull
        val bg = element["backgroundColor"]?.jsonPrimitive?.contentOrNull
        val url = element["url"]?.jsonPrimitive?.contentOrNull

        if (title == null && content == null && icon == null) {
            return null to null
        }

        val children = mutableListOf<WidgetNode>()
        if (!icon.isNullOrBlank() || !title.isNullOrBlank()) {
            val header = mutableListOf<WidgetNode>()
            if (!icon.isNullOrBlank()) {
                header += WidgetNode(
                    type = "image",
                    systemName = icon,
                    foregroundColor = WidgetColor(value = iconColor ?: "systemTeal"),
                    frame = WidgetFrame(width = 18f, height = 18f),
                )
            }
            if (!title.isNullOrBlank()) {
                header += WidgetNode(
                    type = "text",
                    text = title,
                    font = WidgetFont(style = "headline"),
                    fontWeight = "semibold",
                    lineLimit = 1,
                )
            }
            children += WidgetNode(type = "hstack", spacing = 8f, alignment = "center", children = header)
        }
        if (!subtitle.isNullOrBlank()) {
            children += WidgetNode(
                type = "text",
                text = subtitle,
                font = WidgetFont(style = "caption"),
                foregroundColor = WidgetColor(value = "secondaryLabel"),
                lineLimit = 1,
            )
        }
        if (!content.isNullOrBlank()) {
            children += WidgetNode(
                type = "text",
                text = content,
                font = WidgetFont(style = "subheadline"),
                foregroundColor = WidgetColor(value = "label"),
                lineLimit = 6,
            )
        }

        val refreshPolicy = element["refreshAfter"]?.jsonPrimitive?.let { prim ->
            val sec = prim.doubleOrNull
            when {
                sec != null -> WidgetReloadPolicy(policy = "after", date = sec.toLong().toString())
                !prim.contentOrNull.isNullOrBlank() -> WidgetReloadPolicy(policy = "after", date = prim.contentOrNull)
                else -> null
            }
        }

        val root = WidgetNode(
            type = "vstack",
            alignment = "leading",
            spacing = 6f,
            padding = WidgetPadding(14f, 14f, 14f, 14f),
            widgetBackground = bg?.let { WidgetColor(value = it) },
            widgetUrl = url,
            children = children,
        )
        return root to refreshPolicy
    }

    private val KNOWN_TYPES = setOf(
        "vstack", "hstack", "zstack", "text", "image", "spacer", "divider",
        "progress", "gauge", "rectangle", "roundedRectangle", "circle", "link", "button",
    )
}
