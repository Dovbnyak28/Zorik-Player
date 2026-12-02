package app.zorik.player

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.zorik.player.ui.player.PipController
import app.zorik.player.ui.theme.SystemBarAppearance
import app.zorik.player.ui.theme.UaTheme
import app.zorik.player.ui.theme.themeForScreen
import kotlinx.coroutines.launch
import app.zorik.player.remote.PhoneRemoteViewModel
import app.zorik.player.remote.TvRemoteReceiverViewModel
import app.zorik.player.remote.dispatchTvRemote
import app.zorik.player.ui.remote.RemoteControlHost
import app.zorik.player.ui.tv.TvPresentation
import app.zorik.player.ui.tv.TvInputRegistry
import app.zorik.player.ui.tv.isTelevision
import app.zorik.player.core.i18n.AppLanguage
import app.zorik.player.data.prefs.withAppLocale
import android.content.Intent
import app.zorik.player.media.LocalVideoOpenViewModel
import app.zorik.player.ui.language.LanguagePickerScreen
import app.zorik.player.ui.legal.TermsScreen

/** Key for the one entry in `ScaffoldZone`'s [rememberSaveableStateHolder] - see its `else`
 * branch. There is deliberately only ever one: the Help/Terms/AddPlaylist screens are transient and
 * keep nothing, so only the tab scaffold underneath them has state worth holding on to. */
internal const val ROOT_SCAFFOLD_STATE_KEY = "root-scaffold"

/**
 * A plain ComponentActivity crashes the Cast SDK's MediaRouteButton, so this must stay a
 * FragmentActivity even though the app itself doesn't otherwise use fragments.
 */
class MainActivity : FragmentActivity() {

    private val viewModel: AppViewModel by viewModels()
    private val phoneRemote: PhoneRemoteViewModel by viewModels()
    private val tvRemote: TvRemoteReceiverViewModel by viewModels()
    private val localVideo: LocalVideoOpenViewModel by viewModels()
    private val tvInputRegistry = TvInputRegistry()
    private var activeLanguage: AppLanguage? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withAppLocale())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openVideoIntent(intent)
    }

    private fun openVideoIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW || intent.data?.scheme != "content") return
        localVideo.open(checkNotNull(intent.data).toString(),
            persist = intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0)
    }

    override fun onStart() {
        super.onStart()
        viewModel.refreshPremiumAccess()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        // Opting in rather than waiting to be opted in. From targetSdk 35 the system forces
        // edge-to-edge and ignores android:statusBarColor/navigationBarColor outright, so on
        // Android 15+ this happens whether the app asks or not - and the difference between an app
        // that handles it and one that doesn't is content sliding under the system bars. Declaring
        // it here means the layout runs the same way on every API level, so a missing
        // windowInsetsPadding shows up on any test device instead of only on Android 15 hardware.
        // Both bars are transparent with no scrim: every screen is drawn on the app's own dark
        // background, and the chrome that meets the bars (RootTopBar, GlassTabBar, the mini player)
        // pads itself out of them and paints its own background behind them.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openVideoIntent(intent)

        val television = isTelevision()
        if (television) lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                tvRemote.commands.collect { event ->
                    tvRemote.consume(event) { command -> dispatchTvRemote(command, tvInputRegistry::dispatchToDialog) }
                }
            }
        }

        activeLanguage = viewModel.uiState.value.language

        setContent {
            // Only the routing/theme-gate fields of AppUiState are read at this top level - every
            // other flow (playlist, EPG, icons, cast, settings, favorites, ...) used to be collected
            // here too, which meant a change to *any* of them recomposed this entire tree, including
            // the player container and every dialog. They're now collected inside whichever zone
            // composable below actually consumes them (see ScaffoldZone/PlayerZone/BatteryHintZone),
            // so e.g. an icon-prefetch progress tick no longer has anything to do with the player.
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(uiState.language) {
                val previous = activeLanguage
                activeLanguage = uiState.language
                if (previous != null && previous != uiState.language) {
                    recreate()
                }
            }

            AppAppearanceTheme(viewModel, uiState.appTheme, television) {
                if (uiState.needsLanguagePicker || uiState.needsTermsAcceptance) {
                    SystemBarAppearance(UaTheme.palette.isDark)
                }
                TvPresentation(television, tvInputRegistry) {
                    RemoteControlHost(television, phoneRemote, tvRemote) {
                when {
                    uiState.needsLanguagePicker ->
                        LanguagePickerScreen(onLanguageConfirmed = viewModel::selectLanguage)

                    uiState.needsTermsAcceptance ->
                        TermsScreen(onAccept = viewModel::acceptTerms, onDecline = { finish() })

                    // No walkthrough gate here any more. The three static cards that used to sit
                    // between Terms and the app were a second explanation of what the guided tour
                    // explains by pointing at the real thing - and back to back they were four
                    // screens of reading before the first useful tap. The tour opens itself on
                    // first launch instead (see MainAppContent), over the app, where the buttons
                    // it describes actually are.
                    else -> MainAppContent(
                        viewModel = viewModel,
                        currentLanguage = uiState.language,
                        currentAppTheme = themeForScreen(uiState.appTheme, television),
                        onFinish = { finish() },
                    )
                }
                    }
                }
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // API 26-30 only (a no-op elsewhere): those releases have no setAutoEnterEnabled, so Home
        // during fullscreen playback enters picture-in-picture from here instead of pausing.
        PipController.enterOnUserLeave(this)
    }

    override fun onStop() {
        // Also covers language/Activity recreation; no listener or socket survives an invisible owner.
        phoneRemote.disconnect()
        tvRemote.stop()
        super.onStop()
    }
}
