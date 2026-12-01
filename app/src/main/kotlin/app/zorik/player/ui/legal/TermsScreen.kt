package app.zorik.player.ui.legal
import app.zorik.player.ui.theme.UaTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import app.zorik.player.ui.tv.tvReadingFocus
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.zorik.player.R
import app.zorik.player.ui.components.PrimaryButton
import app.zorik.player.ui.components.SecondaryButton
import app.zorik.player.ui.theme.BodyText
import app.zorik.player.ui.theme.Caption
import app.zorik.player.ui.theme.GapM
import app.zorik.player.ui.theme.LargeTitle
import app.zorik.player.ui.theme.ScreenHPadding

/**
 * Renders the Terms of Use text. Used two ways:
 *  - as a mandatory first-launch gate ([onAccept]/[onDecline] both non-null, no back navigation -
 *    see [app.zorik.player.MainActivity]), or
 *  - as an ordinary reachable-any-time screen from Settings ([onBackClick] only).
 *
 * The full legal text also lives standalone at `legal/terms-of-use.html` (for hosting on a website
 * and linking from the Play Store listing); this composable is the in-app copy users actually agree
 * to, so the two need to be kept in sync by hand when either changes.
 */
@Composable
fun TermsScreen(
    modifier: Modifier = Modifier,
    onBackClick: (() -> Unit)? = null,
    onAccept: (() -> Unit)? = null,
    onDecline: (() -> Unit)? = null,
) {
    val sections = listOf(
        R.string.terms_s1_title to R.string.terms_s1_body,
        R.string.terms_s2_title to R.string.terms_s2_body,
        R.string.terms_s3_title to R.string.terms_s3_body,
        R.string.terms_s4_title to R.string.terms_s4_body,
        R.string.terms_s5_title to R.string.terms_s5_body,
        R.string.terms_s6_title to R.string.terms_s6_body,
        R.string.terms_s7_title to R.string.terms_s7_body,
        R.string.terms_s8_title to R.string.terms_s8_body,
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(UaTheme.palette.void)
            // safeDrawing, not statusBars alone. This screen is a full-bleed replacement for the
            // whole UI - no scaffold above it handles the bottom - and under edge-to-edge the
            // "Decline and exit" button ran under the navigation bar, which on a 3-button device
            // covers it outright. safeDrawing also picks up a landscape display cutout.
            .safeDrawingPadding(),
    ) {
        if (onBackClick != null) {
            ReadingPageHeader(title = stringResource(R.string.terms_title), onBackClick = onBackClick)
        } else {
            // First-launch gate: no back target to navigate to, so no back button - accepting or
            // declining (below) are the only two ways forward.
            Text(
                text = stringResource(R.string.terms_title),
                style = LargeTitle,
                color = UaTheme.palette.labelPrimary,
                modifier = Modifier.padding(top = 32.dp, start = ScreenHPadding, end = ScreenHPadding),
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = ScreenHPadding),
            verticalArrangement = Arrangement.spacedBy(GapM),
        ) {
            item(key = "terms-intro") {
                Text(
                    text = stringResource(R.string.terms_intro),
                    style = BodyText,
                    color = UaTheme.palette.labelSecondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            items(sections, key = { it.first }) { (titleRes, bodyRes) ->
                ReadingCard(title = stringResource(titleRes), body = stringResource(bodyRes))
            }
            item(key = "third-party-licenses") {
                Text(stringResource(R.string.legal_ffmpeg_notice), style = Caption,
                    color = UaTheme.palette.labelSecondary, modifier = Modifier.tvReadingFocus())
                ThirdPartyLicensesButton()
            }
            item(key = "terms-bottom-spacer") {
                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        if (onAccept != null && onDecline != null) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenHPadding, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.terms_gate_footer),
                    style = Caption,
                    color = UaTheme.palette.labelSecondary,
                )
                PrimaryButton(
                    text = stringResource(R.string.terms_accept_button),
                    onClick = onAccept,
                    modifier = Modifier.fillMaxWidth(),
                )
                SecondaryButton(
                    text = stringResource(R.string.terms_decline_button),
                    onClick = onDecline,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
