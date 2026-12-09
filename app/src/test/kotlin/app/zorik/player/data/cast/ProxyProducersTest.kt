package app.zorik.player.data.cast

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyProducersTest {

    private val client = OkHttpClient()
    private val producers = ProxyProducers(
        isServerRunning = { true },
        isCurrentChannel = { _, _ -> true },
    ).apply { open() }

    private fun newCall() = client.newCall(Request.Builder().url("https://origin.example/live.m3u8").build())

    private fun track(call: okhttp3.Call) = producers.trackCall(
        call, resourceId = "r1", lease = null, isConnectionOpen = { true }, requiresCurrentChannel = false,
    )

    @Test
    fun `an admitted call is in flight until its handler releases it`() {
        val call = newCall()
        assertFalse(producers.hasUpstreamCallInFlight())

        assertTrue(track(call))
        assertTrue(producers.hasUpstreamCallInFlight())

        producers.releaseCall(call)
        assertFalse(producers.hasUpstreamCallInFlight())
    }

    @Test
    fun `a refused call never counts as in flight`() {
        val closedConnection = producers.trackCall(
            newCall(), resourceId = "r1", lease = null, isConnectionOpen = { false }, requiresCurrentChannel = false,
        )

        assertFalse(closedConnection)
        assertFalse(producers.hasUpstreamCallInFlight())
    }

    @Test
    fun `stopping the proxy leaves nothing in flight`() {
        val call = newCall()
        assertTrue(track(call))

        producers.stopAll()

        assertFalse(producers.hasUpstreamCallInFlight())
        assertTrue(call.isCanceled())
    }
}
