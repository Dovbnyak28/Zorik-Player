package app.zorik.player.data.cast

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one thing that tells the replay loop its owner has gone.
 *
 * [ProxyRendererProfileTest] covers the outcome through the real proxy, but it cannot isolate this:
 * `ProxyServer.stop()` also interrupts the pool thread, and that interrupt alone is enough to end
 * the loop at its next sleep. Measured, by removing the guard and watching that test still pass.
 *
 * So the guard is pinned here instead, with no interrupt anywhere near it - just an owner that
 * answers "no" and a live playlist that would otherwise be polled forever.
 */
class HlsFlattenedStreamTest {

    private var origin: Origin? = null
    private var redirecting: RedirectingOrigin? = null

    /**
     * No silent retry. The fixture origins below close every connection after one response. Before
     * they said so, OkHttp pooled each connection and sent the next request into a socket that was
     * already closing; only its stale-connection retry made that work. On one loaded full-suite run
     * the recovery did not happen: GET saw an IOException, stopped its probe window, and
     * `/gone-2.ts` was never requested. With the retry off, such a fixture fails every run instead
     * of once in a while.
     */
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    @After
    fun tearDown() {
        origin?.close()
        redirecting?.close()
    }

    /**
     * Serves a live media playlist and one segment, counting what was asked for.
     *
     * [segmentPath] is what the playlist points at; only `/a.ts` is actually served, so passing
     * anything else gives a playlist whose segment this origin answers 404 to - a channel listed but
     * not deliverable, which is a real and common state for an IPTV origin.
     *
     * A path starting `/dropped` is read and then closed with no response at all - the
     * connection-level failure (an edge that resets, a worker that dies) as opposed to a refusal.
     */
    private class Origin(
        private val segmentPath: String = "/a.ts",
        private val segmentBytes: Int = SEGMENT_BYTES,
        private val segmentPayload: ByteArray? = null,
        private val playlistOverride: String? = null,
    ) : AutoCloseable {
        private val socket = ServerSocket(0)
        private val worker = Executors.newCachedThreadPool()
        private val hits = mutableMapOf<String, AtomicInteger>()

        fun urlFor(path: String) = "http://127.0.0.1:${socket.localPort}$path"

        fun hitsFor(path: String): Int = synchronized(hits) { hits[path]?.get() ?: 0 }

        /** No `#EXT-X-ENDLIST`: genuinely live, so a loop with nothing to stop it polls forever. */
        private fun playlist() = playlistOverride ?: buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-TARGETDURATION:1")
            appendLine("#EXT-X-MEDIA-SEQUENCE:1")
            appendLine("#EXTINF:1.0,")
            appendLine(urlFor(segmentPath))
        }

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
                val path = readRequestPath(it)
                synchronized(hits) { hits.getOrPut(path) { AtomicInteger(0) }.incrementAndGet() }
                if (path.startsWith("/dropped")) return@use
                val (status, type, body) = when (path) {
                    "/live.m3u8" -> Triple("200 OK", "application/vnd.apple.mpegurl", playlist().toByteArray())
                    "/a.ts" -> Triple(
                        "200 OK",
                        "video/mp2t",
                        segmentPayload ?: ByteArray(segmentBytes) { 0x47 },
                    )
                    else -> Triple("404 Not Found", "text/plain", ByteArray(0))
                }
                val out = it.getOutputStream()
                out.write(responseHead(status, "Content-Type: $type", "Content-Length: ${body.size}"))
                out.write(body)
                out.flush()
            }
        }

        override fun close() {
            runCatching { socket.close() }
            worker.shutdownNow()
        }
    }

    private fun streamFor(origin: Origin, isRunning: () -> Boolean) = HlsFlattenedStream(
        httpClient = client,
        playlistUrl = origin.urlFor("/live.m3u8"),
        userAgent = "test",
        referrer = null,
        isRunning = isRunning,
    )

    @Test
    fun `HEAD eligibility requires a real MPEG TS segment`() {
        val origin = Origin().also { this.origin = it }

        assertTrue(streamFor(origin) { true }.canFlatten())
        assertEquals(1, origin.hitsFor("/live.m3u8"))
        assertEquals(1, origin.hitsFor("/a.ts"))
    }

    @Test
    fun `HEAD segment probe uses the same request semantics as playback`() {
        val origin = Origin().also { this.origin = it }
        val noRangeClient = client.newBuilder().addInterceptor { chain ->
            if (chain.request().header("Range") != null) throw IOException("origin rejects Range requests")
            chain.proceed(chain.request())
        }.build()
        val stream = HlsFlattenedStream(
            httpClient = noRangeClient,
            playlistUrl = origin.urlFor("/live.m3u8"),
            userAgent = "test",
            referrer = null,
            isRunning = { true },
        )

        assertTrue("probe must not fail on origins that reject Range requests", stream.canFlatten())
    }

    @Test
    fun `HEAD falls back when the playlist segment is missing`() {
        val origin = Origin(segmentPath = "/gone.ts").also { this.origin = it }

        assertFalse(streamFor(origin) { true }.canFlatten())
        assertEquals(1, origin.hitsFor("/live.m3u8"))
        assertEquals(1, origin.hitsFor("/gone.ts"))
    }

    @Test
    fun `HEAD falls back when a successful segment response is not MPEG TS`() {
        val origin = Origin(segmentPayload = "<html>expired token</html>".toByteArray())
            .also { this.origin = it }

        assertFalse(streamFor(origin) { true }.canFlatten())
        assertEquals(1, origin.hitsFor("/live.m3u8"))
        assertEquals(1, origin.hitsFor("/a.ts"))
    }

    @Test
    fun `HEAD skips unsupported segment references before applying its probe limit`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:1
            #EXTINF:1,
            ftp://example.test/unsupported-1.ts
            #EXTINF:1,
            data:video/mp2t;base64,AAAA
            #EXTINF:1,
            ftp://example.test/unsupported-2.ts
            #EXTINF:1,
            /a.ts
        """.trimIndent()
        val origin = Origin(playlistOverride = playlist).also { this.origin = it }
        var running = true
        val stream = streamFor(origin) { running }

        assertTrue("HEAD should find the playable TS after unsupported references", stream.canFlatten())
        val body = ByteArrayOutputStream()
        var announced = 0
        val wrote = stream.writeTo(body) {
            announced++
            running = false
        }

        assertTrue("GET should make the same flattened-format decision as HEAD", wrote)
        assertEquals(1, announced)
        assertEquals(0x47, body.toByteArray().first().toInt() and 0xff)
        assertEquals("the origin segment is probed for HEAD and then streamed for GET", 2, origin.hitsFor("/a.ts"))
    }

    /**
     * The guard. An owner that says stop after the first pass must end the loop with the playlist
     * fetched exactly once - and the first pass still served, since the renderer was owed it.
     */
    @Test
    fun `an owner that has gone ends the replay without another refresh`() {
        val origin = Origin().also { this.origin = it }
        var alive = true
        val stream = streamFor(origin) { alive.also { alive = false } }

        val wrote = stream.writeTo(ByteArrayOutputStream()) { }

        assertTrue("the first pass should still have been served", wrote)
        assertEquals("the playlist must not be refreshed after the owner has gone", 1, origin.hitsFor("/live.m3u8"))
        assertEquals(1, origin.hitsFor("/a.ts"))
        assertEquals(SEGMENT_BYTES.toLong(), stream.bytesWritten)
    }

    /**
     * The control, and what stops the assertion above from being satisfied by a loop that simply
     * never loops: with an owner that stays alive the same playlist really is polled again.
     */
    @Test
    fun `an owner that is still there keeps the replay going`() {
        val origin = Origin().also { this.origin = it }
        var passes = 0
        val stream = streamFor(origin) { passes++ < ALIVE_PASSES }

        stream.writeTo(ByteArrayOutputStream()) { }

        assertTrue(
            "expected repeated refreshes, got ${origin.hitsFor("/live.m3u8")}",
            origin.hitsFor("/live.m3u8") > 1,
        )
    }

    /**
     * Committing the response is what forecloses the fallback, so it may not happen on hope.
     *
     * The headers callback used to fire before the first segment was even requested. A channel whose
     * segments all fail - the origin dropped it, the token expired, or (until the test above) the
     * URLs were built on the wrong base - therefore produced a 200 with a valid content type and an
     * endless empty body, because a refused segment is deliberately skipped rather than treated as
     * the end of the channel. The renderer sits on that forever, and the manifest route that might
     * have worked is unreachable: the headers saying "this is a TS stream" have already gone out.
     *
     * Nothing here is an error, which is why it needed a test rather than a log line.
     */
    @Test
    fun `a channel that can serve no segments leaves the route open for the manifest`() {
        val origin = Origin(segmentPath = "/gone.ts").also { this.origin = it }
        var headers = 0
        // An owner that would allow several more passes. Correct code never reaches the second, so
        // the bound changes nothing about what is asserted - it is here only so that reintroducing
        // the bug makes this test *fail* rather than poll a dead channel forever.
        var passes = 0
        val stream = streamFor(origin) { passes++ < ALIVE_PASSES }

        val wrote = stream.writeTo(ByteArrayOutputStream()) { headers++ }

        assertTrue("the response was committed to a stream that carried nothing", !wrote)
        assertEquals("headers went out before a single byte was known to exist", 0, headers)
        assertEquals(0L, stream.bytesWritten)
        assertEquals("it should not have polled for a second pass", 1, origin.hitsFor("/live.m3u8"))
    }

    @Test
    fun `an empty successful segment does not commit an empty flattened response`() {
        val origin = Origin(segmentBytes = 0).also { this.origin = it }
        var headers = 0
        var passes = 0
        val stream = streamFor(origin) { passes++ < ALIVE_PASSES }

        val wrote = stream.writeTo(ByteArrayOutputStream()) { headers++ }

        assertTrue("the empty HTTP 200 was treated as playable media", !wrote)
        assertEquals("headers went out before a single byte existed", 0, headers)
        assertEquals(0L, stream.bytesWritten)
        assertEquals(1, origin.hitsFor("/a.ts"))
        assertEquals(1, origin.hitsFor("/live.m3u8"))
    }

    @Test
    fun `an HTTP 200 error page does not commit a fake MPEG TS response`() {
        val origin = Origin(segmentPayload = "<html>token expired</html>".toByteArray())
            .also { this.origin = it }
        var headers = 0
        var passes = 0
        val stream = streamFor(origin) { passes++ < ALIVE_PASSES }

        val wrote = stream.writeTo(ByteArrayOutputStream()) { headers++ }

        assertFalse("an arbitrary 200 body was advertised as MPEG-TS", wrote)
        assertEquals(0, headers)
        assertEquals(0L, stream.bytesWritten)
        assertEquals(1, origin.hitsFor("/a.ts"))
        assertEquals(1, origin.hitsFor("/live.m3u8"))
    }

    @Test
    fun `GET and HEAD use the same bounded segment window before choosing the format`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:1
            #EXTINF:1,
            /gone-1.ts
            #EXTINF:1,
            /gone-2.ts
            #EXTINF:1,
            /gone-3.ts
            #EXTINF:1,
            /a.ts
        """.trimIndent()
        val origin = Origin(segmentPath = "/a.ts", playlistOverride = playlist).also { this.origin = it }
        val stream = streamFor(origin) { true }
        var headers = 0

        val wrote = stream.writeTo(ByteArrayOutputStream()) { headers++ }

        assertFalse("GET must not select flattened TS outside HEAD's probe window", wrote)
        assertEquals("no TS response headers may be committed", 0, headers)
        assertEquals("the later working segment is outside the shared probe window", 0, origin.hitsFor("/a.ts"))
        assertEquals(1, origin.hitsFor("/gone-1.ts"))
        assertEquals(1, origin.hitsFor("/gone-2.ts"))
        assertEquals(1, origin.hitsFor("/gone-3.ts"))
    }

    /**
     * HEAD treats a segment the origin drops before answering as "not TS" and asks the next one, so
     * GET must too. Otherwise HEAD advertises MPEG-TS, GET gives up at the drop and serves the
     * manifest, and the renderer gets the mismatch it does not recover from.
     */
    @Test
    fun `a segment the origin drops before answering is skipped by GET as HEAD skips it`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:1
            #EXTINF:1,
            /dropped-1.ts
            #EXTINF:1,
            /a.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val origin = Origin(playlistOverride = playlist).also { this.origin = it }
        val stream = streamFor(origin) { true }
        var headers = 0

        val advertised = stream.canFlatten()
        val wrote = stream.writeTo(ByteArrayOutputStream()) { headers++ }

        assertTrue("HEAD looks past the dropped segment", advertised)
        assertEquals("GET must serve the format HEAD advertised", advertised, wrote)
        assertEquals(1, headers)
        assertEquals(SEGMENT_BYTES.toLong(), stream.bytesWritten)
        assertEquals("one probe for HEAD, one fetch for GET", 2, origin.hitsFor("/dropped-1.ts"))
        assertEquals(2, origin.hitsFor("/a.ts"))
    }

    /**
     * Once the response is a TS stream there is no manifest left to fall back to, and an origin that
     * drops a connection mid-channel has failed: the stream ends there, as it always has.
     */
    @Test
    fun `a segment the origin drops after the response is committed ends the stream`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:1
            #EXTINF:1,
            /a.ts
            #EXTINF:1,
            /dropped-1.ts
            #EXTINF:1,
            /a.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val origin = Origin(playlistOverride = playlist).also { this.origin = it }
        val stream = streamFor(origin) { true }
        var headers = 0

        val wrote = stream.writeTo(ByteArrayOutputStream()) { headers++ }

        assertTrue(wrote)
        assertEquals(1, headers)
        assertEquals(1, origin.hitsFor("/dropped-1.ts"))
        assertEquals("nothing after the drop may be fetched", 1, origin.hitsFor("/a.ts"))
    }

    @Test
    fun `an oversized playlist is rejected before it can commit the flattened route`() {
        val origin = Origin(playlistOverride = "#EXTM3U\n" + "x".repeat(TEST_PLAYLIST_LIMIT_BYTES))
            .also { this.origin = it }
        val stream = HlsFlattenedStream(
            httpClient = client,
            playlistUrl = origin.urlFor("/live.m3u8"),
            userAgent = "test",
            referrer = null,
            isRunning = { true },
            maxPlaylistBytes = TEST_PLAYLIST_LIMIT_BYTES,
        )

        val wrote = stream.writeTo(ByteArrayOutputStream()) { }

        assertFalse("an oversized manifest was accepted into the replay route", wrote)
        assertEquals(1, origin.hitsFor("/live.m3u8"))
        assertEquals(0, origin.hitsFor("/a.ts"))
    }

    /**
     * A playlist that redirects, with its segment named relatively - the ordinary shape of an IPTV
     * origin, and the one the first [Origin] cannot express because it writes absolute segment URLs.
     *
     * `/live.m3u8` answers 302 to `/cdn/v.m3u8`, whose body names `a.ts`. Resolved against where the
     * body came from that is `/cdn/a.ts`; resolved against what was asked for it is `/a.ts`, which
     * this origin answers 404 to, exactly as a real one would.
     */
    private class RedirectingOrigin : AutoCloseable {
        private val socket = ServerSocket(0)
        private val worker = Executors.newCachedThreadPool()
        private val hits = mutableMapOf<String, AtomicInteger>()

        fun urlFor(path: String) = "http://127.0.0.1:${socket.localPort}$path"

        fun hitsFor(path: String): Int = synchronized(hits) { hits[path]?.get() ?: 0 }

        private fun playlist() = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-TARGETDURATION:1")
            appendLine("#EXT-X-MEDIA-SEQUENCE:1")
            appendLine("#EXTINF:1.0,")
            // Relative, which is what makes the base matter at all.
            appendLine("a.ts")
        }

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
                val path = readRequestPath(it)
                synchronized(hits) { hits.getOrPut(path) { AtomicInteger(0) }.incrementAndGet() }
                val out = it.getOutputStream()
                if (path == "/live.m3u8") {
                    out.write(responseHead("302 Found", "Location: /cdn/v.m3u8", "Content-Length: 0"))
                    out.flush()
                    return@use
                }
                val (status, type, body) = when (path) {
                    "/cdn/v.m3u8" -> Triple("200 OK", "application/vnd.apple.mpegurl", playlist().toByteArray())
                    "/cdn/a.ts" -> Triple("200 OK", "video/mp2t", ByteArray(SEGMENT_BYTES) { 0x47 })
                    else -> Triple("404 Not Found", "text/plain", ByteArray(0))
                }
                out.write(responseHead(status, "Content-Type: $type", "Content-Length: ${body.size}"))
                out.write(body)
                out.flush()
            }
        }

        override fun close() {
            runCatching { socket.close() }
            worker.shutdownNow()
        }
    }

    /**
     * Segment URIs resolve against where the playlist came from, not against what was asked for.
     *
     * An IPTV `.m3u8` answering 302 to a tokenised CDN path is the norm rather than the exception,
     * and a master playlist's variants redirect almost always. Resolved against the requested URL a
     * relative `a.ts` becomes a URL on the wrong directory, and the origin 404s every segment - which
     * [HlsFlattenedStream.streamSegment] deliberately treats as a glitch worth skipping, so the
     * renderer gets a connection that stays open and plays nothing. There is no error anywhere: this
     * is the failure mode a DLNA user would report as "it just shows a black screen".
     *
     * Every other playlist path in this app already resolves against `response.request.url`; this
     * one did not.
     */
    @Test
    fun `a redirected playlist resolves its segments against where it landed`() {
        val origin = RedirectingOrigin().also { redirecting = it }
        var alive = true
        val stream = HlsFlattenedStream(
            httpClient = client,
            playlistUrl = origin.urlFor("/live.m3u8"),
            userAgent = "test",
            referrer = null,
            isRunning = { alive.also { alive = false } },
        )

        val wrote = stream.writeTo(ByteArrayOutputStream()) { }

        assertTrue("nothing was served at all", wrote)
        assertEquals("the segment was fetched from the wrong base", 1, origin.hitsFor("/cdn/a.ts"))
        assertEquals("a URL built on the pre-redirect base was requested", 0, origin.hitsFor("/a.ts"))
        assertEquals(SEGMENT_BYTES.toLong(), stream.bytesWritten)
    }

    @Test
    fun `stop cancels an upstream segment call blocked on its response`() {
        val segmentStarted = CountDownLatch(1)
        val segmentCancelled = CountDownLatch(1)
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:1
            #EXT-X-MEDIA-SEQUENCE:1
            #EXTINF:1.0,
            https://origin.example/a.ts
        """.trimIndent()
        val blockingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (chain.request().url.encodedPath.endsWith(".m3u8")) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(playlist.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                        .build()
                } else {
                    segmentStarted.countDown()
                    while (!chain.call().isCanceled()) {
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10))
                    }
                    segmentCancelled.countDown()
                    throw IOException("cancelled segment")
                }
            }
            .build()
        val stream = HlsFlattenedStream(
            httpClient = blockingClient,
            playlistUrl = "https://origin.example/live.m3u8",
            userAgent = "test",
            referrer = null,
            isRunning = { true },
        )
        val result = AtomicReference<Boolean?>()
        val worker = thread(name = "flattened-stream-cancellation-test") {
            result.set(stream.writeTo(ByteArrayOutputStream()) { })
        }

        assertTrue("segment request never started", segmentStarted.await(3, TimeUnit.SECONDS))
        stream.stop()

        assertTrue("stop left the upstream Call active", segmentCancelled.await(1, TimeUnit.SECONDS))
        worker.join(TimeUnit.SECONDS.toMillis(1))
        assertFalse("flattened replay worker did not exit", worker.isAlive)
        assertEquals(false, result.get())
    }

    private companion object {
        const val SEGMENT_BYTES = 188 * 4
        const val TEST_PLAYLIST_LIMIT_BYTES = 64

        /** Enough passes to prove the loop came back for more, short enough to keep the test quick
         * at the 500ms refresh floor. */
        const val ALIVE_PASSES = 4

        const val MAX_REQUEST_HEAD_CHARS = 8 * 1024

        /**
         * The path of the one request on [client], read up to the blank line that ends its head.
         *
         * A single `read()` returns whatever has arrived so far, which on a loaded machine need not
         * be the whole request line. Reading the head to its end also keeps the request bytes from
         * sitting unread when the socket closes, which would turn the close into a reset.
         */
        fun readRequestPath(client: Socket): String {
            val input = client.getInputStream()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n") && head.length < MAX_REQUEST_HEAD_CHARS) {
                val next = input.read()
                if (next < 0) break
                head.append(next.toChar())
            }
            val line = head.lineSequence().firstOrNull().orEmpty()
            return line.split(' ').getOrNull(1).orEmpty().substringBefore('?')
        }

        /** Both fixture origins close the socket after one response, so every response says so. An
         * HTTP/1.1 response without `Connection: close` invites the client to pool the connection
         * and send its next request into a socket that is already closing. */
        fun responseHead(status: String, vararg headers: String): ByteArray =
            (listOf("HTTP/1.1 $status", "Connection: close") + headers + listOf("", ""))
                .joinToString("\r\n")
                .toByteArray()
    }
}
