package app.zorik.player.data.icons

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IconResolutionConcurrencyTest {
    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Before fun resetFixture() {
        application.getSharedPreferences("custom_icon_sources", Application.MODE_PRIVATE).edit().clear().commit()
        application.getSharedPreferences("zorik_icon_failures", Application.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun simultaneousRowsAndPrefetchRequestTheSameIconOnlyOnce() = resolveDuplicates(200)

    @Test fun simultaneousMissesDoNotRepeatTheSameFailingRequest() = resolveDuplicates(503)

    @Test fun cancelledWaiterDoesNotCancelTheOwnersHttpRequest() = runBlocking {
        InMemoryIconOrigin().use { origin ->
            val repository = repository(origin)
            val owner = async(start = CoroutineStart.UNDISPATCHED) { repository.resolveIconFile("shared") }
            assertTrue(origin.firstStarted.await(5, TimeUnit.SECONDS))
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { repository.resolveIconFile("shared") }
            waiter.cancelAndJoin()
            origin.releaseFirst.countDown()
            assertNotNull(owner.await())
            assertNotNull(repository.resolveIconFile("shared"))
            assertEquals(1, origin.requests.get())
        }
    }

    @Test fun cancelledOwnerLetsAnActiveWaiterRetryWithoutANegativeCacheEntry() = runBlocking {
        repeat(64) { attempt ->
            resetFixture()
            val channelId = "cancel-owner-$attempt"
            InMemoryIconOrigin(holdDuplicates = false).use { origin ->
                val repository = repository(origin)
                val owner = async(start = CoroutineStart.UNDISPATCHED) { repository.resolveIconFile(channelId) }
                assertTrue(origin.firstStarted.await(5, TimeUnit.SECONDS))
                val waiter = async(start = CoroutineStart.UNDISPATCHED) { repository.resolveIconFile(channelId) }
                owner.cancelAndJoin()
                assertNotNull(
                    "cancelled owner must not cache a failure; attempt=$attempt, requests=${origin.requests.get()}",
                    waiter.await(),
                )
                assertEquals(2, origin.requests.get())
            }
        }
    }

    @Test fun unrelatedChannelDoesNotWaitForTheSlowIcon() = runBlocking {
        InMemoryIconOrigin().use { origin ->
            val repository = repository(origin)
            val slow = async(start = CoroutineStart.UNDISPATCHED) { repository.resolveIconFile("slow") }
            assertTrue(origin.firstStarted.await(5, TimeUnit.SECONDS))
            assertNotNull(repository.resolveIconFile("other"))
            assertEquals(1L, origin.releaseFirst.count)
            origin.releaseFirst.countDown()
            assertNotNull(slow.await())
            assertEquals(2, origin.requests.get())
        }
    }

    @Test fun obsoleteTransientFailureCannotReblockASuccessfulRetryAfterDiskEviction() =
        staleFailureAfterRetry(503)

    @Test fun obsoletePermanentFailureCannotReblockASuccessfulRetryAfterDiskEviction() =
        staleFailureAfterRetry(404)

    private fun repository(origin: InMemoryIconOrigin): IconRepository =
        IconRepository(application, httpClient = origin.client).apply { addCustomIconSource(origin.base) }

    private fun resolveDuplicates(code: Int) = runBlocking {
        InMemoryIconOrigin(code).use { origin ->
            val repository = repository(origin)
            val owner = async(start = CoroutineStart.UNDISPATCHED) { repository.resolveIconFile("shared") }
            assertTrue(origin.firstStarted.await(5, TimeUnit.SECONDS))
            // Each undispatched caller reaches the suspended resolve before any response is released.
            val waiters = List(7) {
                async(start = CoroutineStart.UNDISPATCHED) { repository.resolveIconFile("shared") }
            }
            // Signal-based observation window, not a sleep: an uncached duplicate exposes itself here.
            origin.secondStarted.await(500, TimeUnit.MILLISECONDS)
            origin.releaseFirst.countDown()
            val results = (listOf(owner) + waiters).awaitAll()
            if (code == 200) results.forEach { assertNotNull(it) } else results.forEach { assertNull(it) }
            assertEquals("one generation must request a shared channel logo once", 1, origin.requests.get())
        }
    }

    private fun staleFailureAfterRetry(oldCode: Int) = runBlocking {
        InMemoryIconOrigin(oldCode, holdDuplicates = false).use { origin ->
            val repository = repository(origin)
            val old = async(start = CoroutineStart.UNDISPATCHED) { repository.resolveIconFile("generation") }
            assertTrue(origin.firstStarted.await(5, TimeUnit.SECONDS))
            repository.retryTransientFailures()
            val fresh = repository.resolveIconFile("generation")
            assertNotNull("retry must finish independently of the obsolete HTTP request", fresh)
            origin.releaseFirst.countDown()
            assertNull(old.await())
            // Models an ordinary later LRU eviction: the memory cache is retired after removing its file.
            assertTrue(checkNotNull(fresh).delete())
            repository.invalidateMemoryCache()
            assertNotNull("a stale failure must not blacklist a URL already fetched successfully",
                repository.resolveIconFile("generation"))
            assertEquals(3, origin.requests.get())
        }
    }
}

/**
 * The icon origin every test here talks to, answered in memory by an interceptor: only the first
 * response (or shared duplicates) waits for an explicit release.
 *
 * These tests are about which generation may record a failure, which callers share a request and
 * whose cancellation reaches the HTTP call, not about sockets. Over a loopback socket, in the one
 * JVM the whole unit suite shares, an exchange on Windows now and then stalled until its 15 s read
 * timeout: 1 to 4 in 1000 attempts for the generation tests (#61), and for the cancelled-owner test
 * even with one request per host (#56), which still failed a local gate with "attempt=40,
 * requests=1". The repository then correctly remembered a current-generation IO failure, and the
 * assertions reported it as the bug they guard against.
 *
 * A held response gives up as soon as its call is cancelled, with the IOException OkHttp itself
 * reports for a cancelled call. That is all the cancellation tests need of a real exchange: the
 * owner's [okhttp3.Call.cancel] ends its request, and nothing else does.
 */
private class InMemoryIconOrigin(private val firstCode: Int = 200,
    private val holdDuplicates: Boolean = true) : AutoCloseable {
    /**
     * Only ever a key for the custom-source policy and the candidate URLs: never connected to. Each
     * origin gets its own port, as a listening socket would, so no cached file or failure of an
     * earlier origin can answer for this one.
     */
    val base = "http://127.0.0.1:${NEXT_IN_MEMORY_PORT.getAndIncrement()}"
    val requests = AtomicInteger()
    val firstStarted = CountDownLatch(1)
    val secondStarted = CountDownLatch(1)
    val releaseFirst = CountDownLatch(1)
    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain -> respond(chain) }.build()

    private fun respond(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val number = requests.incrementAndGet()
        if (number == 1) firstStarted.countDown() else secondStarted.countDown()
        val held = number == 1 || (holdDuplicates && request.url.encodedPath.endsWith("/shared.png"))
        if (held) awaitRelease(chain.call())
        val code = if (held) firstCode else 200
        val body = if (code == 200) PNG_BYTES else "fixture failure".toByteArray()
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .body(body.toResponseBody()).build()
    }

    private fun awaitRelease(call: Call) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(HOLD_SECONDS)
        while (!releaseFirst.await(CANCEL_POLL_MILLIS, TimeUnit.MILLISECONDS)) {
            if (call.isCanceled()) throw IOException("Canceled")
            check(System.nanoTime() < deadline) { "A held icon response was never released" }
        }
    }

    override fun close() {
        releaseFirst.countDown()
        client.dispatcher.executorService.shutdown()
    }

    private companion object {
        const val HOLD_SECONDS = 10L
        const val CANCEL_POLL_MILLIS = 5L
    }
}

private val NEXT_IN_MEMORY_PORT = AtomicInteger(20_000)

private val PNG_BYTES = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(64)
