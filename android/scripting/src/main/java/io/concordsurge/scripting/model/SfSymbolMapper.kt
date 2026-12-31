package io.concordsurge.scripting.model

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AttachMoney
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.CurrencyYen
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Grain
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Thunderstorm
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Umbrella
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.ui.graphics.vector.ImageVector

data class SfSymbolMapping(
    val icon: ImageVector,
    val glyph: String,
    val label: String,
)

/**
 * Maps 55+ high-frequency iOS SF Symbols names to Android Material `ImageVector`s
 * (for Compose preview) and crisp Unicode glyphs (for lightweight `RemoteViews` rendering).
 */
object SfSymbolMapper {
    private val mappings: Map<String, SfSymbolMapping> = mapOf(
        // Network & Proxy
        "wifi" to SfSymbolMapping(Icons.Outlined.Wifi, "◉", "Wi-Fi"),
        "wifi.slash" to SfSymbolMapping(Icons.Outlined.WifiOff, "⊘", "No Wi-Fi"),
        "network" to SfSymbolMapping(Icons.Outlined.Public, "◎", "Network"),
        "globe" to SfSymbolMapping(Icons.Outlined.Language, "🌐", "Globe"),
        "globe.asia.australia.fill" to SfSymbolMapping(Icons.Outlined.Public, "🌏", "Globe"),
        "antenna.radiowaves.left.and.right" to SfSymbolMapping(Icons.Outlined.Router, "📡", "Signal"),
        "server.rack" to SfSymbolMapping(Icons.Outlined.Dns, "▤", "Server"),
        "externaldrive" to SfSymbolMapping(Icons.Outlined.Storage, "◫", "Drive"),
        "bolt" to SfSymbolMapping(Icons.Outlined.Bolt, "⚡", "Bolt"),
        "bolt.fill" to SfSymbolMapping(Icons.Outlined.Bolt, "⚡", "Active"),
        "bolt.shield" to SfSymbolMapping(Icons.Outlined.Shield, "🛡", "Shield"),
        "shield" to SfSymbolMapping(Icons.Outlined.Shield, "🛡", "Shield"),
        "shield.fill" to SfSymbolMapping(Icons.Outlined.Shield, "🛡", "Protected"),
        "shield.lefthalf.filled" to SfSymbolMapping(Icons.Outlined.Shield, "🛡", "Protected"),
        "lock" to SfSymbolMapping(Icons.Outlined.Lock, "🔒", "Locked"),
        "lock.fill" to SfSymbolMapping(Icons.Outlined.Lock, "🔒", "Locked"),
        "lock.open" to SfSymbolMapping(Icons.Outlined.LockOpen, "🔓", "Unlocked"),
        "key" to SfSymbolMapping(Icons.Outlined.Key, "🔑", "Key"),
        "key.fill" to SfSymbolMapping(Icons.Outlined.VpnKey, "🔑", "VPN Key"),
        "paperplane" to SfSymbolMapping(Icons.AutoMirrored.Outlined.Send, "✈", "Proxy"),
        "paperplane.fill" to SfSymbolMapping(Icons.AutoMirrored.Outlined.Send, "✈", "Proxy"),
        "link" to SfSymbolMapping(Icons.Outlined.Link, "⛓", "Link"),

        // Status & Controls
        "checkmark.circle" to SfSymbolMapping(Icons.Outlined.CheckCircle, "✓", "OK"),
        "checkmark.circle.fill" to SfSymbolMapping(Icons.Outlined.CheckCircle, "✓", "OK"),
        "xmark.circle" to SfSymbolMapping(Icons.Outlined.Cancel, "✕", "Error"),
        "xmark.circle.fill" to SfSymbolMapping(Icons.Outlined.Cancel, "✕", "Error"),
        "exclamationmark.triangle" to SfSymbolMapping(Icons.Outlined.WarningAmber, "⚠", "Warning"),
        "exclamationmark.triangle.fill" to SfSymbolMapping(Icons.Outlined.WarningAmber, "⚠", "Warning"),
        "info.circle" to SfSymbolMapping(Icons.Outlined.Info, "ℹ", "Info"),
        "power" to SfSymbolMapping(Icons.Outlined.PowerSettingsNew, "⏻", "Power"),
        "play.circle" to SfSymbolMapping(Icons.Outlined.PlayCircle, "▶", "Play"),
        "play.circle.fill" to SfSymbolMapping(Icons.Outlined.PlayCircle, "▶", "Play"),
        "pause.circle" to SfSymbolMapping(Icons.Outlined.PauseCircle, "⏸", "Pause"),
        "pause.circle.fill" to SfSymbolMapping(Icons.Outlined.PauseCircle, "⏸", "Pause"),
        "arrow.clockwise" to SfSymbolMapping(Icons.Outlined.Refresh, "↻", "Refresh"),
        "gear" to SfSymbolMapping(Icons.Outlined.Settings, "⚙", "Settings"),
        "gearshape" to SfSymbolMapping(Icons.Outlined.Settings, "⚙", "Settings"),
        "slider.horizontal.3" to SfSymbolMapping(Icons.Outlined.Tune, "≡", "Tune"),

        // Arrows & Traffic
        "arrow.up" to SfSymbolMapping(Icons.Outlined.ArrowUpward, "↑", "Upload"),
        "arrow.down" to SfSymbolMapping(Icons.Outlined.ArrowDownward, "↓", "Download"),
        "arrow.up.arrow.down" to SfSymbolMapping(Icons.Outlined.SwapVert, "⇅", "Traffic"),
        "arrow.right" to SfSymbolMapping(Icons.AutoMirrored.Outlined.ArrowForward, "→", "Next"),

        // Charts & Metrics
        "chart.bar" to SfSymbolMapping(Icons.Outlined.BarChart, "▮", "Chart"),
        "chart.bar.fill" to SfSymbolMapping(Icons.Outlined.BarChart, "▮", "Chart"),
        "chart.line.uptrend.xyaxis" to SfSymbolMapping(Icons.AutoMirrored.Outlined.ShowChart, "📈", "Trend"),
        "gauge" to SfSymbolMapping(Icons.Outlined.Speed, "◔", "Gauge"),
        "gauge.medium" to SfSymbolMapping(Icons.Outlined.Speed, "◔", "Gauge"),
        "speedometer" to SfSymbolMapping(Icons.Outlined.NetworkCheck, "◔", "Speed"),
        "chart.pie" to SfSymbolMapping(Icons.Outlined.DataUsage, "◔", "Usage"),
        "cpu" to SfSymbolMapping(Icons.Outlined.Memory, "▣", "CPU"),
        "memorychip" to SfSymbolMapping(Icons.Outlined.Memory, "▣", "Memory"),

        // Battery, Clock & Calendar
        "battery.100" to SfSymbolMapping(Icons.Outlined.BatteryFull, "🔋", "Battery"),
        "battery.100.bolt" to SfSymbolMapping(Icons.Outlined.BatteryChargingFull, "⚡", "Charging"),
        "clock" to SfSymbolMapping(Icons.Outlined.AccessTime, "◷", "Clock"),
        "clock.fill" to SfSymbolMapping(Icons.Outlined.AccessTime, "◷", "Clock"),
        "calendar" to SfSymbolMapping(Icons.Outlined.CalendarToday, "📅", "Calendar"),

        // Weather & Nature
        "sun.max" to SfSymbolMapping(Icons.Outlined.WbSunny, "☀", "Sunny"),
        "sun.max.fill" to SfSymbolMapping(Icons.Outlined.WbSunny, "☀", "Sunny"),
        "moon" to SfSymbolMapping(Icons.Outlined.DarkMode, "☾", "Moon"),
        "moon.fill" to SfSymbolMapping(Icons.Outlined.DarkMode, "☾", "Moon"),
        "cloud" to SfSymbolMapping(Icons.Outlined.Cloud, "☁", "Cloud"),
        "cloud.fill" to SfSymbolMapping(Icons.Outlined.Cloud, "☁", "Cloud"),
        "cloud.rain" to SfSymbolMapping(Icons.Outlined.Umbrella, "☂", "Rain"),
        "cloud.bolt" to SfSymbolMapping(Icons.Outlined.Thunderstorm, "⛈", "Storm"),
        "wind" to SfSymbolMapping(Icons.Outlined.Air, "≈", "Wind"),
        "drop.fill" to SfSymbolMapping(Icons.Outlined.WaterDrop, "💧", "Drop"),
        "flame.fill" to SfSymbolMapping(Icons.Outlined.LocalFireDepartment, "🔥", "Flame"),
        "leaf.fill" to SfSymbolMapping(Icons.Outlined.Eco, "🌿", "Leaf"),
        "sparkles" to SfSymbolMapping(Icons.Outlined.Grain, "✦", "Sparkles"),

        // General Utility
        "bell" to SfSymbolMapping(Icons.Outlined.Notifications, "🔔", "Alert"),
        "bell.fill" to SfSymbolMapping(Icons.Outlined.Notifications, "🔔", "Alert"),
        "star" to SfSymbolMapping(Icons.Outlined.StarBorder, "★", "Star"),
        "star.fill" to SfSymbolMapping(Icons.Outlined.StarBorder, "★", "Star"),
        "heart" to SfSymbolMapping(Icons.Outlined.FavoriteBorder, "♥", "Heart"),
        "heart.fill" to SfSymbolMapping(Icons.Outlined.FavoriteBorder, "♥", "Heart"),
        "creditcard" to SfSymbolMapping(Icons.Outlined.CreditCard, "▭", "Card"),
        "creditcard.fill" to SfSymbolMapping(Icons.Outlined.CreditCard, "▭", "Card"),
        "person" to SfSymbolMapping(Icons.Outlined.Person, "●", "User"),
        "person.fill" to SfSymbolMapping(Icons.Outlined.Person, "●", "User"),
        "mappin.and.ellipse" to SfSymbolMapping(Icons.Outlined.LocationOn, "⌖", "Location"),
        "folder" to SfSymbolMapping(Icons.Outlined.Folder, "📁", "Folder"),
        "terminal" to SfSymbolMapping(Icons.Outlined.Terminal, ">_", "Terminal"),
        "chevron.left.forwardslash.chevron.right" to SfSymbolMapping(Icons.Outlined.Code, "</>", "Code"),
        "icloud.fill" to SfSymbolMapping(Icons.Outlined.CloudDone, "☁", "Cloud"),
        "cloud.sun.fill" to SfSymbolMapping(Icons.Outlined.CloudQueue, "⛅", "Partly Cloudy"),
        "yensign.circle.fill" to SfSymbolMapping(Icons.Outlined.CurrencyYen, "¥", "Balance"),
        "yensign.circle" to SfSymbolMapping(Icons.Outlined.CurrencyYen, "¥", "Balance"),
        "dollarsign.circle.fill" to SfSymbolMapping(Icons.Outlined.AttachMoney, "$", "Amount"),
        "phone" to SfSymbolMapping(Icons.Outlined.Phone, "☎", "Voice"),
        "phone.fill" to SfSymbolMapping(Icons.Outlined.Phone, "☎", "Voice"),
        "simcard" to SfSymbolMapping(Icons.Outlined.SimCard, "▤", "SIM"),
        "simcard.fill" to SfSymbolMapping(Icons.Outlined.SimCard, "▤", "SIM"),
        "arrow.triangle.2.circlepath" to SfSymbolMapping(Icons.Outlined.Refresh, "↻", "Sync"),
    )

    private val defaultMapping = SfSymbolMapping(Icons.Outlined.Code, "◆", "Icon")

    fun resolve(systemName: String?): SfSymbolMapping {
        if (systemName.isNullOrBlank()) return defaultMapping
        val normalized = systemName.trim().lowercase()
        mappings[normalized]?.let { return it }
        // Strip `.fill` or `.circle` suffix to gracefully match variants
        val stripped = normalized
            .removeSuffix(".fill")
            .removeSuffix(".circle")
        return mappings[stripped] ?: defaultMapping
    }

    fun supportedSymbolCount(): Int = mappings.size
}
