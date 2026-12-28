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

    /** Names of the policy groups left open on the proxies page. */
    var expandedGroups: Set<String>
        get() = prefs.getStringSet("expanded_groups", null).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("expanded_groups", value) }
}
