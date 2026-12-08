package app.zorik.player.cast

import android.os.SystemClock
import app.zorik.player.core.cast.CastRouteKind
import android.content.Context
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastSession
import app.zorik.player.core.concurrent.AppDispatchers
import app.zorik.player.core.net.AppHttp
import app.zorik.player.data.cast.IncompatibilityMemoryStore
import app.zorik.player.diagnostics.CorrelationId
import app.zorik.player.diagnostics.RemuxEffectivenessStore
import app.zorik.player.log.AppLog
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "CastSessionRepository"

/**
 * App-wide singleton (not a ViewModel, since a Cast session must survive navigating away from and
 * back to the player) wrapping the real GMS Cast callbacks. Owns the session lifecycle and the
 * receiver's status, and hands each channel to [CastDelivery] - the direct-then-proxy pipeline -
 * with [CastReceiverLoader] issuing the loads and [IncompatibilityMemoryStore] remembering a
 * (stream, receiver) pair that failed once, so it goes straight to proxy for the next 30 days.
 * [CastLoadResultReducer] / [CastReceiverStatusReducer] remain the pure source of truth for state
 * transitions; this class is the impure glue driving them from real callbacks and timers.
 */
class CastSessionRepository private constructor(
    context: Context,
    ioDispatcher: CoroutineDispatcher = AppDispatchers.io,
) {

    private val appContext = context.applicationContext
    private val httpClient = AppHttp.client(connectTimeoutSeconds = 10, readTimeoutSeconds = 15)
    private val remuxEffectivenessStore = RemuxEffectivenessStore.getInstance(appContext)
    private val proxy = CastProxySession(appContext, httpClient, ::onProxySourceObserved, ::onProxyOriginRejected)
    private val incompatibilityStore = IncompatibilityMemoryStore(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var currentSession: CastSession? = null
    private var currentReceiverId: String? = null
    private var activeChannel: CastChannel? = null
    private val diagnosticCoordinator = CastDiagnosticCoordinator()
    private var suspensionJob: Job? = null
    private var suspendedChannel: CastChannel? = null

    // See CastReceiverLoader: every load() bumps this before the SDK call, so a result callback
    // for a load a newer one has already superseded (a watchdog fallback or a fast channel switch)
    // can be told apart from the result of the current, still-relevant request.
    private val loadGeneration = CastLoadGeneration()

    private val recovery = CastRecoveryRuntime(
        scope = scope,
        activeChannel = { activeChannel },
        reload = { channel -> delivery.reload(channel) },
    )

    private val routeHistory = CastRouteHistory(
        observe = {
            CastRouteObservation(
                activeChannel?.streamUrl, currentReceiverId, _state.value.deliveryMode, currentRouteKind(),
            )
        },
        remember = incompatibilityStore::record,
        record = remuxEffectivenessStore::record,
    )
    private var sessionCorrelationId: String? = null
    private val channelSwitchSequence = AtomicLong(0)

    private val _state = MutableStateFlow(CastPlaybackState())
    val state: StateFlow<CastPlaybackState> = _state.asStateFlow()

    // Receiver status can repeat PLAYING/BUFFERING while the player is busy rendering a frame.
    // Keep the stream bounded, prefer the newest recovery command, and coalesce duplicate local
    // pause commands below so a slow UI collector cannot starve a later Resume/Apply command.
    private val _sideEffects = MutableSharedFlow<CastSideEffect>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val sideEffects: SharedFlow<CastSideEffect> = _sideEffects.asSharedFlow()
    private var lastLocalControlEffect: CastSideEffect? = null

    private val playbackWatchdogs = CastPlaybackWatchdogs(
        scope = scope,
        inputs = CastWatchdogInputs(
            currentGeneration = { loadGeneration.current },
            activeStreamUrl = { activeChannel?.streamUrl },
            receiverStatus = { _state.value.receiverStatus },
            deliveryMode = { _state.value.deliveryMode },
            everReachedPlaying = { routeHistory.everReachedPlaying },
            deliveryProgress = { proxy.deliveryProgress() },
        ),
        onFailure = ::handleWatchdogFailure,
    )

    private val loader = CastReceiverLoader(
        generation = loadGeneration,
        client = { currentSession?.remoteMediaClient },
        activeChannel = { activeChannel },
        state = _state,
        watchdogs = playbackWatchdogs,
        pauseLocalPlayer = { emitSideEffect(CastSideEffect.PauseLocalPlayer) },
        onResult = { result, context -> delivery.onLoadResult(result, context) },
    )

    private val delivery: CastDelivery = CastDelivery(
        CastDeliveryCollaborators(
            appContext, scope, { proxy }, incompatibilityStore, remuxEffectivenessStore, diagnosticCoordinator,
            loadGeneration, recovery, routeHistory, playbackWatchdogs,
        ),
        CastSessionView(
            hasSession = { currentSession != null },
            receiverId = { currentReceiverId },
            receiverName = { currentSession?.castDevice?.friendlyName },
            activeChannel = { activeChannel },
        ),
        _state, loader, ::applyResult,
    )

    /** Called by [proxy] from a proxy thread; [CastDelivery] hops to the main thread itself. */
    private fun onProxySourceObserved(observed: CastProxyDiagnostic) = delivery.onProxySourceObserved(observed)

    private fun onProxyOriginRejected(rejection: CastOriginRejection) = delivery.onOriginRejected(rejection)

    private val sessionLifecycle = CastSessionLifecycle(
        context = appContext,
        ioDispatcher = ioDispatcher,
        hasCurrentSession = { currentSession != null },
        onEvent = ::handleSessionEvent,
    )
    /** Re-created for every CastSession so a queued GMS callback carries its owner identity. */
    private var remoteMediaClientCallback: CastSdkRemoteMediaCallback? = null

    private fun handleSessionEvent(event: CastSdkSessionEvent) {
        when (event) {
            is CastSdkSessionEvent.Started -> onSessionActive(event.session, event.sessionId)
            is CastSdkSessionEvent.StartFailed -> AppLog.w(TAG) {
                "cast session start failed: error=${event.error}"
            }
            is CastSdkSessionEvent.Ended -> {
                if (!CastSessionIdentityGuard.isCurrent(event.session, currentSession)) {
                    AppLog.d(TAG) { "cast session: stale ended callback ignored" }
                    return
                }
                AppLog.d(TAG) { "cast session=${sessionCorrelationId ?: "unknown"} ended error=${event.error}" }
                onSessionInactive()
            }
            is CastSdkSessionEvent.Resuming -> {
                sessionCorrelationId = CorrelationId.from("cast", event.sessionId)
            }
            is CastSdkSessionEvent.Resumed -> {
                if (sessionLifecycle.isCurrent(event.session)) onSessionActive(event.session)
            }
            is CastSdkSessionEvent.ResumeFailed -> {
                if (event.session === currentSession) onSessionInactive()
            }
            is CastSdkSessionEvent.Suspended -> {
                if (!CastSessionIdentityGuard.isCurrent(event.session, currentSession)) {
                    AppLog.d(TAG) { "cast session: stale suspended callback ignored" }
                    return
                }
                AppLog.d(TAG) { "cast session=${sessionCorrelationId ?: "unknown"} suspended reason=${event.reason}" }
                onSessionSuspended()
            }
        }
    }

    private fun handleRemoteMediaStatus(callbackSession: CastSession) {
        if (_state.value.isSessionSuspended) return
        val status = callbackSession.remoteMediaClient?.mediaStatus ?: return
        when {
            !CastSessionIdentityGuard.isCurrent(callbackSession, currentSession) -> {
                AppLog.d(TAG) { "cast media status: stale session callback ignored" }
            }
            !CastStatusContentPolicy.shouldAccept(
                statusContentId = status.mediaInfo?.contentId,
                expectedContentId = loader.expectedContentId,
            ) -> {
                // The callback still belongs to the current CastSession, but its media item is
                // from a channel load already superseded by a newer one. Processing it could
                // cancel the new channel's watchdog or mark the new route as PLAYING/FAILED with
                // stale evidence.
                AppLog.d(TAG) { "cast media status: stale media item ignored" }
            }
            else -> handleAcceptedRemoteMediaStatus(status)
        }
    }

    private fun handleAcceptedRemoteMediaStatus(status: MediaStatus) {
        val receiverStatus = mapPlayerState(status.playerState)
        if (receiverStatus == ReceiverStatus.PLAYING) {
            delivery.cancelDirectWatchdog()
        }
        playbackWatchdogs.onReceiverStatus(receiverStatus)
        val idleReason = mapIdleReason(status.idleReason)
        val selfInitiated = loader.consumeSelfInitiated()
        handleReceiverStatus(receiverStatus, idleReason, selfInitiated)
    }

    private fun handleWatchdogFailure(failure: CastWatchdogFailure) {
        when (failure) {
            is CastWatchdogFailure.SustainedBuffering -> AppLog.w(TAG) {
                "cast status: sustained buffering watchdog fired after ${failure.timeoutMillis}ms " +
                    "mode=${failure.deliveryMode}"
            }
            is CastWatchdogFailure.LoadStall -> AppLog.w(TAG) {
                "cast status: stall watchdog fired after ${failure.elapsedMillis}ms, " +
                    "${failure.bytesDeliveredThisTick}B served this tick, " +
                    "waitingOnOrigin=${failure.waitingOnOrigin} " +
                    "receiverStatus=${failure.receiverStatus} mode=${failure.deliveryMode}"
            }
        }
        handleReceiverStatus(ReceiverStatus.IDLE, IdleReason.ERROR, selfInitiated = false)
    }

    private fun trackPlayingWindow(status: ReceiverStatus, nowMillis: Long): Long {
        routeHistory.onStatus(status)
        return recovery.onStatus(status, nowMillis)
    }

    private fun currentRouteKind(): CastRouteKind = proxy.routeKind(_state.value.deliveryMode)

    /** [CastRecoveryPolicy.Reload] short-circuits the normal reduce() give-up path entirely - no
     * proxy teardown, no local-playback resume, just a delayed reload of the exact same channel.
     * Anything else (Ignore, GiveUp, or a status this isn't even about) falls through to the
     * existing reducer unchanged. */
    private fun handleReceiverStatus(status: ReceiverStatus, idleReason: IdleReason, selfInitiated: Boolean) {
        // FINISHED is normal for a file, but a recovery signal for an endless IPTV channel.
        if (bufferedVideoFinished(activeChannel, status, idleReason)) {
            delivery.cancelDirectWatchdog()
            playbackWatchdogs.cancelAll()
            recovery.cancel()
            _state.update { it.withBufferedVideoFinished() }
            return
        }
        // Centralized here so synthetic watchdog IDLE events observe and close the same PLAYING
        // window as callbacks received from the Cast SDK.
        val stablePlayingMillis = trackPlayingWindow(status, SystemClock.elapsedRealtime())
        val isFailureReason = idleReason == IdleReason.ERROR || idleReason == IdleReason.FINISHED
        val isRecoverableIdle = status == ReceiverStatus.IDLE && isFailureReason
        if (isRecoverableIdle && tryRecover(idleReason, selfInitiated, stablePlayingMillis)) return
        applyResult(CastReceiverStatusReducer.reduce(_state.value, status, idleReason, selfInitiated))
    }

    /** Returns true if a reload was scheduled (the caller must skip the normal give-up reduction);
     * false means [CastRecoveryPolicy] said Ignore or GiveUp, and the normal reducer path - which
     * already handles both of those correctly on its own - should run instead. A GiveUp additionally
     * records this (stream, receiver) pair first, if [IncompatibilityRecordingPolicy] says the
     * failure was genuine rather than transient. */
    private fun tryRecover(
        idleReason: IdleReason,
        selfInitiated: Boolean,
        stablePlayingMillis: Long,
    ): Boolean {
        val channel = activeChannel ?: return false
        val decision = recoveryDecisionFor(idleReason, selfInitiated, stablePlayingMillis)
        if (decision == CastRecoveryDecision.GiveUp) {
            val current = _state.value
            routeHistory.onGiveUp(channel.streamUrl, current.codecIncompatibility != null, current.originRejected)
        }
        return if (decision is CastRecoveryDecision.Reload) {
            scheduleReload(channel, decision)
            true
        } else {
            false
        }
    }

    private fun recoveryDecisionFor(
        idleReason: IdleReason,
        selfInitiated: Boolean,
        stablePlayingMillis: Long,
    ): CastRecoveryDecision {
        val current = _state.value
        val isConfirmedIncompatible = current.codecIncompatibility != null
        val decision = recovery.decisionFor(idleReason, isConfirmedIncompatible, selfInitiated, current.originRejected)
        AppLog.d(TAG) {
            val mode = _state.value.deliveryMode
            "cast status: state=IDLE idleReason=$idleReason mode=$mode playedMs=$stablePlayingMillis action=$decision"
        }
        return decision
    }

    private fun scheduleReload(channel: CastChannel, decision: CastRecoveryDecision.Reload) {
        val withoutPlayback = CastStatusMessagePolicy.isRecoveringWithoutPlayback(
            everReachedPlaying = routeHistory.everReachedPlaying,
            deliveryMode = _state.value.deliveryMode,
            attempt = decision.attempt,
        )
        _state.update { it.copy(isRecovering = true, recoveringWithoutPlayback = withoutPlayback) }
        recovery.schedule(channel, decision)
    }

    init {
        sessionLifecycle.initialize()
    }

    /**
     * Called by the player whenever its active channel changes, cast or not. While a session is
     * connected this both queues the index as pending (for handoff on disconnect) and starts
     * delivering the new channel to the receiver immediately.
     */
    fun setActiveChannel(channel: CastChannel) {
        activeChannel = channel
        if (currentSession != null) {
            val switchId = channelSwitchSequence.incrementAndGet()
            AppLog.d(TAG) {
                "cast session=${sessionCorrelationId ?: "unknown"} switch=$switchId index=${channel.index}"
            }
            _state.value = CastReceiverStatusReducer.requestChannelSwitch(_state.value, channel.index)
            if (!_state.value.isSessionSuspended) {
                delivery.start(channel.streamUrl, channel.title, channel.userAgent, channel.referrer)
            }
        }
        // Remember the channel without probing while it plays locally. A speculative second GET
        // can displace Media3 on one-connection IPTV accounts, even with no Cast session at all.
        // Uncached codec/source checks remain part of the explicit Cast attempt below.
    }

    private fun onSessionActive(session: CastSession, rawSessionId: String? = null) {
        suspensionJob?.cancel()
        val status = session.remoteMediaClient?.mediaStatus
        val keepMedia = currentSession === session && CastSuspensionPolicy.canKeepMedia(
            channelUnchanged = !_state.value.isSessionSuspended || suspendedChannel == activeChannel,
            expectedContentId = loader.expectedContentId,
            actualContentId = status?.mediaInfo?.contentId,
            status = status?.let { mapPlayerState(it.playerState) } ?: ReceiverStatus.IDLE,
            completedBufferedItem = bufferedVideoFinished(activeChannel, status),
        )
        suspendedChannel = null
        _state.update { it.copy(isSessionSuspended = false, isRecovering = false) }
        val previousSession = currentSession
        if (previousSession !== session) {
            // A callback owned by the previous session may still be in GMS's delivery queue.
            // Detach it and invalidate its PendingResult generation before publishing the new
            // session, even when there is no active channel to issue a replacement load.
            remoteMediaClientCallback?.let { callback ->
                callback.ownerSession.remoteMediaClient?.unregisterCallback(callback)
            }
            loadGeneration.invalidate()
            remoteMediaClientCallback = null
        }
        currentSession = session
        _state.update { it.copy(receiverName = session.castDevice?.friendlyName) }
        currentReceiverId = session.castDevice?.deviceId
        // A resume callback carries the same CastSession instance. Keep the proxy token stable
        // across that lifecycle edge: changing it would restart the local server and invalidate a
        // receiver URL that may still be in flight. Mint a token only when a genuinely new session
        // is adopted/started (or when a defensive recovery finds an empty token).
        proxy.adoptToken(CastProxySessionTokenPolicy.select(
            previousSession = previousSession,
            session = session,
            currentToken = proxy.token,
            newToken = { UUID.randomUUID().toString() },
        ))
        if (rawSessionId != null) {
            sessionCorrelationId = CorrelationId.from("cast", rawSessionId)
        } else if (sessionCorrelationId == null) {
            sessionCorrelationId = CorrelationId.from("cast", proxy.token)
        }
        channelSwitchSequence.set(0)
        AppLog.d(TAG) { "cast session=${sessionCorrelationId ?: "unknown"} active" }
        // Unregister first: this method runs for onSessionStarted, for onSessionResumed - which can
        // fire more than once for the same session across a suspension - and now for adoption at
        // startup. RemoteMediaClient keeps a list, not a set, so registering twice means every
        // receiver status update is handled twice.
        val callback = remoteMediaClientCallback ?: CastSdkRemoteMediaCallback(
            ownerSession = session,
            onStatusUpdated = ::handleRemoteMediaStatus,
        ).also { remoteMediaClientCallback = it }
        session.remoteMediaClient?.unregisterCallback(callback)
        session.remoteMediaClient?.registerCallback(callback)
        proxy.startEagerly()
        // Covers starting a session from the player while a channel is already open, not just
        // switching channels mid-session: setActiveChannel() records every channel the player
        // opens (including the very first one, via start()), so activeChannel is already set by
        // the time a session connects here even if no switch happened while casting was active.
        if (keepMedia) {
            handleRemoteMediaStatus(session)
        } else {
            activeChannel?.let { delivery.start(it.streamUrl, it.title, it.userAgent, it.referrer) }
        }
    }

    private fun onSessionSuspended() {
        if (_state.value.isSessionSuspended) return
        loadGeneration.invalidate()
        delivery.cancelDirectWatchdog()
        recovery.cancel()
        playbackWatchdogs.cancelAll()
        suspendedChannel = activeChannel
        _state.value = CastSuspensionPolicy.suspend(_state.value)
        // Keep the proxy URL/token alive for SDK resume, but never retain locks indefinitely.
        suspensionJob = scope.launch {
            delay(CastSuspensionPolicy.MAX_SUSPENSION_MILLIS)
            if (_state.value.isSessionSuspended) {
                sessionLifecycle.endSession()
                if (_state.value.isSessionSuspended) onSessionInactive()
            }
        }
    }

    private fun onSessionInactive() {
        suspensionJob?.cancel()
        suspensionJob = null
        suspendedChannel = null
        // Invalidate before unregistering/clearing: a PendingResult can complete on another thread
        // while the session is being torn down and must already observe itself as stale.
        loadGeneration.invalidate()
        delivery.cancelDirectWatchdog()
        recovery.cancel()
        playbackWatchdogs.cancelAll()
        remoteMediaClientCallback?.let { callback ->
            currentSession?.remoteMediaClient?.unregisterCallback(callback)
        }
        remoteMediaClientCallback = null
        currentSession = null
        currentReceiverId = null
        loader.forget()
        routeHistory.clearAbandonedRoute()
        routeHistory.reset()
        recovery.reset()
        // See RemuxEffectivenessStore.resetAttemptTracking's doc - its dedupe set otherwise grows
        // for the entire process lifetime, not just one cast session.
        remuxEffectivenessStore.resetAttemptTracking()
        applyResult(CastReceiverStatusReducer.reduce(_state.value, ReceiverStatus.DISCONNECTED))
        sessionCorrelationId = null
    }

    /** Ends the active Cast session outright - used by [CastProxyService]'s notification "Stop" action. */
    fun endSession() {
        sessionLifecycle.endSession()
    }

    private fun applyResult(result: CastReducerResult) {
        _state.value = result.state
        for (effect in result.effects) {
            if (effect is CastSideEffect.CloseProxySession) {
                loadGeneration.invalidate()
                delivery.cancelDirectWatchdog()
                recovery.cancel()
                playbackWatchdogs.cancelAll()
                proxy.stop()
            }
            emitSideEffect(effect)
        }
    }

    /**
     * Side effects are deliberately bounded one-shot hints, while the state flow above is the
     * source of truth. Coalescing repeated pauses prevents a slow collector from filling the
     * buffer with identical PLAYING notifications and dropping a later hand-back command.
     */
    private fun emitSideEffect(effect: CastSideEffect) {
        if (effect == CastSideEffect.PauseLocalPlayer &&
            lastLocalControlEffect == CastSideEffect.PauseLocalPlayer
        ) {
            return
        }
        if (effect == CastSideEffect.PauseLocalPlayer || effect == CastSideEffect.ResumeLocalPlayer) {
            lastLocalControlEffect = effect
        }
        _sideEffects.tryEmit(effect)
    }

    companion object {
        @Volatile private var instance: CastSessionRepository? = null

        fun getInstance(context: Context): CastSessionRepository =
            instance ?: synchronized(this) {
                instance ?: CastSessionRepository(context).also { instance = it }
            }
    }
}
