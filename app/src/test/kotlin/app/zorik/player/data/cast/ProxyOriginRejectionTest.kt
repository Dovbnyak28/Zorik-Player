package app.zorik.player.data.cast

import java.net.Socket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real proxy sockets against an intercepted origin: which HTTP errors reach the Cast owner. */
class ProxyOriginRejectionTest {
    private val rejections = CopyOnWriteArrayList<ProxyOriginRejection>()
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val (code, body) = when (request.url.encodedPath) {
            "/gone.ts" -> 410 to "Gone"
            "/live.m3u8" -> 200 to "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nmissing.ts\n"
            "/missing.ts" -> 404 to "Not Found"
            else -> 200 to "media"
        }
        val type = if (request.url.encodedPath.endsWith(".m3u8")) "application/vnd.apple.mpegurl" else "video/mp2t"
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Origin")
            .header("Content-Type", type).body(body.toResponseBody()).build()
    }.build()
    private val server = ProxyServer(http, onOriginRejected = { rejections += it }).apply {
        start("rejection-session", "127.0.0.1", remuxEnabled = false)
    }

    @After fun tearDown() {
        server.stop()
        http.connectionPool.evictAll()
        http.dispatcher.executorService.shutdownNow()
    }

    @Test fun `the channel URL answering 410 is reported with its code`() {
        val id = server.registerPlaylist("https://origin.test/gone.ts")

        assertTrue(get(URI(server.buildLocalUrl(id))).startsWith("HTTP/1.1 410"))

        val rejection = rejections.single()
        assertEquals(id, rejection.resourceId)
        assertEquals(410, rejection.httpCode)
        assertTrue(server.isReportCurrent(rejection))
    }

    @Test fun `a segment answering 404 under a working playlist says nothing about the channel`() {
        val id = server.registerPlaylist("https://origin.test/live.m3u8")
        val playlist = get(URI(server.buildLocalUrl(id)))
        val segment = playlist.lineSequence().map { it.trim() }.first { it.startsWith("http://") }

        assertTrue(get(URI(segment)).startsWith("HTTP/1.1 404"))
        assertEquals(emptyList<ProxyOriginRejection>(), rejections.toList())
    }

    @Test fun `a working channel URL reports nothing`() {
        val id = server.registerPlaylist("https://origin.test/live.ts")

        assertTrue(get(URI(server.buildLocalUrl(id))).startsWith("HTTP/1.1 200"))
        assertEquals(emptyList<ProxyOriginRejection>(), rejections.toList())
    }

    @Test fun `a rejection stops being current once another channel is registered`() {
        val id = server.registerPlaylist("https://origin.test/gone.ts")
        get(URI(server.buildLocalUrl(id)))
        val rejection = rejections.single()

        server.registerPlaylist("https://origin.test/live.ts")

        assertFalse(server.isReportCurrent(rejection))
    }

    private fun get(uri: URI): String = Socket(uri.host, uri.port).use { socket ->
        socket.soTimeout = 3_000
        socket.getOutputStream().write("GET ${uri.rawPath} HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
        socket.getInputStream().bufferedReader().readText()
    }
}
