package io.concordsurge.data

import android.content.Context
import androidx.core.content.edit
import io.concordsurge.shared.model.ThemeMode
import io.concordsurge.shared.model.ThemePalette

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

    /**
     * Lightweight mirror of `:core`'s theme preference so cold start can paint the right theme
     * on frame 1 without reading & parsing `SettingsStore` JSON on the main thread.
     */
    var themeMode: ThemeMode
        get() = prefs.getString(KEY_THEME_MODE, null)
            ?.let { raw -> ThemeMode.entries.firstOrNull { it.name == raw } }
            ?: ThemeMode.SYSTEM
        set(value) = prefs.edit { putString(KEY_THEME_MODE, value.name) }

    var themePalette: ThemePalette
        get() = prefs.getString(KEY_THEME_PALETTE, null)
            ?.let { raw -> ThemePalette.entries.firstOrNull { it.name == raw } }
            ?: ThemePalette.TIDE
        set(value) = prefs.edit { putString(KEY_THEME_PALETTE, value.name) }

    val hasCachedTheme: Boolean
        get() = prefs.contains(KEY_THEME_MODE) || prefs.contains(KEY_THEME_PALETTE)

    fun cacheTheme(mode: ThemeMode, palette: ThemePalette) {
        if (prefs.getString(KEY_THEME_MODE, null) == mode.name &&
            prefs.getString(KEY_THEME_PALETTE, null) == palette.name
        ) {
            return
        }
        prefs.edit {
            putString(KEY_THEME_MODE, mode.name)
            putString(KEY_THEME_PALETTE, palette.name)
        }
    }

    private companion object {
        const val KEY_HOME_CARD_LAYOUT = "home_card_layout"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_THEME_PALETTE = "theme_palette"
    }
}
