package app.zorik.player.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelIconTest {

    @Test
    fun `a single word takes its first letter`() {
        assertEquals("N", initialsFor("News"))
    }

    @Test
    fun `two words take one letter each`() {
        assertEquals("BS", initialsFor("Best Sports"))
    }

    @Test
    fun `more than two words still takes only the first two`() {
        assertEquals("AB", initialsFor("A B C D"))
    }

    @Test
    fun `repeated whitespace between words is collapsed`() {
        assertEquals("AB", initialsFor("A   B"))
    }

    @Test
    fun `leading and trailing whitespace is trimmed`() {
        assertEquals("N", initialsFor("  News  "))
    }

    @Test
    fun `letters are uppercased`() {
        assertEquals("AB", initialsFor("alpha beta"))
    }

    @Test
    fun `an empty name yields no initials`() {
        assertEquals("", initialsFor(""))
    }

    @Test
    fun `a blank name yields no initials`() {
        assertEquals("", initialsFor("   "))
    }

    @Test
    fun `tabs and newlines separate words like spaces do`() {
        assertEquals("AB", initialsFor("alpha\t\nbeta"))
    }

    /** Only whitespace splits words - punctuation inside one does not, so "1+1" contributes its
     * leading digit and nothing more. */
    @Test
    fun `a leading digit is an initial`() {
        assertEquals("1U", initialsFor("1+1 Ukraine"))
    }

    @Test
    fun `a separator word gives no initial`() {
        assertEquals("U1", initialsFor("UA | 1+1"))
        assertEquals("NH", initialsFor("News \u2014 HD"))
    }

    @Test
    fun `a bracket or quote opening a word gives the letter after it`() {
        assertEquals("UD", initialsFor("(UA) Discovery"))
        assertEquals("\u0406H", initialsFor("\u00ab\u0406\u043d\u0442\u0435\u0440\u00bb HD"))
    }

    /** A flag is two code points outside the BMP; the old char scan put half of one on the tile. */
    @Test
    fun `an emoji ahead of the name gives nothing and is never cut in half`() {
        assertEquals("1U", initialsFor("\uD83C\uDDFA\uD83C\uDDE6 1+1 Ukraine"))
        assertEquals("FO", initialsFor("\u26BD Football One"))
    }

    @Test
    fun `a letter outside the BMP is kept whole`() {
        assertEquals("\uD835\uDC00B", initialsFor("\uD835\uDC00lpha Beta"))
    }

    @Test
    fun `a no-break space separates words`() {
        assertEquals("SH", initialsFor("Sport\u00A0HD"))
    }

    @Test
    fun `a name of nothing but symbols yields no initials`() {
        assertEquals("", initialsFor("\u2605 | \u2014"))
    }

    @Test
    fun `cyrillic initials are uppercased`() {
        assertEquals("НК", initialsFor("новий канал"))
    }

    /** The scan stops at two rather than splitting a long name in full and discarding the rest -
     * this pins that the early exit doesn't change the answer. */
    @Test
    fun `a long name yields the same two initials as a short one`() {
        assertEquals("AB", initialsFor("Alpha Beta Gamma Delta Epsilon Zeta Eta Theta"))
    }
}
