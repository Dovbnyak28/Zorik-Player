package app.zorik.player.icons

/** The plate a channel logo is drawn on. */
enum class LogoPlate { LIGHT, DARK }

/**
 * Chooses the plate a channel logo sits on, from the logo's own pixels.
 *
 * A playlist logo is drawn for whatever background its author had in mind, and most are dark or
 * coloured artwork on transparency: on the app's dark cards they all but vanish. Every logo
 * therefore sits on a light plate - except light artwork (a white wordmark, a pale frame), which
 * would vanish on that plate instead and gets a dark one.
 *
 * **Which pixels count.** Only those at least half opaque; the rest is padding. An image with
 * almost no transparency always gets the light plate: there the plate is only a thin frame around a
 * picture that brings its own background.
 *
 * **What "light" means.** The mean Rec. 709 luma of the counted pixels, on their stored (gamma
 * encoded) values, at or above [LIGHT_ARTWORK_LUMA]. The bar sits well above the middle so that
 * orange, green or blue-and-yellow logos stay on the light plate with the rest; only artwork that
 * is mostly white, pale grey or bright yellow moves. Calibrated on the 43 logos of the public
 * iptv-org Ukrainian playlist on 2026-12-10: the three white ones scored 0.73 to 1.00, the brightest
 * coloured one 0.64.
 */
object LogoPlatePolicy {

    /** Below this the pixel is padding, not artwork. */
    const val MIN_ALPHA = 128

    /** Mean luma from which artwork counts as light. */
    const val LIGHT_ARTWORK_LUMA = 0.66f

    /** Share of padding below which the image is a picture with its own background. */
    const val MIN_TRANSPARENT_FRACTION = 0.03f

    fun of(pixels: IntArray): LogoPlate {
        var counted = 0
        var lumaSum = 0f
        for (pixel in pixels) {
            if (((pixel ushr ALPHA_SHIFT) and CHANNEL_MASK) >= MIN_ALPHA) {
                lumaSum += lumaOf(pixel)
                counted++
            }
        }
        val transparentFraction = if (pixels.isEmpty()) 0f else 1f - counted.toFloat() / pixels.size
        val lightArtwork = counted > 0 &&
            transparentFraction >= MIN_TRANSPARENT_FRACTION &&
            lumaSum / counted >= LIGHT_ARTWORK_LUMA
        return if (lightArtwork) LogoPlate.DARK else LogoPlate.LIGHT
    }

    private fun lumaOf(pixel: Int): Float {
        val red = (pixel shr RED_SHIFT) and CHANNEL_MASK
        val green = (pixel shr GREEN_SHIFT) and CHANNEL_MASK
        val blue = pixel and CHANNEL_MASK
        return (RED_WEIGHT * red + GREEN_WEIGHT * green + BLUE_WEIGHT * blue) / CHANNEL_MAX
    }

    // Rec. 709 luma weights.
    private const val RED_WEIGHT = 0.2126f
    private const val GREEN_WEIGHT = 0.7152f
    private const val BLUE_WEIGHT = 0.0722f

    // ARGB unpacking.
    private const val ALPHA_SHIFT = 24
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
    private const val CHANNEL_MASK = 0xFF
    private const val CHANNEL_MAX = 255f
}
