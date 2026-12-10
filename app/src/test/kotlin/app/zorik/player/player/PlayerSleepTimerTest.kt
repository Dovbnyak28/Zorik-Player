package app.zorik.player.player

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlayerSleepTimerTest {
    @Test fun `expires exactly once without any UI collector`() = runTest {
        var expirations = 0
        val timer = PlayerSleepTimer(this, { testScheduler.currentTime }) { expirations++ }
        timer.start(3.seconds)
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(1, expirations)
        assertNull(timer.remainingMillis.value)
        advanceTimeBy(10_000)
        assertEquals(1, expirations)
    }

    @Test fun `replacement cancels old deadline and explicit close cancels the new deadline`() = runTest {
        var expirations = 0
        val timer = PlayerSleepTimer(this, { testScheduler.currentTime }) { expirations++ }
        timer.start(2.seconds)
        advanceTimeBy(1_000)
        timer.start(5.seconds)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(0, expirations)
        timer.cancel()
        advanceTimeBy(10_000)
        assertNull(timer.remainingMillis.value)
        assertEquals(0, expirations)
    }

    @Test fun `destroying owner cancels deadline`() = runTest {
        val owner = Job()
        var expirations = 0
        val timer = PlayerSleepTimer(
            CoroutineScope(coroutineContext + owner), { testScheduler.currentTime },
        ) { expirations++ }
        timer.start(2.seconds)
        runCurrent()
        owner.cancel()
        advanceTimeBy(3_000)
        assertEquals(0, expirations)
    }

    @Test fun `a cast keeps the CPU up past the deadline so the stop can leave the phone`() = runTest {
        val cpu = RecordingCpu()
        var expirations = 0
        val timer = PlayerSleepTimer(this, { testScheduler.currentTime }, cpu, { true }) { expirations++ }
        timer.start(3.seconds)
        runCurrent()
        assertEquals(listOf(3_000 + PlayerSleepTimer.EXPIRY_GRACE_MILLIS), cpu.holds)
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(1, expirations)
        // Left to run out on its own timeout rather than released under the stop.
        assertTrue(cpu.held)
        assertEquals(listOf(3_000 + PlayerSleepTimer.EXPIRY_GRACE_MILLIS), cpu.holds)
    }

    @Test fun `a countdown on the phone never takes the CPU`() = runTest {
        val cpu = RecordingCpu()
        val timer = PlayerSleepTimer(this, { testScheduler.currentTime }, cpu, { false }) {}
        timer.start(3.seconds)
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(emptyList<Long>(), cpu.holds)
        assertEquals(0, cpu.releases)
    }

    @Test fun `a cast that starts mid-countdown holds the CPU for what is left and frees it when it ends`() =
        runTest {
            val cpu = RecordingCpu()
            var casting = false
            val timer = PlayerSleepTimer(this, { testScheduler.currentTime }, cpu, { casting }) {}
            timer.start(10.seconds)
            runCurrent()
            assertEquals(emptyList<Long>(), cpu.holds)
            casting = true
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(listOf(9_000 + PlayerSleepTimer.EXPIRY_GRACE_MILLIS), cpu.holds)
            casting = false
            advanceTimeBy(1_000)
            runCurrent()
            assertFalse(cpu.held)
            assertEquals(1, cpu.releases)
            timer.cancel()
            assertEquals(1, cpu.releases)
        }

    @Test fun `cancelling or replacing a countdown during a cast leaves only the new one holding the CPU`() =
        runTest {
            val cpu = RecordingCpu()
            val timer = PlayerSleepTimer(this, { testScheduler.currentTime }, cpu, { true }) {}
            timer.start(5.seconds)
            runCurrent()
            timer.start(10.seconds)
            runCurrent()
            assertEquals(1, cpu.releases)
            assertEquals(listOf(5_000L, 10_000L).map { it + PlayerSleepTimer.EXPIRY_GRACE_MILLIS }, cpu.holds)
            advanceTimeBy(1_000)
            runCurrent()
            assertTrue("The replaced countdown's cancellation must not free the new hold", cpu.held)
            timer.cancel()
            assertFalse(cpu.held)
            assertEquals(2, cpu.releases)
        }

    @Test fun `the owner going away mid-cast frees the CPU`() = runTest {
        val owner = Job()
        val cpu = RecordingCpu()
        val timer = PlayerSleepTimer(
            CoroutineScope(coroutineContext + owner), { testScheduler.currentTime }, cpu, { true },
        ) {}
        timer.start(30.seconds)
        runCurrent()
        assertTrue(cpu.held)
        owner.cancel()
        runCurrent()
        assertFalse(cpu.held)
    }

    private class RecordingCpu : CpuWakeLock {
        val holds = mutableListOf<Long>()
        var releases = 0
        var held = false

        override fun hold(timeoutMillis: Long) {
            holds += timeoutMillis
            held = true
        }

        override fun release() {
            releases++
            held = false
        }
    }
}
