package app.zorik.player.cast

/** What to do about a receiver that went IDLE (ERROR, or FINISHED - which for this app's
 * exclusively-live channels always means an unexpected drop, never a legitimate end of content). */
sealed interface CastRecoveryDecision {
    data class Reload(val attempt: Int, val backoffMillis: Long) : CastRecoveryDecision
    data object GiveUp : CastRecoveryDecision
    data object Ignore : CastRecoveryDecision
}

/**
 * A receiver that goes idle mid-playback is often just a momentary hiccup (a brief network blip on
 * the TV's own Wi-Fi, an origin server hiccup) rather than a real failure - reloading the exact
 * same channel a few seconds later frequently just works, and is far less disruptive than falling
 * back to local playback and making the user re-select the channel on the TV. This is purely about
 * *whether and when* to retry; the actual reload (same delivery mode, same URL) is
 * [app.zorik.player.cast.CastSessionRepository]'s job.
 */
object CastRecoveryPolicy {
    /** Number of fast retries before the slower, still bounded recovery phase. */
    const val MAX_ATTEMPTS = 3
    const val MAX_TOTAL_ATTEMPTS = 8
    const val STABLE_PLAYING_RESET_MILLIS = 60_000L
    private const val BACKOFF_1_MILLIS = 2_000L
    private const val BACKOFF_2_MILLIS = 4_000L
    private const val BACKOFF_3_MILLIS = 8_000L
    private const val STEADY_STATE_BACKOFF_MILLIS = 30_000L
    private val BACKOFF_MILLIS = listOf(BACKOFF_1_MILLIS, BACKOFF_2_MILLIS, BACKOFF_3_MILLIS)

    /**
     * [attemptsSoFar] is the number of reload attempts already made in the current failure episode
     * (0 for the first failure since the channel started, or since the last [STABLE_PLAYING_RESET_MILLIS]
     * of continuous PLAYING - see [shouldResetAttemptCounter]). [isConfirmedIncompatible] mirrors
     * [CastPlaybackState.codecIncompatibility] being non-null: a confirmed MPEG-2 verdict means
     * reloading can never help (see [app.zorik.player.proxy.RawTsRemuxActivation]'s own doc), so
     * there is nothing to retry. Other failures get [MAX_TOTAL_ATTEMPTS] attempts per episode:
     * a permanently expired URL must not retain the proxy's foreground service and wake locks
     * indefinitely. Only reloads that run count: one cancelled because the receiver resumed PLAYING
     * on its own is refunded (see [CastRecoveryRuntime]), and a dead URL never plays. A fresh
     * channel selection or a minute of healthy playback resets this budget.
     * [selfInitiated] mirrors the same flag [CastReceiverStatusReducer.reduce] uses - an IDLE this
     * app itself caused (by issuing a new load) is not a failure to recover from at all.
     * [isOriginRejected] mirrors [CastPlaybackState.originRejected]: the origin said the stream is
     * not there (see [OriginRejectionPolicy]), so reloading the same URL cannot help either.
     */
    fun onReceiverIdle(
        idleReason: IdleReason,
        isConfirmedIncompatible: Boolean,
        attemptsSoFar: Int,
        selfInitiated: Boolean,
        isOriginRejected: Boolean = false,
    ): CastRecoveryDecision {
        val isRecoverableReason = idleReason == IdleReason.ERROR || idleReason == IdleReason.FINISHED
        val cannotHelp = isConfirmedIncompatible || isOriginRejected
        return when {
            selfInitiated || !isRecoverableReason -> CastRecoveryDecision.Ignore
            cannotHelp || attemptsSoFar >= MAX_TOTAL_ATTEMPTS -> CastRecoveryDecision.GiveUp
            else -> {
                val nextAttempt = attemptsSoFar + 1
                val backoff = BACKOFF_MILLIS.getOrElse(attemptsSoFar) { STEADY_STATE_BACKOFF_MILLIS }
                CastRecoveryDecision.Reload(attempt = nextAttempt, backoffMillis = backoff)
            }
        }
    }

    /** Whether [stablePlayingMillis] of continuous PLAYING is long enough that a *new* failure
     * should get a fresh attempt budget instead of continuing to count against whatever attempts
     * were already spent on a previous, now long-resolved episode. */
    fun shouldResetAttemptCounter(stablePlayingMillis: Long): Boolean =
        stablePlayingMillis >= STABLE_PLAYING_RESET_MILLIS
}
