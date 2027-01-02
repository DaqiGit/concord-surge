package io.concordsurge.data

import android.content.Context
import androidx.core.content.edit
import io.concordsurge.shared.model.SharedJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** Small things about how pages look. Settings proper belong to `:core`. */
class UiPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    var batteryHintDismissed: Boolean
        get() = prefs.getBoolean("battery_hint_dismissed", false)
        set(value) = prefs.edit { putBoolean("battery_hint_dismissed", value) }

    var dnsHintDismissed: Boolean
        get() = prefs.getBoolean("dns_hint_dismissed", false)
        set(value) = prefs.edit { putBoolean("dns_hint_dismissed", value) }

    var homeCardLayout: HomeCardLayout
        get() = HomeCardLayoutCodec.decode(prefs.getString(KEY_HOME_CARD_LAYOUT, null))
        set(value) = prefs.edit { putString(KEY_HOME_CARD_LAYOUT, HomeCardLayoutCodec.encode(value)) }

    // --- Package D ---

    @Serializable
    internal data class UiPrefsSnapshot(
        val batteryHintDismissed: Boolean = false,
        val dnsHintDismissed: Boolean = false,
        val homeCardLayoutEncoded: String? = null,
        /**
         * Distinguishes an explicit default home layout (which must remove any local custom layout
         * on restore) from a legacy backup that omitted the field altogether.
         */
        val resetHomeCardLayoutToDefault: Boolean = false,
    )

    fun exportSnapshotJson(): String = encodeSnapshot(
        batteryHintDismissed = batteryHintDismissed,
        dnsHintDismissed = dnsHintDismissed,
        rawHomeCardLayout = prefs.getString(KEY_HOME_CARD_LAYOUT, null),
    )

    fun importSnapshotJson(raw: String?) {
        val snap = decodeSnapshot(raw) ?: return
        prefs.edit {
            putBoolean("battery_hint_dismissed", snap.batteryHintDismissed)
            putBoolean("dns_hint_dismissed", snap.dnsHintDismissed)
            when {
                snap.homeCardLayoutEncoded != null -> putString(KEY_HOME_CARD_LAYOUT, snap.homeCardLayoutEncoded)
                snap.resetHomeCardLayoutToDefault -> remove(KEY_HOME_CARD_LAYOUT)
            }
        }
    }

    internal companion object {
        const val KEY_HOME_CARD_LAYOUT = "home_card_layout"

        internal fun encodeSnapshot(
            batteryHintDismissed: Boolean,
            dnsHintDismissed: Boolean,
            rawHomeCardLayout: String?,
        ): String = SharedJson.codec.encodeToString(
            UiPrefsSnapshot(
                batteryHintDismissed = batteryHintDismissed,
                dnsHintDismissed = dnsHintDismissed,
                homeCardLayoutEncoded = rawHomeCardLayout,
                resetHomeCardLayoutToDefault = rawHomeCardLayout == null,
            ),
        )

        internal fun decodeSnapshot(raw: String?): UiPrefsSnapshot? {
            val text = raw?.takeIf { it.isNotBlank() } ?: return null
            return runCatching { SharedJson.codec.decodeFromString<UiPrefsSnapshot>(text) }.getOrNull()
        }
    }
}
