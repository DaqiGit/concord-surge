package io.concordsurge.core.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreEventsCoordinatorTest {

    @Test
    fun sanitizeOpenUrlAllowsOnlySafeHttpAndHttpsUrls() {
        assertEquals("https://example.com/path?a=1", CoreEventsCoordinator.sanitizeOpenUrl("https://example.com/path?a=1"))
        assertEquals("http://192.168.1.1:8080/status", CoreEventsCoordinator.sanitizeOpenUrl("  http://192.168.1.1:8080/status  "))
        assertTrue(CoreEventsCoordinator.isSafeOpenUrl("HTTPS://SUB.DOMAIN.ORG/x"))

        // Malicious or unsupported schemes must be rejected
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("javascript:alert(1)"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("file:///etc/passwd"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("content://io.concordsurge.fileprovider/exports/a.har"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("intent://scan/#Intent;scheme=zxing;end"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("tel:+1234567890"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("data:text/html,<script>alert(1)</script>"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("https://example.com/bad\r\nheader"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("https:///no-host"))
        // Ambiguous authorities (userinfo, malformed/out-of-range ports, trailing colon) must be rejected.
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("https://evil.com@good.com/path"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("http://user:pass@example.com/"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("http://example.com:99999/"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("http://example.com:abc/"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("http://example.com:/path"))
        assertNull(CoreEventsCoordinator.sanitizeOpenUrl("https://exa mple.com/"))
        // Canonical normalization of host case, IPv6, and IDN.
        assertEquals("https://sub.domain.org/x", CoreEventsCoordinator.sanitizeOpenUrl("HTTPS://SUB.DOMAIN.ORG/x"))
        assertEquals("http://[::1]:8080/status", CoreEventsCoordinator.sanitizeOpenUrl("http://[::1]:8080/status"))
        assertEquals("https://xn--r8jz45g.jp/path", CoreEventsCoordinator.sanitizeOpenUrl("https://例え.jp/path"))
        assertFalse(CoreEventsCoordinator.isSafeOpenUrl(""))
        assertFalse(CoreEventsCoordinator.isSafeOpenUrl(null))
    }

    @Test
    fun parsesScriptNotificationDialerLoopAndResourceUpdateEvents() {
        val notifObj = buildJsonObject {
            put("type", "scriptNotification")
            put("script", "daily-checkin")
            put("title", "签到成功")
            put("subtitle", "积分 +10")
            put("body", "已连续签到 7 天")
            put("url", "https://example.com/rewards")
            put("at", 1_700_000_000_000L)
        }
        val parsedNotif = CoreEventsCoordinator.parseEvent(notifObj) as? CoreEventsCoordinator.ParsedCoreEvent.ScriptNotification
        assertNotNull(parsedNotif)
        assertEquals("daily-checkin", parsedNotif!!.script)
        assertEquals("签到成功", parsedNotif.title)
        assertEquals("积分 +10", parsedNotif.subtitle)
        assertEquals("已连续签到 7 天", parsedNotif.body)
        assertEquals("https://example.com/rewards", parsedNotif.safeOpenUrl)

        val unsafeNotif = CoreEventsCoordinator.parseEvent(
            buildJsonObject {
                put("type", "scriptNotification")
                put("script", "evil")
                put("title", "Click me")
                put("url", "intent://evil/#Intent;end")
            },
        ) as CoreEventsCoordinator.ParsedCoreEvent.ScriptNotification
        assertNull(unsafeNotif.safeOpenUrl)

        val loopObj = buildJsonObject {
            put("type", "dialerLoop")
            put("name", "node-relay-a")
        }
        val parsedLoop = CoreEventsCoordinator.parseEvent(loopObj) as? CoreEventsCoordinator.ParsedCoreEvent.DialerLoop
        assertEquals("node-relay-a", parsedLoop?.name)

        val resObj = buildJsonObject {
            put("type", "resourceUpdate")
            put("kind", "mitmModule")
            put("name", "youtube-adblock")
            put("phase", "failed")
            put("error", "connection timed out")
        }
        val parsedRes = CoreEventsCoordinator.parseEvent(resObj) as? CoreEventsCoordinator.ParsedCoreEvent.ResourceUpdate
        assertNotNull(parsedRes)
        assertEquals("mitmModule", parsedRes!!.kind)
        assertEquals("youtube-adblock", parsedRes.name)
        assertEquals("failed", parsedRes.phase)
        assertEquals("connection timed out", parsedRes.error)
    }

    @Test
    fun throttlesNotificationSpamAndRecordsDiagnosticEvents() {
        var nowMs = 10_000L
        val posted = mutableListOf<Pair<Int, String>>()
        val warnings = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

        val coordinator = CoreEventsCoordinator(
            scope = scope,
            onResyncResubscribe = { _, _ -> },
            notificationPoster = { id, ev -> posted += id to ev.title },
            logWarn = { warnings += it },
            clockMs = { nowMs },
            perScriptLimitPerWindow = 2,
            globalLimitPerWindow = 5,
            rateWindowMs = 10_000L,
        )

        // Fire 4 notifications from the same script within 1 second: only 2 should post.
        repeat(4) { idx ->
            coordinator.handleEvents(
                listOf(
                    buildJsonObject {
                        put("type", "scriptNotification")
                        put("script", "noisy-script")
                        put("title", "msg-$idx")
                    },
                ),
            )
            nowMs += 100L
        }
        assertEquals(2, posted.size)
        assertEquals("msg-0", posted[0].second)
        assertEquals("msg-1", posted[1].second)
        assertTrue(posted[0].first in CoreEventsCoordinator.NOTIFICATION_ID_BASE until (CoreEventsCoordinator.NOTIFICATION_ID_BASE + CoreEventsCoordinator.NOTIFICATION_ID_SLOTS))

        // Advance past window -> next notification is allowed again.
        nowMs += 12_000L
        coordinator.handleEvents(
            listOf(
                buildJsonObject {
                    put("type", "scriptNotification")
                    put("script", "noisy-script")
                    put("title", "after-cooldown")
                },
                buildJsonObject {
                    put("type", "dialerLoop")
                    put("name", "loop-node")
                },
                buildJsonObject {
                    put("type", "resourceUpdate")
                    put("kind", "geo")
                    put("name", "GEOSITE")
                    put("phase", "updated")
                },
            ),
        )

        assertEquals(3, posted.size)
        assertEquals("after-cooldown", posted[2].second)

        val recent = coordinator.recentEvents()
        assertTrue(recent.any { it.type == "dialerLoop" && it.detail.contains("loop-node") })
        assertTrue(recent.any { it.type == "resourceUpdate" && it.title.contains("GEOSITE") })
        assertTrue(warnings.any { it.contains("dialer-proxy loop") })
    }
}
