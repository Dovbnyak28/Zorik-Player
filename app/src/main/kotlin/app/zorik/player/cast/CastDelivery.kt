package app.zorik.player.cast

import android.content.Context
import app.zorik.player.core.cast.CastCompatibilityVerdict
import app.zorik.player.core.cast.CastRouteKind
import app.zorik.player.core.cast.IncompatibilityMemoryPolicy
import app.zorik.player.core.cast.TsSourceKind
import app.zorik.player.data.cast.IncompatibilityMemoryStore
import app.zorik.player.data.cast.LocalNetworkAddress
import app.zorik.player.diagnostics.CastRouteOutcome
import app.zorik.player.diagnostics.RemuxEffectivenessStore
import app.zorik.player.log.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "CastSessionRepository"
// The direct-mode watchdog only, now that the stall watchdog ticks on delivered bytes instead (see
// CastStallWatchdogPolicy). The two decide different questions and a flat 4s is right for this one:
// in direct mode nothing travels through the phone, so the receiver fetching the origin itself has
// no reason to be slow, and the consequence of firing is a cheap mode switch to the proxy - not the
// destructive reload that made the same number wrong for the stall watchdog.
private const val WATCHDOG_TIMEOUT_MILLIS = 4_000L

/** The parts of the Cast session [CastDelivery] works inside, owned by [CastSessionRepository]. */
@Suppress("LongParameterList") // This class is the parameter object: it carries those parts together.
internal class CastDeliveryCollaborators(
    val context: Context,
    val scope: CoroutineScope,
    /** Read on every use: the repository owns the reference. */
    val proxy: () -> CastProxySession,
    val incompatibilityStore: IncompatibilityMemoryStore,
    val remuxEffectivenessStore: RemuxEffectivenessStore,
    val diagnosticCoordinator: CastDiagnosticCoordinator,
    val loadGeneration: CastLoadGeneration,
    val recovery: CastRecoveryRuntime,
    val routeHistory: CastRouteHistory,
    val playbackWatchdogs: CastPlaybackWatchdogs,
)

/** What [CastDelivery] reads from the session it is delivering to. */
internal class CastSessionView(
    val hasSession: () -> Boolean,
    val receiverId: () -> String?,
    val receiverName: () -> String?,
    val activeChannel: () -> CastChannel?,
)

/**
 * Gets the active channel playing on the receiver: direct-first per [CastDeliveryStrategy], a
 * watchdog that falls back to the local [CastProxySession] if the receiver isn't PLAYING within 4s
 * (or immediately if a previous proxy attempt already established the source/codec), and the
 * verdicts the proxy observes on the way. The reducers stay the source of truth for state; this is
 * the glue that drives them for one channel at a time.
 */
internal class CastDelivery(
    collaborators: CastDeliveryCollaborators,
    session: CastSessionView,
    private val state: MutableStateFlow<CastPlaybackState>,
    private val loader: CastReceiverLoader,
    private val applyResult: (CastReducerResult) -> Unit,
) {
    private val context = collaborators.context
    private val scope = collaborators.scope
    private val proxyRef = collaborators.proxy
    private val proxy: CastProxySession get() = proxyRef()
    private val incompatibilityStore = collaborators.incompatibilityStore
    private val remuxEffectivenessStore = collaborators.remuxEffectivenessStore
    private val diagnosticCoordinator = collaborators.diagnosticCoordinator
    private val loadGeneration = collaborators.loadGeneration
    private val recovery = collaborators.recovery
    private val routeHistory = collaborators.routeHistory
    private val playbackWatchdogs = collaborators.playbackWatchdogs
    private val hasSession = session.hasSession
    private val receiverId = session.receiverId
    private val receiverName = session.receiverName
    private val activeChannel = session.activeChannel

    private var watchdogJob: Job? = null

    /** The direct-mode watchdog is no longer needed: the receiver is playing, or the attempt ended. */
    fun cancelDirectWatchdog() {
        watchdogJob?.cancel()
    }

    fun reload(channel: CastChannel) {
        when (state.value.deliveryMode) {
            CastDeliveryMode.Direct ->
                loadDirectGuarded(channel.streamUrl, channel.title, channel.userAgent, channel.referrer)
            CastDeliveryMode.Proxy ->
                startProxyAndLoad(channel.streamUrl, channel.title, channel.userAgent, channel.referrer)
        }
    }

    fun start(streamUrl: String, title: String, userAgent: String?, referrer: String?) {
        loadGeneration.invalidate()
        proxy.beginPlaybackAttempt()
        watchdogJob?.cancel()
        recovery.cancel()
        playbackWatchdogs.cancelAll()
        recovery.reset()
        routeHistory.reset()
        routeHistory.clearAbandonedRoute()
        val receiverId = receiverId().orEmpty()
        val record = incompatibilityStore.lookup(streamUrl, receiverId)
        val knownIncompatible = IncompatibilityMemoryPolicy.shouldGoStraightToProxy(record, System.currentTimeMillis())
        val cached = diagnosticCoordinator.cached(CastChannel(0, streamUrl, title, userAgent, referrer))
        val cachedDecision = cached?.let { CastDeliveryStrategy.onDiagnosticResult(it.verdict, it.sourceKind) }
        val mode = if (activeChannel()?.localVideo != null || cachedDecision == CastRouteDecision.ProxyImmediately) {
            CastDeliveryMode.Proxy
        } else {
            CastDeliveryStrategy.initialMode(knownIncompatible)
        }
        loader.lastKnownSourceKind = cached?.sourceKind
        loader.expectedContentId = null
        state.update {
            it.copy(
                deliveryMode = mode,
                codecIncompatibility = null,
                receiverLoadFailed = false,
                isRecovering = false,
                recoveringWithoutPlayback = false,
                proxyUnavailableIpv4Only = false,
                originRejected = false,
                likelyCompatibilityHint = cached?.verdict as? CastCompatibilityVerdict.LikelyCompatible,
            )
        }

        when (mode) {
            CastDeliveryMode.Direct -> loadDirectWithWatchdog(streamUrl, title, userAgent, referrer)
            CastDeliveryMode.Proxy -> startProxyAndLoad(streamUrl, title, userAgent, referrer)
        }
        // Preserve receiver replacement even with a cached codec failure. Returning before
        // load() leaves its previous media playing, while the UI already points at this channel.
        if (cachedDecision is CastRouteDecision.Blocked) onRouteBlocked(streamUrl, cachedDecision.verdict)
    }

    private fun loadDirectWithWatchdog(streamUrl: String, title: String, userAgent: String?, referrer: String?) {
        // A remux/flattened producer owns its origin even after the receiver stops fetching the
        // proxy. Retire it before load() can open the direct stream on a single-slot provider.
        // Proxy -> proxy keeps its listening port and resource grace period; only Direct stops it.
        proxy.stop()
        remuxEffectivenessStore.record(CastRouteKind.DIRECT, CastRouteOutcome.ATTEMPTED)
        loadDirectGuarded(streamUrl, title, userAgent, referrer)
    }

    /**
     * Loads the origin URL under the direct watchdog - for the first load and for every recovery
     * reload on the direct route.
     *
     * Never under the stall watchdog: it counts bytes the proxy served, which stay at zero here, so
     * it fired after 4s and queued yet another direct reload, up to the whole recovery budget. The
     * first direct load in the same spot falls back to the proxy, and so must a reload.
     */
    private fun loadDirectGuarded(streamUrl: String, title: String, userAgent: String?, referrer: String?) {
        watchdogJob?.cancel()
        loader.load(streamUrl, LoadRetryContext(streamUrl, title, userAgent, referrer), scheduleStallWatchdog = false)

        if (state.value.deliveryMode != CastDeliveryMode.Direct ||
            state.value.loadPhase == CastLoadPhase.FAILED
        ) return
        val directGeneration = loadGeneration.current
        watchdogJob = scope.launch {
            // The receiver owns the origin connection. A second GET from a diagnostic can
            // displace it on single-slot IPTV accounts; inspect only existing proxy responses.
            delay(WATCHDOG_TIMEOUT_MILLIS)
            if (!loadGeneration.isCurrent(directGeneration)) return@launch
            if (state.value.receiverStatus != ReceiverStatus.PLAYING && state.value.codecIncompatibility == null) {
                fallBackToProxyIfStillDirect(streamUrl, title, userAgent, referrer, "watchdog_timeout")
            }
        }
    }

    fun onProxySourceObserved(observed: CastProxyDiagnostic) {
        scope.launch {
            if (!hasSession() || state.value.deliveryMode != CastDeliveryMode.Proxy ||
                !proxy.isDiagnosticCurrent(observed)
            ) return@launch
            val channel = activeChannel() ?: return@launch
            val diagnostic = observed.source.diagnostic
            val verdict = diagnosticCoordinator.record(channel, diagnostic)
            loader.lastKnownSourceKind = diagnostic.sourceKind
            handleDiagnosticVerdict(channel.retryContext(), verdict, diagnostic.sourceKind)
        }
    }

    /** Remembered rather than acted on: the receiver reports its own error within seconds, and
     * [CastRecoveryPolicy] then gives up instead of queueing a reload. One path to the give-up keeps
     * the handback, the proxy shutdown and the user-facing message exactly as for any other. */
    fun onOriginRejected(rejection: CastOriginRejection) {
        scope.launch {
            if (!hasSession() || state.value.deliveryMode != CastDeliveryMode.Proxy ||
                !proxy.isRejectionCurrent(rejection)
            ) return@launch
            val code = rejection.source.httpCode
            if (!OriginRejectionPolicy.isDefinitive(code) || state.value.originRejected) return@launch
            AppLog.w(TAG) { "cast origin rejected the channel: http=$code; the next receiver error gives up" }
            state.update { it.copy(originRejected = true) }
        }
    }

    private fun handleDiagnosticVerdict(
        context: LoadRetryContext,
        verdict: CastCompatibilityVerdict,
        sourceKind: TsSourceKind,
    ) {
        val decision = CastDeliveryStrategy.onDiagnosticResult(verdict, sourceKind)
        // One self-contained line per routing decision - no URL, just what was found and what it
        // led to, so a field logcat is enough to diagnose a cast failure on its own.
        AppLog.d(TAG) { "cast route: verdict=$verdict source=$sourceKind action=$decision" }
        // Never blocks or reroutes anything by itself - just remembered in case receiverLoadFailed
        // ends up true later, so that message can name a likely cause.
        if (verdict is CastCompatibilityVerdict.LikelyCompatible) {
            state.update { it.copy(likelyCompatibilityHint = verdict) }
        }
        when (decision) {
            is CastRouteDecision.Blocked -> onRouteBlocked(context.streamUrl, decision.verdict)
            CastRouteDecision.ProxyImmediately -> fallBackToProxyIfStillDirect(
                context.streamUrl,
                context.title,
                context.userAgent,
                context.referrer,
                "raw_ts_compatible",
            )
            CastRouteDecision.NoAction -> Unit
        }
    }

    /** A confirmed codec problem does not justify another container/remux recovery attempt.
     * The current response may already be on the proxy when its in-band metadata is observed.
     * Record the (stream, receiver) pair and expose the codec, without a separate network probe. */
    private fun onRouteBlocked(streamUrl: String, verdict: CastCompatibilityVerdict.IncompatibleVideo) {
        if (!StaleChannelGuard.isCurrent(streamUrl, activeChannel()?.streamUrl)) return
        receiverId()?.let { incompatibilityStore.record(streamUrl, it) }
        reportCodecIncompatibility(CodecIncompatibility.Video(verdict.codec))
    }

    private fun reportCodecIncompatibility(incompatibility: CodecIncompatibility) {
        AppLog.d(TAG) { "Cast codec incompatibility detected: $incompatibility" }
        state.update { it.copy(codecIncompatibility = incompatibility) }
    }

    /** Checks IPv4 availability *before* committing to the proxy - the receiver needs the phone's
     * LAN address to fetch from (see [LocalNetworkAddress]), and an IPv6-only network simply has
     * none, no matter how many times this is retried. Bailing out here rather than inside
     * [startProxyAndLoad] leaves [CastPlaybackState.deliveryMode] at Direct - the direct attempt
     * that's already in flight (or already finished on its own) is never cancelled or superseded
     * by a proxy fallback that could never have worked anyway. */
    private fun fallBackToProxyIfStillDirect(
        streamUrl: String,
        title: String,
        userAgent: String?,
        referrer: String?,
        reason: String,
    ) {
        val isStillDirect = state.value.deliveryMode == CastDeliveryMode.Direct
        val isStillCurrent = StaleChannelGuard.isCurrent(streamUrl, activeChannel()?.streamUrl)
        if (!isStillDirect || !isStillCurrent) return
        if (LocalNetworkAddress.currentIpv4Address(context) == null) {
            reportProxyUnavailableIpv4Only()
            return
        }
        AppLog.d(TAG) { "Falling back to proxy: $reason" }
        // Only a note that it happened - nothing is persisted until the proxy actually plays this
        // channel, which is what tells a route that cannot work apart from a bad moment on the
        // network. See CastRouteHistory.
        routeHistory.abandonDirect(streamUrl)
        switchToProxy(streamUrl, title, userAgent, referrer)
    }

    /** The proxy load replaces whatever the direct attempt had pending. A receiver error on the
     * direct URL schedules a same-mode reload a couple of seconds out; the direct watchdog can take
     * the proxy route inside that window, and the reload would then fire against the proxy and load
     * it a second time - restarting the receiver mid-load and spending one recovery attempt. The
     * budget itself stays: [CastRecoveryRuntime.cancel] keeps the episode's attempt count. */
    private fun switchToProxy(streamUrl: String, title: String, userAgent: String?, referrer: String?) {
        recovery.cancel()
        state.update { it.copy(deliveryMode = CastDeliveryMode.Proxy) }
        startProxyAndLoad(streamUrl, title, userAgent, referrer)
    }

    /** Surfaced instead of silently giving up when no IPv4 LAN address is available at all (an
     * IPv6-only network) - a genuinely unfixable-by-retrying limitation (see
     * docs/PROXY_RULES.md), worth telling the user about explicitly rather than casting quietly
     * failing with no explanation. */
    private fun reportProxyUnavailableIpv4Only() {
        AppLog.w(TAG) { "No IPv4 LAN address available; proxy fallback unavailable on this network" }
        state.update { it.copy(proxyUnavailableIpv4Only = true) }
    }

    private fun startProxyAndLoad(streamUrl: String, title: String, userAgent: String?, referrer: String?) {
        val host = LocalNetworkAddress.currentIpv4Address(context)
        if (host == null) {
            reportProxyUnavailableIpv4Only()
            applyResult(CastProxyFailureReducer.reduce(state.value))
            return
        }
        val prepared = proxy.prepare(
            host, streamUrl, title, userAgent, referrer, receiverName(),
            activeChannel()?.localVideo,
        ).getOrElse { error ->
            AppLog.w(TAG) { "Cast proxy preparation failed: ${error.javaClass.simpleName}" }
            routeHistory.clearAbandonedRoute()
            applyResult(CastProxyFailureReducer.reduce(state.value))
            return
        }
        AppLog.d(TAG) { "Proxy fallback loading receiver (resource=${prepared.resourceId})" }
        loader.load(prepared.localUrl, LoadRetryContext(streamUrl, title, userAgent, referrer))
    }

    fun onLoadResult(result: CastLoadResult, context: LoadRetryContext) {
        // Lets a still-draining previous channel's remux session (see ProxyServer/RemuxHandoffPolicy)
        // be torn down right away instead of waiting out its grace period - a harmless no-op if this
        // load wasn't on the proxy or nothing was draining.
        if (result is CastLoadResult.Success) proxy.confirmActiveSession()
        val shouldRetryOnProxy = DirectFailureFallbackPolicy.shouldRetryOnProxy(
            result = result,
            mode = state.value.deliveryMode,
            isConfirmedIncompatible = state.value.codecIncompatibility != null,
        )
        if (shouldRetryOnProxy) {
            watchdogJob?.cancel()
            switchToProxy(context.streamUrl, context.title, context.userAgent, context.referrer)
            return
        }
        applyResult(CastLoadResultReducer.reduce(state.value, result))
    }
}
