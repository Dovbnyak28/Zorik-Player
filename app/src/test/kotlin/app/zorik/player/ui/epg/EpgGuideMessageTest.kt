package app.zorik.player.ui.epg

import app.zorik.player.R
import org.junit.Assert.assertEquals
import org.junit.Test

class EpgGuideMessageTest {
    @Test fun `in flight retry wins over previous missing or error state`() {
        assertEquals(EpgGuideNotice(R.string.epg_guide_loading), epgGuideNotice(false, true, true))
    }

    @Test fun `failed download is not presented as unmatched channel`() {
        assertEquals(
            EpgGuideNotice(R.string.epg_guide_error_title, R.string.epg_guide_error_hint),
            epgGuideNotice(false, false, true),
        )
    }

    @Test fun `missing guide and channel with no schedule are distinguishable`() {
        assertEquals(
            EpgGuideNotice(R.string.epg_guide_no_match_title, R.string.epg_guide_no_match_hint),
            epgGuideNotice(true, false, false),
        )
        assertEquals(EpgGuideNotice(R.string.epg_guide_no_data), epgGuideNotice(false, false, false))
    }
}
