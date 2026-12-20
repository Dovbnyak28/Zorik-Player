package app.zorik.player.player

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.dlna.DlnaDevice
import app.zorik.player.dlna.DlnaSessionRepository
import app.zorik.player.playlist.M3uChannel
import java.io.IOException
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class StreamHeadersTestApplication : Application(), PlayerCastPortOwner {
    val castChannels = CopyOnWriteArrayList<PlayerCastChannel>()
    override val playerCastPort: PlayerCastPort = object : PlayerCastPort {
        override val state: Flow<PlayerCastState> = MutableStateFlow(PlayerCastState())
        override val sideEffects: Flow<PlayerCastSideEffect> = emptyFlow()
        override fun setActiveChannel(channel: PlayerCastChannel) {
            castChannels += channel
        }
    }
}

/**
 * A channel written as `http://…/stream|User-Agent=…&Referer=…` has to reach the provider's server
 * as a clean address plus two headers, whichever of the three screens plays it. Each one is handed
 * the channel separately, so each is checked at the far end.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = StreamHeadersTestApplication::class)
class PlayerStreamHeadersTest {
    private val application = ApplicationProvider.getApplicationContext<StreamHeadersTestApplication>()
    private val store = ViewModelStore()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val renderer = DlnaDevice("Fixture TV", "https://renderer.example/control")
    private val rendererUrls = CopyOnWriteArrayList<String>()
    private val upstreamRequests = CopyOnWriteArrayList<Request>()
    private var dlna: DlnaSessionRepository? = null

    @After
    fun tearDown() {
        store.clear()
        PlaybackActivity.setActive(false)
        dlna?.stop()
        scope.cancel()
    }

    /** Keeps the head of every request it is sent, and answers with nothing playable. */
    private class RecordingOrigin : AutoCloseable {
        private val socket = ServerSocket(0)
        private val worker = Executors.newSingleThreadExecutor()
        val requests = LinkedBlockingQueue<List<String>>()
        val address: String get() = "http://127.0.0.1:${socket.localPort}"

        init {
            worker.submit {
                try {
                    while (true) {
                        socket.accept().use { client ->
                            val reader = client.getInputStream().bufferedReader()
                            requests += generateSequence { reader.readLine()?.ifEmpty { null } }.toList()
                            client.getOutputStream().apply {
                                write(NOT_FOUND.toByteArray())
                                flush()
                            }
                        }
                    }
                } catch (_: IOException) {
                    // Closing the socket below is how this thread ends.
                }
            }
        }

        override fun close() {
            worker.shutdownNow()
            socket.close()
        }
    }

    private fun channel(address: String) =
        M3uChannel("News", "$address|User-Agent=RequiredAgent&Referer=https%3A%2F%2Fprovider%2F")

    private fun start(channel: M3uChannel): PlayerViewModel = ViewModelProvider(
        store, ViewModelProvider.AndroidViewModelFactory(application),
    )[PlayerViewModel::class.java].also {
        it.start(listOf(channel), 0)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    @Test
    fun `the phone asks for the clean address with both headers`() {
        RecordingOrigin().use { origin ->
            start(channel("${origin.address}/stream.ts?token=a"))

            val head = origin.requests.poll(10, TimeUnit.SECONDS)
            assertNotNull("the player never asked the server for the stream", head)
            assertEquals("GET /stream.ts?token=a HTTP/1.1", head!!.first())
            assertTrue("$head", "User-Agent: RequiredAgent" in head)
            assertTrue("$head", "Referer: https://provider/" in head)
        }
    }

    @Test
    fun `Chromecast is given the clean address with both headers`() {
        start(channel("http://127.0.0.1:9/stream.ts"))

        val sent = application.castChannels.last()
        assertEquals("http://127.0.0.1:9/stream.ts", sent.streamUrl)
        assertEquals("RequiredAgent", sent.userAgent)
        assertEquals("https://provider/", sent.referrer)
    }

    @Test
    fun `a DLNA television connected from the player gets the clean address with both headers`() = runBlocking {
        val repository = dlnaRepository()
        PlayerDlnaController(repository) { channel("https://origin/a.ts") }.connect(renderer)

        assertUpstreamAsked(repository, "https://origin/a.ts")
    }

    @Test
    fun `switching the channel on a DLNA television keeps the address clean too`() = runBlocking {
        val repository = dlnaRepository()
        repository.connect(renderer, "https://origin/first.ts", "First")
        connected(repository)
        val targets = PlayerRemoteTargets(
            scope, DisconnectedPlayerCastPort, repository, RemoteTargetHooks({}, {}, {}, {}, {}),
        )
        rendererUrls.clear()

        targets.setActiveChannel(1, channel("https://origin/b.ts"), logoUrl = null)

        assertUpstreamAsked(repository, "https://origin/b.ts")
    }

    private fun dlnaRepository(): DlnaSessionRepository {
        val soap = OkHttpClient.Builder().addInterceptor { chain ->
            val body = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            if ("<CurrentURI>" in body) {
                rendererUrls += body.substringAfter("<CurrentURI>").substringBefore("</CurrentURI>")
                    .replace("&amp;", "&")
            }
            answer(chain.request(), ByteArray(0))
        }.build()
        val upstream = OkHttpClient.Builder().addInterceptor { chain ->
            upstreamRequests += chain.request()
            answer(chain.request(), ByteArray(TS_PACKET * 3) { if (it % TS_PACKET == 0) TS_SYNC else 0 })
        }.build()
        return DlnaSessionRepository(
            ApplicationProvider.getApplicationContext<Context>(), scope = scope,
            localAddress = { "127.0.0.1" }, soapHttpClient = soap, proxyHttpClient = upstream,
        ).also { dlna = it }
    }

    private fun answer(request: Request, body: ByteArray): Response = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(200).message("OK").header("Content-Type", "video/mp2t")
        .body(body.toResponseBody()).build()

    private suspend fun connected(repository: DlnaSessionRepository) = withTimeout(5_000) {
        repository.state.first { !it.isConnecting && it.connectedDevice != null }
    }

    /** The renderer only ever sees this phone's proxy, so what matters is what the proxy asks for. */
    private suspend fun assertUpstreamAsked(repository: DlnaSessionRepository, url: String) {
        connected(repository)
        upstreamRequests.clear()
        OkHttpClient().newCall(Request.Builder().url(rendererUrls.last()).build()).execute().use {
            assertEquals(200, it.code)
        }
        val asked = upstreamRequests.first()
        assertEquals(url, asked.url.toString())
        assertEquals("RequiredAgent", asked.header("User-Agent"))
        assertEquals("https://provider/", asked.header("Referer"))
    }

    private companion object {
        const val NOT_FOUND = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        const val TS_PACKET = 188
        const val TS_SYNC: Byte = 0x47
    }
}
