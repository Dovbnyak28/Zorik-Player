package app.zorik.player.ui.platform

import android.os.Build
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.TextField
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.zorik.player.testing.RequiresComposeTestManifest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Which focus requests [ignoreLegacyFocusReturn] refuses.
 *
 * Robolectric runs one, recent, Android release here, so it does not ask for a cleared focus back
 * by itself. These tests make that request directly, the way old releases do (`View.requestFocus`
 * on the Compose view), and pass the release in. `LegacyFocusReturnInstrumentedTest` covers the
 * real thing on a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
@Category(RequiresComposeTestManifest::class)
class LegacyFocusReturnTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var view: View
    private lateinit var focus: FocusManager
    private lateinit var inputMode: InputModeManager
    private val requester = FocusRequester()

    private fun show(sdkInt: Int) {
        composeRule.setContent {
            view = LocalView.current
            focus = LocalFocusManager.current
            inputMode = LocalInputModeManager.current
            Column(Modifier.ignoreLegacyFocusReturn(sdkInt)) {
                TextField("", {}, Modifier.testTag("field").focusRequester(requester))
                TextField("", {}, Modifier.testTag("next"))
            }
        }
        composeRule.runOnIdle { assertEquals(InputMode.Touch, inputMode.inputMode) }
    }

    private fun systemAsksForFocus(direction: Int) = composeRule.runOnIdle {
        focus.clearFocus()
        view.requestFocus(direction)
    }

    /** The control: without the guard, the same request does focus the field. */
    @Test
    fun fromAndroid9TheModifierChangesNothing() {
        show(Build.VERSION_CODES.P)

        systemAsksForFocus(View.FOCUS_DOWN)

        composeRule.onNodeWithTag("field").assertIsFocused()
    }

    /** What `clearFocus()` sends on the old releases. */
    @Test
    fun theSystemAskingForFocusBackIsRefused() {
        show(Build.VERSION_CODES.N)

        systemAsksForFocus(View.FOCUS_DOWN)

        composeRule.onNodeWithTag("field").assertIsNotFocused()
    }

    /** What the old releases send when a window first appears. */
    @Test
    fun aNewWindowsInitialRequestIsRefused() {
        show(Build.VERSION_CODES.O_MR1)

        systemAsksForFocus(View.FOCUS_FORWARD)

        composeRule.onNodeWithTag("field").assertIsNotFocused()
    }

    @Test
    fun aTapStillFocusesTheField() {
        show(Build.VERSION_CODES.N)
        systemAsksForFocus(View.FOCUS_DOWN)

        composeRule.onNodeWithTag("field").performClick().assertIsFocused()
    }

    @Test
    fun theAppsOwnRequestStillFocusesTheField() {
        show(Build.VERSION_CODES.N)
        systemAsksForFocus(View.FOCUS_DOWN)

        composeRule.runOnIdle { requester.requestFocus() }

        composeRule.onNodeWithTag("field").assertIsFocused()
    }

    /** The keyboard's Next key: the move starts from a field that already has focus. */
    @Test
    fun movingOnToTheNextFieldStillWorks() {
        show(Build.VERSION_CODES.N)
        composeRule.onNodeWithTag("field").performClick().assertIsFocused()

        composeRule.runOnIdle { focus.moveFocus(FocusDirection.Next) }

        composeRule.onNodeWithTag("next").assertIsFocused()
    }

    /** A D-pad or keyboard user needs the system's request: it is how focus first appears. */
    @Test
    fun outsideTouchModeTheSystemsRequestIsHonoured() {
        show(Build.VERSION_CODES.N)
        composeRule.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        composeRule.runOnIdle { assertEquals(InputMode.Keyboard, inputMode.inputMode) }

        systemAsksForFocus(View.FOCUS_DOWN)

        composeRule.onNodeWithTag("field").assertIsFocused()
    }
}
