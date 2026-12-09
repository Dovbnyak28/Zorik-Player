package app.zorik.player.data.cast

import okhttp3.Call

/**
 * What the proxy has running against origins: its ordinary upstream [Call]s and the
 * [HlsFlattenedStream] replays it feeds DLNA renderers.
 *
 * One lock covers both and channel registration ([registerChannel]). With separate locks a stale
 * Call could join after the new channel's cancellation snapshot, and keep a one-connection
 * account's only connection busy while the new channel tries to start.
 *
 * Admission opens with the server ([open]) and closes with it ([stopAll]). A handler racing
 * teardown either joins the stop snapshot or is turned away before it opens anything upstream.
 */
internal class ProxyProducers(
    private val isServerRunning: () -> Boolean,
    private val isCurrentChannel: (resourceId: String, lease: RemuxRequestLease?) -> Boolean,
) {
    private val lock = Any()
    private val flattenedStreams = mutableMapOf<HlsFlattenedStream, RemuxRequestLease>()
    private var acceptingFlattenedStreams = false

    // Null denotes finite media requests which are allowed to finish during channel handoff.
    private val upstreamCalls = mutableMapOf<Call, RemuxRequestLease?>()
    private var acceptingUpstreamCalls = false

    fun open() = synchronized(lock) {
        acceptingFlattenedStreams = true
        acceptingUpstreamCalls = true
    }

    /**
     * Closes admission and stops everything still running. Called while worker threads and client
     * sockets still exist: a flattened stream can be blocked on the upstream socket, which neither
     * shutting the pool down nor closing only the receiver side is guaranteed to wake.
     */
    fun stopAll() {
        val callsToCancel = synchronized(lock) {
            acceptingUpstreamCalls = false
            upstreamCalls.keys.toList().also { upstreamCalls.clear() }
        }
        val streamsToStop = synchronized(lock) {
            acceptingFlattenedStreams = false
            flattenedStreams.keys.toList().also { flattenedStreams.clear() }
        }
        callsToCancel.forEach(Call::cancel)
        streamsToStop.forEach(HlsFlattenedStream::stop)
    }

    /**
     * Registers a channel and retires whatever the previous one still has running, as one
     * transaction. [register] runs under the lock and returns the new channel's id and owner.
     *
     * A renderer's SOAP Stop may fail or leave its old HTTP request alive, so the previous producer
     * is retired here, atomically with admission of the new one. Finite segments that were already
     * promised are not channel producers and are left to finish.
     */
    fun registerChannel(register: () -> Pair<String, RemuxRequestLease?>): String = synchronized(lock) {
        val (id, owner) = register()
        upstreamCalls.filterValues { it != null && it !== owner }.keys.forEach { call ->
            call.cancel()
            upstreamCalls.remove(call)
        }
        flattenedStreams.filterValues { it !== owner }.keys.forEach { stream ->
            stream.stop()
            flattenedStreams.remove(stream)
        }
        id
    }

    /** Admits [call] if the server is still accepting and, for a channel producer, if [lease] still
     * owns [resourceId]. A false answer means the caller must cancel it unopened. */
    fun trackCall(
        call: Call, resourceId: String, lease: RemuxRequestLease?,
        isConnectionOpen: () -> Boolean, requiresCurrentChannel: Boolean,
    ): Boolean = synchronized(lock) {
        val permitted = !requiresCurrentChannel || isCurrentChannel(resourceId, lease)
        // Finite segments may drain across channel handoff, but not across server stop/start.
        // The shared running flag can be true again when an old worker resumes before admission;
        // its original socket is permanently closed by stop(), even if the token/URL is reused.
        val connectionCanJoin = acceptingUpstreamCalls && isServerRunning() && isConnectionOpen()
        if (connectionCanJoin && permitted) {
            upstreamCalls[call] = lease.takeIf { requiresCurrentChannel }
            true
        } else {
            false
        }
    }

    fun releaseCall(call: Call) {
        synchronized(lock) { upstreamCalls.remove(call) }
    }

    /** True while some receiver request is still open against an origin: tracked from before the
     * Call executes until its handler has finished serving. A remux session's long-lived read is
     * not counted - its handler releases the Call once the initial playlist is out. */
    fun hasUpstreamCallInFlight(): Boolean = synchronized(lock) { upstreamCalls.isNotEmpty() }

    /** Admits [stream] for [resourceId]'s current owner only. */
    fun trackFlattened(stream: HlsFlattenedStream, resourceId: String, lease: RemuxRequestLease?): Boolean =
        synchronized(lock) {
            if (acceptingFlattenedStreams && isServerRunning() && isCurrentChannel(resourceId, lease)) {
                flattenedStreams[stream] = checkNotNull(lease)
                true
            } else {
                false
            }
        }

    fun releaseFlattened(stream: HlsFlattenedStream) {
        synchronized(lock) { flattenedStreams.remove(stream) }
    }
}
