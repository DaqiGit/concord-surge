package io.concordsurge.core.runtime

import io.concordsurge.core.jni.ConcordFrameReceiver
import io.concordsurge.core.jni.ConcordPlatformHost
import io.concordsurge.core.jni.ConcordTransport
import io.concordsurge.core.mitm.MitmTrustChecker
import io.concordsurge.core.rpc.JsonRpcClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class CoreRuntimeContentionTest {

    private class FakeTransport(
        private val onSend: (FakeTransport, JsonObject, ByteArray) -> Unit,
    ) : ConcordTransport {
        val sentFrames = CopyOnWriteArrayList<JsonObject>()
        val sentRawFrames = CopyOnWriteArrayList<ByteArray>()
        private val receiverRef = AtomicReference<ConcordFrameReceiver?>()

        override fun start(): Int = 0
        override fun setPlatformHost(host: ConcordPlatformHost?): Int = 0
        override fun openCallback(receiver: ConcordFrameReceiver): Long {
            receiverRef.set(receiver)
            return 1L
        }

        override fun send(session: Long, data: ByteArray): Int {
            sentRawFrames.add(data)
            val obj = Json.parseToJsonElement(data.toString(Charsets.UTF_8)).jsonObject
            sentFrames.add(obj)
            onSend(this, obj, data)
            return 1
        }

        override fun close(session: Long) {
            receiverRef.getAndSet(null)?.onClosed()
        }

        override fun adoptFd(fd: Int): Long = 100L

        fun emit(payload: String) {
            receiverRef.get()?.onFrame(payload.toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun rpcInitAndSettingsReadDoNotBlockBehindSlowConfigApply() = runBlocking(Dispatchers.Default) {
        val applyStarted = CompletableDeferred<Unit>()
        val releaseApply = CompletableDeferred<Unit>()

        val transport = FakeTransport { fake, req, _ ->
            val id = req["id"]?.jsonPrimitive?.content ?: return@FakeTransport
            when (req["method"]?.jsonPrimitive?.content) {
                "core.hello" -> fake.emit(
                    """{"id":$id,"result":{"protocol":1,"server":{"implementation":"concord","version":"1.2.3","build":"test"}}}""",
                )
                "core.init" -> fake.emit("""{"id":$id,"result":{}}""")
                "config.apply" -> {
                    applyStarted.complete(Unit)
                    launch {
                        releaseApply.await()
                        fake.emit("""{"id":$id,"result":{"warnings":[]}}""")
                    }
                }
            }
        }

        val coordinator = CoreLifecycleCoordinator(
            transport = transport,
            homeDirProvider = { "/tmp/concord-test" },
            sdkIntProvider = { 34 },
        )

        try {
            // Simulate cold-start ensureConfigRunning() stuck in a 90s GeoIP config.apply download.
            val applyJob = async {
                coordinator.applyMutex.withLock {
                    coordinator.ensureReadyUnderApplyLock(
                        requireConfig = true,
                        applyStartupConfig = { client ->
                            client.call("config.apply", JsonObject(emptyMap()))
                            coordinator.configRunning = true
                        },
                    )
                }
            }

            applyStarted.await()
            assertTrue("applyMutex should be held during slow config.apply", coordinator.isApplying())
            assertFalse("configRunning should still be false while config.apply is in flight", coordinator.configRunning)

            // Equivalent to CoreRuntime.getSettingsState(): must NOT block on applyMutex!
            val readStartNs = System.nanoTime()
            val rpcClient = coordinator.ensureRpcInitialized()
            val server = coordinator.helloInfo?.get("server")?.jsonObject
            val elapsedMs = (System.nanoTime() - readStartNs) / 1_000_000.0

            assertNotNull(rpcClient)
            assertEquals("1.2.3", server?.get("version")?.jsonPrimitive?.content)
            assertEquals("concord", server?.get("implementation")?.jsonPrimitive?.content)
            assertTrue(
                "Expected settings/RPC init read to bypass slow config.apply (<250ms), took %.2fms".format(elapsedMs),
                elapsedMs < 250.0,
            )

            // Release the simulated slow GeoIP download and verify configRunning transitions + fast path works.
            releaseApply.complete(Unit)
            applyJob.await()

            assertFalse(coordinator.isApplying())
            assertTrue(coordinator.configRunning)
            assertSame(rpcClient, coordinator.readyClientFastOrNull())
        } finally {
            coordinator.closeForTest()
        }
    }

    @Test
    fun proxyWatchCacheMergesSnapshotDeltasAndOptimisticSelection() {
        val cache = ProxyWatchCache()
        assertNull(cache.snapshotOrNull())

        val snapshot = buildJsonObject {
            put("order", buildJsonArray { add(JsonPrimitive("PROXY")); add(JsonPrimitive("Auto")) })
            put(
                "groups",
                buildJsonArray {
                    add(buildJsonObject { put("name", "PROXY"); put("type", "select"); put("now", "HK-1") })
                    add(buildJsonObject { put("name", "Auto"); put("type", "url-test"); put("now", "JP-1") })
                },
            )
            put(
                "nodes",
                buildJsonArray {
                    add(buildJsonObject { put("name", "HK-1"); put("type", "vless") })
                    add(buildJsonObject { put("name", "JP-1"); put("type", "trojan") })
                },
            )
        }
        assertTrue(cache.applySnapshot(snapshot))

        val delta = buildJsonObject {
            put(
                "groups",
                buildJsonArray {
                    add(buildJsonObject { put("name", "Auto"); put("type", "url-test"); put("now", "SG-1") })
                },
            )
            put(
                "nodes",
                buildJsonArray {
                    add(buildJsonObject { put("name", "SG-1"); put("type", "ss") })
                },
            )
            put("removed", buildJsonArray { add(JsonPrimitive("JP-1")) })
        }
        assertTrue(cache.applyDelta(delta))

        cache.updateGroupSelection("PROXY", "SG-1")
        val merged = checkNotNull(cache.snapshotOrNull())
        val groups = merged["groups"]!!.jsonArray.associateBy { it.jsonObject["name"]!!.jsonPrimitive.content }
        val nodes = merged["nodes"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()

        assertEquals("SG-1", groups["PROXY"]!!.jsonObject["now"]!!.jsonPrimitive.content)
        assertEquals("SG-1", groups["Auto"]!!.jsonObject["now"]!!.jsonPrimitive.content)
        assertEquals(setOf("HK-1", "SG-1"), nodes)

        cache.clear()
        assertNull(cache.snapshotOrNull())
    }

    @Test
    fun mitmTrustCheckerCachesByFingerprintAndHonorsForceRefresh() = runBlocking(Dispatchers.Default) {
        MitmTrustChecker.clearCache()
        val currentFp = AtomicReference("fp-ca-v1")
        val issueCount = AtomicInteger(0)
        val verifyCount = AtomicInteger(0)

        val transport = FakeTransport { fake, req, _ ->
            val id = req["id"]?.jsonPrimitive?.content ?: return@FakeTransport
            when (req["method"]?.jsonPrimitive?.content) {
                "core.hello" -> fake.emit("""{"id":$id,"result":{"protocol":1}}""")
                "mitm.certificate" -> fake.emit(
                    """{"id":$id,"result":{"certificate":{"pem":"CA-PEM","fingerprint":"${currentFp.get()}","subject":"CN=Concord"}}}""",
                )
                "mitm.issueCertificate" -> {
                    issueCount.incrementAndGet()
                    fake.emit("""{"id":$id,"result":{"pem":"LEAF-PEM"}}""")
                }
            }
        }
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        try {
            client.openAndHello()
            val verifier: (String) -> Boolean = {
                verifyCount.incrementAndGet()
                true
            }

            // 1. Cold probe populates cache
            val first = MitmTrustChecker.probe(client, forceRefresh = false, verifyLeaf = verifier)
            assertTrue(first.trusted)
            assertEquals("fp-ca-v1", first.fingerprint)
            assertEquals(1, issueCount.get())
            assertEquals(1, verifyCount.get())

            // 2. Repeated probe with same fingerprint hits cache (zero issueCertificate / AndroidCAStore scan)
            val second = MitmTrustChecker.probe(client, forceRefresh = false, verifyLeaf = verifier)
            assertTrue(second.trusted)
            assertEquals(1, issueCount.get())
            assertEquals(1, verifyCount.get())

            // 3. Explicit forceRefresh re-probes trust store
            val forced = MitmTrustChecker.probe(client, forceRefresh = true, verifyLeaf = verifier)
            assertTrue(forced.trusted)
            assertEquals(2, issueCount.get())
            assertEquals(2, verifyCount.get())

            // 4. CA fingerprint rotation automatically invalidates cache
            currentFp.set("fp-ca-v2")
            val rotated = MitmTrustChecker.probe(client, forceRefresh = false, verifyLeaf = verifier)
            assertTrue(rotated.trusted)
            assertEquals("fp-ca-v2", rotated.fingerprint)
            assertEquals(3, issueCount.get())
            assertEquals(3, verifyCount.get())
        } finally {
            MitmTrustChecker.clearCache()
            client.close()
        }
    }

    @Test
    fun memoryPressureDeduplicatorOnlyEmitsOnTransitions() {
        val dedup = PressureLevelDeduplicator(MemoryPressureMonitor.NONE)
        assertFalse(dedup.shouldReport(MemoryPressureMonitor.NONE))
        assertFalse(dedup.shouldReport(MemoryPressureMonitor.NONE))
        assertTrue(dedup.shouldReport(MemoryPressureMonitor.NO_SCRIPTS))
        assertFalse(dedup.shouldReport(MemoryPressureMonitor.NO_SCRIPTS))
        assertTrue(dedup.shouldReport(MemoryPressureMonitor.NO_BODIES))
        assertFalse(dedup.shouldReport(MemoryPressureMonitor.NO_BODIES))
        assertTrue(dedup.shouldReport(MemoryPressureMonitor.RELAY))
        assertFalse(dedup.shouldReport(MemoryPressureMonitor.RELAY))
        // Clamping out-of-range values
        assertFalse(dedup.shouldReport(99))
        assertTrue(dedup.shouldReport(MemoryPressureMonitor.NONE))
        assertFalse(dedup.shouldReport(-5))

        dedup.reset(MemoryPressureMonitor.NONE)
        assertEquals(MemoryPressureMonitor.NONE, dedup.current())
    }

    @Test
    fun jsonRpcClientReusesPreEncodedCreditBytesWithExactWireEquivalence() = runBlocking(Dispatchers.Default) {
        val expected = """{"method":"$/credit","params":{"sub":7,"n":1}}""".toByteArray(Charsets.UTF_8)
        assertArrayEquals(expected, JsonRpcClient.buildCreditFrameBytes(JsonPrimitive(7), 1))

        val transport = FakeTransport { fake, req, _ ->
            val id = req["id"]?.jsonPrimitive?.content ?: return@FakeTransport
            when (req["method"]?.jsonPrimitive?.content) {
                "core.hello" -> fake.emit("""{"id":$id,"result":{"protocol":1}}""")
                "connection.watch" -> fake.emit("""{"id":$id,"result":{"sub":7,"snapshot":{"connections":[]}}}""")
            }
        }
        val client = JsonRpcClient(transport, dispatcher = Dispatchers.Default)
        try {
            client.openAndHello()
            val received = AtomicInteger(0)
            client.subscribe(
                method = "connection.watch",
                onEvents = { _, _ -> received.incrementAndGet() },
            )

            repeat(10) { seq ->
                transport.emit("""{"method":"$/event","params":{"sub":7,"seq":${seq + 1},"data":[{"opened":[]}]}}""")
            }

            val deadline = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < deadline &&
                transport.sentFrames.count { it["method"]?.jsonPrimitive?.content == "$/credit" } < 10
            ) {
                delay(10L)
            }

            val creditRawArrays = transport.sentRawFrames.filter { bytes ->
                bytes.toString(Charsets.UTF_8).contains("\"$/credit\"")
            }
            assertEquals(10, creditRawArrays.size)
            val first = creditRawArrays.first()
            assertArrayEquals(expected, first)
            // Every $/credit batch reuses the exact same pre-encoded ByteArray instance (zero allocations).
            for (arr in creditRawArrays) {
                assertSame(first, arr)
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun sha256HexMatchesStandardVectors() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            CoreRuntime.sha256Hex(ByteArray(0)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            CoreRuntime.sha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
    }
}
