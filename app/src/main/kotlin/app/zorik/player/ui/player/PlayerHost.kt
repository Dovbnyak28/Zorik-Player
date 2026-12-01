package app.zorik.player.ui.player

import android.content.Context
import android.os.Build
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import app.zorik.player.core.ui.findActivity
import app.zorik.player.ui.components.LocalOpeningInProgress
import app.zorik.player.ui.components.rememberOpening
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.zorik.player.ui.tv.LocalTvMode
import androidx.media3.common.util.UnstableApi
import app.zorik.player.epg.EpgUiState
import app.zorik.player.icons.IconPrefetchUiState
import app.zorik.player.player.PlayerViewModel
import app.zorik.player.player.PlayerRequest
import app.zorik.player.playlist.M3uChannel
import java.io.File

/** [isFavorite]/[onToggleFavorite] bundled since [PlayerHost] only ever threads them through
 * together to [PlayerScreen]/[MiniPlayerBar] - see block 2.4 in the consolidated fix plan. */
data class PlayerFavoriteActions(
    val isFavorite: (M3uChannel) -> Boolean,
    val onToggleFavorite: (M3uChannel) -> Unit,
)

/** [epgState]/[iconPrefetchState] are both supplementary enrichment data neither [PlayerScreen] nor
 * [MiniPlayerBar] treats separately - see [PlayerFavoriteActions]. */
data class PlayerEnrichmentState(
    val epgState: EpgUiState,
    val iconPrefetchState: IconPrefetchUiState,
)

/**
 * Hosts the player UI (fullscreen [PlayerScreen] or the small [MiniPlayerBar]) over a single,
 * Activity-scoped [PlayerViewModel].
 *
 * This used to wrap the player in its own nested single-destination NavHost purely to scope the
 * ViewModelStore. That was the OOM's root cause: every time this composable re-entered composition
 * (close-then-reopen, and each configuration change) it constructed a *new* NavController with a
 * *new* ViewModelStore, producing a second [PlayerViewModel] - and the second ExoPlayer it owns -
 * while the previous one was still being torn down. The logs showed two 90-second-buffer ExoPlayers
 * alive in one process at once, which is exactly enough to exhaust the heap.
 *
 * Now [viewModel] resolves against the host Activity's ViewModelStore (the owner `setContent`
 * installs, since there is no longer a NavHost above this call to shadow it). That store is stable
 * across close/reopen and configuration changes, so exactly one [PlayerViewModel]/ExoPlayer ever
 * exists (enforced defensively by [PlayerViewModel]'s liveInstances guard). [collapsed] just swaps
 * which child renders over that same instance; [PlayerViewModel.start] switches channel within it.
 */
@OptIn(markerClass = [UnstableApi::class])
@Composable
fun PlayerHost(
    request: PlayerRequest,
    collapsed: Boolean,
    onExit: () -> Unit,
    onTapCollapsed: () -> Unit,
    onCollapse: () -> Unit,
    resolveIcon: suspend (M3uChannel) -> File?,
    castArtworkUrl: (M3uChannel) -> String?,
    favoriteActions: PlayerFavoriteActions,
    enrichment: PlayerEnrichmentState,
    modifier: Modifier = Modifier,
    onOpacityChanged: (Boolean) -> Unit = {},
) {
    val (isFavorite, onToggleFavorite) = favoriteActions
    val (epgState, iconPrefetchState) = enrichment
    val channels = request.channels
    val startIndex = request.startIndex

    val viewModel: PlayerViewModel = viewModel()

    // castArtworkUrl is deliberately not a key: it is a bound reference on the Activity-scoped
    // AppViewModel, so a fresh instance each recomposition would carry identical behavior while
    // restarting playback. It reads EPG/settings state at call time, so the one captured here does
    // not go stale as the EPG loads.
    LaunchedEffect(request) {
        viewModel.start(channels, startIndex, castArtworkUrl, request)
    }

    // The Activity-scoped ViewModel outlives this composable, so its ExoPlayer would otherwise keep
    // holding decoders and buffers after the player is fully closed. Freeing playback resources when
    // PlayerHost leaves composition releases them without destroying the (reused) ViewModel. Guarded
    // against configuration changes: on rotation PlayerHost also leaves composition, but the
    // ViewModel is deliberately retained and playback must resume, so releasing there would be wrong.
    val context = LocalContext.current
    DisposableEffect(Unit) {
        onDispose {
            if (context.findActivity()?.isChangingConfigurations != true) {
                viewModel.releasePlayback()
            }
        }
    }

    // Registered here rather than in PlayerScreen because the mini bar is a player too: collapsing
    // to it and then pressing Home is the same stream from the same ExoPlayer, and an observer that
    // only existed on the full screen would miss it. This composable is the one that is mounted
    // whenever anything is playing at all.
    //
    // ON_STOP, not ON_PAUSE: a picture-in-picture window leaves the activity paused but visible,
    // and pausing the video the user is watching in it would be the opposite of the point. See
    // BackgroundPlaybackPolicy for what happens without this.
    //
    // A rotation also goes through ON_STOP, on its way to destroying and rebuilding the Activity -
    // the same reason releasePlayback() above is guarded. Without the same guard here, every
    // rotation would pause and then resume the stream, which on a live channel is a visible stall
    // rather than a no-op.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP ->
                    if (context.findActivity()?.isChangingConfigurations != true) {
                        viewModel.onEnterBackground(context.isInPictureInPicture())
                    }
                Lifecycle.Event.ON_START -> viewModel.onReturnToForeground()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Keep entrance state in the host: the expanded child leaves composition when collapsed,
    // so remembering the same key inside that branch would still replay on every expansion.
    // The video's SurfaceView cannot follow this layer; VideoSurface covers it until the layer is gone.
    val opening = rememberOpening(key = channels to startIndex, onOpacityChanged = onOpacityChanged)
    Box(modifier = modifier) {
        if (collapsed && !LocalTvMode.current) {
            val iconRefreshKey: Any = iconPrefetchState.refreshKey
            MiniPlayerBar(
                viewModel = viewModel,
                resolveIcon = resolveIcon,
                epgState = epgState,
                iconRefreshKey = iconRefreshKey,
                onTap = onTapCollapsed,
                onClose = onExit,
            )
        } else {
            CompositionLocalProvider(LocalOpeningInProgress provides opening.inProgress) {
                PlayerScreen(
                    viewModel = viewModel,
                    channels = channels,
                    onExit = if (LocalTvMode.current) onExit else onCollapse,
                    isFavorite = isFavorite,
                    onToggleFavorite = onToggleFavorite,
                    resolveIcon = resolveIcon,
                    epgState = epgState,
                    iconPrefetchState = iconPrefetchState,
                    modifier = opening.modifier,
                )
            }
        }
    }
}

/** Below API 26 there is no picture-in-picture to be in, and the property does not exist. */
private fun Context.isInPictureInPicture(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && findActivity()?.isInPictureInPictureMode == true
