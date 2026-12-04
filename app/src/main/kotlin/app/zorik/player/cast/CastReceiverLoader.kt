package app.zorik.player.cast

import app.zorik.player.core.cast.TsSourceKind
import app.zorik.player.log.AppLog
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

private const val TAG = "CastSessionRepository"

/**
 * Issues one load on the receiver, and turns the SDK's answer into a [CastLoadResult] for the
 * current request only. Remembers what that load expects back: its content id, so a status for an
 * older media item can be ignored, and that the next status change was caused by this app.
 */
@Suppress("LongParameterList") // One seam per collaborator of a load, each swapped by the tests.
internal class CastReceiverLoader(
    private val generation: CastLoadGeneration,
    private val client: () -> RemoteMediaClient?,
    private val activeChannel: () -> CastChannel?,
    private val state: MutableStateFlow<CastPlaybackState>,
    private val watchdogs: CastPlaybackWatchdogs,
    /** Frees the phone's own upstream connection - see [load]. */
    private val pauseLocalPlayer: () -> Unit,
    private val onResult: (CastLoadResult, LoadRetryContext) -> Unit,
) {
    // True only until the very next receiver status update - see CastReceiverStatusReducer.reduce.
    private var selfInitiatedTransition = false

    /** Content id of the receiver load whose status callbacks are currently relevant. */
    var expectedContentId: String? = null

    // Not a real cache (see cast/CastRecoveryPolicy and the diagnostic's own LruCache for that) -
    // just the most recently resolved sourceKind for the in-flight channel, so a load issued after
    // the diagnostic already answered (proxy fallback, a future reload) gets the right Cast
    // content-type instead of falling back to a URL guess. Reset per channel in startPlayback.
    var lastKnownSourceKind: TsSourceKind? = null

    /** Whether the status now arriving was caused by this app's own load; true once per load. */
    fun consumeSelfInitiated(): Boolean = selfInitiatedTransition.also { selfInitiatedTransition = false }

    /** The session ended: nothing issued so far is still expected. */
    fun forget() {
        selfInitiatedTransition = false
        lastKnownSourceKind = null
        expectedContentId = null
    }

    fun load(
        urlToLoad: String,
        context: LoadRetryContext,
        scheduleStallWatchdog: Boolean = true,
    ) {
        val client = client() ?: return
        val generation = generation.next()
        selfInitiatedTransition = true
        // Only a matching status callback can prove the new media is playing. Carrying the old
        // channel's PLAYING across load() lets both watchdogs settle even if this load never starts.
        // Clear the old idle reason too; this is pending media, not a terminal receiver event.
        state.update {
            it.copy(
                loadPhase = CastLoadPhase.LOADING, receiverStatus = ReceiverStatus.IDLE, idleReason = IdleReason.NONE,
            )
        }
        // Free the phone's own upstream connection BEFORE the receiver (or the proxy's remux
        // reader) needs one - waiting for the load-Success reducer to pause local playback is too
        // late for single-connection IPTV origins, where the still-open local stream blocks the
        // receiver's fetch and the load can never succeed in the first place. A failed/abandoned
        // load still resumes local playback through the existing reducer paths (Failure,
        // receiver error, DISCONNECTED all emit ResumeLocalPlayer).
        pauseLocalPlayer()
        // Read off activeChannel rather than carried in the context: every path here loads the
        // channel that is active right now (the recovery reload guards that with StaleChannelGuard
        // before it gets this far), and the worst a race could produce is the wrong thumbnail.
        val logoUrl = activeChannel()?.logoUrl
        val request = CastMediaLoader.forPlayback(urlToLoad, context.title, activeChannel(), lastKnownSourceKind)
        // Whether artwork went out, never the url itself (it is a third-party host, and this line
        // ends up in a shared diagnostics report). Blank-vs-absent is not worth distinguishing here
        // - CastMediaLoader treats both the same - but "we sent none at all" vs "the receiver
        // ignored what we sent" is exactly the split a missing-artwork report needs.
        AppLog.d(TAG) { "cast load: artwork=${!logoUrl.isNullOrBlank()}" }
        val pendingLoad = try {
            // A malformed provider URL or an SDK-side request validation failure must become the
            // same recoverable load failure as a rejected PendingResult, never an exception on the
            // main thread from a channel tap or a delayed recovery callback.
            expectedContentId = request.mediaInfo?.contentId ?: urlToLoad
            client.load(request)
        } catch (error: IllegalArgumentException) {
            handleSdkLoadException(error, generation, context)
            null
        } catch (error: IllegalStateException) {
            handleSdkLoadException(error, generation, context)
            null
        }
        if (pendingLoad == null) return
        // Arm this before registering the callback. A PendingResult that is already complete may
        // invoke setResultCallback synchronously; if that callback starts a newer proxy load first,
        // scheduling this older generation afterwards would cancel the newer load's watchdog.
        if (scheduleStallWatchdog) watchdogs.watchLoad(generation, context.streamUrl)
        pendingLoad.setResultCallback { result ->
            val loadResult = if (result.status.isSuccess) {
                CastLoadResult.Success
            } else {
                CastLoadResult.Failure("status_${result.status.statusCode}")
            }
            handleLoadResult(generation, result.status.statusCode, loadResult, context)
        }
    }

    private fun handleSdkLoadException(
        error: Exception,
        generation: Long,
        context: LoadRetryContext,
    ) {
        AppLog.w(TAG) { "cast load request rejected: ${error.javaClass.simpleName}" }
        handleLoadResult(
            generation = generation,
            statusCode = -1,
            result = CastLoadResult.Failure("sdk_load_exception"),
            context = context,
        )
    }

    /** First ignores anything from a load a newer request has already superseded - see
     * [CastLoadGeneration] - then, for a same-generation failure, tells apart a status the Cast SDK
     * only reports *because* this request got superseded (see [LoadStatusOutcome.Superseded]) from
     * a genuine failure of this specific request, which still goes through the normal fail path. */
    private fun handleLoadResult(generation: Long, statusCode: Int, result: CastLoadResult, context: LoadRetryContext) {
        if (!this.generation.isCurrent(generation)) {
            AppLog.d(TAG) { "cast load: gen=$generation status=stale action=ignored" }
            return
        }
        val outcome = (result as? CastLoadResult.Failure)?.let { LoadStatusClassifier.classify(statusCode) }
        val superseded = outcome is LoadStatusOutcome.Superseded
        val statusLabel = outcome?.let { "${it.statusName}($statusCode)" } ?: "SUCCESS"
        val action = if (outcome == null) "loaded" else if (superseded) "ignored" else "handled"
        AppLog.d(TAG) { "cast load: gen=$generation status=$statusLabel action=$action" }
        if (!superseded) onResult(result, context)
    }
}
