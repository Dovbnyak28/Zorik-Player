package app.zorik.player.ui.remote

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.R
import app.zorik.player.data.remote.RemoteEndpoint
import app.zorik.player.remote.TvRemoteState
import app.zorik.player.testing.RequiresComposeTestManifest
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.ZorikTheme
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w960dp-h540dp-xhdpi")
@Category(RequiresComposeTestManifest::class)
class TvPairingDialogTest {
    @get:Rule val rule = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun `no address yet reads as connecting, never as a null address`() {
        // The first frame after opening: start() has run, but its "starting" state has not been collected yet.
        rule.setContent { ZorikTheme(AppTheme.CINEMA) { TvPairingDialog(TvRemoteState(), {}, {}) } }
        rule.onNodeWithText(context.getString(R.string.remote_connecting)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.remote_tv_address, "null")).assertDoesNotExist()
    }

    @Test fun `a running receiver shows its address and code`() {
        val endpoint = RemoteEndpoint("192.168.1.20", PORT)
        rule.setContent {
            ZorikTheme(AppTheme.CINEMA) { TvPairingDialog(TvRemoteState(endpoint, CODE), {}, {}) }
        }
        rule.onNodeWithText(context.getString(R.string.remote_tv_address, endpoint.toString())).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.remote_tv_code, CODE)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.remote_connecting)).assertDoesNotExist()
    }

    private companion object {
        const val PORT = 4567
        const val CODE = "12345678"
    }
}
