package app.zorik.player.ui.legal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.zorik.player.R
import app.zorik.player.ui.theme.AppIcons
import app.zorik.player.ui.theme.BodyText
import app.zorik.player.ui.theme.CardPadding
import app.zorik.player.ui.theme.CardTitle
import app.zorik.player.ui.theme.RadiusCard
import app.zorik.player.ui.theme.ScreenHPadding
import app.zorik.player.ui.theme.UaTheme
import app.zorik.player.ui.theme.raisedSurface
import app.zorik.player.ui.tv.tvReadingFocus

/** Back and the page's title, shared by the full-screen text pages (Help, Terms, Privacy). */
@Composable
internal fun ReadingPageHeader(title: String, onBackClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBackClick) {
            Icon(
                AppIcons.ArrowBack,
                contentDescription = stringResource(R.string.common_back),
                tint = UaTheme.palette.labelPrimary,
            )
        }
        Text(
            text = title,
            style = CardTitle,
            color = UaTheme.palette.labelPrimary,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/**
 * One titled block of a text page, meant for a lazy list.
 *
 * A focus stop on a television, where a list scrolls only to bring a focused item into view. Help
 * and Terms used to carry a copy of this card each, and only the Terms one had the focus stop, so
 * most of Help could not be reached with a remote.
 */
@Composable
internal fun ReadingCard(title: String, body: String) {
    Column(
        // Inside a LazyColumn item - shadow = false, see docs/DESIGN_SYSTEM.md "§D Depth".
        modifier = Modifier
            .fillMaxWidth()
            .tvReadingFocus()
            .raisedSurface(
                RoundedCornerShape(RadiusCard),
                UaTheme.palette.surface1,
                edgeColor = UaTheme.palette.hairline,
                shadow = false,
            )
            .padding(CardPadding),
    ) {
        Text(text = title, style = CardTitle, color = UaTheme.palette.labelPrimary)
        Text(
            text = body,
            style = BodyText,
            color = UaTheme.palette.labelSecondary,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
