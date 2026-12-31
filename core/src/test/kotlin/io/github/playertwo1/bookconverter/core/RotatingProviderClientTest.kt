package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import io.github.playertwo1.bookconverter.core.provider.RotatingProviderClient
import io.github.playertwo1.bookconverter.core.provider.SamplingConfig
import io.github.playertwo1.bookconverter.core.provider.Translation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class RotatingProviderClientTest {

    private class StubClient(
        private val onListModels: () -> List<String> = { listOf("model-1") },
        private val onTranslate: (String, String, String, String?) -> Translation = { model, _, text, _ ->
            Translation(text = "ok:$text", model = model, inputTokens = 10L, outputTokens = 10L)
        },
    ) : ProviderClient {
        val listModelsCalls = AtomicInteger(0)
        val translateCalls = AtomicInteger(0)

        override fun listModels(): List<String> {
            listModelsCalls.incrementAndGet()
            return onListModels()
        }

        override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
            translateCalls.incrementAndGet()
            return onTranslate(model, system, text, effort)
        }
    }

    @Test
    fun failsOverOnInvalidKeyAndSkipsInvalidKeyOnSubsequentCalls() {
        val badKey = StubClient(
            onTranslate = { _, _, _, _ -> throw ProviderError(401, "Invalid API key", ErrorKind.INVALID_KEY) },
            onListModels = { throw ProviderError(401, "Invalid API key", ErrorKind.INVALID_KEY) },
        )
        val goodKey = StubClient(
            onListModels = { listOf("gpt-4o", "gpt-4o-mini") },
            onTranslate = { model, _, text, _ -> Translation("good:$text", model, 5L, 5L) },
        )

        val rotating = RotatingProviderClient(listOf(badKey, goodKey))

        val first = rotating.translate("gpt-4o", "sys", "hello", null)
        assertEquals("good:hello", first.text)
        assertEquals(1, badKey.translateCalls.get())
        assertEquals(1, goodKey.translateCalls.get())

        // Subsequent translate and listModels calls go directly to goodKey without touching badKey again.
        val second = rotating.translate("gpt-4o", "sys", "world", null)
        assertEquals("good:world", second.text)
        assertEquals(listOf("gpt-4o", "gpt-4o-mini"), rotating.listModels())
        assertEquals(1, badKey.translateCalls.get())
        assertEquals(0, badKey.listModelsCalls.get())
        assertEquals(2, goodKey.translateCalls.get())
        assertEquals(1, goodKey.listModelsCalls.get())
    }

    @Test
    fun failsOverOnRateLimitAndReusesKeyAfterCooldownExpires() {
        val clock = AtomicLong(1_000L)
        val failKey0 = AtomicInteger(1)
        val failKey1 = AtomicInteger(0)

        val key0 = StubClient(
            onTranslate = { model, _, text, _ ->
                if (failKey0.get() > 0) {
                    throw ProviderError(429, "Rate limit on key 0", ErrorKind.RATE_LIMIT)
                }
                Translation("k0:$text", model, 1L, 1L)
            },
        )
        val key1 = StubClient(
            onTranslate = { model, _, text, _ ->
                if (failKey1.get() > 0) {
                    throw ProviderError(429, "Rate limit on key 1", ErrorKind.RATE_LIMIT)
                }
                Translation("k1:$text", model, 1L, 1L)
            },
        )

        val rotating = RotatingProviderClient(
            delegates = listOf(key0, key1),
            rateLimitCooldownMs = 30_000L,
            nowMs = { clock.get() },
        )

        // Key 0 hits 429 -> rotates to key 1 immediately.
        assertEquals("k1:first", rotating.translate("m", "s", "first", null).text)
        assertEquals(1, key0.translateCalls.get())
        assertEquals(1, key1.translateCalls.get())

        // While key 0 is in cooldown, calls stick to key 1.
        clock.addAndGet(10_000L)
        assertEquals("k1:second", rotating.translate("m", "s", "second", null).text)
        assertEquals(1, key0.translateCalls.get())
        assertEquals(2, key1.translateCalls.get())

        // Advance past key 0 cooldown; now key 1 hits 429 and key 0 recovers.
        clock.addAndGet(25_000L)
        failKey0.set(0)
        failKey1.set(1)
        assertEquals("k0:third", rotating.translate("m", "s", "third", null).text)
        assertEquals(2, key0.translateCalls.get())
        assertEquals(3, key1.translateCalls.get())
    }

    @Test
    fun stopsAfterTryingEachKeyOnceWhenAllKeysAreInvalid() {
        val key0 = StubClient(
            onTranslate = { _, _, _, _ -> throw ProviderError(401, "Bad key 0", ErrorKind.INVALID_KEY) },
        )
        val key1 = StubClient(
            onTranslate = { _, _, _, _ -> throw ProviderError(403, "Bad key 1", ErrorKind.INVALID_KEY) },
        )
        val rotating = RotatingProviderClient(listOf(key0, key1))

        val error = assertThrows(ProviderError::class.java) {
            rotating.translate("m", "s", "text", null)
        }
        assertEquals(ErrorKind.INVALID_KEY, error.kind)
        assertEquals("Bad key 1", error.message)
        assertEquals(1, key0.translateCalls.get())
        assertEquals(1, key1.translateCalls.get())

        // Subsequent call fails immediately without hitting any delegate again.
        val secondError = assertThrows(ProviderError::class.java) {
            rotating.translate("m", "s", "text-2", null)
        }
        assertEquals(ErrorKind.INVALID_KEY, secondError.kind)
        assertEquals(1, key0.translateCalls.get())
        assertEquals(1, key1.translateCalls.get())
    }

    @Test
    fun throwsRateLimitImmediatelyWhenAllKeysAreInCooldown() {
        val clock = AtomicLong(5_000L)
        val key0 = StubClient(
            onTranslate = { _, _, _, _ -> throw ProviderError(429, "Quota 0", ErrorKind.RATE_LIMIT) },
        )
        val key1 = StubClient(
            onTranslate = { _, _, _, _ -> throw ProviderError(429, "Quota 1", ErrorKind.RATE_LIMIT) },
        )
        val rotating = RotatingProviderClient(
            delegates = listOf(key0, key1),
            rateLimitCooldownMs = 60_000L,
            nowMs = { clock.get() },
        )

        val firstError = assertThrows(ProviderError::class.java) {
            rotating.translate("m", "s", "a", null)
        }
        assertEquals(ErrorKind.RATE_LIMIT, firstError.kind)
        assertEquals(1, key0.translateCalls.get())
        assertEquals(1, key1.translateCalls.get())

        // Still inside cooldown: throws RATE_LIMIT immediately without calling either delegate.
        clock.addAndGet(5_000L)
        val immediateError = assertThrows(ProviderError::class.java) {
            rotating.translate("m", "s", "b", null)
        }
        assertEquals(ErrorKind.RATE_LIMIT, immediateError.kind)
        assertEquals(1, key0.translateCalls.get())
        assertEquals(1, key1.translateCalls.get())
    }

    @Test
    fun nonKeyErrorsPropagateImmediatelyWithoutRotating() {
        val key0 = StubClient(
            onTranslate = { _, _, _, _ -> throw ProviderError(503, "Service down", ErrorKind.SERVER) },
        )
        val key1 = StubClient()
        val rotating = RotatingProviderClient(listOf(key0, key1))

        val error = assertThrows(ProviderError::class.java) {
            rotating.translate("m", "s", "hello", null)
        }
        assertEquals(ErrorKind.SERVER, error.kind)
        assertEquals(1, key0.translateCalls.get())
        assertEquals(0, key1.translateCalls.get())
    }

    @Test
    fun concurrentWorkersFailOverWithoutHoldingLockDuringNetworkIo() {
        val workerCount = 6
        val startGate = CountDownLatch(1)
        val enteredHealthy = CountDownLatch(workerCount)
        val releaseHealthy = CountDownLatch(1)

        val failingKey = StubClient(
            onTranslate = { _, _, _, _ ->
                throw ProviderError(429, "Too many requests", ErrorKind.RATE_LIMIT)
            },
        )
        val healthyKey = StubClient(
            onTranslate = { model, _, text, _ ->
                enteredHealthy.countDown()
                // If RotatingProviderClient held its lock during I/O, this latch would deadlock.
                assertTrue("Concurrent calls must overlap on healthy delegate", releaseHealthy.await(5, TimeUnit.SECONDS))
                Translation("ok:$text", model, 2L, 2L)
            },
        )
        val rotating = RotatingProviderClient(listOf(failingKey, healthyKey))

        val pool = Executors.newFixedThreadPool(workerCount)
        try {
            val futures = (0 until workerCount).map { idx ->
                pool.submit(
                    Callable {
                        assertTrue(startGate.await(5, TimeUnit.SECONDS))
                        rotating.translate("m", "s", "chunk-$idx", null).text
                    },
                )
            }
            startGate.countDown()
            assertTrue("All workers should reach healthy delegate concurrently", enteredHealthy.await(5, TimeUnit.SECONDS))
            releaseHealthy.countDown()

            val results = futures.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals((0 until workerCount).map { "ok:chunk-$it" }, results)
            assertEquals(workerCount, healthyKey.translateCalls.get())
        } finally {
            releaseHealthy.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun forwardsSamplingConfigAcrossFailover() {
        val seen = mutableListOf<Pair<String, SamplingConfig>>()
        val first = object : ProviderClient {
            override fun listModels(): List<String> = emptyList()
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                seen += "first" to sampling
                throw ProviderError(429, "rate limit", ErrorKind.RATE_LIMIT)
            }
        }
        val second = object : ProviderClient {
            override fun listModels(): List<String> = emptyList()
            override fun translate(model: String, system: String, text: String, effort: String?, sampling: SamplingConfig): Translation {
                seen += "second" to sampling
                return Translation("ok:$text", model, 1L, 1L)
            }
        }
        val sampling = SamplingConfig(temperature = 0.65, topP = 0.85)
        val rotating = RotatingProviderClient(listOf(first, second))
        assertEquals("ok:hello", rotating.translate("m", "s", "hello", null, sampling).text)
        assertEquals(listOf("first" to sampling, "second" to sampling), seen)
    }
}
