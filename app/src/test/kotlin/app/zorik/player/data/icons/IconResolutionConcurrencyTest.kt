package app.zorik.player.data.icons

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.core.net.AppHttp
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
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
        HeldIconOrigin().use { origin ->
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
            HeldIconOrigin(holdDuplicates = false).use { origin ->
                val repository = repository(origin, oneRequestPerHostClient())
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

    private fun repository(origin: HeldIconOrigin, httpClient: OkHttpClient? = null): IconRepository =
        (httpClient?.let { IconRepository(application, httpClient = it) } ?: IconRepository(application)).apply {
            addCustomIconSource(origin.base)
        }

    private fun repository(origin: InMemoryIconOrigin): IconRepository =
        IconRepository(application, httpClient = origin.client).apply { addCustomIconSource(origin.base) }

    /**
     * The waiter's request may start only once OkHttp has finished the cancelled owner's call, not
     * merely once the owner's coroutine has returned. The coroutine completes as soon as it is
     * cancelled, while OkHttp's own thread is still unwinding its read of the socket that
     * [okhttp3.Call.cancel] just closed. On Windows the JDK frees a socket's handle at once, even
     * with another thread still blocked on it, and the waiter's new sockets in this same process
     * often get the freed handle number. Under load the waiter's exchange then sometimes stalled
     * until its 15 s read timeout: a real IO failure, correctly remembered, which the assertion
     * reported as a cached failure about once in two thousand attempts. One request per host is
     * also how a single-connection IPTV origin behaves.
     */
    private fun oneRequestPerHostClient(): OkHttpClient = AppHttp.client(
        connectTimeoutSeconds = 10,
        readTimeoutSeconds = 15,
    ).newBuilder().dispatcher(Dispatcher().apply { maxRequestsPerHost = 1 }).build()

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
 * The icon origin the generation and sharing tests talk to, answered in memory by an interceptor:
 * only the first response (or shared duplicates) waits for an explicit release.
 *
 * These tests are about which generation may record a failure and which callers share a request,
 * not about sockets. Over a loopback socket, in the one JVM the whole unit suite shares, an
 * exchange on Windows now and then stalled until its 15 s read timeout although the origin had
 * already written the full response on that very connection: 1 to 4 in 1000 attempts, never in
 * a JVM running this class alone. The repository then correctly remembered a current-generation
 * IO failure, and the stale-failure test reported it as an obsolete 404 or 503 blacklisting the
 * URL. Nothing here dials a socket, so the interceptor's own client keeps its own dispatcher.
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
    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain -> respond(chain.request()) }.build()

    private fun respond(request: Request): Response {
        val number = requests.incrementAndGet()
        if (number == 1) firstStarted.countDown() else secondStarted.countDown()
        val held = number == 1 || (holdDuplicates && request.url.encodedPath.endsWith("/shared.png"))
        if (held) check(releaseFirst.await(10, TimeUnit.SECONDS))
        val code = if (held) firstCode else 200
        val body = if (code == 200) PNG_BYTES else "fixture failure".toByteArray()
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .body(body.toResponseBody()).build()
    }

    override fun close() {
        releaseFirst.countDown()
        client.dispatcher.executorService.shutdown()
    }
}

private val NEXT_IN_MEMORY_PORT = AtomicInteger(20_000)

private val PNG_BYTES = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(64)

/**
 * Bounded loopback origin for the cancellation tests, which need a real exchange to cancel: only
 * the first response (or shared duplicates) waits for an explicit release.
 */
private class HeldIconOrigin(private val firstCode: String = "200 OK",
    private val holdDuplicates: Boolean = true) : AutoCloseable {
    private val listener = ServerSocket(0)
    private val workers = Executors.newCachedThreadPool()
    val base = "http://127.0.0.1:${listener.localPort}"
    val requests = AtomicInteger()
    val firstStarted = CountDownLatch(1)
    val secondStarted = CountDownLatch(1)
    val releaseFirst = CountDownLatch(1)

    init {
        workers.execute {
            while (!listener.isClosed) {
                try {
                    val client = listener.accept()
                    workers.execute { serve(client) }
                } catch (_: IOException) { return@execute }
            }
        }
    }

    private fun serve(client: Socket) {
        try {
            client.use { socket ->
                socket.soTimeout = 5_000
                val reader = socket.getInputStream().bufferedReader()
                val line = reader.readLine()
                while (!reader.readLine().isNullOrEmpty()) { /* consume headers */ }
                val number = requests.incrementAndGet()
                if (number == 1) firstStarted.countDown() else secondStarted.countDown()
                val sharedDuplicate = holdDuplicates && line.contains("/shared.png")
                if (number == 1 || sharedDuplicate) check(releaseFirst.await(10, TimeUnit.SECONDS))
                val code = if (number == 1 || sharedDuplicate) firstCode else "200 OK"
                val body = if (code == "200 OK") PNG_BYTES else "fixture failure".toByteArray()
                val headers = "HTTP/1.1 $code\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().apply { write(headers.toByteArray()); write(body); flush() }
            }
        } catch (_: IOException) { /* owner cancellation deliberately closes a held socket */
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            check(listener.isClosed) { "An active icon fixture was interrupted: $error" }
        }
    }

    override fun close() {
        releaseFirst.countDown()
        listener.close()
        workers.shutdownNow()
        check(workers.awaitTermination(5, TimeUnit.SECONDS)) { "Icon fixture workers did not terminate" }
    }
}
