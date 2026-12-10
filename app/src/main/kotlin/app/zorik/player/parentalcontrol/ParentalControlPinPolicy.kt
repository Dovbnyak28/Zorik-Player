package app.zorik.player.parentalcontrol

import app.zorik.player.core.i18n.AsciiDigits

/** Pure rules for the parental-control PIN, kept separate from [app.zorik.player.core.security.PinHasher]
 * so the format check (what a caller should even bother hashing) doesn't depend on any crypto API. */
object ParentalControlPinPolicy {

    /** Short enough to type on a TV remote's number pad - the same length convention as a phone's
     * SIM PIN or a TV's parental-control code. Public so the input dialogs (SetPinDialog etc.) can
     * cap typing at the same length instead of duplicating the number. */
    const val PIN_LENGTH = 4

    /** Exactly [PIN_LENGTH] ASCII digits. A PIN in another script's digits would be hashed as typed
     * and then never match the same PIN pressed on a TV remote, so it is not a PIN here - the input
     * dialogs pass what they receive through [acceptInput] first. */
    fun isValidFormat(pin: String): Boolean = pin.length == PIN_LENGTH && pin.all(AsciiDigits::isAsciiDigit)

    /** What a PIN field should hold after the user typed [raw]: its digits as ASCII (see
     * [AsciiDigits]), or null to keep the previous value when [raw] is too long or is not all
     * digits. */
    fun acceptInput(raw: String): String? =
        AsciiDigits.normalize(raw).takeIf { it.length <= PIN_LENGTH && it.all(AsciiDigits::isAsciiDigit) }
}
