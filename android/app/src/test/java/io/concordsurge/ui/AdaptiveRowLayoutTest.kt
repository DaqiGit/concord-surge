package io.concordsurge.ui

import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.MemoryBudget
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveRowLayoutTest {

    @Test
    fun historyLimitsAndLongSettingValuesStackAtLargeFontScalesInsteadOfTruncating() {
        val history500 = historyLimitsLabel(CoreSettings(maxRequests = 500, maxDns = 500))
        val history1000 = historyLimitsLabel(CoreSettings(maxRequests = 1000, maxDns = 500))
        val memoryCapture = memoryBudgetLabel(CoreSettings(memoryBudget = MemoryBudget.CAPTURE))

        // At 1.0x default font scale, compact settings remain crisp single-line rows.
        assertFalse(shouldStackGroupedRowValue(title = "保留条数", value = history500, fontScale = 1.0f))
        assertFalse(shouldStackGroupedRowValue(title = "保留条数", value = history1000, fontScale = 1.0f))
        assertFalse(shouldStackGroupedRowValue(title = "内存预设", value = memoryCapture, fontScale = 1.0f))
        assertFalse(shouldStackGroupedRowValue(title = "外观", value = "潮汐 · 跟随系统", fontScale = 1.0f))

        // At 1.2x and 1.3x Dynamic Type, long values stack cleanly below the title with zero ellipsis truncation.
        assertTrue(shouldStackGroupedRowValue(title = "保留条数", value = history500, fontScale = 1.2f))
        assertTrue(shouldStackGroupedRowValue(title = "保留条数", value = history1000, fontScale = 1.3f))
        assertTrue(shouldStackGroupedRowValue(title = "内存预设", value = memoryCapture, fontScale = 1.3f))
        assertTrue(shouldStackGroupedRowValue(title = "外观", value = "潮汐 · 跟随系统", fontScale = 1.3f))
    }

    @Test
    fun shortStatusValuesStayInlineEvenAtLargeFontScale() {
        assertFalse(shouldStackGroupedRowValue(title = "IPv6", value = "开启", fontScale = 1.3f))
        assertFalse(shouldStackGroupedRowValue(title = "通知", value = "已开启", fontScale = 1.3f))
        assertFalse(shouldStackGroupedRowValue(title = "核心日志", value = "", fontScale = 1.5f))
        assertFalse(shouldStackGroupedRowValue(title = "核心日志", value = "   ", fontScale = 1.5f))
    }

    @Test
    fun extremeLengthValuesStackEvenAtDefaultFontScaleWhenNoSubtitleExists() {
        val longValue = "v2.4.12-beta.20270102-arm64"
        assertTrue(shouldStackGroupedRowValue(title = "版本", value = longValue, fontScale = 1.0f, hasSubtitle = false))
    }
}
