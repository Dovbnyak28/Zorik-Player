package app.zorik.player.ui.epg

import android.app.Application
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.R
import app.zorik.player.epg.EpgChannel
import app.zorik.player.epg.EpgData
import app.zorik.player.epg.EpgIndex
import app.zorik.player.epg.EpgProgramme
import app.zorik.player.epg.EpgRetentionPolicy
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.testing.RequiresComposeTestManifest
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.ZorikTheme
import app.zorik.player.ui.tv.TvInputRegistry
import app.zorik.player.ui.tv.TvPresentation
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The day switcher offers exactly the days the guide keeps. Every earlier day and every later one
 * was dropped when the feed was read, so stepping onto one only ever said "no programmes".
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w411dp-h891dp-xhdpi")
@Category(RequiresComposeTestManifest::class)
class EpgGuideDayRangeTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var previousZone: TimeZone
    private val today = Instant.parse("2026-01-01T00:00:00Z")
    private val now = today.plus(10, ChronoUnit.HOURS).toEpochMilli()
    private val channel = M3uChannel("Channel", "https://unused.example.test", tvgId = "ch")
    private val data = EpgData(
        EpgIndex(listOf(EpgChannel("ch", listOf("Channel"), null))),
        mapOf("ch" to (0 until EpgRetentionPolicy.DAYS_KEPT).map { day ->
            val start = today.plus(day.toLong(), ChronoUnit.DAYS).plus(12, ChronoUnit.HOURS)
            EpgProgramme("ch", start.toEpochMilli(), start.plus(1, ChronoUnit.HOURS).toEpochMilli(), film(day))
        }),
    )

    @Before fun useUtc() {
        previousZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After fun restoreDeviceZone() { TimeZone.setDefault(previousZone) }

    @Test fun `today is the first day offered, because nothing earlier is kept`() {
        show()
        rule.onNodeWithText(film(0)).assertIsDisplayed()
        previous().assertIsNotEnabled()
        next().assertIsEnabled()
    }

    @Test fun `next stops on the last kept day and previous walks back to today`() {
        show()
        repeat(LAST_DAY) { day ->
            next().assertIsEnabled().performClick()
            rule.onNodeWithText(film(day + 1)).assertIsDisplayed()
        }
        next().assertIsNotEnabled()
        repeat(LAST_DAY) { previous().assertIsEnabled().performClick() }
        rule.onNodeWithText(film(0)).assertIsDisplayed()
        previous().assertIsNotEnabled()
    }

    @Test fun `on TV focus moves to the other arrow when the focused one switches off`() {
        show(television = true)
        next().performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        repeat(LAST_DAY) { next().assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) } }
        rule.onNodeWithText(film(LAST_DAY)).assertIsDisplayed()
        previous().assertIsFocused()

        repeat(LAST_DAY) { previous().assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) } }
        rule.onNodeWithText(film(0)).assertIsDisplayed()
        next().assertIsFocused()
    }

    @Test fun `on TV jumping back to today hands the focus to next, as the jump button goes away`() {
        show(television = true)
        next().performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        next().performKeyInput { pressKey(Key.DirectionCenter) }
        val jump = rule.onNodeWithText(context.getString(R.string.epg_jump_today))
        jump.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        jump.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.onNodeWithText(film(0)).assertIsDisplayed()
        next().assertIsFocused()
    }

    private fun show(television: Boolean = false) {
        rule.setContent {
            ZorikTheme(AppTheme.CINEMA) {
                TvPresentation(television, remember { TvInputRegistry() }) {
                    EpgGuideSheet(channel, data, now, onDismiss = {})
                }
            }
        }
    }

    private fun previous(): SemanticsNodeInteraction =
        rule.onNodeWithContentDescription(context.getString(R.string.epg_previous_day))

    private fun next(): SemanticsNodeInteraction =
        rule.onNodeWithContentDescription(context.getString(R.string.epg_next_day))

    private fun film(day: Int) = "Film on day $day"

    private companion object {
        const val LAST_DAY = EpgRetentionPolicy.DAYS_KEPT - 1
    }
}
