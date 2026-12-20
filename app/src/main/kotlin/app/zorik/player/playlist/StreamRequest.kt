package app.zorik.player.playlist

import app.zorik.player.core.net.HttpHeaderValuePolicy

/** What to ask the provider's server for when a channel is played, here or on a television. */
data class StreamRequest(val url: String, val userAgent: String?, val referrer: String?)

/**
 * Options this player either sends ([StreamRequest]) or at least knows not to be part of an
 * address. A pipe is only taken for the start of options in front of one of these: some providers
 * sign their addresses with a raw pipe, and those must be requested exactly as written.
 */
private val OPTIONS_START = Regex(
    """\|\s*(?:user-agent|referr?er|origin|cookie|authorization|verifypeer|x-[a-z0-9-]+)\s*=""",
    RegexOption.IGNORE_CASE,
)
private val PERCENT_ESCAPE = Regex("%([0-9a-fA-F]{2})")
private const val HEX_RADIX = 16

/**
 * Takes apart Kodi's way of writing request headers into the address itself,
 * `http://…/stream|User-Agent=…&Referer=…`. Sent whole, that address is one the server has never
 * heard of.
 *
 * Done when a channel is played and not while the playlist is parsed, so that [M3uChannel.streamUrl]
 * stays as the playlist has it: favorites, channel locks and the last watched channel are keyed by
 * it (see [app.zorik.player.favorites.FavoriteKey]), and playlists and favorites already saved on
 * the device hold the whole line as well.
 *
 * A header given here wins over the same one from an `#EXTVLCOPT` line, being written for this very
 * address. Options other than these two headers are dropped: nothing further on can send them.
 */
fun M3uChannel.streamRequest(): StreamRequest {
    val optionsStart = OPTIONS_START.find(streamUrl)?.range?.first
        ?: return StreamRequest(streamUrl, userAgent, referrer)
    var pipedUserAgent: String? = null
    var pipedReferrer: String? = null
    for (option in streamUrl.substring(optionsStart + 1).split('&')) {
        val value = HttpHeaderValuePolicy.sanitize(decodeOption(option.substringAfter('=', "")))
        when (option.substringBefore('=').trim().lowercase()) {
            "user-agent" -> pipedUserAgent = value
            "referer", "referrer" -> pipedReferrer = value
        }
    }
    return StreamRequest(
        url = streamUrl.substring(0, optionsStart).trimEnd(),
        userAgent = pipedUserAgent ?: userAgent,
        referrer = pipedReferrer ?: referrer,
    )
}

/**
 * Percent-escapes and `+` for a space. Anything that is not a valid escape stays as it is, because
 * many playlists do not encode these values at all. Escapes become single characters and not UTF-8
 * sequences: a header can carry only ASCII, so [HttpHeaderValuePolicy] refuses the rest anyway.
 */
private fun decodeOption(value: String): String =
    PERCENT_ESCAPE.replace(value.replace('+', ' ')) { it.groupValues[1].toInt(HEX_RADIX).toChar().toString() }
