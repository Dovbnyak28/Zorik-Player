package app.zorik.player.core.i18n

/**
 * Digits as the rest of the app reads them: ASCII `0`-`9`.
 *
 * A number field does not promise ASCII. With an Arabic, Persian, Bengali or Devanagari system
 * language the keyboard's number pad types that script's digits, and `Char.isDigit` accepts them,
 * because they are digits. What reads the field afterwards does not: a pairing code is matched
 * against `[0-9]{8}`, a remote address is parsed octet by octet in ASCII, and a PIN hashed in
 * Eastern Arabic digits never matches the same PIN pressed on a TV remote's number keys.
 *
 * [normalize] rewrites every decimal digit, in any script, to its ASCII counterpart and leaves
 * everything else alone, so a field can convert as the user types and everything after it only ever
 * sees ASCII. Other numerals (superscripts, fractions, Roman numerals) are not decimal digits and
 * stay as they are, for the field's own check to refuse.
 */
object AsciiDigits {

    /** [text] with every decimal digit in the Basic Multilingual Plane written as ASCII. */
    fun normalize(text: String): String =
        if (text.none(::isNonAsciiDecimalDigit)) {
            text
        } else {
            buildString(text.length) {
                for (char in text) {
                    append(if (isNonAsciiDecimalDigit(char)) '0' + Character.digit(char, RADIX) else char)
                }
            }
        }

    /** Only `0`-`9`: what [normalize] produces, and all a field that wants digits should keep. */
    fun isAsciiDigit(char: Char): Boolean = char in '0'..'9'

    private fun isNonAsciiDecimalDigit(char: Char): Boolean =
        !isAsciiDigit(char) && Character.getType(char) == Character.DECIMAL_DIGIT_NUMBER.toInt()

    private const val RADIX = 10
}
