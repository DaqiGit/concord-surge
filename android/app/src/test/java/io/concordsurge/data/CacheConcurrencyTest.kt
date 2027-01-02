package io.concordsurge.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class CacheConcurrencyTest {

    @Test
    fun inFlightCoalescerDeduplicatesTenConcurrentLoadsIntoSingleExecution() = runTest {
        val coalescer = InFlightCoalescer<String, String>()
        val cache = ByteLruCache<String, String>(maxBytes = 1024 * 1024) { it.length }
        val loadCount = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()

        val jobs = List(10) {
            async {
                coalescer.getOrLoad(
                    key = "com.example.chat",
                    fastPath = { cache.get("com.example.chat") },
                    load = {
                        loadCount.incrementAndGet()
                        gate.await()
                        val value = "Chat App"
                        cache.put("com.example.chat", value)
                        value
                    },
                )
            }
        }

        // Advance all 10 coroutines until Job 0 suspends on gate and Jobs 1..9 suspend on in-flight deferred.
        runCurrent()
        assertEquals(1, loadCount.get())

        gate.complete(Unit)
        val results = jobs.awaitAll()

        assertEquals(1, loadCount.get())
        assertTrue(results.all { it == "Chat App" })
        assertEquals("Chat App", cache.get("com.example.chat"))
    }

    @Test
    fun inFlightCoalescerHandlesMultiThreadedContentionSafely() = runBlocking(Dispatchers.Default) {
        val coalescer = InFlightCoalescer<String, String>()
        val cache = ByteLruCache<String, String>(maxBytes = 1024 * 1024) { it.length }
        val loadCount = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()

        val jobs = List(10) {
            async {
                coalescer.getOrLoad(
                    key = "com.example.mt",
                    fastPath = { cache.get("com.example.mt") },
                    load = {
                        loadCount.incrementAndGet()
                        started.complete(Unit)
                        gate.await()
                        val value = "MT App"
                        cache.put("com.example.mt", value)
                        value
                    },
                )
            }
        }

        started.await()
        gate.complete(Unit)
        val results = jobs.awaitAll()

        assertEquals(1, loadCount.get())
        assertTrue(results.all { it == "MT App" })
    }

    @Test
    fun inFlightCoalescerPromotesLiveWaiterWhenLeaderIsCancelled() = runTest {
        val coalescer = InFlightCoalescer<String, String>()
        val attempt = AtomicInteger(0)
        val firstGate = CompletableDeferred<Unit>()

        val leader = launch {
            coalescer.getOrLoad(
                key = "com.example.video",
                fastPath = { null },
                load = {
                    val n = attempt.incrementAndGet()
                    if (n == 1) firstGate.await()
                    "Video-$n"
                },
            )
        }
        runCurrent()
        assertEquals(1, attempt.get())

        val waiter = async {
            coalescer.getOrLoad(
                key = "com.example.video",
                fastPath = { null },
                load = {
                    val n = attempt.incrementAndGet()
                    "Video-$n"
                },
            )
        }
        runCurrent()
        // Waiter is now definitely suspended on leader's deferred.
        assertEquals(1, attempt.get())

        leader.cancelAndJoin()
        val result = waiter.await()

        assertEquals("Video-2", result)
        assertEquals(2, attempt.get())
    }

    @Test
    fun inFlightCoalescerPropagatesNullResultWithoutLooping() = runTest {
        val coalescer = InFlightCoalescer<String, String>()
        val loadCount = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()

        val jobs = List(5) {
            async {
                coalescer.getOrLoad(
                    key = "https://example.invalid/icon.png",
                    fastPath = { null },
                    load = {
                        loadCount.incrementAndGet()
                        gate.await()
                        null
                    },
                )
            }
        }

        runCurrent()
        assertEquals(1, loadCount.get())

        gate.complete(Unit)
        val results = jobs.awaitAll()

        assertEquals(1, loadCount.get())
        assertTrue(results.all { it == null })
    }

    @Test
    fun byteLruCacheEnforcesByteBudgetRecencyAndBackgroundTrim() {
        val bytesPerItem = 100 * 1024
        val cache = ByteLruCache<String, ByteArray>(maxBytes = 2 * 1024 * 1024) { it.size }

        // Insert 25 items of 100 KB -> max 20 items (2000 KB <= 2048 KB).
        for (i in 0 until 25) {
            cache.put("pkg.$i", ByteArray(bytesPerItem))
        }
        assertTrue("byteSize=${cache.byteSize}", cache.byteSize <= 2 * 1024 * 1024)
        assertEquals(20, cache.entryCount)
        assertNull(cache.get("pkg.0"))
        assertNull(cache.get("pkg.4"))
        assertNotNull(cache.get("pkg.5"))

        // Touching pkg.5 promotes it to most-recently-used so pkg.6 is evicted first on trim.
        cache.trimToBytes(512 * 1024)
        assertTrue("trimmed byteSize=${cache.byteSize}", cache.byteSize <= 512 * 1024)
        assertEquals(5, cache.entryCount)
        assertNotNull(cache.get("pkg.5"))
        assertNull(cache.get("pkg.6"))
        assertNotNull(cache.get("pkg.24"))

        cache.evictAll()
        assertEquals(0, cache.entryCount)
        assertEquals(0, cache.byteSize)
    }

    @Test
    fun canonicalAliasByteCacheStoresOneSlotPerIconAndSupportsGranularInvalidation() {
        val iconBytes = 32 * 1024
        val cache = CanonicalAliasByteCache<ByteArray>(
            maxBytes = 4 * 1024 * 1024,
            maxEntries = 48,
            sizeOfValue = { it.size },
        )

        // Register 48 unique icons, each with 2 aliases (path + url); all 48 must fit without 3x eviction!
        for (i in 0 until 48) {
            val canonical = "file:/icons/$i.png:100:$iconBytes"
            cache.put(
                canonicalKey = canonical,
                aliasKeys = listOf("path:/icons/$i.png", "url:https://cdn.example/$i.png"),
                value = ByteArray(iconBytes) { i.toByte() },
            )
        }

        assertEquals(48, cache.entryCount)
        assertEquals(48 * iconBytes, cache.byteSize)
        assertNotNull(cache.getByAlias("path:/icons/0.png"))
        assertNotNull(cache.getByAlias("url:https://cdn.example/0.png"))
        assertNotNull(cache.getByAlias("path:/icons/47.png"))

        // Invalidating icon 10 removes both its aliases & canonical entry while keeping all 47 others.
        cache.invalidateAliases(listOf("path:/icons/10.png", "url:https://cdn.example/10.png"))
        assertEquals(47, cache.entryCount)
        assertNull(cache.getByAlias("path:/icons/10.png"))
        assertNull(cache.getByAlias("url:https://cdn.example/10.png"))
        assertNotNull(cache.getByAlias("path:/icons/11.png"))

        // Trimming to 16 entries retains 16 unique icons (not 5!) and drops stale aliases.
        cache.trimToEntries(16)
        assertEquals(16, cache.entryCount)
        assertEquals(16 * iconBytes, cache.byteSize)
        assertNotNull(cache.getByAlias("url:https://cdn.example/47.png"))
        assertNull(cache.getByAlias("url:https://cdn.example/1.png"))
    }
}
