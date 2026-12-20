package app.zorik.player.player

import app.zorik.player.dlna.DlnaConnectionState
import app.zorik.player.dlna.DlnaSessionRepository
import app.zorik.player.log.AppLog
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.playlist.streamRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

private const val TAG = "PlayerViewModel"

/** What the local player does when a receiver takes the stream or lets go of it. */
internal class RemoteTargetHooks(
    /**
     * Stops the local player and its pending recovery. stop(), not pause(): a paused live stream
     * keeps its upstream connection (and often keeps buffering), and IPTV providers routinely
     * enforce ONE connection per account - as long as the phone holds that slot, the receiver's own
     * fetch (direct mode) or the proxy's remux reader can never get a working connection, so
     * casting starves forever. The media item survives stop(), and [handBack]'s prepare()+play()
     * fully recovers from it. Stall recovery cannot fight this: it is disabled while casting.
     */
    val standDown: () -> Unit,
    /** Takes the stream back onto the phone - see PlayerViewModel.resumeLocalPlayback. */
    val handBack: () -> Unit,
    val applyPendingSwitch: (index: Int) -> Unit,
    val publishCast: (PlayerCastState) -> Unit,
    /** A receiver came or went: recompute seekability and the playback controls. */
    val refresh: () -> Unit,
)

/**
 * The two remote targets the local player stands down for, Chromecast and DLNA: the edges at which
 * it does so, and what both are told about the current channel.
 *
 * DLNA is a second, independent cast target (see dlna/DlnaSessionRepository) - a receiver only
 * ever reachable one way or the other, never both, but nothing enforces that here: as far as the
 * player is concerned there are simply two reasons the local player might have to stand down.
 * [isRemoteCasting] is what the player checks, so a new target would only need to be OR'd in there.
 */
internal class PlayerRemoteTargets(
    private val scope: CoroutineScope,
    private val castPort: PlayerCastPort,
    private val dlnaRepository: DlnaSessionRepository,
    private val hooks: RemoteTargetHooks,
) {
    var isCasting: Boolean = false
        private set

    /** Last Chromecast connection edge observed by the player. Cast side effects are one-shot
     * hints; this edge is the state-driven safety net when a SharedFlow event is emitted while
     * the collector is busy or temporarily absent. */
    private var observedCastConnection = false

    var isDlnaCasting: Boolean = false
        private set

    val isRemoteCasting: Boolean get() = isCasting || isDlnaCasting

    fun onCastState(state: PlayerCastState) {
        val wasCasting = observedCastConnection
        isCasting = state.isConnected
        if (state.isConnected && !wasCasting) {
            // A missed PauseLocalPlayer must not leave the phone consuming the origin in
            // parallel with the receiver. Stop is idempotent and the media item remains
            // available for a later hand-back.
            hooks.standDown()
        } else if (!state.isConnected && wasCasting &&
            LocalPlaybackPolicy.shouldResumeAfterDisconnect(
                isChromecastActive = false,
                isDlnaActive = isDlnaCasting,
            )
        ) {
            // ResumeLocalPlayer is also delivered as an event, but this state edge makes
            // hand-back reliable when that one-shot event was dropped by SharedFlow. Give
            // the side-effect collector one dispatcher turn first, so ApplyPendingChannel-
            // Switch is handled before the resumed player starts the old channel.
            scope.launch {
                yield()
                if (!isCasting && !isDlnaCasting && !observedCastConnection) {
                    hooks.handBack()
                }
            }
        }
        observedCastConnection = state.isConnected
        hooks.publishCast(state)
        hooks.refresh()
    }

    /**
     * DLNA has no receiver-status callbacks to reduce over the way Cast does (see
     * [onCastSideEffect] and `docs/DLNA.md`), so local playback is driven straight off the
     * connected/disconnected edge instead - with the same stop(), not pause(), that
     * [RemoteTargetHooks.standDown] explains.
     */
    fun onDlnaState(state: DlnaConnectionState) {
        val isConnected = state.connectedDevice != null || state.isConnecting
        if (isConnected == isDlnaCasting) return
        isDlnaCasting = isConnected
        if (isConnected) {
            hooks.standDown()
        } else if (
            // isCasting, not "nothing else is connected": a Chromecast session can still be running,
            // and resuming here would put the same stream on the phone and the receiver at once -
            // audible twice, and the phone takes the origin's one allowed connection, starving the
            // receiver that was playing fine a second ago. See LocalPlaybackPolicy.
            LocalPlaybackPolicy.shouldResumeAfterDisconnect(
                isChromecastActive = isCasting,
                isDlnaActive = false,
            )
        ) {
            hooks.handBack()
        }
        hooks.refresh()
    }

    fun onCastSideEffect(effect: PlayerCastSideEffect) {
        when (effect) {
            PlayerCastSideEffect.PauseLocalPlayer -> hooks.standDown()
            PlayerCastSideEffect.ResumeLocalPlayer -> if (
                // A DLNA renderer can still be playing: the two targets are connected and dropped
                // independently, so "the cast ended" is not "nothing is playing remotely". Resuming
                // anyway puts the same stream on the phone and the renderer at once, and the phone
                // takes the origin's one allowed connection - the renderer then starves. See
                // LocalPlaybackPolicy.
                //
                // isChromecastActive is passed as false rather than read from isCasting: this
                // effect *is* the end of the cast, and it arrives on a different flow from the one
                // that clears that flag, with no ordering between them. Reading it here would
                // sometimes see a session that is already over and leave the phone silent.
                LocalPlaybackPolicy.shouldResumeAfterDisconnect(
                    isChromecastActive = false,
                    isDlnaActive = isDlnaCasting,
                )
            ) {
                hooks.handBack()
            }
            is PlayerCastSideEffect.ApplyPendingChannelSwitch -> hooks.applyPendingSwitch(effect.index)
            is PlayerCastSideEffect.RecordIncompatibility ->
                AppLog.d(TAG) { "Cast incompatibility recorded: ${effect.reason}" }
            PlayerCastSideEffect.CloseProxySession -> Unit // The Cast adapter owns and closes the proxy itself.
        }
    }

    /** Tells both receivers which channel is now current. */
    fun setActiveChannel(index: Int, channel: M3uChannel, logoUrl: String?) {
        val request = channel.streamRequest()
        castPort.setActiveChannel(
            PlayerCastChannel(
                index = index,
                streamUrl = request.url,
                title = channel.displayName,
                userAgent = request.userAgent,
                referrer = request.referrer,
                logoUrl = logoUrl,
                localVideo = channel.localVideo,
            ),
        )
        // No-op unless a DLNA renderer is actually connected. Unconditional on purpose: the local
        // player has already stood down for a remote target, so without this a channel switch
        // during a DLNA cast would change nothing anywhere - the TV keeps the old channel and the
        // phone plays nothing.
        dlnaRepository.setActiveChannel(
            request.url, channel.displayName, request.userAgent, request.referrer, channel.localVideo,
        )
    }

    /** Ends playback on both receivers. */
    fun stopPlayback() {
        castPort.stopPlayback()
        dlnaRepository.stop()
    }

    /** Test seam: production changes these only through the collectors above. */
    fun setForTest(chromecast: Boolean, dlna: Boolean) {
        isCasting = chromecast
        isDlnaCasting = dlna
    }
}
