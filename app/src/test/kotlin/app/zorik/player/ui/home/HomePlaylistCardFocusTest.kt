package app.zorik.player.ui.home

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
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
import app.zorik.player.epg.EpgUiState
import app.zorik.player.playlist.PlaylistUiState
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

/** The playlist card's controls on a remote: a press must never leave the D-pad without a focus. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w960dp-h540dp-land-xhdpi")
@Category(RequiresComposeTestManifest::class)
class HomePlaylistCardFocusTest {
    @get:Rule val rule = createComposeRule()

    private fun text(@StringRes id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun showExpandedCard(
        television: Boolean,
        playlist: MutableState<PlaylistUiState> = mutableStateOf(PlaylistUiState()),
        epg: MutableState<EpgUiState> = mutableStateOf(EpgUiState(nowMillis = 0L)),
        onRefresh: () -> Unit = {},
        onRetry: () -> Unit = {},
    ) {
        rule.setContent {
            ZorikTheme(AppTheme.CINEMA) {
                TvPresentation(television, remember { TvInputRegistry() }) {
                    HomePlaylistCard(
                        playlistState = playlist.value,
                        epgState = epg.value,
                        totalChannels = 3,
                        favoriteCount = 0,
                        onRefreshPlaylist = onRefresh,
                        onChangeSource = {},
                        onOpenEpgSettings = {},
                        onRetryEpg = onRetry,
                    )
                }
            }
        }
        rule.onNodeWithContentDescription(text(R.string.home_details)).performClick()
    }

    /** Retry disappears under the focus, and Compose's own fallback is the first focusable in the
     * card's column: Refresh, near the top, for a playlist with a URL - which is why it has one. */
    @Test fun `a guide retry hands the TV focus to the guide settings below it`() {
        val epg = mutableStateOf(EpgUiState(hasError = true, customUrl = "https://example/guide.xml", nowMillis = 0L))
        var retries = 0
        showExpandedCard(
            television = true,
            playlist = mutableStateOf(PlaylistUiState(sourceUrl = "https://example/list.m3u")),
            epg = epg,
            onRetry = {
                retries++
                epg.value = epg.value.copy(hasError = false, isLoading = true)
            },
        )
        val retry = rule.onNodeWithText(text(R.string.common_retry))
        retry.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        retry.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.onNodeWithText(text(R.string.home_epg_configure)).assertIsFocused()
        assertEquals(1, retries)
    }

    @Test fun `refresh keeps the TV focus through the load and ignores presses meanwhile`() {
        val playlist = mutableStateOf(PlaylistUiState(sourceUrl = "https://example/list.m3u"))
        var refreshes = 0
        showExpandedCard(television = true, playlist = playlist, onRefresh = {
            refreshes++
            playlist.value = playlist.value.copy(isLoading = true)
        })
        val refresh = rule.onNodeWithContentDescription(text(R.string.home_refresh_playlist))
        refresh.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        refresh.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        refresh.assertIsFocused().assertIsNotEnabled().performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(1, refreshes)
        playlist.value = playlist.value.copy(isLoading = false)
        refresh.assertIsFocused().assertIsEnabled().performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(2, refreshes)
    }

    @Test fun `on a phone refresh is simply disabled while the playlist loads`() {
        showExpandedCard(
            television = false,
            playlist = mutableStateOf(PlaylistUiState(sourceUrl = "https://example/list.m3u", isLoading = true)),
        )
        rule.onNodeWithContentDescription(text(R.string.home_refresh_playlist)).assertIsNotEnabled()
    }

    @Test fun `the details toggle keeps one name and reports whether it is open`() {
        showExpandedCard(television = false)
        val toggle = rule.onNodeWithContentDescription(text(R.string.home_details))
        toggle.assert(state(R.string.home_details_expanded))
        toggle.performClick()
        toggle.assert(state(R.string.home_details_collapsed))
    }

    private fun state(@StringRes id: Int) =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(id))
}
