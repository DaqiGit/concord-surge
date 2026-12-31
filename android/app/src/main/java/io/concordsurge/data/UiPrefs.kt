package io.concordsurge.data

import android.content.Context
import androidx.core.content.edit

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

    private companion object {
        const val KEY_HOME_CARD_LAYOUT = "home_card_layout"
    }
}
