package app.zorik.player.ui.components
import app.zorik.player.ui.theme.UaTheme

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import app.zorik.player.ui.tv.TvDialogInputRegistration
import app.zorik.player.ui.tv.tvFocus
import app.zorik.player.ui.tv.tvTextFieldNavigation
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
import app.zorik.player.R
import app.zorik.player.parentalcontrol.ParentalControlPinPolicy
import app.zorik.player.ui.theme.AppTheme
import app.zorik.player.ui.theme.AppThemePreviewParameter
import app.zorik.player.ui.theme.Caption
import app.zorik.player.ui.theme.ZorikTheme

/**
 * Prompts for the already-set parental-control PIN (see `app/ParentalControlController.verifyPin`)
 * - used both to unlock a locked channel for playback and to unlock Settings' own parental-control
 * management rows. [isError] shows an inline "incorrect PIN" message, but doesn't dismiss - the
 * caller decides success (dismiss + proceed) from [onSubmit]'s result.
 *
 * **The field empties on submit, not on [isError].** Clearing it used to be an effect keyed on
 * [isError], and the caller sets that flag to true on every wrong guess - so it changed on the
 * first one and on no other, leaving the second wrong guess's four digits sitting in the field.
 * That is a dead end rather than an annoyance: input is capped at
 * [ParentalControlPinPolicy.PIN_LENGTH], so with four characters still in it every further digit is
 * refused outright, Confirm stays enabled and keeps resubmitting the same wrong PIN, and nothing on
 * screen changes because the error text was already showing. Behind a mask that shows dots either
 * way, the only way out was to guess the field was not empty and backspace four times.
 *
 * Emptying it where the guess is taken is right for every attempt rather than for the first one,
 * and it needs no signal back from the caller at all. It also disables Confirm for the length of
 * the verification, which is no longer instant - PBKDF2 runs off the main thread - so the same
 * guess can no longer be submitted twice while the first is still being checked.
 */
@Composable
fun ParentalControlPinDialog(
    title: String,
    isError: Boolean,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    // A PIN is a secret, not restorable UI state. Keeping it in rememberSaveable would copy it
    // into the Activity saved-state Bundle on rotation/process recreation.
    var pin by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = UaTheme.palette.surface2,
        titleContentColor = UaTheme.palette.labelPrimary,
        textContentColor = UaTheme.palette.labelSecondary,
        title = { Text(title) },
        text = {
            TvDialogInputRegistration()
            Column {
                OutlinedTextField(
                    value = pin,
                    onValueChange = { typed -> ParentalControlPinPolicy.acceptInput(typed)?.let { pin = it } },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    colors = uaTextFieldColors(),
                    modifier = Modifier.fillMaxWidth().tvTextFieldNavigation(),
                )
                if (isError) {
                    Text(
                        text = stringResource(R.string.parental_control_pin_incorrect),
                        color = UaTheme.palette.routeRed,
                        style = Caption,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val guess = pin
                    pin = ""
                    onSubmit(guess)
                },
                enabled = ParentalControlPinPolicy.isValidFormat(pin),
                modifier = Modifier.tvFocus(enabled = ParentalControlPinPolicy.isValidFormat(pin)),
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
private fun ParentalControlPinDialogPreview(@PreviewParameter(AppThemePreviewParameter::class) theme: AppTheme) {
    ZorikTheme(theme) {
        ParentalControlPinDialog(
            title = stringResource(R.string.parental_control_enter_pin),
            isError = true,
            onSubmit = {},
            onDismiss = {},
        )
    }
}
