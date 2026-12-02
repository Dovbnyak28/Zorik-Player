package app.zorik.player.ui.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.util.Rational
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.lang.ref.WeakReference
import app.zorik.player.core.concurrent.runCatchingNonFatal
import androidx.media3.common.VideoSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.zorik.player.log.AppLog
import app.zorik.player.player.BrightnessGestureStart
import app.zorik.player.ui.theme.AppIcons
import app.zorik.player.ui.theme.RadiusField
import app.zorik.player.ui.theme.UaTheme
import kotlin.math.roundToInt

private const val TAG = "PlayerGestureLayer"
private const val MIN_WINDOW_BRIGHTNESS = 0.01f

internal const val DEFAULT_BRIGHTNESS_LEVEL = 0.5f

internal enum class GestureIndicatorKind { BRIGHTNESS, VOLUME }

internal fun AudioManager?.currentVolumeFraction(): Float {
    return this?.let { manager ->
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        max.takeIf { it > 0 }?.let {
            manager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / it.toFloat()
        }
    } ?: DEFAULT_BRIGHTNESS_LEVEL
}

internal fun applyWindowBrightness(activity: Activity, level: Float) {
    val window = activity.window
    val params = window.attributes
    params.screenBrightness = level.coerceIn(MIN_WINDOW_BRIGHTNESS, 1f)
    window.attributes = params
}

/** Restores the window to following the system/auto brightness - undoes [applyWindowBrightness]. */
internal fun restoreWindowBrightness(activity: Activity) {
    val window = activity.window
    val params = window.attributes
    params.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    window.attributes = params
}

private const val MAX_SYSTEM_BRIGHTNESS = 255f

internal fun initialBrightnessLevel(activity: Activity): Float {
    val windowBrightness = activity.window.attributes.screenBrightness
    if (windowBrightness >= 0f) return BrightnessGestureStart.level(windowBrightness, null)
    val systemBrightness = try {
        Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / MAX_SYSTEM_BRIGHTNESS
    } catch (_: Settings.SettingNotFoundException) {
        null
    }
    return BrightnessGestureStart.level(windowBrightness, systemBrightness)
}

internal fun applyStreamVolume(audioManager: AudioManager, level: Float) = applyStreamVolume(
    max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
    level = level,
    setVolume = { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) },
)

/** Button presses follow the actual stream, including hardware/route changes and platform limits. */
internal fun stepStreamVolume(audioManager: AudioManager, increase: Boolean): Float {
    val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
    val target = (current + if (increase) 1 else -1).coerceIn(0, max)
    setStreamVolumeSafely(target) { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) }
    return audioManager.currentVolumeFraction()
}

/**
 * The volume drag, with the one call that can refuse handed in.
 *
 * `AudioManager.setStreamVolume` documents a `SecurityException` "if the volume change triggers a
 * Do Not Disturb change and the caller is not granted notification policy access". This app does
 * not hold `ACCESS_NOTIFICATION_POLICY` and has no business asking for it, so with Do Not Disturb
 * in its total-silence mode - where media is silenced too - a drag on the right-hand side of the
 * fullscreen player is a documented way to throw an unchecked exception straight out of a pointer
 * handler on the main thread. The gesture is discoverable and unlabelled, so the first thing a user
 * with Do Not Disturb on learns about it is the app closing mid-programme.
 *
 * Refused is not failed: Do Not Disturb is holding the volume where the user put it, and the right
 * answer is to leave it there. Steppers read the real value back after each request; a drag
 * retains sub-step travel until completion, then reads the platform value back too.
 *
 * Taking [setVolume] as a function rather than the manager is what makes the refusal testable at
 * all.
 */
internal fun applyStreamVolume(max: Int, level: Float, setVolume: (Int) -> Unit) {
    val target = (level * max).toInt().coerceIn(0, max)
    setStreamVolumeSafely(target, setVolume)
}

private fun setStreamVolumeSafely(target: Int, setVolume: (Int) -> Unit) {
    try {
        setVolume(target)
    } catch (e: SecurityException) {
        AppLog.w(TAG) { "Do Not Disturb refused the volume change: ${e.javaClass.simpleName}" }
    }
}

/** Thin vertical fill bar shown while dragging in the brightness/volume zones of the fullscreen
 * player - mirrors the system overlay's shape but stays inside the app's own design system. */
@Composable
internal fun GestureLevelIndicator(kind: GestureIndicatorKind, level: Float, modifier: Modifier = Modifier) {
    Column(
        // flat by design: deliberately mirrors the system volume/brightness overlay's minimal
        // look (see the KDoc above), not the app's own raised chrome.
        modifier = modifier
            .width(44.dp)
            .height(150.dp)
            .clip(RoundedCornerShape(RadiusField))
            .background(UaTheme.palette.surface2)
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (kind == GestureIndicatorKind.BRIGHTNESS) AppIcons.Brightness else AppIcons.Volume,
            contentDescription = null,
            tint = UaTheme.palette.azure,
            modifier = Modifier.size(18.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(RadiusField / 2))
                .background(UaTheme.palette.overlayHighlight),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(level.coerceIn(0f, 1f))
                    .align(Alignment.BottomCenter)
                    .clip(RoundedCornerShape(RadiusField / 2))
                    .background(UaTheme.palette.azure),
            )
        }
    }
}

internal object FullscreenController {
    fun apply(activity: Activity, enabled: Boolean) {
        val orientation = if (enabled) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (activity.requestedOrientation != orientation) activity.requestedOrientation = orientation
        val windowInsetsController = WindowCompat.getInsetsController(
            activity.window,
            activity.window.decorView,
        )
        if (enabled) {
            windowInsetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

internal object PipController {

    /** Denominator for a ratio that cannot be expressed exactly as the frame's own dimensions. */
    private const val RATIO_PRECISION = 1000

    /**
     * Android rejects a PiP aspect ratio outside roughly 1:2.39 .. 2.39:1, throwing
     * IllegalArgumentException out of `enterPictureInPictureMode` - so whatever the stream reports
     * has to be clamped rather than passed through, or a corrupt reported size crashes the app on
     * the PiP button.
     *
     * The bounds are integers pre-scaled by [RATIO_PRECISION] rather than a float `coerceIn`,
     * because the rounding has to land *inside* the range: clamping to 1/2.39 and then truncating
     * 418.4 gives 0.418, which is below the limit and throws at exactly the point this is meant to
     * protect. 2.39:1 becomes 2390/1000; 1:2.39 rounds up to 419/1000, just inside.
     */
    private const val MIN_SCALED_ASPECT = 419
    private const val MAX_SCALED_ASPECT = 2390
    private const val FALLBACK_ASPECT_WIDTH = 16
    private const val FALLBACK_ASPECT_HEIGHT = 9

    /** Used when the stream has not reported a size yet (nothing decoded, or an audio-only
     * channel). 16:9 is the right guess for "unknown TV channel"; it is wrong as a *constant*,
     * which is what it used to be. */
    private val FALLBACK_ASPECT = Rational(FALLBACK_ASPECT_WIDTH, FALLBACK_ASPECT_HEIGHT)

    /**
     * Display aspect ratio for [width] x [height] sample dimensions with pixel aspect
     * [pixelWidthHeightRatio].
     *
     * The pixel ratio is not a detail to skip on an IPTV app: broadcast SD is routinely anamorphic
     * (704x576 or 720x576 samples carrying a 4:3 or 16:9 *display* picture), so sample dimensions
     * alone would describe a shape the viewer never sees. media3 reports 1.0 for square pixels,
     * which is the common HD case and leaves the arithmetic untouched.
     */
    fun aspectRatioFor(width: Int, height: Int, pixelWidthHeightRatio: Float = 1f): Rational {
        val par = squarePixelsUnless(pixelWidthHeightRatio)
        val ratio = if (width > 0 && height > 0) width.toFloat() * par / height.toFloat() else Float.NaN
        if (!ratio.isFinite() || ratio <= 0f) return FALLBACK_ASPECT
        val scaled = (ratio * RATIO_PRECISION).roundToInt()
        // Kept exact for the overwhelmingly common square-pixel, in-range case (1920x1080 stays
        // 1920:1080) so the window matches the decoded frame to the pixel.
        return if (par == 1f && scaled in MIN_SCALED_ASPECT..MAX_SCALED_ASPECT) {
            Rational(width, height)
        } else {
            Rational(scaled.coerceIn(MIN_SCALED_ASPECT, MAX_SCALED_ASPECT), RATIO_PRECISION)
        }
    }

    /** media3 reports 0, NaN or infinity for pixel aspect on some streams; all of those mean "no
     * information", which is square pixels, not a ratio to propagate into the arithmetic. */
    private fun squarePixelsUnless(pixelWidthHeightRatio: Float): Float =
        if (pixelWidthHeightRatio.isFinite() && pixelWidthHeightRatio > 0f) pixelWidthHeightRatio else 1f

    /**
     * [sourceRectHint] is the on-screen rectangle the video currently occupies, in window
     * coordinates. Without it the system cross-fades into the PiP window; with it, it scales the
     * actual video out of where it already was.
     */
    fun enter(activity: Activity, videoSize: VideoSize, sourceRectHint: Rect?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        activity.enterPictureInPictureMode(buildParams(videoSize, sourceRectHint))
    }

    /**
     * Keeps the activity's PiP params current *before* anyone asks to enter, which is what
     * `setAutoEnterEnabled` needs: from API 31 the system enters PiP by itself when the user
     * gestures home, using whatever params were last set. Set only while video is actually playing
     * - auto-entering PiP for a paused or errored channel would put an empty window on screen.
     */
    fun syncParams(
        activity: Activity,
        videoSize: VideoSize,
        sourceRectHint: Rect?,
        autoEnter: Boolean,
        legacyApi: Boolean = isLegacyPipApi(),
    ) {
        if (legacyApi) {
            legacyAutoEnter = if (autoEnter) {
                LegacyAutoEnter(WeakReference(activity), videoSize, sourceRectHint?.let(::Rect))
            } else {
                null
            }
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatchingNonFatal {
            activity.setPictureInPictureParams(buildParams(videoSize, sourceRectHint, autoEnter))
        }
    }

    /** Auto-enter belongs to the expanded video surface, not to the surviving Activity. */
    fun disableAutoEnter(activity: Activity, legacyApi: Boolean = isLegacyPipApi()) {
        if (legacyApi) {
            if (legacyAutoEnter?.activity?.get() === activity) legacyAutoEnter = null
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatchingNonFatal {
            activity.setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(false).build())
        }
    }

    /**
     * The API 26-30 stand-in for `setAutoEnterEnabled`, called from the activity's
     * `onUserLeaveHint`. Those releases have picture-in-picture but no auto-enter, so without this
     * pressing Home during fullscreen playback just paused the video (seen on a Mi A2, Android 11).
     * It uses exactly what [syncParams] last recorded, so the rule is the same as on API 31+:
     * fullscreen, playing, not casting, no fatal error. Returns whether PiP was entered.
     */
    fun enterOnUserLeave(activity: Activity, legacyApi: Boolean = isLegacyPipApi()): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !legacyApi) return false
        val pending = legacyAutoEnter?.takeIf { it.activity.get() === activity }
        return pending != null && runCatchingNonFatal {
            activity.enterPictureInPictureMode(buildParams(pending.videoSize, pending.sourceRectHint))
        }.getOrDefault(false)
    }

    /** API 26-30: picture-in-picture exists, `setAutoEnterEnabled` does not. A parameter on the
     * calls above (defaulting to this) so the legacy path is testable on the one Robolectric SDK. */
    private fun isLegacyPipApi(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Build.VERSION.SDK_INT < Build.VERSION_CODES.S

    /** What [syncParams] last asked for below API 31, held for [enterOnUserLeave]. The activity is
     * weak so a player torn down without [disableAutoEnter] cannot keep it alive. */
    private class LegacyAutoEnter(
        val activity: WeakReference<Activity>,
        val videoSize: VideoSize,
        val sourceRectHint: Rect?,
    )

    @Volatile
    private var legacyAutoEnter: LegacyAutoEnter? = null

    /** Both callers gate on the SDK level themselves, but lint cannot see through the call - and a
     * silent `@Suppress` here would also hide a genuinely unguarded future caller. */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildParams(
        videoSize: VideoSize,
        sourceRectHint: Rect?,
        autoEnter: Boolean = false,
    ): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(aspectRatioFor(videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio))
        sourceRectHint?.let(builder::setSourceRectHint)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAutoEnterEnabled(autoEnter)
        return builder.build()
    }
}
