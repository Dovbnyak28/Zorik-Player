package app.zorik.player.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import app.zorik.player.icons.LogoPlate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** Decodes real PNG files, as the disk cache hands them to ChannelIcon. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogoPlateFileTest {

    @get:Rule val files = TemporaryFolder()

    @Test
    fun `a white logo on transparency is put on the dark plate`() {
        assertEquals(LogoPlate.DARK, logoPlateFor(wordmark("white.png", WHITE)))
    }

    @Test
    fun `a dark logo on transparency is put on the light plate`() {
        assertEquals(LogoPlate.LIGHT, logoPlateFor(wordmark("navy.png", NAVY)))
    }

    @Test
    fun `a file that cannot be decoded gets the light plate`() {
        val broken = files.newFile("broken.png").apply { writeText("not an image") }
        assertEquals(LogoPlate.LIGHT, logoPlateFor(broken))
        assertEquals(LogoPlate.LIGHT, logoPlateFor(File(files.root, "missing.png")))
    }

    /** The disk cache names a file after its URL, so a refreshed logo arrives at the same path. */
    @Test
    fun `a logo rewritten at the same path is judged again`() {
        val file = wordmark("same.png", WHITE)
        assertEquals(LogoPlate.DARK, logoPlateFor(file))

        drawWordmark(file, NAVY)
        file.setLastModified(file.lastModified() + 2_000)
        assertEquals(LogoPlate.LIGHT, logoPlateFor(file))
    }

    private fun wordmark(name: String, colour: Int): File = files.newFile(name).also { drawWordmark(it, colour) }

    /** A bar of [colour] across the middle of a transparent 32px square, like a one-line wordmark. */
    private fun drawWordmark(file: File, colour: Int) {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).drawRect(4f, 10f, 28f, 22f, Paint().apply { color = colour })
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val NAVY = 0xFF1A2A6C.toInt()
    }
}
