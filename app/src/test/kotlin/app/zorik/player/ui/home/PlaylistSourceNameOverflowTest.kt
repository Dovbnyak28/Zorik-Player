package app.zorik.player.ui.home

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import app.zorik.player.playlist.PlaylistSource
import app.zorik.player.playlist.PlaylistSourceType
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

/**
 * A saved playlist's name is the user's own text and has no length limit. Cut at one line with the
 * default clip, a long one lost everything after the first words with nothing to say so - "My home
 * playlist with all" read as a complete name - and a bare host was cut mid-character. The home
 * card shows the same name on up to two lines with an ellipsis; the source list matches it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w320dp-h640dp-xhdpi")
@Category(RequiresComposeTestManifest::class)
class PlaylistSourceNameOverflowTest {
    @get:Rule val rule = createComposeRule()

    @Test fun `a name longer than the row shows two lines and ends with an ellipsis`() {
        val name = "My home playlist with every Ukrainian channel, the regional ones and the radio stations too"
        rule.setContent {
            ZorikTheme(AppTheme.CINEMA) {
                PlaylistSourceSheet(
                    listOf(PlaylistSource("long", PlaylistSourceType.URL, "https://example/long", name, 1)),
                    "long", {}, {}, {}, {},
                )
            }
        }
        val layout = layoutOf(name)
        assertEquals("lines shown for $name", MAX_NAME_LINES, layout.lineCount)
        assertTrue("the cut must be marked with an ellipsis", layout.isLineEllipsized(layout.lineCount - 1))
    }

    @Test fun `a name that fits is not ellipsized`() {
        rule.setContent {
            ZorikTheme(AppTheme.CINEMA) {
                PlaylistSourceSheet(
                    listOf(PlaylistSource("short", PlaylistSourceType.URL, "https://example/short", "Sport", 1)),
                    "short", {}, {}, {}, {},
                )
            }
        }
        val layout = layoutOf("Sport")
        assertEquals(1, layout.lineCount)
        assertTrue("Sport must not be ellipsized", !layout.isLineEllipsized(0))
    }

    private fun layoutOf(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        // Unmerged: the selectable row merges its texts, and the name's own layout is the one wanted.
        rule.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private companion object {
        const val MAX_NAME_LINES = 2
    }
}
