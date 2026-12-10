package app.zorik.player.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * The plates channel logos sit on (ui/components/ChannelIcon.kt; icons/LogoPlatePolicy.kt picks
 * one per logo). The same on every theme: a plate is there to contrast with the logo its provider
 * drew, not with the card around it. Off-white rather than white, so a grid of plates does not glare
 * on the dark themes; the dark plate is a near-black ink for logos drawn in white.
 */
internal object ChannelLogoPlateColors {
    val light: Color = Color(0xFFF2F4F8)
    val dark: Color = Color(0xFF161C28)
}
