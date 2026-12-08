package app.zorik.player.data.cast

import app.zorik.player.core.cast.CastRouteKind
import app.zorik.player.log.AppLog
import app.zorik.player.proxy.RemuxHandoffPolicy
import app.zorik.player.data.media.LocalVideoSource
import app.zorik.player.media.LocalVideo
import java.io.OutputStream
import okhttp3.OkHttpClient
import okhttp3.Response

private const val TAG = "ProxyServer"
private const val HTTP_NOT_FOUND = 404

/**
 * Local HLS proxy: rewrites and re-serves an HLS stream so a Cast receiver that can't (or won't)
 * play the origin URL directly can play it through the phone instead. Every path is
 * `/hls/<sessionToken>/<resourceId>`, `resourceId = SHA-256("type:url")`. Only GET/HEAD are
 * served; headers are capped at 16KB; the resource map is LRU-bounded to 512 entries.
 *
 * A routing facade over its collaborators, each with its own file: [ProxyHttpServer] (sockets and
 * request parsing), [ProxyResponseServing] (headers, bodies, progress accounting and traffic
 * rollups), [ProxyResourceRegistry] (the resource map, tokens and idempotency), [ProxyProducers]
 * (what runs against origins), [ProxyUpstreamServing] (fetching from the origin and choosing how
 * to serve it) and [RawTsRemuxSession] (one continuous raw-TS reader per active remux). This class
 * owns session identity and dispatches each request; it does not write response bytes itself.
 */
class ProxyServer(
    httpClient: OkHttpClient,
    /** Injected so the serve rollup's windows can be driven by a test rather than by the clock -
     * the usual clock seam. Declared before
     * [onRouteAttempted] so that stays the trailing parameter its call site passes as a lambda. */
    now: () -> Long = System::currentTimeMillis,
    /** Observational only: consumers must recheck ownership after dispatching to another thread. */
    onSourceObserved: (ProxySourceObservation) -> Unit = {},
    /** The origin answered a channel's own URL with an HTTP error; same recheck rule as above. */
    onOriginRejected: (ProxyOriginRejection) -> Unit = {},
    localVideoSource: LocalVideoSource? = null,
    /** Fired once per top-level (channel) resource, the first time this server decides whether it
     * takes the raw-TS remux path or an ordinary rewritten-HLS passthrough - see
     * [ProxyUpstreamServing.serve]. Callers own de-duplication (see
     * `RemuxEffectivenessStore.recordProxyRouteAttemptOnce`) since a non-remuxed resource has no
     * "already decided" shortcut and is reclassified on every manifest poll. */
    onRouteAttempted: (resourceId: String, route: CastRouteKind) -> Unit = { _, _ -> },
) {

    private val resourceRegistry = ProxyResourceRegistry(httpClient)
    private val httpServer = ProxyHttpServer(
        onRequest = ::serveRequest,
        isRequestAuthorized = ::isAuthorizedRequest,
    )
    private val responseServing = ProxyResponseServing(httpServer, now)
    private val localVideoServing = LocalVideoResponseServing(localVideoSource, responseServing)
    private val producers = ProxyProducers({ httpServer.isRunning }, resourceRegistry::isCurrentChannel)
    private val upstreamServing = ProxyUpstreamServing(
        httpClient = httpClient,
        resourceRegistry = resourceRegistry,
        responseServing = responseServing,
        producers = producers,
        switches = { switches },
        isServerRunning = { httpServer.isRunning },
        localUrl = ::buildLocalUrl,
        remuxSegmentUrl = ::buildRemuxSegmentUrl,
        onSourceObserved = onSourceObserved,
        onOriginRejected = onOriginRejected,
        onRouteAttempted = onRouteAttempted,
    )

    // Written from the main thread (start/ensureStarted, reached from CastSessionRepository on
    // Dispatchers.Main.immediate) and read from ProxyHttpServer's pool threads - isSessionToken,
    // the route switches, buildLocalUrl. @Volatile for the same reason ProxyHttpServer marks its
    // own boundPort/running, which this class had simply been missing.
    //
    // Starting the server happens to publish the first two safely on its own, since httpServer
    // .start() creates the pool *after* they are assigned and thread creation carries a
    // happens-before edge. ensureStarted's already-running fast path has no such edge: it writes
    // the switches while the pool is live, so without this they could go unseen by the threads
    // serving the current session.
    @Volatile private var sessionToken: String = ""
    @Volatile private var host: String = "127.0.0.1"
    @Volatile private var switches = ProxyRouteSwitches()

    /**
     * Starts the server if it isn't already running for this exact `(sessionToken, host)` pair -
     * otherwise a no-op that reuses the running socket, port, and every resource/remux session
     * already registered on it. A cast session's channel switches all share one `sessionToken` (see
     * `cast/CastSessionRepository`), so a mid-session switch that calls this instead of [start]
     * doesn't tear down and rebind a fresh port out from under a receiver that's still fetching the
     * previous channel's URL - which is exactly what a raw [start] call does unconditionally (see
     * its own doc). Only an actual new cast session (a new token) or a host change forces a real
     * [start].
     */
    @Synchronized
    fun ensureStarted(
        sessionToken: String,
        host: String,
        remuxEnabled: Boolean = true,
        unwrapWrapperPlaylists: Boolean = true,
        flattenHlsToStream: Boolean = false,
    ): Int {
        val currentPort = httpServer.port
        val sameSession = this.sessionToken == sessionToken && this.host == host
        if (httpServer.isRunning && currentPort != null && sameSession) {
            switches = ProxyRouteSwitches(remuxEnabled, unwrapWrapperPlaylists, flattenHlsToStream)
            return currentPort
        }
        return start(sessionToken, host, remuxEnabled, unwrapWrapperPlaylists, flattenHlsToStream)
    }

    /** Always tears down and rebinds a fresh socket/port, discarding every resource and remux
     * session - appropriate for an actual new cast session, not a mid-session channel switch (see
     * [ensureStarted], which every caller other than this class's own tests should prefer). */
    @Synchronized
    fun start(
        sessionToken: String,
        host: String,
        remuxEnabled: Boolean = true,
        unwrapWrapperPlaylists: Boolean = true,
        flattenHlsToStream: Boolean = false,
    ): Int {
        stop()
        this.sessionToken = sessionToken
        this.host = host
        switches = ProxyRouteSwitches(remuxEnabled, unwrapWrapperPlaylists, flattenHlsToStream)
        val port = httpServer.start()
        resourceRegistry.openSession()
        producers.open()
        if (flattenHlsToStream) AppLog.d(TAG) { "DLNA proxy listening on $host:$port" }
        return port
    }

    @Synchronized
    fun stop() {
        localVideoServing.stop()
        // Before the HTTP server, while worker threads and client sockets still exist.
        producers.stopAll()
        httpServer.stop()
        resourceRegistry.clearAll()
        // Before the counters go quiet, not after: the window a session ends in is the one a reader
        // wants most, and without this it would be the one window that never got written down.
        responseServing.flushRollup()
        val httpMetrics = httpServer.metricsSnapshot()
        val rejected = httpMetrics.rejectedPerIp + httpMetrics.rejectedAdmissionQueue +
            httpMetrics.rejectedResponseQueue + httpMetrics.unauthorizedRequests
        if (switches.flattenHlsToStream || rejected > 0 || httpMetrics.malformedRequests > 0) {
            AppLog.d(TAG) {
                "proxy admission: accepted=${httpMetrics.acceptedConnections}, rejected=$rejected, " +
                    "malformed=${httpMetrics.malformedRequests}"
            }
        }
    }

    /** Called once the new channel's load is confirmed to have succeeded on the receiver (see
     * `cast/CastSessionRepository`) - lets a still-draining previous remux session be torn down
     * right away instead of waiting out the rest of [RemuxHandoffPolicy.DRAIN_TIMEOUT_MILLIS]. A
     * harmless no-op when nothing is draining. */
    fun confirmActiveSession() = resourceRegistry.confirmActiveSession()

    fun registerPlaylist(
        url: String, userAgent: String? = null, referrer: String? = null, localVideo: LocalVideo? = null,
    ): String = producers.registerChannel {
        val id = resourceRegistry.registerPlaylist(url, userAgent, referrer, localVideo)
        localVideoServing.select(localVideo)
        id to resourceRegistry.captureRemuxLease(id)
    }

    /** True once [resourceId]'s first fetch decided to engage the raw-TS remux path rather than an
     * ordinary rewritten-HLS passthrough - see [ProxyUpstreamServing.serve] and the constructor's
     * `onRouteAttempted`. */
    fun wasRemuxed(resourceId: String): Boolean = resourceRegistry.remuxSessionFor(resourceId) != null

    /**
     * Total response-body bytes handed to the receiver so far - playlists, remuxed segments and
     * passthrough media alike. Counted per chunk as it is written rather than per completed
     * response, so a receiver that is halfway through a 6MB segment still reads as progress; that
     * is the whole point, since the case worth telling apart from a stall is precisely a transfer
     * that has not finished yet. Read by [app.zorik.player.cast.CastStallWatchdogPolicy] to tell a
     * load that is merely slow from one that is genuinely stuck.
     */
    fun bytesServedToReceiver(): Long = responseServing.bytesServedToReceiver()

    /** Whether the proxy is still waiting on, or streaming from, an origin for some receiver
     * request. Zero bytes to the receiver with this true is a slow origin, not a silent receiver. */
    val hasUpstreamCallInFlight: Boolean get() = producers.hasUpstreamCallInFlight()

    /** @throws IllegalStateException if called while the server isn't running - a caller asking
     * for a URL into a stopped proxy is a bug upstream, not something to paper over with a
     * malformed "http://host:null/..." URL. */
    fun buildLocalUrl(resourceId: String): String {
        val port = checkNotNull(httpServer.port) { "buildLocalUrl() called while the proxy server is not running" }
        return "http://$host:$port/hls/$sessionToken/$resourceId"
    }

    private fun buildRemuxSegmentUrl(resourceId: String, sequence: Int): String {
        val port = checkNotNull(httpServer.port) {
            "buildRemuxSegmentUrl() called while the proxy server is not running"
        }
        return "http://$host:$port/hls/$sessionToken/$resourceId/seg$sequence.ts"
    }

    /** Exposed only so tests can verify header inheritance (see [servePlaylist]) without going
     * through a real socket. */
    internal fun resourcesForTesting(): Map<String, ResourceEntry> = resourceRegistry.snapshot()

    private fun serveRequest(request: ParsedRequest, output: OutputStream) {
        when (val target = ProxyRequestTarget.parse(request.path, sessionToken)) {
            null -> {
                responseServing.writeError(output, HTTP_NOT_FOUND, "Not Found")
                return
            }
            is ProxyRequestTarget.RemuxSegment -> {
                serveRemuxSegment(
                    resourceId = target.resourceId,
                    segmentPathPart = target.segmentPathPart,
                    method = request.method,
                    output = output,
                )
                return
            }
            is ProxyRequestTarget.Resource -> serveResource(target.resourceId, request, output)
        }
    }

    private fun serveResource(resourceId: String, request: ParsedRequest, output: OutputStream) {
        val resource = resourceRegistry.get(resourceId)
        if (resource == null) {
            AppLog.d(TAG) { "Unknown resource requested: $resourceId" }
            responseServing.writeError(output, HTTP_NOT_FOUND, "Not Found")
            return
        }
        resource.localVideo?.let {
            localVideoServing.serve(it, request, output)
            return
        }
        if (switches.flattenHlsToStream && resource.type == RESOURCE_TYPE_PLAYLIST) {
            // SOAP Play only proves the control command was accepted. This entry proves that the
            // renderer could reach the phone's HTTP socket; omit URL/token and header values.
            val hasRange = request.headers.containsKey("range")
            AppLog.d(TAG) { "DLNA proxy root request: ${request.method}, range=$hasRange" }
        }
        servePlaylistOrMediaResource(resourceId, resource, request, output)
    }

    /** Checked in [ProxyHttpServer]'s admission pool before a request can consume a serving worker. */
    private fun isAuthorizedRequest(request: ParsedRequest): Boolean =
        ProxyRequestTarget.parse(request.path, sessionToken) != null

    private fun servePlaylistOrMediaResource(
        resourceId: String,
        resource: ResourceEntry,
        request: ParsedRequest,
        output: OutputStream,
    ) {
        // A second (or third, ...) poll of a channel already being remuxed - serve the live
        // playlist as it stands right now, no upstream fetch involved. Falls back to a still-
        // draining previous session (see RemuxHandoffPolicy) so an in-flight poll for the channel
        // just switched away from doesn't 404 mid-handoff. Falling through (null) starts a fresh
        // remux session, which also stops and replaces the dead one - see remuxSessionForPlaylist
        // for exactly which sessions are served vs. restarted.
        val existingSession = resourceRegistry.remuxSessionForPlaylist(resourceId)
        if (existingSession != null) {
            responseServing.writePlaylistText(existingSession.currentPlaylist(), request.method, output)
        } else {
            upstreamServing.serve(resourceId, resource, request, output)
        }
    }

    fun isReportCurrent(report: ProxyChannelReport): Boolean =
        resourceRegistry.isCurrentChannel(report.resourceId, report.lease)

    /** For tests: rewrites and serves [response] as a playlist found under [parent]. */
    internal fun servePlaylist(response: Response, method: String, output: OutputStream, parent: ResourceEntry) =
        upstreamServing.servePlaylist(response, method, output, parent)

    private fun serveRemuxSegment(resourceId: String, segmentPathPart: String, method: String, output: OutputStream) {
        val sequence = parseSegmentSequence(segmentPathPart)
        val session = resourceRegistry.remuxSessionFor(resourceId)
        val bytes = sequence?.let { session?.segmentBytes(it) }
        if (bytes == null) {
            // Field-debugging aid (resourceId is a SHA fingerprint, never a raw URL): tells apart
            // "receiver asked for a segment that already rolled off / never existed" from
            // "receiver never asked for segments at all", which a sender-side logcat otherwise
            // can't distinguish - both just look like the receiver idling until IDLE/ERROR.
            AppLog.d(TAG) { "Remux segment miss: $segmentPathPart of $resourceId (session=${session != null})" }
            responseServing.writeError(output, HTTP_NOT_FOUND, "Not Found")
            return
        }
        AppLog.d(TAG) { "Remux segment served: seq=$sequence ${bytes.size}B of $resourceId" }
        responseServing.writeRemuxSegment(bytes, method, output)
    }

    private fun parseSegmentSequence(segmentPathPart: String): Int? {
        if (!segmentPathPart.startsWith("seg") || !segmentPathPart.endsWith(".ts")) return null
        return segmentPathPart.removePrefix("seg").removeSuffix(".ts").toIntOrNull()
    }

}

