package app.zorik.player.dlna

import android.content.Context
import app.zorik.player.cast.CastProxyService
import app.zorik.player.cast.CastProxyTarget
import app.zorik.player.core.concurrent.AppDispatchers
import app.zorik.player.core.concurrent.runCatchingNonFatal
import app.zorik.player.data.cast.LocalNetworkAddress
import app.zorik.player.data.cast.ProxyServer
import app.zorik.player.diagnostics.CorrelationId
import app.zorik.player.log.AppLog
import app.zorik.player.data.media.AndroidLocalVideoSource
import app.zorik.player.media.LocalVideo
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

private const val TAG = "DlnaSessionRepository"
/**
 * App-wide singleton (same lifetime rationale as [app.zorik.player.cast.CastSessionRepository]:
 * a cast connection must survive navigating away from and back to the player) for DLNA/UPnP
 * casting. Deliberately independent of the Chromecast repository - there is no shared state between
 * them, only a shared [ProxyServer] *mechanism* (each repository owns its own instance).
 *
 * Independent is not the same as exclusive. Both were measured connected at once, each feeding its
 * own renderer through its own proxy, and neither disturbed the other. What is absent is
 * coordination: see `player/LocalPlaybackPolicy.shouldResumeAfterDisconnect`, which has to know
 * about both targets because disconnecting one used to resume the phone underneath the other.
 *
 * Reuses the app's local HLS proxy exactly the way Chromecast does
 * ([app.zorik.player.cast.CastSessionRepository.startProxyAndLoad]): start it, register the
 * channel's playlist url, hand the resulting local url to the renderer instead of the origin url.
 * This is deliberate, not incidental - it sidesteps the same geo/TLS/header issues Chromecast has,
 * and keeps one proxy implementation instead of two. See `docs/DLNA.md` for what this MVP does
 * and does not do (no seek/position sync, no codec gating). Volume is supported, through the
 * renderer's separate RenderingControl service - see [setVolume].
 */
class DlnaSessionRepository internal constructor(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = AppDispatchers.io,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val localAddress: (Context) -> String? = LocalNetworkAddress::currentIpv4Address,
    private val soapHttpClient: OkHttpClient = DlnaHttpClients.soap(),
    /** The proxy's own long-timeout client - see [DlnaHttpClients.proxy]. */
    proxyHttpClient: OkHttpClient = DlnaHttpClients.proxy(),
) {

    private val appContext = context.applicationContext

    private val discoveryHttpClient = DlnaHttpClients.discovery()

    private val proxyServer = ProxyServer(proxyHttpClient, localVideoSource = AndroidLocalVideoSource(appContext))
    private val setUriHttpClient = DlnaHttpClients.setUri(soapHttpClient)

    private val avTransportClient = AvTransportClient(soapHttpClient, setUriHttpClient)
    // Shares soapHttpClient's connection pool and timeouts: volume is a small, fast action against
    // the same host the transport actions already talk to.
    private val renderingControlClient = RenderingControlClient(soapHttpClient)
    private val rendererWatchdog = DlnaRendererWatchdog(scope, DlnaTransportStateReader(soapHttpClient)::read)
    private val ssdpDiscovery = SsdpDiscovery(appContext, discoveryHttpClient, ioDispatcher)

    private val connectAttempts = LatestDlnaAttemptSerializer()
    private val volumeAttempts = LatestDlnaAttemptSerializer()

    // One token for the whole DLNA session, not one per connect(): it is what makes the channel
    // switch below a ProxyServer.ensureStarted() no-op instead of a socket rebind. Cleared on stop()
    // and on a failed connect, both of which do tear the server down. Every access is protected by
    // [LatestDlnaAttemptSerializer.withLifecycle], since connect runs on IO and stop on main.
    private var sessionToken: String? = null

    // Cancelling the previous attempt retires its STATE assignment immediately. Its synchronous
    // SOAP call can still be blocked, so [connectAttempts] also serializes the actual renderer
    // commands and checks cancellation between them; see [connectGeneration].
    private var connectJob: Job? = null
    /** Latest target, including an attempt whose network work has not committed state yet. */
    private var pendingConnectDevice: DlnaDevice? = null

    /**
     * Which connect attempt is the current one. Bumped by every [startSession] and by [stop], and
     * captured by the attempt the bump started.
     *
     * [connectBlocking] runs on `Dispatchers.IO` through blocking OkHttp calls and `Thread.sleep`,
     * and cancellation interrupts none of them: a superseded attempt runs to completion regardless
     * of [connectJob], reaching its own failure teardown minutes-old. Without this counter that
     * teardown belonged to nobody - a first connect the user superseded by tapping again went on to
     * call `proxyServer.stop()` and clear [sessionToken] underneath the attempt that had since
     * succeeded, killing a cast that was working. `cast/CastSessionRepository` guards the same class
     * of race with its `loadGeneration`/`StaleChannelGuard` checks; this is the DLNA counterpart.
     */
    private val connectGeneration = AtomicLong(0)

    /**
     * The [connectGeneration] idea applied to volume - see [setVolume] for why it is needed.
     *
     * Bumped by [startSession] and [stop] as well as by each [setVolume], for the same reason
     * [connectGeneration] is: a session ending or a new one starting retires every answer still in
     * flight for the old one. Without those two, the "still connected" half of [setVolume]'s guard
     * did not mean what it says - `connectedDevice` is non-null again the moment the user connects
     * to the next renderer, so a volume read belonging to the session they just stopped could land
     * on the one they just started and sit there until the next drag.
     */
    private val volumeGeneration = AtomicLong(0)

    private val _state = MutableStateFlow(DlnaConnectionState())
    val state: StateFlow<DlnaConnectionState> = _state.asStateFlow()

    /** The address baked into the URL the renderer is fetching from - see [DlnaNetworkChangePolicy]
     * for why a session is only as durable as this. Written on connect, cleared on [stop]. */
    @Volatile private var sessionHost: String? = null

    /** Unregisters [watchForNetworkChange]'s callback; held only while a session is up. */
    private var networkWatch: AutoCloseable? = null

    /**
     * Ends the session when this phone stops being reachable at the address the renderer is using.
     *
     * DLNA has no way to tell the app that its stream died - see [DlnaNetworkChangePolicy] - so
     * without this the app kept claiming to cast to a TV that had been staring at a dead URL since
     * the moment Wi-Fi handed over to mobile data. Ending it is the honest outcome and the only one
     * available: re-pointing the renderer at the new address needs it to still be reachable, which
     * on mobile data it is not, and on a new Wi-Fi it may not be either.
     *
     * Observe the Wi-Fi carrying the proxy address, including local-only networks with no
     * Internet capability. Its onLost fires when the phone falls back to mobile data; watching
     * only Internet-capable networks missed that event for a local-only Wi-Fi and left a stale
     * "connected" session on screen.
     */
    private fun watchForNetworkChange(generation: Long) {
        networkWatch?.close()
        // On failure the closed handle stays, exactly as before: closing it again only logs.
        DlnaNetworkWatch.register(appContext) { checkSessionStillServable(generation) }
            ?.let { networkWatch = it }
    }

    private fun checkSessionStillServable(generation: Long) {
        // NetworkCallback runs on the connectivity thread. Query on our owning thread, outside
        // the callback, and decide there: a queued loss can already have recovered by then, and
        // an old callback must not inspect or stop a replacement session.
        scope.launch {
            if (generation != connectGeneration.get() || _state.value.connectedDevice == null) return@launch
            val current = localAddress(appContext)
            if (DlnaNetworkChangePolicy.sessionSurvives(sessionHost, current)) return@launch
            AppLog.d(TAG) { "The address this session was served from is gone; ending it" }
            stop()
        }
    }

    /** Never throws except for cancellation - see [discoverOrEmpty]. */
    suspend fun discoverDevices(): List<DlnaDevice> = ssdpDiscovery.discoverOrEmpty(ioDispatcher)

    /** Starts the proxy for [streamUrl] and points [device] at the resulting local url. */
    fun connect(
        device: DlnaDevice,
        streamUrl: String,
        title: String,
        userAgent: String? = null,
        referrer: String? = null,
        localVideo: LocalVideo? = null,
    ) = startSession(device, DlnaMedia(streamUrl, title, userAgent, referrer, localVideo), isRepoint = false)

    private fun startSession(device: DlnaDevice, media: DlnaMedia, isRepoint: Boolean) {
        rendererWatchdog.stop()
        networkWatch?.close()
        networkWatch = null
        _state.update { it.copy(isConnecting = true, connectingDevice = device, failedDevice = null) }
        val generation = connectGeneration.incrementAndGet()
        val previousDevices = DlnaConnectionAttemptPolicy.previousDevices(
            pendingDevice = pendingConnectDevice,
            connectedDevice = _state.value.connectedDevice,
            targetDevice = device,
        )
        pendingConnectDevice = device
        AppLog.d(TAG) {
            "DLNA attempt gen=$generation action=${if (isRepoint) "switch" else "connect"} started"
        }
        // This session ends by publishing the volume it read from the renderer itself, so an answer
        // still in flight for the previous one describes a state that is about to be replaced.
        volumeGeneration.incrementAndGet()
        connectJob?.cancel()
        connectJob = scope.launch {
            val request = DlnaConnectRequest(
                device = device,
                media = media,
                isRepoint = isRepoint,
                previousDevices = previousDevices,
                generation = generation,
            )
            val connected = withContext(ioDispatcher) {
                connectAttempts.run(generation, connectGeneration::get) { checkpoint ->
                    connectBlocking(request, checkpoint)
                }
            }
            // Read after the session is up rather than at discovery: a renderer answers
            // RenderingControl whether or not it is playing, but reading it here means the number
            // shown is the one in force for this session, and one failed read costs the slider
            // rather than the cast.
            val reportedVolume = if (connected && device.renderingControlUrl != null) {
                withContext(ioDispatcher) {
                    volumeAttempts.runSerialized {
                        renderingControlClient.getVolume(device.renderingControlUrl)
                    }
                }
            } else {
                null
            }
            // The renderer call may have completed just before a newer connect was requested;
            // cancellation cannot interrupt a blocking SOAP read. Never let that old answer publish
            // a device over the newer attempt's state.
            if (!DlnaConnectionAttemptPolicy.shouldCommit(generation, connectGeneration.get())) {
                return@launch
            }
            pendingConnectDevice = null
            _state.value = if (connected) DlnaConnectionState(connectedDevice = device, volume = reportedVolume)
                else DlnaConnectionState(failedDevice = device)
            // Started once there is something to watch over, and only then: a callback registered
            // for a connect that failed would outlive it with no session to end.
            if (_state.value.connectedDevice != null) {
                watchConnectedSession(device, generation)
            }
        }
    }

    /** Monitoring belongs to the committed session, not a pending SOAP transaction. */
    private fun watchConnectedSession(device: DlnaDevice, generation: Long) {
        watchForNetworkChange(generation)
        rendererWatchdog.start(device.controlUrl, onUnverified = {
            if (generation == connectGeneration.get() && _state.value.connectedDevice == device) {
                _state.update { it.copy(playbackStatusUnverified = true) }
                AppLog.w(TAG) { "DLNA playback status is unavailable for this renderer" }
            }
        }) {
            if (generation == connectGeneration.get()) {
                AppLog.w(TAG) { "DLNA renderer is no longer playing or reachable; ending session" }
                stop()
            }
        }
    }

    /**
     * Re-points an already-connected renderer at a different channel - the DLNA counterpart of
     * `cast/CastSessionRepository.setActiveChannel`, called from `PlayerViewModel` on every channel
     * switch. A no-op when nothing is connected, which is why the player can call it
     * unconditionally.
     *
     * Without this a channel switch during a DLNA cast changed nothing on the TV: the renderer was
     * never told about the new url and kept playing the old one, while the phone (which stands down
     * for a remote target, see `LocalPlaybackPolicy`) played nothing either.
     */
    fun setActiveChannel(
        streamUrl: String, title: String, userAgent: String? = null, referrer: String? = null,
        localVideo: LocalVideo? = null,
    ) {
        // A channel selected while the first connection is preparing must replace that attempt.
        val device = pendingConnectDevice ?: _state.value.connectedDevice ?: return
        startSession(device, DlnaMedia(streamUrl, title, userAgent, referrer, localVideo), isRepoint = true)
    }

    /**
     * Sets the renderer's volume, in two phases: the requested value is published immediately, then
     * replaced by what the renderer actually reports.
     *
     * Publishing straight away is what lets the slider be a plain function of this state with no
     * local copy of its own. Without it the thumb had to either snap back to the old volume for the
     * length of a LAN round trip, or hold a value of its own that a refused action would leave
     * standing as a lie.
     *
     * The read-back is what makes the optimism safe. A renderer whose real scale is smaller than
     * [VolumeRange.MAX] clamps or refuses a value above it, and the correction lands within the
     * round trip. Always read back, including after a refusal/timeout: an older optimistic value
     * was not necessarily accepted, and a timed-out command may still have reached the TV. If the
     * read also fails, null honestly represents unknown volume instead of inventing a rollback.
     */
    fun setVolume(expectedDevice: DlnaDevice, volume: Int) {
        val current = _state.value
        val device = current.connectedDevice ?: return
        val url = device.renderingControlUrl
        // The UI can still deliver a gesture before it has observed the next renderer state.
        val matchesTarget = device.controlUrl == expectedDevice.controlUrl && url == expectedDevice.renderingControlUrl
        if (current.isConnecting || url == null || !matchesTarget) return
        val requested = VolumeRange.clamp(volume)
        val generation = volumeGeneration.incrementAndGet()
        _state.update { it.copy(volume = requested) }
        scope.launch {
            val reported = withContext(ioDispatcher) {
                volumeAttempts.run(generation, volumeGeneration::get) { checkpoint ->
                    renderingControlClient.setVolume(url, requested)
                    checkpoint()
                    val readBack = renderingControlClient.getVolume(url)
                    checkpoint()
                    readBack
                }
            }
            // Two guards on one write. Still connected: a stop() that landed while this was in
            // flight must not resurrect a volume for a session that is over. Still current: dragging
            // the slider twice in quick succession leaves two round trips racing, and the older
            // one's answer describes a volume the user has already moved past.
            if (_state.value.connectedDevice == device && generation == volumeGeneration.get()) {
                _state.update { it.copy(volume = reported) }
            }
        }
    }

    private suspend fun connectBlocking(
        request: DlnaConnectRequest,
        checkpoint: suspend () -> Unit,
    ): Boolean {
        checkpoint()
        request.previousDevices.forEach { previous ->
            // A device selected from the DLNA sheet may differ from the currently active renderer.
            // Stop the old renderer before handing the shared proxy to the new one, otherwise the
            // old TV keeps playing invisibly and may consume the origin's only allowed connection.
            avTransportClient.stop(previous.controlUrl)
            checkpoint()
        }
        val prepared = prepareProxyForAttempt(request) ?: return false
        checkpoint()
        val correlationId = CorrelationId.from("dlna", prepared.token)
        AppLog.d(TAG) {
            "DLNA session=$correlationId attempt=${request.generation} " +
                "action=${if (request.isRepoint) "switch" else "connect"}"
        }

        // Always stop first, and ignore whether it worked. The AVTransport state table only
        // guarantees SetAVTransportURI from STOPPED and NO_MEDIA_PRESENT; from PLAYING it is
        // renderer-specific, and the ones that do accept it still spend time transitioning, which
        // is what made Play come back 701 four times in a row on a Samsung. Stopping first turns a
        // renderer-specific case into the one every renderer implements. The result is ignored on
        // purpose: a renderer that refuses Stop because it was not playing anyway has told us
        // nothing that should abort the connect.
        //
        // This was `if (isRepoint)` on the reasoning that a fresh connect finds an idle renderer.
        // A logcat says otherwise: a first connect to the Samsung took five refused Plays - three
        // seconds of the user watching nothing. Measuring the set directly afterwards (see
        // docs/DLNA.md) found the state it is actually left in: `stop()` below leaves this Samsung
        // in PAUSED_PLAYBACK, not STOPPED, and it stays there. So the state a first connect meets is
        // usually one *this app* left behind on its last session - and PAUSED_PLAYBACK is not one
        // of the two the AVTransport table guarantees SetAVTransportURI from.
        //
        // The same measurement is why the result is ignored rather than checked: the set answered
        // Stop with HTTP 200 and still reported PAUSED_PLAYBACK, so a success here would not have
        // meant the renderer was idle either.
        avTransportClient.stop(request.device.controlUrl)
        checkpoint()
        val uriAccepted = avTransportClient.setAvTransportUri(
            request.device.controlUrl,
            prepared.localUrl,
            request.media.title,
            request.media.localVideo?.mimeType,
        )
        checkpoint()
        val ok = uriAccepted && avTransportClient.play(request.device.controlUrl)
        checkpoint()
        if (!ok) {
            AppLog.w(TAG) {
                "DLNA session=$correlationId attempt=${request.generation} " +
                    "${if (request.isRepoint) "channel switch" else "connect"} " +
                    "failed for ${request.device.friendlyName}"
            }
            // Stop was already issued above: the previous channel is not a valid fallback.
            // Release ownership so the phone can resume instead of claiming a stopped TV plays.
            tearDownProxyIfCurrent(request.generation)
        } else {
            AppLog.d(TAG) { "DLNA session=$correlationId attempt=${request.generation} connected" }
        }
        return ok
    }

    private fun prepareProxyForAttempt(request: DlnaConnectRequest): PreparedDlnaProxy? {
        val host = localAddress(appContext)
        if (host == null) {
            AppLog.w(TAG) { "No LAN address available; cannot start DLNA proxy" }
            tearDownProxyIfCurrent(request.generation)
            return null
        }
        return runCatchingNonFatal {
            prepareProxy(request, host)
        }.getOrElse { error ->
            AppLog.w(TAG) { "DLNA proxy setup failed: ${error.javaClass.simpleName}" }
            tearDownProxyIfCurrent(request.generation)
            null
        }
    }

    /**
     * Atomically claims the proxy for [generation]. [stop] increments the generation before taking
     * the same lock, so either this setup wins and stop tears it down afterwards, or stop wins and
     * this stale attempt is rejected before it can restart the foreground service.
     */
    private fun prepareProxy(request: DlnaConnectRequest, host: String): PreparedDlnaProxy =
        connectAttempts.withCurrentLifecycle(request.generation, connectGeneration::get) {
            // The foreground service owns the CPU/Wi-Fi locks for exactly the proxy's lifetime.
            CastProxyService.start(
                appContext,
                request.media.title,
                request.device.friendlyName,
                CastProxyTarget.DLNA,
            )
            val token = sessionToken ?: UUID.randomUUID().toString().also { sessionToken = it }
            // DLNA renderers prefer continuous MPEG-TS. Raw TS therefore stays raw, while an HLS
            // origin is flattened when possible and safely falls back to its manifest otherwise.
            proxyServer.ensureStarted(
                sessionToken = token,
                host = host,
                remuxEnabled = false,
                flattenHlsToStream = true,
            )
            val localUrl = proxyServer.buildLocalUrl(
                proxyServer.registerPlaylist(
                    request.media.url, request.media.userAgent, request.media.referrer, request.media.localVideo,
                ),
            )
            sessionHost = host
            PreparedDlnaProxy(token, localUrl)
        }

    private fun tearDownProxyIfCurrent(generation: Long) = connectAttempts.withLifecycle {
        if (generation == connectGeneration.get()) tearDownProxyLocked()
    }

    /** Caller owns [LatestDlnaAttemptSerializer.withLifecycle]. */
    private fun tearDownProxyLocked(): String? {
        val token = sessionToken
        sessionToken = null
        sessionHost = null
        proxyServer.stop()
        CastProxyService.stop(CastProxyTarget.DLNA)
        return token
    }

    /**
     * Stops playback on the connected renderer (if any) and tears down the local proxy.
     *
     * The teardown is synchronous and the SOAP `Stop` is what gets deferred, not the other way
     * round: leaving `proxyServer.stop()` behind a coroutine that first waits out a renderer's SOAP
     * timeout let a user who stopped and immediately picked another device have that pending
     * teardown land *after* the new session's [connectBlocking] had already bound a port, killing
     * the proxy the renderer was just handed. Neither call blocks here - `ProxyServer.stop` closes
     * sockets and signals its reader threads without joining them (see `RawTsRemuxSession.stop`),
     * which is the same main-thread teardown the Chromecast path performs.
     */
    fun stop() {
        rendererWatchdog.stop()
        val devices = listOfNotNull(_state.value.connectedDevice, pendingConnectDevice).distinctRenderers()
        _state.value = DlnaConnectionState()
        // Retires any in-flight attempt along with the session: without this, a connect still
        // blocked on a renderer that never answers would come back after the user had already
        // stopped, find its own generation current, and tear down a second time.
        connectGeneration.incrementAndGet()
        pendingConnectDevice = null
        // And the same for volume: see volumeGeneration. The next session reads its own.
        volumeGeneration.incrementAndGet()
        connectJob?.cancel()
        connectJob = null
        networkWatch?.close()
        networkWatch = null
        val stoppedToken = connectAttempts.withLifecycle { tearDownProxyLocked() }
        stoppedToken?.let { token ->
            AppLog.d(TAG) { "DLNA session=${CorrelationId.from("dlna", token)} stopped" }
        }
        if (devices.isNotEmpty()) {
            // Acquire the same FIFO command lane before this method returns. A new connect then
            // cannot overtake the old renderer's deferred SOAP Stop and be stopped by it later.
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                connectAttempts.runSerialized {
                    withContext(ioDispatcher) { devices.forEach { avTransportClient.stop(it.controlUrl) } }
                }
            }
        }
    }

    companion object {
        @Volatile private var instance: DlnaSessionRepository? = null

        fun getInstance(context: Context): DlnaSessionRepository =
            instance ?: synchronized(this) {
                instance ?: DlnaSessionRepository(context).also { instance = it }
            }
    }
}
