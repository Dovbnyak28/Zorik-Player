package app.zorik.player.cast

import app.zorik.player.media.LocalVideo

/**
 * Everything [CastSessionRepository] needs about the channel being cast. A value type rather than a
 * parameter list because it is exactly the same set of fields in both directions - the caller
 * describing a channel, and the repository remembering the active one - and that list had grown
 * long enough that the two were only kept in step by hand.
 */
data class CastChannel(
    val index: Int,
    val streamUrl: String,
    val title: String,
    val userAgent: String? = null,
    val referrer: String? = null,
    /** The channel's artwork URL, shown on the receiver - see [CastMediaLoader]. Resolved by the
     * caller from an explicitly user-added icon pack, never playlist/EPG/default artwork.
     * See [app.zorik.player.icons.CastArtworkPolicy]. Not part of
     * [LoadRetryContext] because nothing about *retrying* depends on it: a wrong thumbnail on a
     * racing channel switch is cosmetic, where a wrong stream URL would not be. */
    val logoUrl: String? = null,
    val localVideo: LocalVideo? = null,
)

/** What a failed direct load needs to be retried on the proxy - see [CastReceiverLoader]. */
internal data class LoadRetryContext(
    val streamUrl: String,
    val title: String,
    val userAgent: String?,
    val referrer: String?,
)

internal fun CastChannel.retryContext() = LoadRetryContext(streamUrl, title, userAgent, referrer)
