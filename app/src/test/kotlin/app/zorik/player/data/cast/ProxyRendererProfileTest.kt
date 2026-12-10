package app.zorik.player.data.cast

import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the proxy hands a renderer that is not a Chromecast.
 *
 * The two behaviours separated here used to be one flag, and a field report is what pulled them
 * apart. A Hisense VIDAA set was handed an HLS manifest over DLNA, fetched it once, refused
 * SetAVTransportURI and put "Archivo no compatible" on screen - never having asked for a single
 * segment. The proxy's own counters said the same from this side: `1 playlist(s), 0 segment(s),
 * 0MB`.
 *
 * The reason is in this project's own documents, in two places that had not been read against each
 * other. docs/PROXY_RULES.md explains the remux: "Chromecast's Default Receiver generally won't
 * play [a continuous raw MPEG-TS] directly ... it's a *container* problem", so raw TS is turned
 * into HLS for it. `AvTransportSoapBuilder` describes the opposite audience: "the ones that cannot
 * do HLS over DLNA at all - which is most sets that are not Samsung". A DMR's native food is
 * precisely what the remux converts away.
 *
 * Driven through the proxy's real socket with a real HTTP client rather than through an internal
 * seam - the routing under test is decided inside the request path, and there is no MockWebServer
 * in this project (see `CastRoutingIntegrationTest`), so the origin is a hand-rolled
 * [ServerSocket] too.
 */
class ProxyRendererProfileTest {

    private var proxy: ProxyServer? = null
    private var origin: Origin? = null

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    /**
     * The proxy's own client to the [Origin], with no silent retry. The origin closes every
     * connection after one response; before it said so, OkHttp pooled each connection and sent the
     * proxy's next request into a socket that was already closing, and only that retry made the
     * request work. With the retry off, an origin that forgets to say so fails every run instead
     * of once in a while.
     */
    private val upstream = OkHttpClient.Builder().retryOnConnectionFailure(false).build()

    @After
    fun tearDown() {
        proxy?.stop()
        origin?.close()
    }

    /** Serves fixed bodies by path and counts what was actually requested. */
    private class Origin(private val routes: MutableMap<String, Pair<String, ByteArray>>) : AutoCloseable {
        private val socket = ServerSocket(0)
        private val worker = Executors.newCachedThreadPool()
        private val hits = mutableMapOf<String, AtomicInteger>()

        val port: Int get() = socket.localPort

        fun urlFor(path: String) = "http://127.0.0.1:$port$path"

        fun hitsFor(path: String): Int = synchronized(hits) { hits[path]?.get() ?: 0 }

        fun addRoute(path: String, contentType: String, body: ByteArray) {
            synchronized(routes) { routes[path] = contentType to body }
        }

        init {
            worker.execute {
                while (!socket.isClosed) {
                    try {
                        val client = socket.accept()
                        try {
                            worker.execute { serve(client) }
                        } catch (_: RejectedExecutionException) {
                            // close() can win between accept() and this submit. The pool is gone, so release
                            // the socket here; an uncaught rejection on this thread crashed the test process.
                            runCatching { client.close() }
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
                val route = synchronized(routes) { routes[path] }
                if (route == null) {
                    out.write(responseHead("404 Nope", "Content-Length: 0"))
                } else {
                    val (type, body) = route
                    out.write(responseHead("200 OK", "Content-Type: $type", "Content-Length: ${body.size}"))
                    out.write(body)
                }
                out.flush()
            }
        }

        override fun close() {
            runCatching { socket.close() }
            worker.shutdownNow()
        }
    }

    /**
     * Well-formed MPEG-TS: 0x47 every 188 bytes, which is what the proxy sniffs for when deciding
     * whether an upstream is a raw stream. Built rather than faked, so the sniff under test is the
     * real one.
     */
    private fun tsBytes(packets: Int = 40): ByteArray = ByteArray(packets * TS_PACKET_SIZE) { index ->
        if (index % TS_PACKET_SIZE == 0) 0x47.toByte() else (index % 251).toByte()
    }

    /**
     * Serves a channel whose top-level URL is the IPTV "wrapper playlist" - an m3u8 whose whole
     * content is one pointer at an endless stream, with no `#EXT-X-TARGETDURATION` to make it a
     * real media playlist (see [app.zorik.player.proxy.PlaylistUnwrapPolicy]).
     */
    private fun fetchWrappedChannel(unwrap: Boolean, remux: Boolean): Pair<String, String?> {
        // The origin is bound first so the wrapper body can name the origin's own port - which is
        // the whole shape under test: a playlist whose content is a pointer somewhere else.
        val origin = Origin(mutableMapOf("/live.ts" to ("video/mp2t" to tsBytes()))).also { this.origin = it }
        origin.addRoute(
            path = "/wrapper.m3u8",
            contentType = "application/vnd.apple.mpegurl",
            body = "#EXTM3U\n#EXTINF:-1,Channel\n${origin.urlFor("/live.ts")}\n".toByteArray(),
        )
        return fetch(origin.urlFor("/wrapper.m3u8"), unwrap, remux)
    }

    /** Returns the response body and its Content-Type. */
    private fun fetch(
        originUrl: String,
        unwrap: Boolean,
        remux: Boolean,
        flatten: Boolean = false,
    ): Pair<String, String?> {
        val server = ProxyServer(upstream).also { proxy = it }
        server.start(
            sessionToken = "session",
            host = "127.0.0.1",
            remuxEnabled = remux,
            unwrapWrapperPlaylists = unwrap,
            flattenHlsToStream = flatten,
        )
        val resourceId = server.registerPlaylist(originUrl)
        val request = Request.Builder().url(server.buildLocalUrl(resourceId)).build()
        client.newCall(request).execute().use { response ->
            return response.body.string() to response.header("Content-Type")
        }
    }

    /**
     * The DLNA profile: the pointer is followed and the stream behind it is passed through
     * untouched, so the renderer receives continuous MPEG-TS rather than a manifest.
     */
    @Test
    fun `a wrapper playlist is unwrapped to a passthrough stream when the remux is off`() {
        val (body, contentType) = fetchWrappedChannel(unwrap = true, remux = false)

        assertEquals("video/mp2t", contentType)
        assertFalse("a manifest is the one thing this renderer cannot read", body.contains("#EXTM3U"))
        assertEquals("the pointed-at stream must actually be fetched", 1, origin!!.hitsFor("/live.ts"))
    }

    /**
     * The control, and the bug: with the unwrap tied to the remux flag, turning the remux off
     * turned the unwrap off with it - and the renderer got a manifest whose single "segment" is an
     * endless raw stream. This is the shape the Hisense refused.
     */
    @Test
    fun `without the unwrap the same channel comes back as a manifest`() {
        val (body, _) = fetchWrappedChannel(unwrap = false, remux = false)

        assertTrue("expected a rewritten manifest, got:\n${body.take(200)}", body.contains("#EXTM3U"))
        assertEquals("and the stream itself is never fetched", 0, origin!!.hitsFor("/live.ts"))
    }

    /**
     * A real media playlist is not a pointer, and must go through the normal rewrite path whatever
     * the profile - unwrapping one would hand the renderer a single segment as if it were the
     * whole channel.
     */
    @Test
    fun `a real media playlist is never unwrapped`() {
        val media = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nseg1.ts\n"
        val origin = Origin(
            mutableMapOf("/media.m3u8" to ("application/vnd.apple.mpegurl" to media.toByteArray())),
        ).also { this.origin = it }

        val (body, _) = fetch(origin.urlFor("/media.m3u8"), unwrap = true, remux = false)

        assertTrue(
            "expected the rewritten media playlist, got:\n${body.take(200)}",
            body.contains("#EXT-X-TARGETDURATION"),
        )
    }

    // ---- replaying an HLS channel as a continuous stream (the DLNA profile) ----

    /**
     * A real live media playlist and the segments it lists.
     *
     * Ends with `#EXT-X-ENDLIST` so the replay finishes and can be asserted on - a genuinely live
     * playlist never would, which is the point of it but not something a test can wait for.
     */
    private fun hlsOrigin(segments: List<String> = listOf("/a.ts", "/b.ts")): Origin {
        val routes = segments.associateWith { "video/mp2t" to tsBytes(SEGMENT_PACKETS) }.toMutableMap()
        val origin = Origin(routes).also { this.origin = it }
        val body = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:3")
            appendLine("#EXT-X-TARGETDURATION:4")
            appendLine("#EXT-X-MEDIA-SEQUENCE:7")
            segments.forEach {
                appendLine("#EXTINF:4.0,")
                appendLine(origin.urlFor(it))
            }
            appendLine("#EXT-X-ENDLIST")
        }
        origin.addRoute("/live.m3u8", "application/vnd.apple.mpegurl", body.toByteArray())
        return origin
    }

    /**
     * The channel the field report was actually about: one whose *origin* is HLS, where no flag can
     * help because the manifest is what the origin hands out. The renderer has to receive the
     * segments' bytes, in order, as one MPEG-TS response.
     */
    @Test
    fun `an hls channel is replayed to the renderer as one continuous stream`() {
        val origin = hlsOrigin()

        val (body, contentType) = fetch(origin.urlFor("/live.m3u8"), unwrap = true, remux = false, flatten = true)

        assertEquals("video/mpeg", contentType)
        assertFalse("the renderer must not see a manifest", body.contains("#EXTM3U"))
        assertEquals("both segments must be fetched", 1, origin.hitsFor("/a.ts"))
        assertEquals(1, origin.hitsFor("/b.ts"))
        assertEquals(
            "and both must arrive, concatenated",
            tsBytes(SEGMENT_PACKETS).size * 2,
            body.toByteArray(Charsets.ISO_8859_1).size,
        )
        val packets = body.toByteArray(Charsets.ISO_8859_1)
        assertEquals(
            "the response contains ordinary 188-byte TS, not 192-byte timestamped TS",
            0x47,
            packets[188].toInt(),
        )
        assertEquals(
            "flattened media must advance the watchdog's delivered-byte signal",
            tsBytes(SEGMENT_PACKETS).size.toLong() * 2,
            proxy!!.bytesServedToReceiver(),
        )
    }

    /**
     * The control. Chromecast reads HLS natively, so with the profile off the same channel comes
     * back as the manifest it always did, and the phone fetches no media at all.
     */
    @Test
    fun `the same channel is still served as a manifest when flattening is off`() {
        val origin = hlsOrigin()

        val (body, _) = fetch(origin.urlFor("/live.m3u8"), unwrap = true, remux = false, flatten = false)

        assertTrue("expected a rewritten manifest, got:\n${body.take(200)}", body.contains("#EXTM3U"))
        assertEquals("the phone must not fetch media for a receiver that fetches its own", 0, origin.hitsFor("/a.ts"))
    }

    /**
     * Falling back rather than failing. Encrypted segments cannot be concatenated into anything
     * meaningful - the bytes would be noise - so the manifest is served instead, which leaves a
     * receiver that can read one exactly as well off as before.
     */
    @Test
    fun `an encrypted channel falls back to the manifest instead of serving noise`() {
        val origin = Origin(mutableMapOf()).also { this.origin = it }
        val playlist = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-TARGETDURATION:4")
            appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"k.key\"")
            appendLine("#EXTINF:4,")
            appendLine("/a.ts")
            appendLine("#EXT-X-ENDLIST")
        }
        origin.addRoute("/live.m3u8", "application/vnd.apple.mpegurl", playlist.toByteArray())

        val (body, _) = fetch(origin.urlFor("/live.m3u8"), unwrap = true, remux = false, flatten = true)

        assertTrue("expected the manifest as a fallback, got:\n${body.take(200)}", body.contains("#EXTM3U"))
    }

    /** The Content-Type a HEAD is answered with - what a renderer decides on before it ever asks
     * for the body. */
    private fun headContentType(originUrl: String): String? {
        val server = ProxyServer(upstream).also { proxy = it }
        server.start(
            sessionToken = "session",
            host = "127.0.0.1",
            remuxEnabled = false,
            unwrapWrapperPlaylists = true,
            flattenHlsToStream = true,
        )
        val resourceId = server.registerPlaylist(originUrl)
        val request = Request.Builder().url(server.buildLocalUrl(resourceId)).head().build()
        client.newCall(request).execute().use { return it.header("Content-Type") }
    }

    private fun headResponseHeaders(originUrl: String): Map<String, String> {
        val server = ProxyServer(upstream).also { proxy = it }
        server.start(
            sessionToken = "session",
            host = "127.0.0.1",
            remuxEnabled = false,
            unwrapWrapperPlaylists = true,
            flattenHlsToStream = true,
        )
        val resourceId = server.registerPlaylist(originUrl)
        val request = Request.Builder().url(server.buildLocalUrl(resourceId)).head().build()
        client.newCall(request).execute().use { response ->
            return response.headers.names().associateWith { name -> response.header(name).orEmpty() }
        }
    }

    /**
     * A HEAD has to name the content type the GET will actually produce.
     *
     * DLNA renderers ask what a resource is before asking for it, and this path answered "video/
     * mp2t" for every channel without checking - while the GET falls back to the manifest whenever
     * flattening turns out to be impossible, which is routine. The renderer commits to MPEG-TS and
     * is then handed an M3U8.
     *
     * That mismatch is not a new theory. [ProxyServer.serveUpstreamPlaylist]'s own KDoc records it
     * arriving in the field from the other direction: "M3U8 *text* where the receiver expects
     * MPEG-TS *bytes* - confirmed in the field as the receiver going permanently silent after its
     * very first playlist fetch."
     */
    @Test
    fun `a head on a channel that cannot be flattened names the manifest`() {
        val origin = Origin(mutableMapOf()).also { this.origin = it }
        val encrypted = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-TARGETDURATION:4")
            appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"k.key\"")
            appendLine("#EXTINF:4,")
            appendLine("/a.ts")
            appendLine("#EXT-X-ENDLIST")
        }
        origin.addRoute("/live.m3u8", "application/vnd.apple.mpegurl", encrypted.toByteArray())

        assertEquals("application/vnd.apple.mpegurl", headContentType(origin.urlFor("/live.m3u8")))
    }

    @Test
    fun `a head on an HLS-labelled error body does not promise MPEG TS`() {
        val origin = Origin(mutableMapOf()).also { this.origin = it }
        origin.addRoute(
            "/live.m3u8",
            "application/vnd.apple.mpegurl",
            "Access denied".toByteArray(),
        )

        assertEquals("application/vnd.apple.mpegurl", headContentType(origin.urlFor("/live.m3u8")))
        assertEquals(
            "an error body must not be resolved and fetched as a segment",
            0,
            origin.hitsFor("/Access%20denied"),
        )
    }

    /** A channel that can be flattened still advertises its MPEG-TS profile, after a bounded
     * sniff of the first segment. */
    @Test
    fun `a head on a channel that can be flattened names the stream`() {
        val origin = hlsOrigin()

        assertEquals("video/mpeg", headContentType(origin.urlFor("/live.m3u8")))
        assertEquals(
            "HEAD probes only the first segment needed to verify the advertised format",
            1,
            origin.hitsFor("/a.ts"),
        )
    }

    @Test
    fun `a head on a playlist with a missing first segment names the manifest`() {
        val origin = Origin(mutableMapOf()).also { this.origin = it }
        val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\n/gone.ts\n#EXT-X-ENDLIST\n"
        origin.addRoute("/live.m3u8", "application/vnd.apple.mpegurl", playlist.toByteArray())

        assertEquals("application/vnd.apple.mpegurl", headContentType(origin.urlFor("/live.m3u8")))
        assertEquals(1, origin.hitsFor("/gone.ts"))
    }

    @Test
    fun `a head on an HTTP 200 non-TS segment names the manifest`() {
        val origin = Origin(mutableMapOf()).also { this.origin = it }
        val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\n/a.ts\n#EXT-X-ENDLIST\n"
        origin.addRoute("/live.m3u8", "application/vnd.apple.mpegurl", playlist.toByteArray())
        origin.addRoute("/a.ts", "video/mp2t", "<html>expired token</html>".toByteArray())

        assertEquals("application/vnd.apple.mpegurl", headContentType(origin.urlFor("/live.m3u8")))
        assertEquals(1, origin.hitsFor("/a.ts"))
    }

    @Test
    fun `HEAD and GET agree when the first playable TS is outside the probe window`() {
        val origin = Origin(mutableMapOf()).also { this.origin = it }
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
        origin.addRoute("/live.m3u8", "application/vnd.apple.mpegurl", playlist.toByteArray())
        origin.addRoute("/a.ts", "video/mp2t", tsBytes())
        val server = ProxyServer(upstream).also { proxy = it }
        server.start(
            sessionToken = "session",
            host = "127.0.0.1",
            remuxEnabled = false,
            unwrapWrapperPlaylists = true,
            flattenHlsToStream = true,
        )
        val resourceId = server.registerPlaylist(origin.urlFor("/live.m3u8"))
        val localUrl = server.buildLocalUrl(resourceId)
        val headType = client.newCall(Request.Builder().url(localUrl).head().build()).execute().use {
            it.header("Content-Type")
        }
        val getResponse = client.newCall(Request.Builder().url(localUrl).build()).execute().use {
            it.body.string() to it.header("Content-Type")
        }

        assertEquals("application/vnd.apple.mpegurl", headType)
        assertEquals("HEAD must not advertise a format GET will not serve", headType, getResponse.second)
        assertTrue("GET should retain the safe manifest fallback", getResponse.first.contains("#EXTM3U"))
        assertEquals(
            "the segment outside the shared probe window must not be fetched",
            0,
            origin.hitsFor("/a.ts"),
        )
    }

    @Test
    fun `flattened HLS advertises the DLNA live streaming profile`() {
        val origin = hlsOrigin()

        val server = ProxyServer(upstream).also { proxy = it }
        server.start(
            sessionToken = "session",
            host = "127.0.0.1",
            remuxEnabled = false,
            unwrapWrapperPlaylists = true,
            flattenHlsToStream = true,
        )
        val resourceId = server.registerPlaylist(origin.urlFor("/live.m3u8"))
        val request = Request.Builder().url(server.buildLocalUrl(resourceId)).build()
        client.newCall(request).execute().use { response ->
            assertEquals("video/mpeg", response.header("Content-Type"))
            assertEquals("Streaming", response.header("transferMode.dlna.org"))
            assertTrue(response.header("contentFeatures.dlna.org").orEmpty().contains("DLNA.ORG_OP=00"))
            assertEquals("chunked", response.header("Transfer-Encoding"))
            assertEquals("keep-alive", response.header("Connection")?.lowercase())
            assertTrue(response.header("Content-Length") == null)
            response.body.bytes()
        }
    }

    @Test
    fun `flattened HLS HEAD advertises DLNA features without a body`() {
        val origin = hlsOrigin()

        val headers = headResponseHeaders(origin.urlFor("/live.m3u8"))

        assertEquals("video/mpeg", headers["Content-Type"])
        assertEquals("Streaming", headers["transferMode.dlna.org"])
        assertTrue(headers["contentFeatures.dlna.org"].orEmpty().contains("DLNA.ORG_OP=00"))
        assertTrue(headers["Content-Length"] == null)
        assertEquals(1, origin.hitsFor("/a.ts"))
    }

    /**
     * A master playlist is followed one level to its first variant. A renderer being fed a fixed
     * stream cannot adapt anyway, and the first entry is conventionally the most compatible one.
     */
    @Test
    fun `a master playlist is followed to its first variant`() {
        val origin = hlsOrigin(listOf("/a.ts"))
        val master = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-STREAM-INF:BANDWIDTH=800000")
            appendLine(origin.urlFor("/live.m3u8"))
        }
        origin.addRoute("/master.m3u8", "application/vnd.apple.mpegurl", master.toByteArray())

        val (_, contentType) = fetch(origin.urlFor("/master.m3u8"), unwrap = true, remux = false, flatten = true)

        assertEquals("video/mpeg", contentType)
        assertEquals(1, origin.hitsFor("/a.ts"))
    }

    /**
     * A master preference is not a compatibility guarantee. The first variant can be fMP4 (or
     * encrypted/unreachable) while a later one is ordinary MPEG-TS; falling back to the manifest at
     * the first refusal recreates the exact shape the Hisense rejects.
     */
    @Test
    fun `a master skips an unsupported first variant and replays a compatible fallback`() {
        val origin = hlsOrigin(listOf("/a.ts"))
        val unsupported = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-TARGETDURATION:4")
            appendLine("#EXT-X-MAP:URI=\"init.mp4\"")
            appendLine("#EXTINF:4,")
            appendLine("part.m4s")
        }
        origin.addRoute("/modern.m3u8", "application/vnd.apple.mpegurl", unsupported.toByteArray())
        val master = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-STREAM-INF:BANDWIDTH=3000000")
            appendLine(origin.urlFor("/modern.m3u8"))
            appendLine("#EXT-X-STREAM-INF:BANDWIDTH=800000")
            appendLine(origin.urlFor("/live.m3u8"))
        }
        origin.addRoute("/master.m3u8", "application/vnd.apple.mpegurl", master.toByteArray())

        val (_, contentType) = fetch(origin.urlFor("/master.m3u8"), unwrap = true, remux = false, flatten = true)

        assertEquals("video/mpeg", contentType)
        assertEquals(1, origin.hitsFor("/modern.m3u8"))
        assertEquals(1, origin.hitsFor("/live.m3u8"))
        assertEquals(1, origin.hitsFor("/a.ts"))
    }

    /**
     * A stopped session must stop pulling the origin, whatever ends the loop.
     *
     * The playlist here is genuinely live - no `#EXT-X-ENDLIST` - so a loop that ignored the stop
     * would poll forever, and this asserts the origin is not asked again after it.
     *
     * **What this does not measure, said plainly**: it passes with or without the explicit
     * `isRunning` guard, because `stop()` tears the pool down with `shutdownNow()` and the interrupt
     * that leaves behind makes the next `Thread.sleep` throw by itself. That was checked by removing
     * the guard and watching this still pass. It stays as the regression test for the outcome;
     * `HlsFlattenedStreamTest` is where the guard itself is pinned, with no interrupt near it.
     */
    @Test
    fun `stopping the proxy stops the replay from pulling the origin`() {
        val origin = Origin(mutableMapOf("/a.ts" to ("video/mp2t" to tsBytes(SEGMENT_PACKETS))))
            .also { this.origin = it }
        val live = buildString {
            appendLine("#EXTM3U")
            // The smallest target duration the policy will honour, so a leak shows up quickly.
            appendLine("#EXT-X-TARGETDURATION:1")
            appendLine("#EXT-X-MEDIA-SEQUENCE:1")
            appendLine("#EXTINF:1.0,")
            appendLine(origin.urlFor("/a.ts"))
        }
        origin.addRoute("/live.m3u8", "application/vnd.apple.mpegurl", live.toByteArray())

        val server = ProxyServer(upstream).also { proxy = it }
        server.start("session", "127.0.0.1", remuxEnabled = false, flattenHlsToStream = true)
        val resourceId = server.registerPlaylist(origin.urlFor("/live.m3u8"))
        val request = Request.Builder().url(server.buildLocalUrl(resourceId)).build()

        // Read only the head of the response and walk away, the way a renderer that was told to
        // Stop does - the body is endless, so consuming it would never finish.
        val call = client.newCall(request)
        call.execute().use { it.body.byteStream().read(ByteArray(1)) }

        server.stop()
        val afterStop = origin.hitsFor("/live.m3u8")
        Thread.sleep(REFRESH_SETTLE_MILLIS)

        assertEquals(
            "the replay kept refreshing the playlist after the session was stopped",
            afterStop,
            origin.hitsFor("/live.m3u8"),
        )
    }

    private companion object {
        const val TS_PACKET_SIZE = 188
        const val SEGMENT_PACKETS = 10

        /** Several times the 500ms floor the refresh interval is bounded at, so a loop that ignored
         * the stop would have polled repeatedly inside it. */
        const val REFRESH_SETTLE_MILLIS = 2_500L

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

        /** The [Origin] closes the socket after one response, so every response says so. An HTTP/1.1
         * response without `Connection: close` invites the client to pool the connection and send
         * its next request into a socket that is already closing. */
        fun responseHead(status: String, vararg headers: String): ByteArray =
            (listOf("HTTP/1.1 $status", "Connection: close") + headers + listOf("", ""))
                .joinToString("\r\n")
                .toByteArray()
    }
}
