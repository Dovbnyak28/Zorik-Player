package app.zorik.player.cast

/**
 * Which HTTP answers to a channel's own URL mean no reload of that channel can work.
 *
 * Field log, 2026-12-08: a whole provider package answered 410 Gone. Each channel spent the full
 * recovery budget on the receiver (eight reloads, about 2.7 minutes), only for the phone to get the
 * same 410 on handback and skip to the next channel, which then did the same. The proxy sees that
 * answer on the receiver's first request, long before the receiver gives up on its own.
 *
 * Deliberately narrow. 404 and 410 say the stream is not there. Everything else keeps the normal
 * reload budget:
 * - 401 and 403 are also what one-connection IPTV accounts answer while the previous connection,
 *   often the phone's own player, is still closing. The first reload two seconds later is exactly
 *   what gets past that.
 * - 408, 429 and 5xx are transient by definition.
 */
object OriginRejectionPolicy {
    private const val HTTP_NOT_FOUND = 404
    private const val HTTP_GONE = 410

    fun isDefinitive(httpCode: Int): Boolean = httpCode == HTTP_NOT_FOUND || httpCode == HTTP_GONE
}
