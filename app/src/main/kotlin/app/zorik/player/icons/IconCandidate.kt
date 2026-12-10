package app.zorik.player.icons

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** A channel logo from a user-added pack or from the playlist's own `tvg-logo`. */
data class IconCandidate(val url: String)

object IconResolver {

    /**
     * User packs first, in the order they were added, since the user chose them; then the
     * playlist's own [tvgLogo], if [PlaylistLogoPolicy] accepts it. A pack needs a channel ID, a
     * playlist logo does not. Never an EPG or built-in CDN fallback.
     */
    fun candidates(
        tvgId: String?,
        customBaseUrls: List<String> = emptyList(),
        tvgLogo: String? = null,
    ): List<IconCandidate> = buildList {
        if (!tvgId.isNullOrBlank()) {
            customBaseUrls.mapNotNull(CustomIconSourcePolicy::canonicalize).forEach { baseUrl ->
                add(IconCandidate(iconUrl(baseUrl, tvgId)))
            }
        }
        PlaylistLogoPolicy.safeUrl(tvgLogo)?.let { add(IconCandidate(it)) }
    }.distinctBy(IconCandidate::url)

    /** Joins a base URL (e.g. `https://mycdn.com/logos/`) with [tvgId] into a full icon URL. */
    fun iconUrl(baseUrl: String, tvgId: String): String =
        "${baseUrl.trimEnd('/')}/${encodePathSegment(tvgId)}.png"

    /** Encodes provider-controlled IDs as one path segment, never as path/query syntax. */
    private fun encodePathSegment(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
}
