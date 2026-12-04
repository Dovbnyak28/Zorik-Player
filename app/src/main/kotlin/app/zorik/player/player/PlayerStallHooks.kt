package app.zorik.player.player

import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.zorik.player.data.prefs.AppPreferences
import app.zorik.player.log.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

private const val TAG = "PlayerViewModel"

/**
 * What [PlayerStallRecovery] reads from the engine and does to it. That class owns the timing and
 * stays free of Media3 (scripts/check-architecture-boundaries.sh); this is the Media3 side.
 */
@UnstableApi
internal class PlayerStallHooks(
    private val engine: ExoPlayer,
    private val preferences: AppPreferences,
    private val uiState: MutableStateFlow<PlayerUiState>,
    private val retryScheduler: PlayerRetryScheduler,
    /** False while a receiver owns playback, with no channel, or after a fatal error. */
    private val mayRecover: () -> Boolean,
    private val syncControls: () -> Unit,
) {
    fun observe(): PlayerStallObservation = PlayerStallObservation(
        tick = StallDetectionPolicy.Tick(
            nowMillis = SystemClock.elapsedRealtime(),
            positionMs = engine.currentPosition,
            phase = when (engine.playbackState) {
                Player.STATE_BUFFERING -> StallDetectionPolicy.PlaybackPhase.BUFFERING
                Player.STATE_READY -> StallDetectionPolicy.PlaybackPhase.READY
                else -> StallDetectionPolicy.PlaybackPhase.OTHER
            },
            playWhenReady = engine.playWhenReady,
            isLive = engine.isCurrentMediaItemLive,
        ),
        thresholdMillis = StallDetectionPolicy.thresholdMillisFor(preferences.effectiveBufferSize),
        mayRecover = mayRecover(),
    )

    fun apply(effect: PlayerSessionStateMachine.StallEffect) {
        when (effect) {
            PlayerSessionStateMachine.StallEffect.None -> Unit
            PlayerSessionStateMachine.StallEffect.ClearRecoveryIndicator -> {
                if (uiState.value.isRecoveringPlayback) {
                    uiState.update { it.copy(isRecoveringPlayback = false, stallRecoveryAttempt = 0) }
                }
            }
            PlayerSessionStateMachine.StallEffect.GiveUp -> {
                retryScheduler.cancel()
                engine.stop()
                uiState.update {
                    it.copy(
                        fatalError = true,
                        isBuffering = false,
                        isRecoveringPlayback = false,
                        autoSkipRecovery = null,
                    )
                }
                syncControls()
            }
            is PlayerSessionStateMachine.StallEffect.ScheduleRecovery -> {
                uiState.update { it.copy(isRecoveringPlayback = true, stallRecoveryAttempt = effect.attempt) }
                AppLog.d(TAG) { "Silent-stall recovery attempt ${effect.attempt} in ${effect.delayMillis}ms" }
            }
        }
    }

    fun recover(kind: StallRecoveryKind) {
        when (kind) {
            StallRecoveryKind.LIGHT -> {
                engine.seekToDefaultPosition()
                engine.prepare()
            }
            StallRecoveryKind.HEAVY -> {
                engine.stop()
                engine.prepare()
                engine.play()
            }
        }
    }
}
