package app.zorik.player.ui.screenshot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.testing.RequiresComposeTestManifest
import app.zorik.player.ui.components.ChannelIcon
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.UaTheme
import app.zorik.player.ui.theme.ZorikTheme
import coil3.EventListener
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.BitmapFactoryDecoder
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Channel logos on their plates, next to the initials tile a channel without a logo keeps.
 *
 * Pins the rule a diff cannot show: dark, coloured and opaque logos sit on the light plate, a white
 * logo sits on the dark one, and the plate is the same on a dark theme (Cinema) and the light one
 * (Daylight). The logos are drawn here rather than taken from a playlist, so no channel's artwork
 * lives in the repository.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
@Category(RequiresComposeTestManifest::class)
@OptIn(DelicateCoilApi::class)
class ChannelLogoPlateScreenshotTest {

    @get:Rule val composeRule = createComposeRule()
    @get:Rule val files = TemporaryFolder()

    private val decoded = AtomicInteger()
    private lateinit var previousLoader: ImageLoader
    private lateinit var loader: ImageLoader

    @Before fun useHostDecoder() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        previousLoader = SingletonImageLoader.get(context)
        // Coil's legacy decoder runs on the host; hardware bitmaps need a device.
        // By default Coil calls the listener on a worker thread before it publishes the result to the
        // composition, so the screenshot could miss a logo already counted. On the main
        // thread both happen in one step.
        loader = ImageLoader.Builder(context).components { add(BitmapFactoryDecoder.Factory()) }
            .coroutineContext(Dispatchers.Main.immediate)
            .allowHardware(false).eventListener(object : EventListener() {
                override fun onSuccess(request: ImageRequest, result: SuccessResult) {
                    decoded.incrementAndGet()
                }
            }).build()
        SingletonImageLoader.setUnsafe(loader)
    }

    @After fun restoreLoader() {
        SingletonImageLoader.setUnsafe(previousLoader)
        loader.shutdown()
    }

    @Test
    fun logoPlates_cinema() {
        capture(AppTheme.CINEMA, "channel_logo_plates_cinema")
    }

    @Test
    fun logoPlates_daylight() {
        capture(AppTheme.DAYLIGHT, "channel_logo_plates_daylight")
    }

    private fun capture(theme: AppTheme, name: String) {
        val logos = mapOf(
            "Dark Wordmark" to wordmark("dark.png", NAVY),
            "White Wordmark" to wordmark("white.png", WHITE),
            "Orange Mark" to wordmark("orange.png", ORANGE),
            "Opaque Picture" to picture("picture.png"),
        )
        val channels = (logos.keys + "No Logo").mapIndexed { index, title ->
            M3uChannel(title, "http://example.test/$index")
        }
        composeRule.setContent {
            ZorikTheme(theme) {
                Row(
                    Modifier.background(UaTheme.palette.surface1).padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    channels.forEach { channel ->
                        ChannelIcon(channel, { logos[it.displayName] }, size = 64.dp)
                    }
                }
            }
        }
        composeRule.waitUntil(5_000) {
            composeRule.waitForIdle()
            decoded.get() == logos.size
        }
        composeRule.onRoot().captureRoboImage("src/test/screenshots/$name.png")
    }

    /** Three "letters" of [colour] on a transparent strip. */
    private fun wordmark(name: String, colour: Int): File = draw(name, width = 96, height = 40) { canvas ->
        val paint = Paint().apply { color = colour; isAntiAlias = true }
        canvas.drawRect(6f, 8f, 26f, 32f, paint)
        canvas.drawCircle(48f, 20f, 12f, paint)
        canvas.drawRect(70f, 8f, 90f, 32f, paint)
    }

    /** A square picture with its own background, like a channel that ships an app-icon logo. */
    private fun picture(name: String): File = draw(name, width = 64, height = 64) { canvas ->
        canvas.drawColor(RED)
        canvas.drawRect(12f, 26f, 52f, 38f, Paint().apply { color = WHITE })
    }

    private fun draw(name: String, width: Int, height: Int, paint: (Canvas) -> Unit): File {
        val file = files.newFile(name)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            paint(Canvas(bitmap))
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val NAVY = 0xFF1A2A6C.toInt()
        const val ORANGE = 0xFFF58220.toInt()
        const val RED = 0xFFD81E28.toInt()
    }
}
