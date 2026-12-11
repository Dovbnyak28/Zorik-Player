package app.zorik.player.ui.home

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.zorik.player.epg.EpgUiState
import app.zorik.player.playlist.PlaylistUiState
import app.zorik.player.testing.RequiresComposeTestManifest
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.ZorikTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w320dp-h891dp-xhdpi")
@Category(RequiresComposeTestManifest::class)
class HomePlaylistCardTest {
    @get:Rule val rule = createComposeRule()

    @Test fun sourceIsShownOnceAndGuideDetailsAreExplicitlyExpanded() {
        var configured = 0
        var changed = 0
        rule.setContent { ZorikTheme(AppTheme.DAYLIGHT) {
            HomePlaylistCard(PlaylistUiState(displayName = "My source"), EpgUiState(), 40_000, 3,
                {}, { changed++ }, { configured++ })
        } }
        rule.onAllNodesWithText("My source").assertCountEquals(1)
        rule.onNodeWithText("Guide not configured").assertDoesNotExist()
        rule.onNodeWithContentDescription("Playlist details").performClick()
        rule.onNodeWithText("Guide not configured").assertIsDisplayed()
        rule.onNodeWithText("Configure guide").performClick()
        assertEquals(1, configured)
        rule.onNodeWithContentDescription("Playlist details").performClick()
        rule.onNodeWithText("Configure guide").assertDoesNotExist()
        rule.onNodeWithContentDescription("Change playlist").performClick()
        assertEquals(1, changed)
    }

    /** "Restored from cache" sat right under the channel count, where it read as that counter's
     * caption, and Refresh was a bare icon on a row of its own above the counters. Now the note and
     * Refresh share a line below the counters, and the guide's two actions share one too. */
    @Test @Config(qualifiers = "en-w411dp-h891dp-xhdpi")
    fun cacheNoteSitsBesideRefreshBelowTheCountersAndGuideActionsShareALine() {
        rule.setContent { ZorikTheme(AppTheme.DAYLIGHT) {
            HomePlaylistCard(
                PlaylistUiState(
                    displayName = "My source",
                    sourceUrl = "https://example/list",
                    restoredFromCache = true,
                ),
                EpgUiState(hasError = true, customUrl = "https://example/guide.xml"), 40_000, 3, {}, {}, {},
            )
        } }
        rule.onNodeWithContentDescription("Playlist details").performClick()
        val counter = rule.onNodeWithText("Channels").getUnclippedBoundsInRoot()
        val note = rule.onNodeWithText("Restored from cache").getUnclippedBoundsInRoot()
        val refresh = rule.onNodeWithText("Refresh playlist").getUnclippedBoundsInRoot()
        assertTrue("refresh $refresh should be below the counters $counter", refresh.top >= counter.bottom)
        assertTrue(
            "note $note and refresh $refresh share a line",
            note.top < refresh.bottom && refresh.top < note.bottom,
        )
        assertTrue("note $note comes before refresh $refresh", note.right <= refresh.left)
        val retry = rule.onNodeWithText("Try again").getUnclippedBoundsInRoot()
        val configure = rule.onNodeWithText("Configure guide").getUnclippedBoundsInRoot()
        assertEquals(retry.top, configure.top)
        assertTrue("retry $retry comes before configure $configure", retry.right <= configure.left)
    }
}
