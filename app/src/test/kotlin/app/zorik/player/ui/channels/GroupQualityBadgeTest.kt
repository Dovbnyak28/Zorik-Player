package app.zorik.player.ui.channels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The quality chip on a group card: whole words only, and never a repeat of the title. */
class GroupQualityBadgeTest {
    @Test fun `a high definition group of a category is badged HD`() {
        assertEquals("HD", groupQualityBadge("Sport FHD"))
        assertEquals("HD", groupQualityBadge("Movies HD"))
    }

    @Test fun `UHD is 4K, not plain HD`() {
        assertEquals("4K", groupQualityBadge("Movies UHD"))
        assertEquals("4K", groupQualityBadge("Nature 4K"))
    }

    @Test fun `letters inside a word are not a quality marker`() {
        assertNull(groupQualityBadge("CHDTV Network"))
        assertNull(groupQualityBadge("SHD Classics"))
    }

    @Test fun `a group named after its quality alone gets no badge`() {
        assertNull(groupQualityBadge("4K"))
        assertNull(groupQualityBadge("HD"))
        assertNull(groupQualityBadge("[UHD]"))
    }

    @Test fun `standard definition and unmarked groups get no badge`() {
        assertNull(groupQualityBadge("News SD"))
        assertNull(groupQualityBadge("Sports"))
    }
}
