package app.zorik.player.icons

import org.junit.Assert.assertEquals
import org.junit.Test

class LogoPlatePolicyTest {

    private val transparent = 0x00000000

    /** [artwork] pixels of [colour] over [padding] fully transparent ones. */
    private fun logo(colour: Int, artwork: Int = 40, padding: Int = 60): IntArray =
        IntArray(artwork) { colour } + IntArray(padding) { transparent }

    @Test
    fun `dark artwork on transparency gets the light plate`() {
        assertEquals(LogoPlate.LIGHT, LogoPlatePolicy.of(logo(0xFF1A2A6C.toInt())))
    }

    @Test
    fun `a white wordmark gets the dark plate`() {
        assertEquals(LogoPlate.DARK, LogoPlatePolicy.of(logo(0xFFFFFFFF.toInt())))
    }

    @Test
    fun `pale grey artwork counts as light`() {
        assertEquals(LogoPlate.DARK, LogoPlatePolicy.of(logo(0xFFD0D0D0.toInt())))
    }

    @Test
    fun `orange artwork stays on the light plate`() {
        assertEquals(LogoPlate.LIGHT, LogoPlatePolicy.of(logo(0xFFF58220.toInt())))
    }

    @Test
    fun `a bright yellow wordmark moves to the dark plate, where yellow reads`() {
        assertEquals(LogoPlate.DARK, LogoPlatePolicy.of(logo(0xFFFFD200.toInt())))
    }

    /** Grey 169 has luma 0.663, just over the bar; grey 168 has 0.659, just under it. */
    @Test
    fun `grey at the bar is light and one step darker is not`() {
        assertEquals(LogoPlate.DARK, LogoPlatePolicy.of(logo(0xFFA9A9A9.toInt())))
        assertEquals(LogoPlate.LIGHT, LogoPlatePolicy.of(logo(0xFFA8A8A8.toInt())))
    }

    @Test
    fun `an opaque white picture keeps the light plate`() {
        assertEquals(LogoPlate.LIGHT, LogoPlatePolicy.of(logo(0xFFFFFFFF.toInt(), artwork = 100, padding = 0)))
    }

    @Test
    fun `two percent padding is still a picture and five percent is a logo`() {
        assertEquals(LogoPlate.LIGHT, LogoPlatePolicy.of(logo(0xFFFFFFFF.toInt(), artwork = 98, padding = 2)))
        assertEquals(LogoPlate.DARK, LogoPlatePolicy.of(logo(0xFFFFFFFF.toInt(), artwork = 95, padding = 5)))
    }

    @Test
    fun `pixels under half opacity do not vote`() {
        val faintWhite = 0x64FFFFFF
        val faintBlack = 0x64000000
        val darkWithWhiteHaze = IntArray(40) { 0xFF1A2A6C.toInt() } + IntArray(40) { faintWhite } +
            IntArray(20) { transparent }
        val whiteWithBlackHaze = IntArray(40) { 0xFFFFFFFF.toInt() } + IntArray(40) { faintBlack } +
            IntArray(20) { transparent }
        assertEquals(LogoPlate.LIGHT, LogoPlatePolicy.of(darkWithWhiteHaze))
        assertEquals(LogoPlate.DARK, LogoPlatePolicy.of(whiteWithBlackHaze))
    }

    @Test
    fun `no artwork at all keeps the light plate`() {
        assertEquals(LogoPlate.LIGHT, LogoPlatePolicy.of(IntArray(0)))
        assertEquals(LogoPlate.LIGHT, LogoPlatePolicy.of(IntArray(100) { transparent }))
    }
}
