package app.zorik.player.testsupport

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource

/**
 * Puts the device in touch mode - the state a phone is in while someone uses it.
 *
 * A CI run does not reliably start in it. The emulator runner sends a Menu key after boot, and on a
 * local API 24 emulator that key takes the device out of touch mode. Why a few CI runs behaved as
 * if it had not is unknown; the key may have arrived too early. Compose tests inject their touches
 * straight into the view, past the system, so they never put the device back into touch mode.
 * Focus works differently in the two states, which is how a real bug on Android 7-8.1 showed up
 * only as a rare failure of three unrelated tests (see `LegacyFocusReturn.kt`).
 *
 * Has to run before the Activity's window exists, so make it the outer rule:
 * `RuleChain.outerRule(TouchModeRule()).around(composeRule)`. The device stays in touch mode
 * afterwards.
 */
class TouchModeRule : ExternalResource() {
    override fun before() = InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
}
