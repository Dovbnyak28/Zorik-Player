package app.zorik.player.ui.epg

import androidx.compose.runtime.compositionLocalOf
import androidx.annotation.StringRes
import app.zorik.player.R

/** App composition supplies the EPG owner's action to both guide entry points. No UI retry loop. */
val LocalEpgRefresh = compositionLocalOf<(() -> Unit)?> { null }

/**
 * What the guide says in place of a schedule: a [title] short enough for the card's heading, and
 * a [hint] with what to do about it, set as body text under it. A whole two-sentence paragraph in
 * the heading style ran to six heavy lines on a phone.
 */
internal data class EpgGuideNotice(@StringRes val title: Int, @StringRes val hint: Int? = null)

internal fun epgGuideNotice(hasData: Boolean, isLoading: Boolean, hasError: Boolean): EpgGuideNotice = when {
    isLoading -> EpgGuideNotice(R.string.epg_guide_loading)
    hasError -> EpgGuideNotice(R.string.epg_guide_error_title, R.string.epg_guide_error_hint)
    hasData -> EpgGuideNotice(R.string.epg_guide_no_match_title, R.string.epg_guide_no_match_hint)
    else -> EpgGuideNotice(R.string.epg_guide_no_data)
}
