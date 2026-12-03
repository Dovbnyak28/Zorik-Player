package app.zorik.player.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.zorik.player.log.AppLog

private const val TAG = "PlayerViewModel"

/**
 * Whether the app is on screen, and the local playback it owes for when it returns.
 *
 * [BackgroundPlaybackPolicy] and [LocalPlaybackRetryPolicy] decide; this class remembers what they
 * decided, and pays what is owed when the app comes back.
 */
@UnstableApi
internal class PlayerForeground(
    private val engine: ExoPlayer,
    private val isRemoteCasting: () -> Boolean,
    /** The sleep timer has stopped playback until the user starts it again. */
    private val isAsleep: () -> Boolean,
    private val hasChannel: () -> Boolean,
    /** False for a local video file, which a hand-back must not start by itself. */
    private val autoplays: () -> Boolean,
    private val syncControls: () -> Unit,
) {
    /** True only between a pause this app made because the screen went away and the resume that
     * undoes it - see [BackgroundPlaybackPolicy.shouldResumeOnStart]. */
    private var pausedForBackground = false

    /** Whether the app is off screen. Distinct from [pausedForBackground], which records only the
     * narrower fact that *this policy* was what paused: while casting nothing is paused at all, and
     * that is precisely when [resumeLocal] needs to know the phone is away. */
    var isInBackground = false
        private set

    /** A local resume a cast handed back while the app was off screen, owed until it returns - see
     * [resumeLocal]. */
    private var resumeLocalWhenForeground = false

    /** A delayed error retry that became ready while the app was off screen. Kept separate from a
     * receiver handback because the events that create and cancel them are different, even though
     * both are paid by one fresh prepare/play on return. */
    private var retryLocalWhenForeground = false

    /** Nothing is owed any more: the stream is gone, or the sleep timer stopped it. */
    fun forgetOwed() {
        pausedForBackground = false
        resumeLocalWhenForeground = false
        retryLocalWhenForeground = false
    }

    /** A local file played to its end: there is neither a pause to undo nor a resume to pay. */
    fun forgetResume() {
        pausedForBackground = false
        resumeLocalWhenForeground = false
    }

    /** The retry was for a channel or an owner that no longer applies. */
    fun forgetRetry() {
        retryLocalWhenForeground = false
    }

    /** Starts a newly requested channel now, or owes it to the return when the app is away. */
    fun playOrOwe() {
        if (isInBackground) resumeLocalWhenForeground = true else engine.play()
    }

    /**
     * Takes the stream back onto the phone after a receiver let go of it - deferred if the app is
     * not on screen to take it.
     *
     * Both cast paths end here (see [PlayerRemoteTargets]), and both used to `prepare()` + `play()`
     * on the spot. That is right when the user is looking at the player and wrong in the case that
     * reaches it just as often: casting and then putting the phone away is, in
     * [BackgroundPlaybackPolicy]'s own words, "the normal way to use a cast" - so the policy
     * deliberately does not pause on backgrounding while a cast is running, and the phone is off
     * screen with nothing paused when the TV is switched off. Playing then produced exactly what
     * that policy exists to prevent, arriving by a door it never sees: a live stream out of a
     * stopped activity, several megabits a minute, a wake lock and a Wi-Fi lock held, and audio
     * out of the speaker of a phone in somebody's pocket - with no notification to stop it,
     * because this app has no MediaSessionService.
     *
     * Deferred rather than dropped. Dropping it would leave the user returning to a player that is
     * simply dead - the media item is set but was never prepared (PlayerViewModel skips prepare
     * while casting) - so the resume is owed and [returnToForeground] pays it.
     *
     * While casting, the current channel's `prepare()` is skipped so the phone is not buffering the
     * same stream in parallel with the receiver. The media item is still set, just never prepared,
     * which is why `prepare()` has to come before `play()` here.
     */
    fun resumeLocal() {
        if (isAsleep() || !hasChannel()) return
        val autoplay = autoplays()
        if (!autoplay) engine.pause()
        if (isInBackground) {
            AppLog.d(TAG) { "Cast ended off screen - local playback owed until the app is back" }
            resumeLocalWhenForeground = autoplay
        } else {
            engine.prepare()
            if (autoplay) engine.play()
        }
    }

    fun performScheduledRetry() {
        when (
            LocalPlaybackRetryPolicy.decide(
                isRemoteCasting = isRemoteCasting(),
                isInBackground = isInBackground,
                wantsToPlay = engine.playWhenReady,
                pausedForBackground = pausedForBackground,
            )
        ) {
            LocalPlaybackRetryAction.PREPARE_NOW -> {
                retryLocalWhenForeground = false
                engine.prepare()
            }
            LocalPlaybackRetryAction.DEFER_UNTIL_FOREGROUND -> {
                AppLog.d(TAG) { "Playback retry became ready off screen - deferring until foreground" }
                retryLocalWhenForeground = true
            }
            LocalPlaybackRetryAction.DROP ->
                AppLog.d(TAG) { "Skipping stale playback retry: local playback is no longer wanted" }
        }
    }

    /** The app is no longer on screen. See [BackgroundPlaybackPolicy] for what this is preventing. */
    fun enterBackground(isInPictureInPicture: Boolean) {
        // Picture-in-picture is still a window the user is looking at, so it does not count as off
        // screen for the purposes of starting playback - same distinction the pause decision below
        // draws, for the same reason.
        isInBackground = !isInPictureInPicture
        syncControls()
        val shouldPause = BackgroundPlaybackPolicy.shouldPauseOnStop(
            // Both receivers own playback. Passing only the UI's Chromecast flag here made a
            // background/foreground round-trip call play() locally over an active DLNA session.
            isCasting = isRemoteCasting(),
            // playWhenReady, not isPlaying - see the policy: a stream that is still buffering is not
            // "playing", and would otherwise have gone on downloading from a stopped activity.
            wantsToPlay = engine.playWhenReady,
            isInPictureInPicture = isInPictureInPicture,
        )
        if (!shouldPause) return
        pausedForBackground = true
        engine.pause()
    }

    /** The app is visible again. Resumes only what [enterBackground] stopped, so a channel the
     * user paused themselves stays paused. */
    fun returnToForeground() {
        isInBackground = false
        syncControls()
        if (isAsleep()) return
        val shouldResume = BackgroundPlaybackPolicy.shouldResumeOnStart(
            pausedByPolicy = pausedForBackground,
            isCasting = isRemoteCasting(),
        )
        // Cleared either way: the pause it records has been answered for, and carrying it forward
        // would resume a later, unrelated backgrounding that the user had paused through.
        pausedForBackground = false
        // A cast that ended off screen left local playback owed instead of started - see
        // resumeLocal. Cleared either way, for the same reason as above, and only paid if nothing
        // has taken the stream back in the meantime.
        val owedLocalResume = resumeLocalWhenForeground
        resumeLocalWhenForeground = false
        val owedLocalRetry = retryLocalWhenForeground
        retryLocalWhenForeground = false
        when {
            (owedLocalResume || owedLocalRetry) && !isRemoteCasting() -> resumeLocal()
            shouldResume -> engine.play()
            else -> Unit
        }
    }
}
