package app.zorik.player.ui.platform

import android.os.Build
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager

/**
 * Stops Android 7-8.1 from focusing a text field nobody touched.
 *
 * Below API 28 `View.clearFocus()` does not just clear focus: it immediately asks the window's root
 * for it again (`clearFocusInternal` -> `rootViewRequestFocus`). Compose calls it whenever its focus
 * goes away - an explicit `clearFocus()`, or a focused field leaving the screen - and then answers
 * the request itself by focusing the first element that can take focus. In touch mode, which is how
 * a phone is used, only text fields can. So opening a Settings page after tapping the search field
 * focused that page's own field: the keyboard came up by itself and the page scrolled down to it.
 * Releasing the search field on purpose (see `GroupsOverview`) just handed the focus straight back.
 * From API 28 on, nothing is refocused in touch mode, so this does nothing there.
 *
 * Only the system's request is refused. It arrives with a direction of its own (Down or Next),
 * while a tap on a field and `FocusRequester.requestFocus()` arrive as [FocusDirection.Enter], and
 * moving between fields that are already inside (the keyboard's Next) never enters the group. With
 * a D-pad or a keyboard the system leaves touch mode before it asks, so focus works as before.
 *
 * Focus belongs to a window: apply this once around the main window's content, and once inside a
 * dialog or sheet that clears the focus of a field while it stays open.
 */
@Composable
internal fun Modifier.ignoreLegacyFocusReturn(sdkInt: Int = Build.VERSION.SDK_INT): Modifier {
    if (sdkInt >= Build.VERSION_CODES.P) return this
    val inputMode = LocalInputModeManager.current
    return focusProperties {
        onEnter = {
            if (inputMode.inputMode == InputMode.Touch && requestedFocusDirection != FocusDirection.Enter) {
                cancelFocusChange()
            }
        }
    }.focusGroup()
}
