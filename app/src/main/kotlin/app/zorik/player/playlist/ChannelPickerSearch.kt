package app.zorik.player.playlist

/** Indices stay relative to the supplied (possibly parentally filtered) playback session. */
internal data class ChannelPickerMatches(val positions: List<Int>, val scrollPosition: Int)

/**
 * The player's channel picker filter. It matches by the same rule as [ChannelSearch]: display name
 * or tvg-name, with case, whitespace runs and apostrophes folded alike. It used to be a plain
 * case-insensitive `contains` on the display name, so "hbo max" found "HBO   Max" in the playlist
 * search but not in the picker, and a channel found there by its tvg-name was missing here.
 */
internal object ChannelPickerSearch {
    fun search(
        channels: List<M3uChannel>,
        query: String,
        currentChannel: M3uChannel?,
        checkCancellation: () -> Unit = {},
    ): ChannelPickerMatches {
        val normalizedQuery = ChannelNameFolding.normalizeQuery(query)
        val matcher = normalizedQuery.takeIf { it.isNotEmpty() }?.let { NormalizedChannelQuery(it, checkCancellation) }
        val positions = ArrayList<Int>()
        var scrollPosition = 0
        channels.forEachIndexed { index, channel ->
            checkCancellation()
            if (matcher == null || matcher.matches(channel, checkCancellation)) {
                if (matcher == null && channel == currentChannel) scrollPosition = positions.size
                positions.add(index)
            }
        }
        return ChannelPickerMatches(positions, scrollPosition)
    }
}
