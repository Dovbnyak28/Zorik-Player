package app.zorik.player.cast

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Owns the entire reload episode: budget, stable-playback window, pending job and invalidation.
 * The SDK adapter only executes reloads. All calls run on the owner's Main-bound scope.
 *
 * Only reloads that run are spent. A receiver that resumes PLAYING during the backoff recovered on
 * its own, so its pending reload is refunded; otherwise a stream that stutters but keeps coming back
 * reaches GiveUp without one reload having run. Every other cancellation keeps the attempt. */
internal class CastRecoveryRuntime(
    private val scope: CoroutineScope,
    private val activeChannel: () -> CastChannel?,
    private val reload: (CastChannel) -> Unit,
) {
    private val episode = CastRecoveryEpisode()
    private var pending: Job? = null
    /** The scheduled reload whose backoff has not ended yet; cleared once it runs or is cancelled. */
    private var unexecuted: CastRecoveryDecision.Reload? = null
    private var generation = 0L

    fun onStatus(status: ReceiverStatus, nowMillis: Long): Long {
        if (status == ReceiverStatus.PLAYING) {
            unexecuted?.let(episode::refund)
            cancel()
        }
        return episode.onStatus(status, nowMillis)
    }

    fun decisionFor(
        reason: IdleReason,
        incompatible: Boolean,
        selfInitiated: Boolean,
        originRejected: Boolean = false,
    ): CastRecoveryDecision = episode.decisionFor(reason, incompatible, selfInitiated, originRejected)

    fun schedule(channel: CastChannel, decision: CastRecoveryDecision.Reload) {
        cancel()
        episode.scheduled(decision)
        unexecuted = decision
        val expectedGeneration = generation
        pending = scope.launch {
            delay(decision.backoffMillis)
            if (expectedGeneration != generation) return@launch
            unexecuted = null
            if (channel == activeChannel()) reload(channel)
        }
    }

    /** Suspension keeps the budget but invalidates the delayed operation, even for A → B → A. */
    fun cancel() {
        generation++
        pending?.cancel()
        pending = null
        unexecuted = null
    }

    fun reset() {
        cancel()
        episode.reset()
    }
}
