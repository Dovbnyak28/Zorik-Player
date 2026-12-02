package app.zorik.player.ui.channels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.zorik.player.ui.theme.BodyText
import app.zorik.player.ui.theme.UaTheme

/** One action in the long-press sheets: [ChannelActionsSheet] and [GroupActionsSheet]. */
@Composable
internal fun SheetActionRow(label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .padding(vertical = 14.dp),
    ) {
        Text(text = label, style = BodyText, color = UaTheme.palette.labelPrimary)
    }
}
