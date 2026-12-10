package app.zorik.player.icons

/**
 * Pack edits invalidate the cache; within one source revision the channel ID and the playlist logo
 * decide the candidate chain. [playlistLogo] is expected already checked by [PlaylistLogoPolicy].
 */
object IconMemoryCacheKey {
    fun of(tvgId: String?, playlistLogo: String? = null): String {
        val id = tvgId?.takeUnless(String::isBlank).orEmpty()
        // The length prefix keeps the pair unambiguous whatever characters either part contains.
        return "${id.length}:$id${playlistLogo.orEmpty()}"
    }
}
