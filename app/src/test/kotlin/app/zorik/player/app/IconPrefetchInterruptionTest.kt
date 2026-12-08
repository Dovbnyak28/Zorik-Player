package app.zorik.player.app

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.data.icons.IconPrefetcher
import app.zorik.player.data.icons.IconRepository
import app.zorik.player.data.prefs.AppPreferences
import app.zorik.player.data.playlist.withPlaylistCpu
import app.zorik.player.core.settings.IconDisplayMode
import app.zorik.player.player.PlaybackActivity
import app.zorik.player.playlist.M3uChannel
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * What the icon prefetch's progress indicator says once playback interrupts the prefetch.
 *
 * [IconController] holds the background logo prefetch off while something is playing, and it did
 * that by cancelling the job and nothing else. But the line that clears
 * [app.zorik.player.icons.IconPrefetchUiState.isRunning] is the *last* line of `runPrefetch`, which
 * a cancellation never reaches - so the flag stayed set with no prefetch behind it. Two places draw
 * from it: the top-bar `DownloadStatusBanner` and the channel list's `LinearProgressIndicator`.
 *
 * Local playback covers both, so the frozen bar was invisible there. Casting does not - the user
 * stays on the channel list for the whole session, watching a progress bar that stopped moving the
 * moment they hit cast. `cancelPrefetch()` already existed and already did the right thing; the
 * collector simply was not using it.
 *
 * The server here holds every icon request open, which is what keeps the prefetch genuinely in
 * flight at the moment the test interrupts it. Waiting on [HeldIconServer.requestReceived] before
 * that is what stops this passing vacuously: if the prefetch had been gated off (no network in the
 * Robolectric environment, say) it would never reach the server and the test fails there rather
 * than "proving" a flag that was never set in the first place.
 */
@RunWith(RobolectricTestRunner::class)
class IconPrefetchInterruptionTest {
    @Test fun `closing the held icon server closes its accepted clients`() {
        HeldIconServer().use { server ->
            Socket("127.0.0.1", URI(server.url).port).use { client ->
                client.soTimeout = 1_000
                client.getOutputStream().write(1)
                client.getOutputStream().flush()
                assertTrue(server.requestReceived.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                server.close()
                assertEquals("Closing the fixture must unblock its held connection", -1, client.getInputStream().read())
            }
        }
    }

    @Test fun `held icon connections remain open during garbage collection`() {
        HeldIconServer().use { server ->
            Socket("127.0.0.1", URI(server.url).port).use { client ->
                client.soTimeout = 1_000
                client.getOutputStream().write(1)
                client.getOutputStream().flush()
                assertTrue(server.requestReceived.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                repeat(3) { System.gc(); System.runFinalization() }
                assertThrows(SocketTimeoutException::class.java) { client.getInputStream().read() }
            }
        }
    }

    @Test fun `production selection leaves the caller thread before visiting channels`() {
        val observed = java.util.concurrent.atomic.AtomicReference<Thread>()
        val visited = CountDownLatch(1)
        val caller = Thread.currentThread()
        val channels = object : AbstractList<M3uChannel>() {
            override val size: Int = 1
            override fun get(index: Int): M3uChannel {
                observed.set(Thread.currentThread())
                visited.countDown()
                return M3uChannel("One", "https://example.test/one")
            }
        }
        val controller = controller()
        controller.triggerPrefetch(
            channels, IconDisplayMode.CACHE,
            context = IconController.PrefetchContext(favoriteKeys = setOf("Missing")),
        )
        assertTrue(visited.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertFalse(caller === observed.get())
        // Coroutine debug mode appends an active coroutine ID to the worker's name.
        assertTrue(observed.get().name.startsWith("zorik-playlist-cpu"))
    }

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        // Process-wide singleton - leaving it set would follow this test into every other one.
        PlaybackActivity.setActive(false)
        scope.cancel()
        application.getSharedPreferences("custom_icon_sources", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** Accepts icon requests forever and answers none of them, so every fetch stays in flight. */
    private class HeldIconServer : AutoCloseable {
        private val socket = ServerSocket(0)
        private val worker = Executors.newSingleThreadExecutor()
        private val clientLock = Any()
        private val heldClients = mutableListOf<Socket>()
        private var closed = false

        /** Counts down once some icon request has actually arrived. */
        val requestReceived = CountDownLatch(1)
        val requestCount = AtomicInteger()

        val url: String get() = "http://127.0.0.1:${socket.localPort}/logo.png"

        init {
            worker.submit {
                try {
                    while (true) {
                        val client = socket.accept()
                        val retained = synchronized(clientLock) {
                            if (closed) false else {
                                heldClients += client
                                true
                            }
                        }
                        if (!retained) {
                            client.close()
                            break
                        }
                        client.getInputStream().read()
                        requestCount.incrementAndGet()
                        requestReceived.countDown()
                        // Retain the socket so GC cannot end the client's held read. close() owns
                        // all accepted connections, not only the listening ServerSocket.
                    }
                } catch (_: IOException) {
                    // The socket being closed by close() below is how this thread ends.
                }
            }
        }

        override fun close() {
            val clients = synchronized(clientLock) {
                closed = true
                heldClients.toList().also { heldClients.clear() }
            }
            socket.close()
            clients.forEach(Socket::close)
            worker.shutdownNow()
            check(worker.awaitTermination(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                "Held icon server worker did not stop"
            }
        }

        fun awaitRequestCount(expected: Int): Boolean {
            val deadline = System.currentTimeMillis() + STATE_WAIT_MILLIS
            while (System.currentTimeMillis() < deadline && requestCount.get() < expected) {
                Thread.sleep(POLL_INTERVAL_MILLIS)
            }
            return requestCount.get() >= expected
        }
    }

    /**
     * Robolectric's default active network reports no NET_CAPABILITY_INTERNET, so
     * [app.zorik.player.icons.PrefetchGate] refuses before a single icon is fetched. That is the
     * environment's default, not the app's behaviour, and it has to be said out loud here or the
     * prefetch never starts and there is nothing to interrupt.
     */
    private fun giveTheDeviceANetwork() {
        val manager = application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(manager).setNetworkCapabilities(network, capabilities)
    }

    private fun controller(logoUrl: String = "http://example.test/logo.png"): IconController {
        giveTheDeviceANetwork()
        val preferences = AppPreferences(application)
        // Metered is what the Robolectric default network is, so the prefetch has to be allowed to
        // run on one - the gate this test needs open is connectivity, not the wifi-only setting.
        preferences.iconWifiOnly = false
        val iconRepository = IconRepository(application).apply {
            addCustomIconSource(logoUrl.substringBeforeLast('/'))
        }
        return IconController(
            preferences = preferences,
            iconRepository = iconRepository,
            iconPrefetcher = IconPrefetcher(application, iconRepository),
            scope = scope,
            onPrefetchFinished = {},
        )
    }

    private fun channelsPointingAt(logoUrl: String) = listOf(
        M3uChannel(displayName = "One", streamUrl = "http://example.test/one.ts", tvgLogo = logoUrl, tvgId = "logo"),
    )

    private fun IconController.awaitRunning(running: Boolean): Boolean {
        val deadline = System.currentTimeMillis() + STATE_WAIT_MILLIS
        while (System.currentTimeMillis() < deadline && iconPrefetchState.value.isRunning != running) {
            Thread.sleep(POLL_INTERVAL_MILLIS)
        }
        return iconPrefetchState.value.isRunning == running
    }

    @Test
    fun `a wifi-only pass blocked on metered network is not persisted as completed`() {
        giveTheDeviceANetwork()
        val preferences = AppPreferences(application).apply {
            iconWifiOnly = true
            lastIconPrefetchAtMillis = null
        }
        var finishedCallbacks = 0
        val repository = IconRepository(application).apply { addCustomIconSource("http://example.test") }
        val controller = IconController(
            preferences = preferences,
            iconRepository = repository,
            iconPrefetcher = IconPrefetcher(application, repository),
            scope = scope,
            onPrefetchFinished = { finishedCallbacks++ },
        )
        val channels = channelsPointingAt("http://example.test/logo.png")

        controller.triggerPrefetch(
            channels = channels,
            iconDisplayMode = IconDisplayMode.CACHE,
            context = IconController.PrefetchContext(firstGroupChannels = channels),
        )

        assertFalse(controller.iconPrefetchState.value.isRunning)
        assertEquals(0, controller.iconPrefetchState.value.completedRuns)
        assertTrue(controller.iconPrefetchState.value.updateReminderDue)
        assertEquals(null, preferences.lastIconPrefetchAtMillis)
        assertEquals(0, finishedCallbacks)
    }

    @Test
    fun `a prefetch interrupted by playback stops claiming to be running`() {
        HeldIconServer().use { server ->
            val controller = controller(server.url)
            val channels = channelsPointingAt(server.url)
            controller.triggerPrefetch(
                channels = channels,
                iconDisplayMode = IconDisplayMode.CACHE,
                // PrefetchSelectionPolicy only ever picks priority channels - favorites, the
                // last-watched one, the first group - so a bare channel list selects nothing and
                // the prefetch returns before it starts.
                context = IconController.PrefetchContext(firstGroupChannels = channels),
            )

            assertTrue(
                "the prefetch should have got as far as fetching an icon",
                server.requestReceived.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            assertTrue("the prefetch should be reporting itself as running", controller.awaitRunning(true))

            PlaybackActivity.setActive(true)

            assertFalse(
                "nothing is prefetching once playback has cancelled it, and the progress bars must agree",
                controller.iconPrefetchState.value.isRunning,
            )
        }
    }

    @Test fun `enabling wifi-only cancels an active metered prefetch immediately`() {
        HeldIconServer().use { server ->
            val controller = controller(server.url)
            val channels = channelsPointingAt(server.url)
            controller.triggerPrefetch(channels, IconDisplayMode.CACHE,
                IconController.PrefetchContext(firstGroupChannels = channels))
            assertTrue(server.requestReceived.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            assertTrue(controller.awaitRunning(true))

            controller.setIconWifiOnly(true)

            assertTrue("The active job must observe the new network policy", controller.awaitRunning(false))
            assertEquals(0, controller.iconPrefetchState.value.completedRuns)
        }
    }

    @Test fun `allowing metered traffic restarts a previously blocked prefetch`() {
        HeldIconServer().use { server ->
            val controller = controller(server.url)
            controller.setIconWifiOnly(true)
            val channels = channelsPointingAt(server.url)
            controller.triggerPrefetch(channels, IconDisplayMode.CACHE,
                IconController.PrefetchContext(firstGroupChannels = channels))
            // Unconfined resumes the controller on the single selection worker. Drain that
            // worker so the policy change happens after the initial pass was actually refused.
            runBlocking { withPlaylistCpu {} }
            assertTrue(controller.awaitRunning(false))
            assertEquals(0, server.requestCount.get())

            controller.setIconWifiOnly(false)

            assertTrue("Changing policy must re-evaluate the remembered request", server.awaitRequestCount(1))
            assertTrue(controller.awaitRunning(true))
        }
    }

    @Test fun `setting the same network policy does not interrupt a running pass`() {
        HeldIconServer().use { server ->
            val controller = controller(server.url)
            val channels = channelsPointingAt(server.url)
            controller.triggerPrefetch(channels, IconDisplayMode.CACHE,
                IconController.PrefetchContext(firstGroupChannels = channels))
            assertTrue(server.requestReceived.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            assertTrue(controller.awaitRunning(true))
            val observations = mutableListOf<Boolean>()
            val observer = scope.launch {
                controller.iconPrefetchState.collect { observations += it.isRunning }
            }

            controller.setIconWifiOnly(false)

            assertEquals(listOf(true), observations)
            assertEquals(1, server.requestCount.get())
            observer.cancel()
        }
    }

    @Test
    fun `cache limited mode prefetches a bounded priority batch`() {
        HeldIconServer().use { server ->
            val controller = controller(server.url)
            val channels = channelsPointingAt(server.url)
            controller.triggerPrefetch(
                channels = channels,
                iconDisplayMode = IconDisplayMode.CACHE_LIMITED,
                context = IconController.PrefetchContext(firstGroupChannels = channels),
            )

            assertTrue(
                "CACHE_LIMITED should warm the first visible priority channel",
                server.requestReceived.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            assertTrue(controller.awaitRunning(true))
        }
    }

    /**
     * The re-arm still works. The controller restarts the prefetch once playback stops, and this
     * pins that clearing the flag on the way in does not cost that: the indicator comes back
     * because the work came back.
     */
    @Test
    fun `the prefetch comes back once playback stops`() {
        HeldIconServer().use { server ->
            val controller = controller(server.url)
            val channels = channelsPointingAt(server.url)
            controller.triggerPrefetch(
                channels = channels,
                iconDisplayMode = IconDisplayMode.CACHE,
                // PrefetchSelectionPolicy only ever picks priority channels - favorites, the
                // last-watched one, the first group - so a bare channel list selects nothing and
                // the prefetch returns before it starts.
                context = IconController.PrefetchContext(firstGroupChannels = channels),
            )
            assertTrue(
                "the prefetch should have got as far as fetching an icon",
                server.requestReceived.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            assertTrue(controller.awaitRunning(true))

            PlaybackActivity.setActive(true)
            assertFalse(controller.iconPrefetchState.value.isRunning)

            PlaybackActivity.setActive(false)

            assertTrue("the prefetch must resume once playback is over", controller.awaitRunning(true))
        }
    }

    @Test
    fun `an ineligible replacement clears the previous prefetch progress`() {
        HeldIconServer().use { server ->
            val controller = controller(server.url)
            val channels = channelsPointingAt(server.url)
            val context = IconController.PrefetchContext(firstGroupChannels = channels)
            controller.triggerPrefetch(
                channels = channels,
                iconDisplayMode = IconDisplayMode.CACHE,
                context = context,
            )
            assertTrue(
                "the first generation must really be running before it is replaced",
                server.requestReceived.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            assertTrue(controller.awaitRunning(true))

            controller.triggerPrefetch(
                channels = channels,
                iconDisplayMode = IconDisplayMode.PLACEHOLDERS,
                context = context,
            )

            assertFalse(
                "the PLACEHOLDERS replacement skips work, so the cancelled CACHE generation cannot stay visible",
                controller.iconPrefetchState.value.isRunning,
            )
        }
    }

    @Test
    fun `a callback from a replaced network watcher cannot restart the current prefetch`() {
        HeldIconServer().use { server ->
            giveTheDeviceANetwork()
            val preferences = AppPreferences(application).apply { iconWifiOnly = false }
            val repository = IconRepository(application).apply {
                addCustomIconSource(server.url.substringBeforeLast('/'))
            }
            val callbacks = mutableListOf<() -> Unit>()
            val controller = IconController(
                preferences = preferences,
                iconRepository = repository,
                iconPrefetcher = IconPrefetcher(application, repository),
                scope = scope,
                onPrefetchFinished = {},
                awaitNetwork = { callback ->
                    callbacks += callback
                    AutoCloseable { }
                },
            )
            val channels = channelsPointingAt(server.url)
            val context = IconController.PrefetchContext(firstGroupChannels = channels)

            controller.triggerPrefetch(channels, IconDisplayMode.CACHE, context = context)
            assertTrue(server.awaitRequestCount(1))
            controller.triggerPrefetch(channels, IconDisplayMode.CACHE, context = context)
            assertTrue(server.awaitRequestCount(2))
            assertEquals(2, callbacks.size)

            callbacks.first().invoke() // Android may deliver an already-queued callback after unregister.
            assertFalse(
                "an obsolete network event must not cancel the current prefetch",
                server.awaitRequestCount(3),
            )
            assertTrue(controller.awaitRunning(true))
            callbacks.last().invoke()
            assertTrue("the current watcher still restarts on a fresh network", server.awaitRequestCount(3))
            controller.dispose()
        }
    }

    @Test
    fun `a late obsolete watcher registration cannot restart the replacement prefetch`() {
        HeldIconServer().use { server ->
            giveTheDeviceANetwork()
            val preferences = AppPreferences(application).apply { iconWifiOnly = false }
            val repository = IconRepository(application).apply {
                addCustomIconSource(server.url.substringBeforeLast('/'))
            }
            val channels = channelsPointingAt(server.url)
            val context = IconController.PrefetchContext(firstGroupChannels = channels)
            var registrations = 0
            lateinit var controller: IconController
            controller = IconController(
                preferences = preferences,
                iconRepository = repository,
                iconPrefetcher = IconPrefetcher(application, repository),
                scope = scope,
                onPrefetchFinished = {},
                awaitNetwork = {
                    registrations++
                    if (registrations == 1) {
                        // The second request wins while the first is still registering its watcher.
                        controller.triggerPrefetch(channels, IconDisplayMode.CACHE, context = context)
                        assertTrue(server.awaitRequestCount(1))
                    }
                    AutoCloseable { }
                },
            )

            controller.triggerPrefetch(channels, IconDisplayMode.CACHE, context = context)
            assertEquals(2, registrations)
            assertFalse(
                "the obsolete first trigger must not replace the newer prefetch",
                server.awaitRequestCount(2),
            )
            assertTrue(controller.awaitRunning(true))
            controller.dispose()
        }
    }

    @Test
    fun `cache clear waits for row icon resolution and blocks new row writers`() = runBlocking {
        HeldIconServer().use { server ->
            val controller = controller(server.url)
            val channel = channelsPointingAt(server.url).single()
            val firstResolution = scope.launch {
                controller.resolveChannelIcon(channel, IconDisplayMode.CACHE)
            }
            assertTrue(
                "the row resolver must be inside a real icon write path before clear begins",
                server.requestReceived.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )

            val barrier = controller.beginIconCacheClear()
            try {
                val barrierWait = scope.async { barrier.awaitStopped() }
                delay(RESTART_GUARD_MILLIS)
                assertFalse(
                    "clear may not delete while an already-started row resolution can still write",
                    barrierWait.isCompleted,
                )

                firstResolution.cancelAndJoin()
                barrierWait.await()
                val requestsAfterFirstResolution = server.requestCount.get()

                val blockedResolution = scope.launch {
                    controller.resolveChannelIcon(channel, IconDisplayMode.CACHE)
                }
                delay(RESTART_GUARD_MILLIS)
                assertEquals(
                    "a new visible row must wait behind the active cache delete",
                    requestsAfterFirstResolution,
                    server.requestCount.get(),
                )

                controller.finishIconCacheClear(barrier)
                assertTrue(
                    "the waiting row should continue when deletion releases the cache",
                    server.awaitRequestCount(requestsAfterFirstResolution + 1),
                )
                blockedResolution.cancelAndJoin()
            } finally {
                firstResolution.cancelAndJoin()
                controller.finishIconCacheClear(barrier)
            }
        }
    }

    @Test
    fun `overlapping cache clears block every prefetch restart until the last delete ends`() = runBlocking {
        HeldIconServer().use { server ->
            val controller = controller(server.url)
            val channels = channelsPointingAt(server.url)
            val context = IconController.PrefetchContext(firstGroupChannels = channels)
            controller.triggerPrefetch(
                channels = channels,
                iconDisplayMode = IconDisplayMode.CACHE,
                context = context,
            )
            assertTrue(
                "the regression needs a real writer in the icon cache before clearing it",
                server.requestReceived.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            assertTrue(controller.awaitRunning(true))

            val firstClear = controller.beginIconCacheClear()
            val secondClear = controller.beginIconCacheClear()
            try {
                firstClear.awaitStopped()
                secondClear.awaitStopped()
                assertFalse(controller.iconPrefetchState.value.isRunning)
                val requestsAfterCancellation = server.requestCount.get()

                controller.finishIconCacheClear(firstClear)
                controller.triggerPrefetch(
                    channels = channels,
                    iconDisplayMode = IconDisplayMode.CACHE,
                    context = context,
                )
                delay(RESTART_GUARD_MILLIS)

                assertEquals(
                    "one finished clear must not reopen the cache while another delete is active",
                    requestsAfterCancellation,
                    server.requestCount.get(),
                )
                assertFalse(controller.iconPrefetchState.value.isRunning)

                controller.finishIconCacheClear(secondClear)
                controller.triggerPrefetch(
                    channels = channels,
                    iconDisplayMode = IconDisplayMode.CACHE,
                    context = context,
                )
                assertTrue(
                    "prefetch should become available again after the final clear releases its barrier",
                    server.awaitRequestCount(requestsAfterCancellation + 1),
                )
                assertTrue(controller.awaitRunning(true))
            } finally {
                // Idempotent: keep the controller usable even when an assertion above fails.
                controller.finishIconCacheClear(firstClear)
                controller.finishIconCacheClear(secondClear)
            }
        }
    }

    private companion object {
        const val REQUEST_TIMEOUT_SECONDS = 10L
        const val STATE_WAIT_MILLIS = 5_000L
        const val POLL_INTERVAL_MILLIS = 20L
        const val RESTART_GUARD_MILLIS = 250L
    }
}
