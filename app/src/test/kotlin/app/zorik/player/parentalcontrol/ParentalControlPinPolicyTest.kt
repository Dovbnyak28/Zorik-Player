package app.zorik.player.parentalcontrol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParentalControlPinPolicyTest {

    @Test
    fun `four digits is valid`() {
        assertTrue(ParentalControlPinPolicy.isValidFormat("1234"))
        assertTrue(ParentalControlPinPolicy.isValidFormat("0000"))
    }

    @Test
    fun `wrong length is invalid`() {
        assertFalse(ParentalControlPinPolicy.isValidFormat("123"))
        assertFalse(ParentalControlPinPolicy.isValidFormat("12345"))
        assertFalse(ParentalControlPinPolicy.isValidFormat(""))
    }

    @Test
    fun `non-digit characters are invalid`() {
        assertFalse(ParentalControlPinPolicy.isValidFormat("12a4"))
        assertFalse(ParentalControlPinPolicy.isValidFormat("12 4"))
        assertFalse(ParentalControlPinPolicy.isValidFormat("-123"))
    }

    /** Hashed as typed, such a PIN could never be entered again from a TV remote's number keys. */
    @Test
    fun `digits of another script are not a valid pin`() {
        assertFalse(ParentalControlPinPolicy.isValidFormat("١٢٣٤"))
        assertFalse(ParentalControlPinPolicy.isValidFormat("１２３４"))
    }

    @Test
    fun `input in any script is kept as ascii digits`() {
        assertEquals("1234", ParentalControlPinPolicy.acceptInput("١٢٣٤"))
        assertEquals("12", ParentalControlPinPolicy.acceptInput("۱۲"))
        assertEquals("0907", ParentalControlPinPolicy.acceptInput("0907"))
        assertEquals("", ParentalControlPinPolicy.acceptInput(""))
    }

    @Test
    fun `input that is too long or not all digits is refused`() {
        assertNull(ParentalControlPinPolicy.acceptInput("12345"))
        assertNull(ParentalControlPinPolicy.acceptInput("١٢٣٤٥"))
        assertNull(ParentalControlPinPolicy.acceptInput("12a"))
        assertNull(ParentalControlPinPolicy.acceptInput("1²"))
        assertNull(ParentalControlPinPolicy.acceptInput("1 2"))
    }
}
