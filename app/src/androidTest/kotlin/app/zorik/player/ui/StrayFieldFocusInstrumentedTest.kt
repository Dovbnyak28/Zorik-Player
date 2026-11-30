package app.zorik.player.ui

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.zorik.player.MainActivity
import app.zorik.player.R
import app.zorik.player.testsupport.FakeOriginServer
import app.zorik.player.testsupport.TouchModeRule
import app.zorik.player.testsupport.loadTestPlaylist
import app.zorik.player.testsupport.openChannelViaSearch
import app.zorik.player.testsupport.setAutoSkipDeadChannels
import app.zorik.player.testsupport.skipOnboarding
import app.zorik.player.testsupport.waitForChannelsLoaded
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * What the missing `ignoreLegacyFocusReturn` looked like to someone using the app on Android 7.
 *
 * Goes through the real Activity, so it also covers that the app's main window applies it.
 */
@RunWith(AndroidJUnit4::class)
class StrayFieldFocusInstrumentedTest {
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(TouchModeRule()).around(rule)

    /**
     * Tap the settings search, hide the keyboard, open "Appearance and language". The keyboard used
     * to come back by itself, with the page scrolled down to the icon-pack address field and the
     * theme row gone off the top.
     */
    @Test
    fun openingASettingsPageAfterSearchingLeavesThePagesOwnFieldAlone() {
        rule.activityRule.scenario.onActivity { skipOnboarding(it) }
        rule.onNodeWithContentDescription(label(R.string.nav_settings)).performClick()
        rule.onNodeWithTag(UiTestTags.SETTINGS_SEARCH).performClick().assertIsFocused()
        Espresso.closeSoftKeyboard()

        rule.onNodeWithText(label(R.string.settings_section_general)).performClick()

        rule.onNodeWithText(label(R.string.settings_theme_label)).assertIsDisplayed()
        rule.onAllNodes(hasSetTextAction() and isFocused()).assertCountEquals(0)
    }

    /**
     * Opening a search result releases the search field, so that the keyboard does not stay over
     * the video (see `GroupsOverview`). Asked of the input method rather than of the field: the
     * channel list is behind the player by now, and this is what brings the keyboard back.
     */
    @Test
    fun openingAChannelFromSearchLeavesNothingAcceptingText() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val previousAutoSkip = setAutoSkipDeadChannels(context, enabled = false)
        val server = FakeOriginServer.startWithChannels(channelCount = 3)
        try {
            rule.activityRule.scenario.onActivity { skipOnboarding(it); loadTestPlaylist(it, server) }
            rule.waitForChannelsLoaded(server)

            rule.openChannelViaSearch("Channel 1")

            rule.runOnIdle {
                val keyboard = rule.activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                assertFalse("a text field still has the keyboard's input", keyboard.isAcceptingText)
            }
        } finally {
            server.shutdown()
            setAutoSkipDeadChannels(context, previousAutoSkip)
        }
    }

    private fun label(resource: Int): String = rule.activity.getString(resource)
}
