package app.zorik.player.player

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** What [PlayerPlaybackControls] reads from the rest of the player when it decides. */
internal class PlaybackControlInputs(
    val wrapAround: () -> Boolean,
    val isRemoteCasting: () -> Boolean,
    val isInBackground: () -> Boolean,
    /** The sleep timer has stopped playback until the user starts it again. */
    val isAsleep: () -> Boolean,
    /** Undoes the sleep timer's stop, ahead of a play the user asked for. */
    val wakeUp: () -> Unit,
    /** The system media session reads the controls too; it is told when they change. */
    val refreshSessionCommands: () -> Unit,
)

/**
 * Which playback controls work right now - play/pause, seek, next/previous - for the player's own
 * buttons and for the system media session alike, and what a play/pause press does.
 */
@UnstableApi
internal class PlayerPlaybackControls(
    private val engine: ExoPlayer,
    private val session: PlayerSessionStateMachine,
    private val uiState: MutableStateFlow<PlayerUiState>,
    private val inputs: PlaybackControlInputs,
) {
    private val hasEndedLocalVideo: Boolean get() = uiState.value.currentChannel?.localVideo != null &&
        engine.playbackState == Player.STATE_ENDED

    /** Read engine intent at invocation time, so rapid taps and buffering can both be paused. */
    fun toggle() {
        setIntent(inputs.isAsleep() || !engine.playWhenReady)
    }

    fun setIntent(play: Boolean) {
        val capabilities = capabilities()
        if (!capabilities.canPlayPause) return
        val needsPrepare = play && (inputs.isAsleep() || engine.playbackState == Player.STATE_IDLE)
        if (needsPrepare && !capabilities.canPrepare) return
        if (play && inputs.isAsleep()) {
            inputs.wakeUp()
            engine.prepare()
        } else if (play) {
            if (engine.playbackState == Player.STATE_IDLE) engine.prepare()
            else if (hasEndedLocalVideo) engine.seekToDefaultPosition()
            engine.play()
        } else engine.pause()
        sync()
    }

    fun policy(): SessionPlayerControls {
        val hasChannel = session.hasCurrentChannel
        val isRemoteCasting = inputs.isRemoteCasting()
        val local = hasChannel && !isRemoteCasting && !inputs.isInBackground()
        val navigable = hasChannel && (isRemoteCasting || !inputs.isInBackground())
        return SessionPlayerControls(
            canPlay = local && !uiState.value.fatalError,
            canStop = local,
            canSeek = local && !uiState.value.fatalError && SeekPolicy.canSeek(
                engine.isCurrentMediaItemLive, engine.isCurrentMediaItemSeekable, isRemoteCasting,
            ),
            canGoNext = navigable && session.nextIndex(inputs.wrapAround()) != null,
            canGoPrevious = navigable && session.previousIndex(inputs.wrapAround()) != null,
        )
    }

    fun capabilities(): PlaybackCapabilities = policy().resolve(engine::isCommandAvailable)

    /** Publishes the controls to the UI, the network-activity gate and the media session. */
    fun sync() {
        val hasChannel = session.hasCurrentChannel
        val capabilities = capabilities()
        uiState.update {
            it.copy(
                wantsToPlay = hasChannel && engine.playWhenReady,
                canControlPlayback = capabilities.canPlayPause,
                canSeek = capabilities.canSeek,
                canGoNext = capabilities.canGoNext,
                canGoPrevious = capabilities.canGoPrevious,
            )
        }
        PlaybackActivity.setActive(
            PlaybackActivityPolicy.protectNetwork(
                hasChannel = hasChannel,
                wantsToPlay = engine.playWhenReady,
                ended = engine.playbackState == Player.STATE_ENDED,
                fatalError = uiState.value.fatalError,
                remote = inputs.isRemoteCasting(),
            ),
        )
        inputs.refreshSessionCommands()
    }
}
