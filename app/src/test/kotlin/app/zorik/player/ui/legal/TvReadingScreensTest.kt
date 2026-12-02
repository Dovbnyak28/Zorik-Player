package app.zorik.player.ui.legal

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.R
import app.zorik.player.testing.RequiresComposeTestManifest
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.ZorikTheme
import app.zorik.player.ui.tv.TvInputRegistry
import app.zorik.player.ui.tv.TvPresentation
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Long text pages read with a remote. A list scrolls only to bring a focused item into view, and
 * nothing on these pages can be clicked, so every entry needs a focus stop of its own. Without one,
 * Down jumps from Back straight past the list and the rest of the page cannot be read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w960dp-h540dp-television-xhdpi")
@Category(RequiresComposeTestManifest::class)
class TvReadingScreensTest {
    @get:Rule
    val rule = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun theRemoteReachesTheLastHelpEntry() {
        show { HelpScreen(onBackClick = {}, onBuildDiagnosticsReport = { "" }) }

        pressDownFromBack(times = HELP_ENTRIES)

        rule.onNodeWithText(context.getString(R.string.help_q8_title)).assertIsDisplayed()
    }

    @Test
    fun theRemoteReachesTheLastSectionOfTheTerms() {
        show { TermsScreen(onBackClick = {}) }

        pressDownFromBack(times = TERMS_SECTIONS)

        rule.onNodeWithText(context.getString(R.string.terms_s8_title)).assertIsDisplayed()
    }

    private fun pressDownFromBack(times: Int) {
        rule.onNodeWithContentDescription(context.getString(R.string.common_back)).requestFocus()
        repeat(times) { rule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) } }
    }

    private fun show(screen: @Composable () -> Unit) {
        rule.setContent {
            ZorikTheme(AppTheme.CINEMA) {
                TvPresentation(television = true, registry = remember { TvInputRegistry() }) { screen() }
            }
        }
    }

    private companion object {
        const val HELP_ENTRIES = 12
        const val TERMS_SECTIONS = 8
    }
}
