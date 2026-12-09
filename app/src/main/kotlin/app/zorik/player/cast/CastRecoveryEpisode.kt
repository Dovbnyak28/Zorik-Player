package app.zorik.player.cast

/**
 * Mutable state for one channel's recovery episode, deliberately independent of the Cast SDK.
 *
 * [CastRecoveryRuntime] owns the coroutines and asks this state machine for decisions;
 * this class owns only the inputs that decide the next recovery action. Keeping the
 * attempt counter and PLAYING window together prevents their reset rules from drifting apart.
 */
internal class CastRecoveryEpisode {
    private var attempts = 0
    private var playingSinceMillis: Long? = null

    fun reset() {
        attempts = 0
        playingSinceMillis = null
    }

    /** Applies a receiver status and returns the stable PLAYING duration that preceded it. */
    fun onStatus(status: ReceiverStatus, nowMillis: Long): Long {
        val transition = PlayingWindowPolicy.transition(playingSinceMillis, status, nowMillis)
        if (CastRecoveryPolicy.shouldResetAttemptCounter(transition.stableBeforeTransitionMillis)) {
            attempts = 0
        }
        playingSinceMillis = transition.nextStartMillis
        return transition.stableBeforeTransitionMillis
    }

    fun decisionFor(
        idleReason: IdleReason,
        isConfirmedIncompatible: Boolean,
        selfInitiated: Boolean,
        isOriginRejected: Boolean = false,
    ): CastRecoveryDecision = CastRecoveryPolicy.onReceiverIdle(
        idleReason = idleReason,
        isConfirmedIncompatible = isConfirmedIncompatible,
        attemptsSoFar = attempts,
        selfInitiated = selfInitiated,
        isOriginRejected = isOriginRejected,
    )

    fun scheduled(decision: CastRecoveryDecision.Reload) {
        attempts = decision.attempt
    }

    /** Gives back [decision]'s attempt when its reload never ran - unless the counter has since
     * moved on (a stable-playback reset or a newer reload), which already decided the budget. */
    fun refund(decision: CastRecoveryDecision.Reload) {
        if (attempts == decision.attempt) attempts = decision.attempt - 1
    }
}
