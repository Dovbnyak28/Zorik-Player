package app.zorik.player.core.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AsciiDigitsTest {

    @Test
    fun `ascii text is returned as it is`() {
        val text = "192.168.1.10:12345"
        assertSame(text, AsciiDigits.normalize(text))
    }

    @Test
    fun `eastern arabic digits become ascii`() {
        assertEquals("0123456789", AsciiDigits.normalize("٠١٢٣٤٥٦٧٨٩"))
    }

    @Test
    fun `persian digits become ascii`() {
        assertEquals("0123456789", AsciiDigits.normalize("۰۱۲۳۴۵۶۷۸۹"))
    }

    @Test
    fun `devanagari bengali and fullwidth digits become ascii`() {
        assertEquals("0123", AsciiDigits.normalize("०१२३"))
        assertEquals("4567", AsciiDigits.normalize("৪৫৬৭"))
        assertEquals("8901", AsciiDigits.normalize("８９０１"))
    }

    @Test
    fun `only the digits of an address change`() {
        assertEquals("192.168.1.10:12345", AsciiDigits.normalize("١٩٢.١٦٨.١.١٠:١٢٣٤٥"))
        assertEquals("Кухня 2", AsciiDigits.normalize("Кухня ٢"))
    }

    /** Superscripts, fractions and Roman numerals are numbers but not decimal digits. */
    @Test
    fun `other numerals are left for the field to refuse`() {
        assertEquals("²½Ⅻ", AsciiDigits.normalize("²½Ⅻ"))
    }

    @Test
    fun `only zero to nine are ascii digits`() {
        assertTrue(('0'..'9').all(AsciiDigits::isAsciiDigit))
        assertFalse(AsciiDigits.isAsciiDigit('٣'))
        assertFalse(AsciiDigits.isAsciiDigit('a'))
        assertFalse(AsciiDigits.isAsciiDigit('/'))
        assertFalse(AsciiDigits.isAsciiDigit(':'))
    }
}
