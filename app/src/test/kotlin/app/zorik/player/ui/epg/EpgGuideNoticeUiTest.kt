package app.zorik.player.ui.epg

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.R
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.testing.RequiresComposeTestManifest
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.ZorikTheme
import app.zorik.player.ui.tv.TvInputRegistry
import app.zorik.player.ui.tv.TvPresentation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the guide says, and offers, when it has no schedule to show for the channel. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w411dp-h891dp-xhdpi")
@Category(RequiresComposeTestManifest::class)
class EpgGuideNoticeUiTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val channel = M3uChannel("Channel", "https://unused.example.test", tvgId = "ch")
    private var refreshes = 0
    private var loading by mutableStateOf(false)

    @Test fun `a failed guide says so in a short title, explains under it, and retries from the card`() {
        show()
        rule.onNodeWithText(text(R.string.epg_guide_error_title)).assertIsDisplayed()
        rule.onNodeWithText(text(R.string.epg_guide_error_hint)).assertIsDisplayed()
        rule.onNodeWithText(text(R.string.epg_guide_error)).assertDoesNotExist()
        rule.onNodeWithText(text(R.string.common_retry)).assertIsDisplayed().performClick()
        assertEquals(1, refreshes)
        rule.onNodeWithText(text(R.string.epg_guide_loading)).assertIsDisplayed()
        rule.onNodeWithText(text(R.string.common_retry)).assertDoesNotExist()
    }

    @Test fun `on TV the focus goes to the next day arrow as the retry goes away`() {
        show(television = true)
        val retry = rule.onNodeWithText(text(R.string.common_retry))
        retry.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        retry.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.onNodeWithText(text(R.string.epg_guide_loading)).assertIsDisplayed()
        rule.onNodeWithContentDescription(text(R.string.epg_next_day)).assertIsFocused()
        assertEquals(1, refreshes)
    }

    private fun show(television: Boolean = false) {
        rule.setContent {
            ZorikTheme(AppTheme.CINEMA) {
                TvPresentation(television, remember { TvInputRegistry() }) {
                    CompositionLocalProvider(LocalEpgRefresh provides {
                        refreshes++
                        loading = true
                    }) {
                        EpgGuideSheet(channel, null, NOW, onDismiss = {}, isLoading = loading, hasError = !loading)
                    }
                }
            }
        }
    }

    private fun text(id: Int) = context.getString(id)

    private companion object {
        const val NOW = 1_767_261_600_000L
    }
}
