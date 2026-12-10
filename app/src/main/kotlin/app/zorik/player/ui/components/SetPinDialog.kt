package app.zorik.player.ui.components
import app.zorik.player.ui.theme.UaTheme

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import app.zorik.player.ui.tv.TvDialogInputRegistration
import app.zorik.player.ui.tv.tvFocus
import app.zorik.player.ui.tv.tvTextFieldNavigation
import app.zorik.player.R
import app.zorik.player.parentalcontrol.ParentalControlPinPolicy
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.AppThemePreviewParameter
import app.zorik.player.ui.theme.Caption
import app.zorik.player.ui.theme.ZorikTheme

/**
 * Creates or replaces the parental-control PIN - two fields (new + confirm) so a typo doesn't lock
 * the owner out with a PIN they didn't mean to type. [onSubmit] only ever fires with a 4-digit,
 * matching PIN; format/match failures show inline instead of calling it.
 */
@Composable
fun SetPinDialog(onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    // PIN material must never be serialized into the Activity saved-state Bundle.
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    val bothEntered = pin.length == ParentalControlPinPolicy.PIN_LENGTH &&
        confirmPin.length == ParentalControlPinPolicy.PIN_LENGTH
    val mismatch = bothEntered && pin != confirmPin
    val canSubmit = bothEntered && !mismatch && ParentalControlPinPolicy.isValidFormat(pin)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = UaTheme.palette.surface2,
        titleContentColor = UaTheme.palette.labelPrimary,
        textContentColor = UaTheme.palette.labelSecondary,
        title = { Text(stringResource(R.string.parental_control_set_pin_title)) },
        text = {
            TvDialogInputRegistration()
            Column {
                OutlinedTextField(
                    value = pin,
                    onValueChange = { typed -> ParentalControlPinPolicy.acceptInput(typed)?.let { pin = it } },
                    label = { Text(stringResource(R.string.parental_control_new_pin)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    colors = uaTextFieldColors(),
                    modifier = Modifier.fillMaxWidth().tvTextFieldNavigation(),
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { typed -> ParentalControlPinPolicy.acceptInput(typed)?.let { confirmPin = it } },
                    label = { Text(stringResource(R.string.parental_control_confirm_pin)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    colors = uaTextFieldColors(),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).tvTextFieldNavigation(),
                )
                if (mismatch) {
                    Text(
                        text = stringResource(R.string.parental_control_pin_mismatch),
                        color = UaTheme.palette.routeRed,
                        style = Caption,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(pin) },
                enabled = canSubmit,
                modifier = Modifier.tvFocus(enabled = canSubmit),
            ) {
                Text(stringResource(R.string.common_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.tvFocus()) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Preview(showBackground = true, backgroundColor = 0xFF0B0B12L)
@Composable
private fun SetPinDialogPreview(@PreviewParameter(AppThemePreviewParameter::class) theme: AppTheme) {
    ZorikTheme(theme) {
        SetPinDialog(onSubmit = {}, onDismiss = {})
    }
}
