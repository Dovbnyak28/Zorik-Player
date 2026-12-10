package app.zorik.player.icons

/** Chromecast artwork follows the order local channel logos use: user packs, then `tvg-logo`. */
object CastArtworkPolicy {
    fun artworkUrl(candidates: List<IconCandidate>): String? = candidates.firstOrNull()?.url
}
