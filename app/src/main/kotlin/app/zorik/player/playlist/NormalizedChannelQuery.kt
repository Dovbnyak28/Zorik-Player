package app.zorik.player.playlist

/**
 * A KMP prefix table shared by every name in one search. Each name is scanned in O(length),
 * including repeated near-matches, without allocating a normalized copy. Only the query needs
 * O(query.length) extra memory; no channel objects are cached or retained after the search.
 *
 * Names are read through [ChannelNameFolding], the same rule [ChannelNameFolding.normalizeQuery]
 * applied to the query. Since the query is already trimmed, trimming the source cannot affect a
 * match.
 */
internal class NormalizedChannelQuery(private val query: String, checkCancellation: () -> Unit) {
    private val prefixLengths = IntArray(query.length)

    init {
        require(query.isNotEmpty())
        var matched = 0
        for (index in 1 until query.length) {
            if (index % CANCELLATION_CHECK_INTERVAL_CHARS == 0) checkCancellation()
            matched = nextMatchedLength(matched, query[index], checkCancellation)
            prefixLengths[index] = matched
        }
    }

    /** Whether [channel]'s display name or, failing that, its tvg-name contains the query. */
    fun matches(channel: M3uChannel, checkCancellation: () -> Unit): Boolean =
        contains(channel.displayName, checkCancellation) ||
            channel.tvgName?.let { contains(it, checkCancellation) } == true

    // Collapsing whitespace and folding individual characters cannot make a name longer.
    fun contains(source: String, checkCancellation: () -> Unit): Boolean =
        source.length >= query.length && scan(source, checkCancellation)

    private fun scan(source: String, checkCancellation: () -> Unit): Boolean {
        var matched = 0
        var previousWhitespace = false
        for ((index, rawChar) in source.withIndex()) {
            if (source.length >= CANCELLATION_CHECK_INTERVAL_CHARS &&
                index % CANCELLATION_CHECK_INTERVAL_CHARS == 0) checkCancellation()
            val whitespace = rawChar.isWhitespace()
            if (whitespace && previousWhitespace) continue
            previousWhitespace = whitespace
            val char = if (whitespace) ' ' else ChannelNameFolding.fold(rawChar)
            matched = nextMatchedLength(matched, char, checkCancellation)
            if (matched == query.length) return true
        }
        return false
    }

    private fun nextMatchedLength(initial: Int, char: Char, checkCancellation: () -> Unit): Int {
        var matched = initial
        var fallbacks = 0
        while (matched > 0 && query[matched] != char) {
            // A single fallback can walk a long prefix even though the total work is linear.
            if (++fallbacks % CANCELLATION_CHECK_INTERVAL_CHARS == 0) checkCancellation()
            matched = prefixLengths[matched - 1]
        }
        return if (query[matched] == char) matched + 1 else matched
    }

    private companion object {
        const val CANCELLATION_CHECK_INTERVAL_CHARS = 1_024
    }
}

/**
 * The one rule both channel searches compare text by: the playlist search and the player's channel
 * picker. It is applied to the query once and to each name one character at a time, so the two
 * sides are always folded identically.
 *
 * The query used to go through `String.lowercase`, while names went through [Char.lowercaseChar].
 * The two disagree exactly where a lower-case letter depends on its neighbours. `String.lowercase`
 * turns a word-final Greek capital sigma into the final form, so a name like "ΑΘΗΝΑΣ" became
 * "αθηνας" as a query but "αθηνασ" as a name. Typed letter for letter, it found nothing.
 */
internal object ChannelNameFolding {

    /** Trims, collapses every whitespace run to one space, and [fold]s the rest. Empty if blank. */
    fun normalizeQuery(query: String): String = buildString(query.length) {
        var spacePending = false
        for (char in query) {
            if (char.isWhitespace()) {
                spacePending = isNotEmpty()
            } else {
                if (spacePending) append(' ')
                spacePending = false
                append(fold(char))
            }
        }
    }

    /**
     * Case, final sigma, and apostrophes.
     *
     * Ukrainian names carry an apostrophe ("П'ятий", "Здоров'я", "Сім'я"), and the same name is
     * written with any of several characters for it. Keyboards differ too: one types the ASCII
     * mark, another the typographic one, a third the modifier letter that Ukrainian spelling
     * prefers. All of them read as one character here, so the name is found however both sides
     * wrote it.
     */
    fun fold(char: Char): Char = when (char) {
        // ' ’ ‘ ʼ ` ´ - spelled out rather than looked up in a string: this runs for
        // every character of every name the search scans.
        '\'', RIGHT_QUOTE, LEFT_QUOTE, MODIFIER_APOSTROPHE, '`', ACUTE_ACCENT -> '\''
        FINAL_SIGMA -> SIGMA
        else -> char.lowercaseChar()
    }

    private const val RIGHT_QUOTE = '\u2019'
    private const val LEFT_QUOTE = '\u2018'
    private const val MODIFIER_APOSTROPHE = '\u02BC'
    private const val ACUTE_ACCENT = '\u00B4'
    private const val FINAL_SIGMA = '\u03C2'
    private const val SIGMA = '\u03C3'
}
