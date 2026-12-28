package io.concordsurge.ui

import io.concordsurge.data.InstalledApp
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.LogLevel
import io.concordsurge.shared.model.LogRecord
import io.concordsurge.ui.logs.filterLogs
import io.concordsurge.ui.settings.AppFilter
import io.concordsurge.ui.settings.filterApps
import io.concordsurge.ui.settings.versionLabel
import org.junit.Assert.assertEquals
import org.junit.Test

class FiltersTest {
    private val logs = LogLevel.entries.mapIndexed { i, level -> LogRecord(i + 1L, level, 0L, "Line ${level.name}") }

    @Test
    fun aRepeatedErrorIsAnnouncedAgainButALingeringOneIsNot() {
        val unseen = UnseenErrors()
        val old = CoreStatus(lastError = "old", errorSeq = 1)
        assertEquals("old", unseen.next(old))
        assertEquals(null, unseen.next(old.copy(activeConnections = 3)))
        assertEquals("old", unseen.next(old.copy(errorSeq = 2)))
        assertEquals("a failed request", unseen.next(CoreStatus(lastError = "a failed request", errorSeq = 3)))
        assertEquals("the next broadcast still carries the old one", null, unseen.next(old.copy(errorSeq = 2)))
        assertEquals(null, unseen.next(CoreStatus()))
        assertEquals("after a restart", unseen.next(CoreStatus(lastError = "after a restart", errorSeq = 1)))
    }

    @Test
    fun levelIsAMinimumAndSearchIgnoresCase() {
        assertEquals(listOf(3L, 4L), filterLogs(logs, LogLevel.WARNING, "").map { it.seq })
        assertEquals(listOf(4L), filterLogs(logs, LogLevel.DEBUG, " error ").map { it.seq })
    }

    @Test
    fun appsAreFilteredByKindSelectionAndText() {
        val apps = listOf(InstalledApp("com.a", "微信", false), InstalledApp("com.android.b", "Phone", true))
        assertEquals(listOf("com.a"), filterApps(apps, AppFilter.USER, emptySet(), "").map { it.packageName })
        assertEquals(listOf("com.android.b"), filterApps(apps, AppFilter.SYSTEM, emptySet(), "PHO").map { it.packageName })
        assertEquals(listOf("com.a"), filterApps(apps, AppFilter.SELECTED, setOf("com.a"), "微").map { it.packageName })
    }

    @Test
    fun coreVersionHasOnePrefix() {
        assertEquals("v0.1.1", versionLabel("0.1.1"))
        assertEquals("v0.1.1", versionLabel("v0.1.1"))
        assertEquals("未连接", versionLabel(""))
    }
}
