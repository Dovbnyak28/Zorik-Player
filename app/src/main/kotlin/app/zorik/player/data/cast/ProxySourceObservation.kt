package app.zorik.player.data.cast

import app.zorik.player.core.cast.CastCompatibilityVerdict
import app.zorik.player.core.cast.TsSourceKind

/** Metadata obtained from bytes already buffered for proxy routing; never a separate HTTP fetch. */
data class ProxySourceDiagnostic(
    val verdict: CastCompatibilityVerdict,
    val sourceKind: TsSourceKind,
)

/** Something the proxy reports about a channel from one of its worker threads. It carries the
 * reporting producer's identity, and the Cast owner rechecks it with [ProxyServer.isReportCurrent]
 * on its own thread: a newer channel may own the proxy by the time the report arrives. */
sealed class ProxyChannelReport(val resourceId: String, internal val lease: RemuxRequestLease)

/** Keeps the original producer's identity across asynchronous delivery to the Cast owner. */
class ProxySourceObservation internal constructor(
    resourceId: String,
    val diagnostic: ProxySourceDiagnostic,
    lease: RemuxRequestLease,
) : ProxyChannelReport(resourceId, lease)

/** The origin answered a channel's own URL - the top-level resource, never a variant or segment -
 * with an HTTP error. Reported for every unsuccessful status; whether it means "stop retrying" is
 * the Cast owner's call. */
class ProxyOriginRejection internal constructor(
    resourceId: String,
    val httpCode: Int,
    lease: RemuxRequestLease,
) : ProxyChannelReport(resourceId, lease)
