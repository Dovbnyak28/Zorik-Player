package app.zorik.player.cast

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CastRecoveryRuntimeTest {
    private val channel = CastChannel(0, "https://example.test/live", "Live")
    private var active: CastChannel? = channel
    private val loaded = mutableListOf<CastChannel>()

    /** A stuttering stream that keeps recovering on its own must not reach GiveUp without a single
     * reload having run: only reloads that actually ran count against the budget. */
    @Test
    fun `playing before the backoff ends refunds the reload that never ran`() = runTest {
        val runtime = CastRecoveryRuntime(backgroundScope, { active }, loaded::add)
        runtime.schedule(channel, CastRecoveryDecision.Reload(CastRecoveryPolicy.MAX_TOTAL_ATTEMPTS, 2_000))
        runtime.onStatus(ReceiverStatus.PLAYING, 0)
        advanceTimeBy(3_000)
        assertEquals(emptyList<CastChannel>(), loaded)
        runtime.onStatus(ReceiverStatus.IDLE, 500)
        assertEquals(
            CastRecoveryDecision.Reload(CastRecoveryPolicy.MAX_TOTAL_ATTEMPTS, 30_000),
            runtime.decisionFor(IdleReason.ERROR, false, false),
        )
    }

    /** The bound that keeps a dead URL from holding the proxy forever: a reload that ran stays spent,
     * even when the receiver plays briefly afterwards. */
    @Test
    fun `a reload that ran stays counted when the receiver plays afterwards`() = runTest {
        val runtime = CastRecoveryRuntime(backgroundScope, { active }, loaded::add)
        runtime.schedule(channel, CastRecoveryDecision.Reload(CastRecoveryPolicy.MAX_TOTAL_ATTEMPTS, 2_000))
        advanceTimeBy(2_001)
        runCurrent()
        assertEquals(listOf(channel), loaded)
        runtime.onStatus(ReceiverStatus.PLAYING, 3_000)
        runtime.onStatus(ReceiverStatus.IDLE, 3_500)
        assertEquals(CastRecoveryDecision.GiveUp, runtime.decisionFor(IdleReason.ERROR, false, false))
    }

    @Test
    fun `suspension keeps the cancelled reload counted`() = runTest {
        val runtime = CastRecoveryRuntime(backgroundScope, { active }, loaded::add)
        runtime.schedule(channel, CastRecoveryDecision.Reload(CastRecoveryPolicy.MAX_TOTAL_ATTEMPTS, 2_000))
        runtime.cancel()
        runtime.onStatus(ReceiverStatus.PLAYING, 0)
        runtime.onStatus(ReceiverStatus.IDLE, 500)
        assertEquals(CastRecoveryDecision.GiveUp, runtime.decisionFor(IdleReason.ERROR, false, false))
    }

    @Test
    fun `changing credentials for the same URL does not reload a stale channel`() = runTest {
        val runtime = CastRecoveryRuntime(backgroundScope, { active }, loaded::add)
        runtime.schedule(channel, CastRecoveryDecision.Reload(1, 2_000))
        active = channel.copy(userAgent = "Updated")
        advanceTimeBy(2_001)
        runCurrent()
        assertEquals(emptyList<CastChannel>(), loaded)
    }

    @Test
    fun `reset and suspension cancel reloads even after A B A`() = runTest {
        val runtime = CastRecoveryRuntime(backgroundScope, { active }, loaded::add)
        runtime.schedule(channel, CastRecoveryDecision.Reload(1, 2_000))
        active = channel.copy(index = 1)
        runtime.reset()
        active = channel
        advanceTimeBy(2_001)
        assertEquals(emptyList<CastChannel>(), loaded)
        runtime.schedule(channel, CastRecoveryDecision.Reload(1, 2_000))
        runtime.cancel()
        advanceTimeBy(2_001)
        assertEquals(emptyList<CastChannel>(), loaded)
    }

    @Test
    fun `replacement schedules one reload and healthy playback grants a new budget`() = runTest {
        val runtime = CastRecoveryRuntime(backgroundScope, { active }, loaded::add)
        runtime.schedule(channel, CastRecoveryDecision.Reload(1, 2_000))
        runtime.schedule(channel, CastRecoveryDecision.Reload(2, 2_000))
        advanceTimeBy(2_001)
        runCurrent()
        assertEquals(listOf(channel), loaded)
        runtime.onStatus(ReceiverStatus.PLAYING, 3_000)
        runtime.onStatus(ReceiverStatus.IDLE, 63_000)
        assertEquals(CastRecoveryDecision.Reload(1, 2_000), runtime.decisionFor(IdleReason.ERROR, false, false))
    }
}
