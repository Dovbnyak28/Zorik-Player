package app.zorik.player.cast

import app.zorik.player.core.cast.CastCompatibilityVerdict
import app.zorik.player.core.cast.CodecDisplayName
import app.zorik.player.core.cast.VideoCodec

enum class CastLoadPhase { IDLE, LOADING, LOADED, FAILED }

/** Mirrors the receiver's actual playback state, plus a synthetic DISCONNECTED for session loss. */
enum class ReceiverStatus { BUFFERING, PLAYING, PAUSED, IDLE, DISCONNECTED }

enum class IdleReason { NONE, FINISHED, ERROR, CANCELLED, INTERRUPTED }

/** Surfaced when [app.zorik.player.core.cast.CastCompatibilityPolicy] finds a codec that
 * hard-blocks casting (MPEG-2 video
 * only, see [CastCompatibilityVerdict.IncompatibleVideo]) - proxy fallback would not help (it
 * re-serves the same codecs, see docs/PROXY_RULES.md), so this is shown to the user - naming the
 * actual codec (see [CodecDisplayName]) rather than a vague "not supported" - instead of silently
 * retrying. Cleared whenever a new channel starts casting. */
sealed interface CodecIncompatibility {
    data class Video(val codec: VideoCodec) : CodecIncompatibility
}

data class CastPlaybackState(
    val receiverName: String? = null,
    val isSessionConnected: Boolean = false,
    val loadPhase: CastLoadPhase = CastLoadPhase.IDLE,
    val receiverStatus: ReceiverStatus = ReceiverStatus.DISCONNECTED,
    val idleReason: IdleReason = IdleReason.NONE,
    val pendingChannelIndex: Int? = null,
    val deliveryMode: CastDeliveryMode = CastDeliveryMode.Direct,
    val codecIncompatibility: CodecIncompatibility? = null,
    // The receiver went idle/error even after falling back to the proxy - unlike
    // codecIncompatibility, this covers everything else that can go wrong (the proxy URL
    // unreachable from the receiver's network, a malformed playlist, etc.), where retrying
    // wouldn't obviously help either. Previously this only logged a debug line - from the user's
    // side, casting silently reverting to local playback with no explanation looked identical to
    // "casting doesn't work at all".
    val receiverLoadFailed: Boolean = false,
    // A non-blocking codec hint from CastCompatibilityPolicy.LikelyCompatible - never prevents a
    // cast attempt, only picked up if receiverLoadFailed ends up true, so the failure message can
    // name a likely cause instead of a generic "couldn't cast" with no explanation.
    val likelyCompatibilityHint: CastCompatibilityVerdict.LikelyCompatible? = null,
    // True while CastRecoveryPolicy is retrying a receiver that went idle mid-playback - see
    // CastSessionRepository.tryRecover. Shown to the user instead of silently bouncing to local
    // playback and back on a transient hiccup that a same-channel reload will likely fix.
    val isRecovering: Boolean = false,
    // True once the retries in isRecovering are demonstrably not getting anywhere: the receiver has
    // never played a millisecond, the proxy fallback has already been taken, and the fast attempts
    // are spent (see CastStatusMessagePolicy.isRecoveringWithoutPlayback). Slower retries continue - this
    // only decides whether the user is shown "recovering" or the actual likely cause, which until
    // is shown until the bounded recovery budget succeeds or is exhausted.
    val recoveringWithoutPlayback: Boolean = false,
    // True when a proxy fallback was needed but the phone has no IPv4 LAN address to serve it from
    // (an IPv6-only network - see data/cast/LocalNetworkAddress.kt) - unlike every other failure
    // here, retrying can never fix this, so it's surfaced as its own explicit message instead of
    // silently giving up. The direct attempt itself is never cancelled because of this.
    val proxyUnavailableIpv4Only: Boolean = false,
    // The origin answered this channel's own URL with 404 or 410 through the proxy (see
    // OriginRejectionPolicy). The next receiver error gives up instead of reloading, and the give-up
    // is not recorded against the receiver: the stream is gone for every device. Reset per channel.
    val originRejected: Boolean = false,
    val isSessionSuspended: Boolean = false,
)

sealed interface CastLoadResult {
    data object Success : CastLoadResult
    data class Failure(val reason: String) : CastLoadResult
}

/**
 * Signals for the caller to act on; the reducers themselves never touch the player, disk, or
 * network directly.
 */
sealed interface CastSideEffect {
    data object PauseLocalPlayer : CastSideEffect
    data object ResumeLocalPlayer : CastSideEffect
    data class RecordIncompatibility(val reason: String) : CastSideEffect
    data object CloseProxySession : CastSideEffect
    data class ApplyPendingChannelSwitch(val index: Int) : CastSideEffect
}

data class CastReducerResult(val state: CastPlaybackState, val effects: List<CastSideEffect> = emptyList())
