package app.zorik.player.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.zorik.player.favorites.FavoriteKey
import app.zorik.player.playlist.ChannelGroup
import app.zorik.player.playlist.GroupedChannels
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.playlist.PlaylistUiState
import app.zorik.player.playlist.groupDisplayKey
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

/**
 * The hidden-groups and locked-channels sheets are where a user undoes "Hide group" and "Lock
 * channel". Both laid their rows out in a plain Column inside the bottom sheet, which cannot grow
 * past the screen and does not scroll: the rows below the bottom edge were drawn off-screen and
 * could not be reached, so a group or channel there could be hidden or locked but never brought
 * back from here. A few rows are enough at a large font; ten are enough on a small phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w320dp-h640dp-xhdpi")
@Category(RequiresComposeTestManifest::class)
class AccessSheetScrollTest {
    @get:Rule val rule = createComposeRule()

    private val channels = List(ROWS) { M3uChannel("Channel $it", "http://example/$it", tvgId = "ch$it") }

    @Test fun `the last hidden group can be restored when the list is taller than the screen`() {
        val groups = List(ROWS) { GroupedChannels(ChannelGroup.Custom("Group $it"), channels.take(1)) }
        val restored = mutableListOf<String>()
        rule.setContent {
            ZorikTheme(AppTheme.CINEMA) {
                HiddenGroupsSheet(groups, onRestore = { restored += it }, onDismiss = {})
            }
        }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Group ${ROWS - 1}"))
        rule.onAllNodesWithText("Restore").onLast().performClick()
        assertEquals(listOf(groupDisplayKey(groups.last().group)), restored)
    }

    @Test fun `the last locked channel can be unlocked when the list is taller than the screen`() {
        val unlocked = mutableListOf<M3uChannel>()
        rule.setContent {
            ZorikTheme(AppTheme.CINEMA) {
                Column {
                    ParentalControlSection(
                        playlistState = PlaylistUiState(
                            groups = listOf(GroupedChannels(ChannelGroup.Ungrouped, channels)),
                        ),
                        lockedChannelKeys = channels.map(FavoriteKey::of).toSet(),
                        parentalControlPinSet = true,
                        onSetParentalControlPin = { true },
                        onResetParentalControl = {},
                        onUnlockChannel = { unlocked += it },
                        requireParentalControlUnlock = { it() },
                    )
                }
            }
        }
        rule.onNodeWithText("Locked channels ($ROWS)").performClick()
        // The sheet filters the playlist off the main thread before it lists anything.
        rule.waitUntil(LIST_TIMEOUT_MS) { rule.onAllNodesWithText("Unlock").fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Channel ${ROWS - 1}"))
        rule.onAllNodesWithText("Unlock").onLast().performClick()
        assertEquals(listOf(channels.last()), unlocked)
    }

    private companion object {
        const val ROWS = 20
        const val LIST_TIMEOUT_MS = 5_000L
    }
}
