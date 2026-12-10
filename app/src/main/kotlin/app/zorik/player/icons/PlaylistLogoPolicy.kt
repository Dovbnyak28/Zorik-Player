package app.zorik.player.icons

import java.net.URI

/**
 * Which playlist `tvg-logo` values may be fetched. The value is written by whoever publishes the
 * playlist, so only an absolute http(s) address with a host qualifies: never `file:`, `content:`
 * or `data:`, and never one with user-info, which would hand credentials to the host it names.
 */
object PlaylistLogoPolicy {

    const val MAX_URL_LENGTH = 2_048

    /** The address to request, without its fragment, or null when [raw] is not a safe logo URL. */
    fun safeUrl(raw: String?): String? {
        val value = raw?.trim()?.substringBefore('#')
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_URL_LENGTH }
        val uri = value?.let { runCatching { URI(it) }.getOrNull() }
        return value?.takeIf { uri != null && isFetchable(uri) }
    }

    private fun isFetchable(uri: URI): Boolean {
        val scheme = uri.scheme?.lowercase()
        return uri.isAbsolute &&
            (scheme == "http" || scheme == "https") &&
            !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port in 1..MAX_TCP_PORT)
    }

    private const val MAX_TCP_PORT = 65_535
}
