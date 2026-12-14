package app.zorik.player.ui.epg

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import app.zorik.player.epg.DayScheduleBuilder
import app.zorik.player.epg.EpgProgramme
import app.zorik.player.testing.RequiresComposeTestManifest
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.ZorikTheme
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The day's lineup as it is actually drawn, against feeds that are not tidy.
 *
 * This is the one screen in the app that renders raw XMLTV rows in a list, and a `LazyColumn` is
 * strict about its keys in a way nothing else here is: two items with the same key is not a
 * duplicate row, it is an `IllegalArgumentException` thrown out of composition. Nothing between the
 * feed and this list ever promised the keys would differ - [app.zorik.player.epg.XmlTvParser] keeps
 * every `<programme>` it is given, and `EpgRepository` only sorts them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "uk-w320dp-h480dp-xhdpi")
@Category(RequiresComposeTestManifest::class)
class ScheduleListTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val zone: ZoneId = ZoneOffset.UTC

    /** 2026-01-01T00:00:00Z, the same anchor `DayScheduleBuilderTest` uses. */
    private val dayStart = 1_767_225_600_000L
    private val hour = 60 * 60 * 1000L

    private fun programme(title: String, startMillis: Long, stopMillis: Long) =
        EpgProgramme(channelId = "ch", startMillis = startMillis, stopMillis = stopMillis, title = title)

    private fun render(programmes: List<EpgProgramme>, nowMillis: Long, progressNowMillis: Long? = nowMillis) {
        composeRule.setContent {
            ZorikTheme(AppTheme.CINEMA) {
                ScheduleList(
                    schedule = DayScheduleBuilder.build(programmes, nowMillis, zone),
                    nowMillis = nowMillis,
                    zoneId = zone,
                    progressNowMillis = progressNowMillis,
                )
            }
        }
    }

    @Test
    fun theDayIsDrawnInOrder() {
        render(
            listOf(
                programme("Ранкові новини", dayStart + hour, dayStart + 2 * hour),
                programme("Фільм", dayStart + 2 * hour, dayStart + 4 * hour),
                programme("Вечірні новини", dayStart + 5 * hour, dayStart + 6 * hour),
            ),
            nowMillis = dayStart + 3 * hour,
        )

        composeRule.onNodeWithText("Ранкові новини").assertIsDisplayed()
        composeRule.onNodeWithText("Фільм").assertIsDisplayed()
        composeRule.onNodeWithText("Вечірні новини").assertIsDisplayed()
    }

    /**
     * Two `<programme>` entries with the same start on the same channel.
     *
     * Aggregated feeds - the kind that merge several providers into one file, which is what the
     * playlists this app is pointed at tend to advertise - carry these routinely, and nothing
     * upstream of the guide sheet removes them. The list keyed its rows on `startMillis` alone, so
     * the second one collided with the first and opening the guide for that channel threw.
     */
    @Test
    fun aChannelListedTwiceAtTheSameTimeStillOpens() {
        render(
            listOf(
                programme("Той самий фільм", dayStart + 5 * hour, dayStart + 6 * hour),
                programme("Той самий фільм", dayStart + 5 * hour, dayStart + 6 * hour),
            ),
            nowMillis = dayStart + hour,
        )

        assertEquals(2, composeRule.onAllNodesWithText("Той самий фільм").fetchSemanticsNodes().size)
    }

    /** The same collision one bucket over: a duplicated programme that has already finished. */
    @Test
    fun aDuplicatedProgrammeInThePastStillOpens() {
        render(
            listOf(
                programme("Повтор", dayStart, dayStart + hour),
                programme("Повтор", dayStart, dayStart + hour),
            ),
            nowMillis = dayStart + 3 * hour,
        )

        assertEquals(2, composeRule.onAllNodesWithText("Повтор").fetchSemanticsNodes().size)
    }

    /**
     * And across buckets: the programme on air and one already finished sharing a start.
     *
     * Reachable from a feed that gives a repeat no stop time - [EpgProgramme] then falls back to the
     * start, which puts a zero-length row in the past at the exact instant a real programme begins.
     */
    @Test
    fun aFinishedProgrammeSharingTheCurrentOnesStartStillOpens() {
        render(
            listOf(
                programme("Анонс", dayStart + hour, dayStart + hour),
                programme("Концерт", dayStart + hour, dayStart + 4 * hour),
            ),
            nowMillis = dayStart + 2 * hour,
        )

        composeRule.onNodeWithText("Анонс").assertIsDisplayed()
        composeRule.onNodeWithText("Концерт").assertIsDisplayed()
    }

    private val progressBars = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    /** A feed without stop times: each listing runs until the next starts, as the player reads it. */
    @Test
    fun aFeedWithoutStopTimesShowsTheProgrammeOnAirWithItsRangeAndProgress() {
        val nowMillis = dayStart + 11 * hour + hour / 2
        render(
            listOf(10, 11, 12).map { programme("Show $it", dayStart + it * hour, dayStart + it * hour) },
            nowMillis,
            progressNowMillis = nowMillis,
        )

        composeRule.onNodeWithText("11:00 – 12:00").assertIsDisplayed()
        val progress = composeRule.onAllNodes(progressBars).fetchSemanticsNodes()
            .single().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0.5f, progress.current, 0.01f)
    }

    /** The feed's last stop-less listing is still on air, but how far through it is nobody knows. */
    @Test
    fun theLastStopLessProgrammeOnAirShowsNoProgressItCannotKnow() {
        val nowMillis = dayStart + 23 * hour
        render(
            listOf(programme("Evening", dayStart + 20 * hour, dayStart + 20 * hour),
                programme("Night", dayStart + 22 * hour, dayStart + 22 * hour)),
            nowMillis,
            progressNowMillis = nowMillis,
        )

        composeRule.onNodeWithText("Night").assertIsDisplayed()
        assertEquals(emptyList<ProgressBarRangeInfo>(),
            composeRule.onAllNodes(progressBars).fetchSemanticsNodes()
                .map { it.config[SemanticsProperties.ProgressBarRangeInfo] })
    }
}
