package app.zorik.player.data.icons

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.icons.IconFailurePolicy
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Which icon fetches are remembered as having failed.
 *
 * [IconFailureStore] exists so a URL that did not work is not asked again for a while - it is
 * consulted before every fetch. It was only ever *told* about two things: a non-2xx response and an
 * IOException. The third kind was invisible to it, and it is the one that happens most.
 *
 * An origin with hotlink protection commonly refuses by answering **200 with an HTML page** rather
 * than with the 403 the status branch catches. That produced a successful response, a body that is
 * not an image, a null from the disk cache, and no record anywhere - so the same URL was fetched
 * again on the next prefetch pass, and the one after that, forever. On a 3,500-channel playlist
 * whose provider serves logos from such a host, that is a few thousand pointless requests per
 * playlist load.
 *
 * The origin here is a hand-rolled [ServerSocket] - no MockWebServer in this project, see
 * `CastRoutingIntegrationTest` - and it counts requests, because "was it asked again" is the whole
 * question.
 */
@RunWith(RobolectricTestRunner::class)
class IconFetchFailureTest {

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    private var origin: Origin? = null

    @Before
    fun setUp() {
        // The failure store is SharedPreferences and the disk cache is filesDir; both outlive a
        // single test method under Robolectric.
        application.getSharedPreferences("zorik_icon_failures", android.content.Context.MODE_PRIVATE)
            .edit().clear().commit()
        application.getSharedPreferences("custom_icon_sources", android.content.Context.MODE_PRIVATE)
            .edit().clear().commit()
        java.io.File(application.filesDir, "icon_cache").listFiles()?.forEach { it.delete() }
    }

    @After
    fun tearDown() {
        origin?.close()
    }

    private class Origin(private val contentType: String, private val body: ByteArray) : AutoCloseable {
        private val socket = ServerSocket(0)
        private val worker = Executors.newCachedThreadPool()
        val requests = AtomicInteger(0)
        @Volatile var statusCode = 200

        fun urlFor(path: String) = "http://127.0.0.1:${socket.localPort}$path"

        init {
            worker.execute {
                while (!socket.isClosed) {
                    try {
                        val accepted = socket.accept()
                        try {
                            worker.execute { serve(accepted) }
                        } catch (_: RejectedExecutionException) {
                            // close() can win between accept() and this submit. The pool is gone, so release
                            // the socket here; an uncaught rejection on this thread crashed the test process.
                            runCatching { accepted.close() }
                            return@execute
                        }
                    } catch (_: IOException) {
                        return@execute
                    }
                }
            }
        }

        private fun serve(client: Socket) {
            client.use {
                drainRequestHead(it)
                requests.incrementAndGet()
                val out = it.getOutputStream()
                out.write(
                    // The socket closes after this one response, so the response says so. Without
                    // it, the client pools the connection and sends its next request into a socket
                    // that is already closing; only OkHttp's silent retry made that work.
                    ("HTTP/1.1 $statusCode Response\r\nConnection: close\r\nContent-Type: $contentType\r\n" +
                        "Content-Length: ${body.size}\r\n\r\n").toByteArray(),
                )
                out.write(body)
                out.flush()
            }
        }

        override fun close() {
            runCatching { socket.close() }
            worker.shutdownNow()
        }
    }

    /** A real PNG, by its magic bytes - what the format sniff is actually looking for. */
    private fun pngBytes(): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(64)

    @Test fun `a transient miss retries after expiry without an explicit cache invalidation`() = runBlocking {
        val now = AtomicLong(1_000_000L)
        val origin = Origin("image/png", pngBytes()).also { this@IconFetchFailureTest.origin = it }
        origin.statusCode = 503
        val repository = IconRepository(application, nowMillis = now::get)
        repository.addCustomIconSource(origin.urlFor("/"))
        assertNull(repository.resolveIconFile("logo"))
        origin.statusCode = 200
        now.addAndGet(IconFailurePolicy.TRANSIENT_TTL_MILLIS)
        assertNull("The existing backoff must still protect the server", repository.resolveIconFile("logo"))
        assertEquals(1, origin.requests.get())
        now.incrementAndGet()
        assertNotNull("A cached null must not outlive the failure backoff", repository.resolveIconFile("logo"))
        assertEquals(2, origin.requests.get())
        assertNotNull(repository.resolveIconFile("logo"))
        assertEquals("Success remains cached", 2, origin.requests.get())
    }

    @Test fun `a permanent miss respects its longer backoff but eventually recovers`() = runBlocking {
        val now = AtomicLong(1_000_000L)
        val origin = Origin("image/png", pngBytes()).also { this@IconFetchFailureTest.origin = it }
        origin.statusCode = 404
        val repository = IconRepository(application, nowMillis = now::get)
        repository.addCustomIconSource(origin.urlFor("/"))
        assertNull(repository.resolveIconFile("logo"))
        origin.statusCode = 200
        now.addAndGet(IconFailurePolicy.TRANSIENT_TTL_MILLIS + 1)
        assertNull(repository.resolveIconFile("logo"))
        assertEquals("An expired memory miss must not bypass a permanent record", 1, origin.requests.get())
        now.addAndGet(IconFailurePolicy.PERMANENT_TTL_MILLIS)
        assertNotNull(repository.resolveIconFile("logo"))
        assertEquals(2, origin.requests.get())
    }

    /**
     * The pack owner adds the missing file after a 404 and the pack check then finds it. A
     * permanent record kept the list on initials for its whole week, through a logo cache clear,
     * and through removing and re-adding the pack: no user action lifted it.
     */
    @Test fun `forgetting failures retries a logo the pack once answered 404 for`() = runBlocking {
        val origin = Origin("image/png", pngBytes()).also { this@IconFetchFailureTest.origin = it }
        origin.statusCode = 404
        val repository = IconRepository(application)
        repository.addCustomIconSource(origin.urlFor("/"))
        assertNull(repository.resolveIconFile("logo"))
        origin.statusCode = 200

        repository.forgetFailures()

        val resolved = repository.resolveIconFile("logo")
        assertNotNull("the user asked to start over, so the fixed file must be fetched", resolved)
        assertEquals(2, origin.requests.get())
    }

    @Test fun `re-adding a pack retries a logo it once answered 404 for`() = runBlocking {
        val origin = Origin("image/png", pngBytes()).also { this@IconFetchFailureTest.origin = it }
        origin.statusCode = 404
        val repository = IconRepository(application)
        val pack = origin.urlFor("/logos")
        repository.addCustomIconSource(pack)
        assertNull(repository.resolveIconFile("logo"))
        origin.statusCode = 200

        repository.removeCustomIconSource(pack)
        repository.addCustomIconSource(pack)

        assertNotNull(repository.resolveIconFile("logo"))
        assertEquals(2, origin.requests.get())
    }

    @Test fun `clock rollback does not keep a cached miss from the future`() = runBlocking {
        val now = AtomicLong(1_000_000L)
        val origin = Origin("image/png", pngBytes()).also { this@IconFetchFailureTest.origin = it }
        origin.statusCode = 503
        val repository = IconRepository(application, nowMillis = now::get)
        repository.addCustomIconSource(origin.urlFor("/"))
        assertNull(repository.resolveIconFile("logo"))
        origin.statusCode = 200
        now.decrementAndGet()
        assertNotNull(repository.resolveIconFile("logo"))
        assertEquals(2, origin.requests.get())
    }

    private fun resolveTwice(origin: Origin): Pair<java.io.File?, java.io.File?> {
        val repository = IconRepository(application)
        repository.addCustomIconSource(origin.urlFor("/"))
        val first = runBlocking { repository.resolveIconFile("logo") }
        // The in-memory cache would answer the second call on its own, which is not what is under
        // test - the question is whether the *failure store* learned anything.
        repository.invalidateMemoryCache()
        val second = runBlocking { repository.resolveIconFile("logo") }
        return first to second
    }

    @Test
    fun `malformed pack URL is rejected before any resolution`() {
        val repository = IconRepository(application)
        val malformed = "not a valid http url"
        repository.addCustomIconSource(malformed)

        val first = runBlocking {
            repository.resolveIconFile("logo")
        }
        repository.invalidateMemoryCache()
        val second = runBlocking {
            repository.resolveIconFile("logo")
        }

        assertNull(first)
        assertNull(second)
        assertTrue(repository.customIconSources().isEmpty())
    }

    /** The bug: hotlink protection answering 200 with a page instead of a picture. */
    @Test
    fun `a 200 that is not an image is not fetched again`() {
        val origin = Origin("text/html", "<html><body>Hotlinking is not allowed</body></html>".toByteArray())
            .also { this.origin = it }

        val (first, second) = resolveTwice(origin)

        assertNull(first)
        assertNull(second)
        assertEquals("the same non-image url must not be fetched twice", 1, origin.requests.get())
    }

    /** A file past the cache's own size limit: downloaded in full before being rejected, so
     * repeating it is the most expensive of these mistakes. */
    @Test
    fun `an icon past the size cap is not fetched again`() {
        val huge = pngBytes() + ByteArray(IconDiskCache.MAX_ICON_BYTES + 1)
        val origin = Origin("image/png", huge).also { this.origin = it }

        val (first, second) = resolveTwice(origin)

        assertNull(first)
        assertNull(second)
        assertEquals(1, origin.requests.get())
    }

    /**
     * The control, and what stops the two above from being satisfied by a repository that simply
     * never fetches: a real image is resolved, and the second call is served without asking the
     * origin again because it is now on disk.
     */
    @Test
    fun `a real image resolves and is then served from disk`() {
        val origin = Origin("image/png", pngBytes()).also { this.origin = it }

        val (first, second) = resolveTwice(origin)

        assertNotNull("a real PNG must resolve", first)
        assertNotNull(second)
        assertEquals("the second resolve must come from disk", 1, origin.requests.get())
    }

    @Test
    fun `transient failures can be cleared for a retry after connectivity recovery`() {
        val repository = IconRepository(application)
        // Use a local origin that returns a valid HTTP response with HTML: this records a
        // transient invalid-image failure without depending on the public network.
        val origin = Origin("text/html", "temporary outage".toByteArray()).also { this.origin = it }
        repository.addCustomIconSource(origin.urlFor("/"))
        assertNull(runBlocking { repository.resolveIconFile("logo") })
        repository.retryTransientFailures()

        // A retry is allowed to contact the origin again; the response is still invalid, so it is
        // recorded anew rather than being served from the negative memory cache.
        repository.invalidateMemoryCache()
        assertNull(runBlocking { repository.resolveIconFile("logo") })
        assertEquals("clearing a transient failure must permit a new request", 2, origin.requests.get())
    }

    @Test
    fun `adding a custom source invalidates a cached miss`() {
        val origin = Origin("image/png", pngBytes()).also { this.origin = it }
        val repository = IconRepository(application)

        // With no selected pack, the channel has no authorized icon and must resolve to a
        // negative memory-cache entry. Adding a user source must make the same key try that source
        // immediately; otherwise this channel would remain blank until the next process launch.
        assertNull(runBlocking { repository.resolveIconFile("channel-1") })
        repository.addCustomIconSource(origin.urlFor("/logos"))

        val resolved = runBlocking { repository.resolveIconFile("channel-1") }

        assertNotNull("a newly added source must be consulted after a cached miss", resolved)
        assertEquals(1, origin.requests.get())
    }

    @Test
    fun `trimming invalidates memory entries whose files disappeared`() {
        val origin = Origin("image/png", pngBytes()).also { this.origin = it }
        val repository = IconRepository(application)
        repository.addCustomIconSource(origin.urlFor("/"))

        assertNotNull(runBlocking { repository.resolveIconFile("logo") })
        java.io.File(application.filesDir, "icon_cache").listFiles()?.forEach { it.delete() }

        runBlocking { repository.trimCache() }
        val resolvedAgain = runBlocking { repository.resolveIconFile("logo") }

        assertNotNull("trim must not leave a stale in-memory file reference", resolvedAgain)
        assertEquals("the missing file must be fetched again", 2, origin.requests.get())
    }

    @Test
    fun `lazy icon downloads eventually trim stale cache files without prefetch`() {
        val origin = Origin("image/png", pngBytes()).also { this.origin = it }
        val repository = IconRepository(application, trimAfterWrites = 2, trimAfterBytes = Long.MAX_VALUE)
        repository.addCustomIconSource(origin.urlFor("/"))
        val stale = File(application.filesDir, "icon_cache/abandoned.tmp").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(System.currentTimeMillis() - IconDiskCache.STALE_TEMP_AGE_MILLIS - 60_000)
        }

        val first = runBlocking { repository.resolveIconFile("first") }
        assertNotNull(first)
        assertTrue("maintenance is deferred until the write budget is reached", stale.exists())

        val second = runBlocking { repository.resolveIconFile("second") }
        assertNotNull(second)
        assertFalse("lazy resolution must enforce cache maintenance too", stale.exists())
        assertTrue(checkNotNull(second).isFile)
    }

    private companion object {
        const val MAX_REQUEST_HEAD_CHARS = 8 * 1024

        /**
         * Reads the one request on [client] up to the blank line that ends its head. A single
         * `read()` returns whatever has arrived so far; request bytes left unread when the socket
         * closes turn the close into a reset, which can discard the response before it is read.
         */
        fun drainRequestHead(client: Socket) {
            val input = client.getInputStream()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n") && head.length < MAX_REQUEST_HEAD_CHARS) {
                val next = input.read()
                if (next < 0) break
                head.append(next.toChar())
            }
        }
    }
}
