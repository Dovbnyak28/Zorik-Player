package app.zorik.player.remote

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.zorik.player.MainActivity
import app.zorik.player.core.remote.RemoteCommand
import app.zorik.player.data.remote.PhoneRemoteClient
import app.zorik.player.data.remote.TvRemoteServer
import app.zorik.player.data.remote.RemoteWire
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android Main dispatcher and Activity lifecycle; loopback fixtures never change stored user data. */
@RunWith(AndroidJUnit4::class)
class RemoteLifecycleInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun backgroundAndActivityRecreationEndControlWithoutAutomaticReconnection(): Unit = runBlocking {
        val phone = activityPhone()
        TvRemoteServer("127.0.0.1", { _, _ -> true }, { _, _ -> }).use { server ->
            try {
                connect(phone, server)
                rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
                assertEquals(PhoneRemoteState(), phone.state.value)
                assertFalse(phone.send(RemoteCommand.SELECT))
                rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
                assertEquals(PhoneRemoteState(), phone.state.value)
                connect(phone, server)
                rule.activityRule.scenario.recreate()
                assertEquals(PhoneRemoteState(), phone.state.value)
                assertFalse(phone.send(RemoteCommand.NEXT))
                assertTrue("Activity should retain the same disconnected ViewModel", phone === activityPhone())
            } finally { onMain { phone.disconnect() } }
        }
    }

    @Test fun cancelledHandshakeCannotClearTheReplacementConnection(): Unit = runBlocking {
        val phone = activityPhone()
        val received = Channel<RemoteCommand>(1)
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { stalled ->
            stalled.soTimeout = TIMEOUT_MILLIS.toInt()
            TvRemoteServer(
                "127.0.0.1",
                { _, command -> received.trySend(command).isSuccess },
                { _, _ -> },
            ).use { server ->
                try {
                    onMain { phone.connect("127.0.0.1:${stalled.localPort}", "12345678") }
                    withContext(Dispatchers.IO) { stalled.accept() }.use { pending ->
                        assertTrue(phone.state.value.connecting)
                        onMain { phone.disconnect() }
                        connect(phone, server)
                        onMain { assertTrue(phone.send(RemoteCommand.SELECT)) }
                        assertEquals(RemoteCommand.SELECT, withTimeout(TIMEOUT_MILLIS) { received.receive() })
                        assertTrue(phone.state.value.connected)
                        pending.soTimeout = TIMEOUT_MILLIS.toInt()
                        assertEquals("Cancelled handshake must close its socket", -1,
                            withContext(Dispatchers.IO) { pending.getInputStream().read() })
                    }
                } finally { onMain { phone.disconnect() }; received.close() }
            }
        }
    }

    @Test fun receiverDisconnectIsRetryableAndDoesNotClaimCommandsWereDelivered(): Unit = runBlocking {
        val phone = activityPhone()
        val first = TvRemoteServer("127.0.0.1", { _, _ -> true }, { _, _ -> })
        val received = Channel<RemoteCommand>(1)
        try {
            connect(phone, first)
            first.close()
            // Receiver EOF must be observed without a button press; queue admission is not delivery.
            val failed = withTimeout(TIMEOUT_MILLIS) { phone.state.first { it.failed } }
            assertFalse(failed.connected)
            assertFalse(phone.send(RemoteCommand.NEXT))
            TvRemoteServer(
                "127.0.0.1",
                { _, command -> received.trySend(command).isSuccess },
                { _, _ -> },
            ).use { next ->
                connect(phone, next)
                onMain { assertTrue(phone.send(RemoteCommand.NEXT)) }
                assertEquals(RemoteCommand.NEXT, withTimeout(TIMEOUT_MILLIS) { received.receive() })
            }
        } finally { first.close(); onMain { phone.disconnect() }; received.close() }
    }

    @Test fun replacementAndViewModelDestructionRetireOldCommandsAndSockets(): Unit = runBlocking {
        val store = ViewModelStore()
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val receiver = withContext(Dispatchers.Main.immediate) {
            TvRemoteReceiverViewModel(application) { "127.0.0.1" }.also { store.put("receiver", it); it.start() }
        }
        try {
            val ready = withTimeout(TIMEOUT_MILLIS) { receiver.state.first { it.endpoint != null } }
            PhoneRemoteClient().use { old ->
                withContext(Dispatchers.IO) {
                    old.connect(checkNotNull(ready.endpoint), checkNotNull(ready.code))
                    old.send(RemoteCommand.SELECT)
                }
                val oldEvent = withTimeout(TIMEOUT_MILLIS) { receiver.commands.first() }
                PhoneRemoteClient().use { replacement ->
                    withContext(Dispatchers.IO) {
                        replacement.connect(checkNotNull(ready.endpoint), checkNotNull(ready.code))
                        replacement.send(RemoteCommand.NEXT)
                    }
                    val latest = withTimeout(TIMEOUT_MILLIS) { receiver.commands.first() }
                    assertNotEquals(oldEvent.connection, latest.connection)
                    var applied = 0
                    onMain {
                        // Refresh only the test timestamp to prove rejection is by ownership, not just age.
                        receiver.consume(oldEvent.copy(createdAtNanos = System.nanoTime())) { applied++ }
                        receiver.consume(latest) { applied++ }
                    }
                    assertEquals(1, applied)
                    assertTrue(receiver.state.value.paired)
                    onMain { store.clear() }
                    assertEquals(TvRemoteState(), receiver.state.value)
                    onMain { receiver.consume(latest) { applied++ } }
                    assertEquals(1, applied)
                    withContext(Dispatchers.IO) {
                        assertThrows(IOException::class.java) { replacement.send(RemoteCommand.BACK) }
                    }
                }
            }
        } finally { onMain { store.clear() } }
    }

    private fun activityPhone(): PhoneRemoteViewModel {
        lateinit var phone: PhoneRemoteViewModel
        rule.activityRule.scenario.onActivity { phone = ViewModelProvider(it)[PhoneRemoteViewModel::class.java] }
        return phone
    }

    private suspend fun connect(phone: PhoneRemoteViewModel, server: TvRemoteServer) {
        val trace = ConnectionTrace()
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(trace)
        try {
            onMain { phone.connect(server.endpoint.toString(), server.pairingCode) }
            // Only authentication has a larger production budget on old Android crypto providers.
            // Delivery, cancellation, socket EOF and state changes retain their original 8s assertions.
            withTimeout(RemoteWire.AUTH_TIMEOUT_MILLIS + TIMEOUT_MILLIS) {
                phone.state.first { trace.record("phone $it"); it.connected }
            }
        } catch (timeout: TimeoutCancellationException) {
            throw AssertionError(trace.report(), timeout)
        } finally {
            ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(trace)
        }
    }

    private suspend fun onMain(action: () -> Unit) = withContext(Dispatchers.Main.immediate) { action() }

    private companion object { const val TIMEOUT_MILLIS = 8_000L }
}

/**
 * What a connection wait saw, for the one case it cannot show by itself: a connection that never
 * became connected. On the API 24 CI emulator one replacement connection did not connect in 48 s
 * (2026-12-16), while 300 local repetitions each connected within 1.4 s. The phone then either
 * failed its handshake, hung in it, or was reset by its Activity stopping - MainActivity.onStop
 * disconnects it. The phone's states and the Activity's lifecycle stages, timed from the connect
 * call, and the stacks of the threads that run the handshake tell those apart.
 */
private class ConnectionTrace : ActivityLifecycleCallback {
    private val startedAt = SystemClock.elapsedRealtime()
    private val events = CopyOnWriteArrayList<String>()

    fun record(event: String) {
        events += "+${SystemClock.elapsedRealtime() - startedAt} ms $event"
    }

    override fun onActivityLifecycleChanged(activity: Activity, stage: Stage) {
        record("activity@${Integer.toHexString(System.identityHashCode(activity))} $stage")
    }

    fun report(): String = buildString {
        appendLine("The phone never became connected. Phone states (StateFlow may skip some) and Activity stages:")
        events.forEach { appendLine("  $it") }
        // On the API 24 emulator getAllStackTraces() left out the main thread, so it is asked for by itself.
        val main = Looper.getMainLooper().thread
        appendThread(main, main.stackTrace)
        Thread.getAllStackTraces()
            .filter { (thread, stack) -> thread !== main &&
                (thread.name.startsWith("ZorikRemote") || stack.any { it.className.startsWith(REMOTE_PACKAGE) }) }
            .forEach { (thread, stack) -> appendThread(thread, stack) }
    }

    private fun StringBuilder.appendThread(thread: Thread, stack: Array<StackTraceElement>) {
        appendLine("Thread ${thread.name} (${thread.state}):")
        stack.take(STACK_FRAMES).forEach { appendLine("    at $it") }
    }

    private companion object {
        const val REMOTE_PACKAGE = "app.zorik.player.data.remote."
        const val STACK_FRAMES = 12
    }
}
