package app.zorik.player.ui.platform

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.Dialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.zorik.player.testsupport.TouchModeRule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * [ignoreLegacyFocusReturn] against the real platform, which is the only place the bug exists: below
 * API 28 the system answers a cleared focus by asking for it back. On newer releases these tests
 * pin that nothing changed.
 */
@RunWith(AndroidJUnit4::class)
class LegacyFocusReturnInstrumentedTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(TouchModeRule()).around(rule)

    /** Leaving a screen whose search field has focus: the next screen's field must not take it. */
    @Test
    fun aFieldNobodyTouchedStaysUnfocusedWhenTheFocusedOneGoesAway() {
        val nextScreen = mutableStateOf(false)
        rule.setContent {
            Column(Modifier.ignoreLegacyFocusReturn()) {
                Text("row", Modifier.clickable { })
                if (nextScreen.value) {
                    TextField("", {}, Modifier.testTag("untouched"))
                } else {
                    TextField("", {}, Modifier.testTag("search"))
                }
            }
        }
        rule.onNodeWithTag("search").performClick().assertIsFocused()

        rule.runOnIdle { nextScreen.value = true }

        rule.onNodeWithTag("untouched").assertIsNotFocused()
    }

    /** A dialog or sheet is a window of its own, with its own focus. */
    @Test
    fun aFieldClearedInsideADialogStaysCleared() {
        lateinit var focus: FocusManager
        rule.setContent {
            Dialog(onDismissRequest = {}) {
                focus = LocalFocusManager.current
                Column(Modifier.ignoreLegacyFocusReturn()) {
                    TextField("", {}, Modifier.testTag("field"))
                }
            }
        }
        rule.onNodeWithTag("field").performClick().assertIsFocused()

        rule.runOnIdle { focus.clearFocus() }

        rule.onNodeWithTag("field").assertIsNotFocused()
    }

    /** Only the system's own request is refused: a tap and the app's request still work, even
     * right after one was refused. */
    @Test
    fun aTapAndAnExplicitRequestStillFocusAField() {
        val requester = FocusRequester()
        lateinit var focus: FocusManager
        rule.setContent {
            focus = LocalFocusManager.current
            Column(Modifier.ignoreLegacyFocusReturn()) {
                TextField("", {}, Modifier.testTag("first"))
                TextField("", {}, Modifier.testTag("second").focusRequester(requester))
            }
        }
        rule.onNodeWithTag("first").performClick().assertIsFocused()
        rule.runOnIdle { focus.clearFocus() }

        rule.runOnIdle { requester.requestFocus() }
        rule.onNodeWithTag("second").assertIsFocused()
        rule.runOnIdle { focus.clearFocus() }

        rule.onNodeWithTag("first").performClick().assertIsFocused()
    }

    /** Filling in a form with the keyboard's Next key, as in the Xtream sign-in. */
    @Test
    fun theKeyboardsNextKeyStillMovesToTheNextField() {
        rule.setContent {
            Column(Modifier.ignoreLegacyFocusReturn()) {
                TextField(
                    "", {}, Modifier.testTag("first"),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                TextField("", {}, Modifier.testTag("second"))
            }
        }
        rule.onNodeWithTag("first").performClick().assertIsFocused()

        rule.onNodeWithTag("first").performImeAction()

        rule.onNodeWithTag("second").assertIsFocused()
    }
}
