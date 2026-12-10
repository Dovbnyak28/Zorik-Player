package app.zorik.player.ui.components

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.R
import app.zorik.player.testing.RequiresComposeTestManifest
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.ZorikTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A number pad set to Arabic or Persian types that script's digits. The PIN dialogs keep them as
 * ASCII, so a PIN set on the phone's keyboard is the same PIN on a TV remote's number keys.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w320dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Category(RequiresComposeTestManifest::class)
class PinDigitsUiTest {

    @get:Rule val rule = createComposeRule()

    private val confirm get() = ApplicationProvider.getApplicationContext<Context>().getString(R.string.common_confirm)

    @Test
    fun `a new pin typed in arabic digits matches its ascii confirmation and is saved as ascii`() {
        var submitted: String? = null
        rule.setContent { ZorikTheme(AppTheme.CINEMA) { SetPinDialog(onSubmit = { submitted = it }, onDismiss = {}) } }

        val fields = rule.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("١٢٣٤")
        fields[1].performTextInput("1234")
        rule.onNodeWithText(confirm).performClick()

        rule.runOnIdle { assertEquals("1234", submitted) }
    }

    @Test
    fun `a pin entered in persian digits is submitted as ascii`() {
        var submitted: String? = null
        rule.setContent { PinDialog { submitted = it } }

        rule.onNode(hasSetTextAction()).performTextInput("۴۳۲۱")
        rule.onNodeWithText(confirm).performClick()

        rule.runOnIdle { assertEquals("4321", submitted) }
    }

    @Test
    fun `a letter or a fifth digit is not typed into a pin`() {
        var submitted: String? = null
        rule.setContent { PinDialog { submitted = it } }

        val field = rule.onNode(hasSetTextAction())
        field.performTextInput("12")
        field.performTextInput("a")
        field.performTextInput("34")
        field.performTextInput("5")
        rule.onNodeWithText(confirm).performClick()

        rule.runOnIdle { assertEquals("1234", submitted) }
    }

    @Composable
    private fun PinDialog(onSubmit: (String) -> Unit) {
        ZorikTheme(AppTheme.CINEMA) {
            ParentalControlPinDialog(title = "PIN", isError = false, onSubmit = onSubmit, onDismiss = {})
        }
    }
}
