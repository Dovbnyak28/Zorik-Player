package app.zorik.player.player

import android.os.SystemClock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Owned by the playback ViewModel, not by whichever full/mini screen currently renders it. */
class PlayerSleepTimer(
    private val scope: CoroutineScope,
    // A casting phone may suspend. Uptime/nanoTime excludes that time and extends the timer;
    // elapsedRealtime lets the first tick after wake observe the original elapsed deadline.
    private val nowMillis: () -> Long = SystemClock::elapsedRealtime,
    /**
     * Held while [keepCpuAwake] says so. The countdown ticks on the main thread's delays, which stop
     * while the CPU sleeps. During a cast nothing on the phone plays and holds it awake, so with the
     * screen off the phone slept through the deadline and the TV played on until it was woken.
     */
    private val cpu: CpuWakeLock = CpuWakeLock.None,
    private val keepCpuAwake: () -> Boolean = { false },
    private val onExpire: () -> Unit,
) {
    private var timerJob: Job? = null
    private var holdsCpu = false
    private val remaining = MutableStateFlow<Long?>(null)
    val remainingMillis = remaining.asStateFlow()

    fun start(duration: Duration) {
        cancel()
        val end = SleepTimerCalculator.endTimeMillis(nowMillis(), duration)
        remaining.value = duration.inWholeMilliseconds.coerceAtLeast(0)
        timerJob = scope.launch {
            val run = coroutineContext.job
            try {
                while (!SleepTimerCalculator.hasExpired(nowMillis(), end)) {
                    val left = SleepTimerCalculator.remainingMillis(nowMillis(), end)
                    remaining.value = left
                    holdCpuWhileNeeded(left)
                    delay(TICK_MILLIS)
                }
            } catch (cancelled: CancellationException) {
                // The owner went away mid-countdown. cancel() has already let go of the CPU, and a
                // timer that replaced this one may hold it now: only a run still current releases.
                if (timerJob === run) releaseCpu()
                throw cancelled
            }
            // Not released: the lock runs out on its own EXPIRY_GRACE_MILLIS after the deadline,
            // so the stop below still leaves the phone. A new start() takes the lock over.
            holdsCpu = false
            remaining.value = null
            onExpire()
        }
    }

    fun cancel() {
        timerJob?.cancel()
        timerJob = null
        remaining.value = null
        releaseCpu()
    }

    /** Asked every tick, so a cast that starts or ends mid-countdown takes or frees the CPU. */
    private fun holdCpuWhileNeeded(leftMillis: Long) {
        val wanted = keepCpuAwake()
        if (wanted && !holdsCpu) cpu.hold(leftMillis + EXPIRY_GRACE_MILLIS)
        if (!wanted && holdsCpu) cpu.release()
        holdsCpu = wanted
    }

    private fun releaseCpu() {
        if (holdsCpu) cpu.release()
        holdsCpu = false
    }

    internal companion object {
        /** How long the CPU stays up past the deadline: the stop goes out on other threads (Cast
         * through Play services, DLNA over HTTP), and a phone asleep again would hold it back. */
        const val EXPIRY_GRACE_MILLIS = 15_000L
    }
}

private const val TICK_MILLIS = 1_000L
