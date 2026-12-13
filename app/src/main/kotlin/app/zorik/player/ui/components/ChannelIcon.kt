package app.zorik.player.ui.components
import app.zorik.player.ui.theme.UaTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import app.zorik.player.core.concurrent.AppDispatchers
import app.zorik.player.icons.LogoPlate
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.AppIcons
import app.zorik.player.ui.theme.AppThemePreviewParameter
import app.zorik.player.ui.theme.Caption
import app.zorik.player.ui.theme.ChannelAvatarColors
import app.zorik.player.ui.theme.ChannelLogoPlateColors
import app.zorik.player.ui.theme.ChannelLogoRadius
import app.zorik.player.ui.theme.ChannelLogoSize
import app.zorik.player.ui.theme.ZorikTheme
import app.zorik.player.ui.theme.raisedSurface
import java.io.File
import kotlinx.coroutines.withContext

private const val MAX_INITIALS = 2

/** The longest number kept whole as one initial; a longer one is a year or a code, not a channel
 * number, and gives its first digit as before. */
private const val MAX_NUMBER_DIGITS = 3

/** Two initials fill the tile at [INITIALS_SCALE]. A number makes them longer - "S10", "C100" - and
 * these draw them smaller, so a wide letter still clears the edge of a 32dp tile. */
private const val THREE_INITIALS_FACTOR = 0.85f
private const val FOUR_INITIALS_FACTOR = 0.72f

/** Initials at about a third of the tile: legible on a 40dp row icon, bold on a 96dp card. */
private const val INITIALS_SCALE = 0.34f

/** Margin between a logo and the edge of its plate, as a share of the tile. */
private const val PLATE_INSET = 0.1f

/** Smallest corner a logo that fills its plate is rounded to, on the largest tiles. */
private val MIN_LOGO_RADIUS = 2.dp

/**
 * A channel's resolved logo on its plate, falling back to its initials in a plain box while
 * resolving, if none is available, or if Coil fails to decode the file [resolveIcon] returned - a
 * file IconDiskCache already accepted as *a* recognized format (see ImageFormatDetector) can still
 * fail to decode (e.g. a malformed SVG, or a format accepted there but unsupported by the installed
 * decoders), and an empty square must never be a possible rendered state.
 *
 * The plate is light, or dark for a logo drawn in white (see LogoPlatePolicy), so a provider's logo
 * stays visible whatever background it was drawn for.
 */
@Composable
fun ChannelIcon(
    channel: M3uChannel,
    resolveIcon: suspend (M3uChannel) -> File?,
    modifier: Modifier = Modifier,
    size: Dp = ChannelLogoSize,
    // Included in produceState's key so a caller can force a re-resolve once new information that
    // could change the result becomes available (user pack edits or completed downloads).
    refreshKey: Any? = null,
) {
    if (channel.localVideo != null) {
        Box(modifier.size(size).raisedSurface(RoundedCornerShape(ChannelLogoRadius), UaTheme.palette.surface2),
            contentAlignment = Alignment.Center) {
            Icon(AppIcons.Play, null, tint = UaTheme.palette.azure, modifier = Modifier.size(size / 2))
        }
        return
    }
    // produceState restarts work for new keys but retains its previous value. Own the file,
    // decode error and painter by the same generation so none can leak into a different channel
    // or prevent a repaired file at the same path from being decoded after an explicit refresh.
    key(channel, refreshKey) {
        ChannelIconContent(channel, resolveIcon, modifier, size)
    }
}

@Composable
private fun ChannelIconContent(
    channel: M3uChannel,
    resolveIcon: suspend (M3uChannel) -> File?,
    modifier: Modifier,
    size: Dp,
) {
    // The outer key owns both the channel and selected-pack revision. The plate is chosen before the
    // logo is shown, so a white logo never flashes on the light plate first.
    val logo by produceState<PlatedLogo?>(initialValue = null) {
        val file = resolveIcon(channel) ?: return@produceState
        value = PlatedLogo(file, withContext(AppDispatchers.io) { logoPlateFor(file) })
    }
    var isDecodeError by remember(logo) { mutableStateOf(false) }
    val shown = logo

    if (shown != null && !isDecodeError) {
        // A logo that fills the plate (a picture with its own background) gets corners concentric
        // with the plate's; transparent corners of an ordinary logo are unaffected.
        val logoRadius = (ChannelLogoRadius - size * PLATE_INSET).coerceAtLeast(MIN_LOGO_RADIUS)
        Box(
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(ChannelLogoRadius))
                .background(plateColour(shown.plate))
                .padding(size * PLATE_INSET),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = shown.file,
                contentDescription = null,
                onState = { state -> isDecodeError = state is AsyncImagePainter.State.Error },
                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(logoRadius)),
            )
        }
    } else {
        // A coloured tile, stable per channel name, so logo-less playlists still scan by colour.
        // Initials are sized from the tile, not the font scale, so they never outgrow it.
        val initials = initialsFor(channel.displayName)
        val initialsSize = with(LocalDensity.current) { (size * initialsScale(initials)).toSp() }
        Box(
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(ChannelLogoRadius))
                .background(ChannelAvatarColors.brushFor(channel.displayName)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials,
                style = Caption.copy(fontWeight = FontWeight.Bold, fontSize = initialsSize),
                color = ChannelAvatarColors.initials,
                maxLines = 1,
            )
        }
    }
}

/** A resolved logo file and the plate chosen for it, published together. */
private class PlatedLogo(val file: File, val plate: LogoPlate)

private fun plateColour(plate: LogoPlate) = when (plate) {
    LogoPlate.LIGHT -> ChannelLogoPlateColors.light
    LogoPlate.DARK -> ChannelLogoPlateColors.dark
}

/**
 * The first letter or digit of each of the first [MAX_INITIALS] words that have one, uppercased.
 * A word that starts with a number gives the whole number, up to [MAX_NUMBER_DIGITS] digits:
 * "Sport 1" and "Sport 10" were both "S1", and "Канал 24" was "К2".
 *
 * Punctuation and symbols are passed over: a separator word ("UA | 1+1") gives nothing rather than
 * a "|" on the tile, a bracket or quote opening a word ("(UA)", "«Інтер»") gives the letter after
 * it, and an emoji ahead of the name gives nothing. Read by code point, so neither an emoji nor a
 * letter outside the BMP is cut in half - half a surrogate pair drew as a broken glyph.
 *
 * Scans [name] once instead of the `trim().split(regex).mapNotNull{}.take(2).joinToString()` this
 * replaced: that ran a regex matcher and built four intermediate lists per call, and it is called
 * on every recomposition of every channel row falling back to initials - no icon resolved yet, or a
 * decode error - including the swipe-preview rail that recomposes live during playback. Stopping at
 * [MAX_INITIALS] also means a long name is no longer split in full just to discard all but two
 * pieces of it.
 */
fun initialsFor(name: String): String {
    val initials = StringBuilder(MAX_INITIALS)
    var taken = 0
    var atWordStart = true
    var index = 0
    // Having enough initials is a loop condition rather than a break: a long name stops being
    // scanned the moment the answer is complete.
    while (index < name.length && taken < MAX_INITIALS) {
        val codePoint = name.codePointAt(index)
        if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
            atWordStart = true
        } else if (atWordStart && Character.isLetterOrDigit(codePoint)) {
            val digits = if (Character.isDigit(codePoint)) leadingDigitCount(name, index) else 0
            if (digits in 2..MAX_NUMBER_DIGITS) {
                initials.append(name, index, index + digits)
                index += digits
                taken++
                atWordStart = false
                continue
            }
            initials.appendCodePoint(Character.toUpperCase(codePoint))
            taken++
            atWordStart = false
        }
        index += Character.charCount(codePoint)
    }
    return initials.toString()
}

/** Counted in code points: a letter outside the BMP is one character on the tile, not two. */
private fun initialsScale(initials: String): Float {
    val characters = initials.codePointCount(0, initials.length)
    return INITIALS_SCALE * when {
        characters <= MAX_INITIALS -> 1f
        characters == MAX_INITIALS + 1 -> THREE_INITIALS_FACTOR
        else -> FOUR_INITIALS_FACTOR
    }
}

/** How many digits run on from [start] in [name], stopping one past [MAX_NUMBER_DIGITS] - enough
 * to tell a number that fits from one that does not. */
private fun leadingDigitCount(name: String, start: Int): Int {
    var end = start
    while (end < name.length && end - start <= MAX_NUMBER_DIGITS && Character.isDigit(name[end])) end++
    return end - start
}

/** No file to resolve here, so this always renders the initials-fallback path - the file-found/
 * AsyncImage path needs a real decodable file on disk, which a static preview doesn't have. */
@Preview(showBackground = true, backgroundColor = 0xFF0B0B12L)
@Composable
private fun ChannelIconPreview(@PreviewParameter(AppThemePreviewParameter::class) theme: AppTheme) {
    ZorikTheme(theme) {
        ChannelIcon(
            channel = M3uChannel(displayName = "BBC News", streamUrl = "https://example.com/stream.m3u8"),
            resolveIcon = { null },
        )
    }
}
