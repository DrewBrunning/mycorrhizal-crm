package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

/**
 * "Confirm it's you" before enabling biometric sign-in from Settings (maintainer spec): the
 * account password, plus a second-factor proof when [BiometricReauthPrompt.needsCode]: a TOTP or
 * recovery code, or (with [BiometricReauthPrompt.hasPasskey]) a passkey. The
 * server enforces the same re-authentication on the grant request; the post-login offer is the
 * only enrolment that skips it (it rides the server's single-use post-login window).
 *
 * What is typed lives in `remember`, never `rememberSaveable` (issue #4037): saved instance state
 * is held outside the app process, so neither secret goes there and both are empty after the
 * activity is recreated.
 */
@Composable
fun BiometricReauthDialog(
    prompt: BiometricReauthPrompt,
    isBusy: Boolean,
    onSubmit: (password: String, code: String) -> Unit,
    onCancel: () -> Unit,
    onSubmitWithPasskey: (password: String) -> Unit = {}
) {
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val ready = password.isNotEmpty() && (!prompt.needsCode || code.isNotBlank())

    AlertDialog(
        onDismissRequest = { if (!isBusy) onCancel() },
        title = { Text(stringResource(R.string.biometric_reauth_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    stringResource(
                        when {
                            !prompt.needsCode -> R.string.biometric_reauth_body
                            prompt.authenticatorApp -> R.string.biometric_reauth_body_code
                            else -> R.string.biometric_reauth_body_recovery
                        }
                    )
                )
                ThemedOutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.biometric_reauth_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth().testTag("biometric-reauth-password")
                )
                if (prompt.needsCode) {
                    ThemedOutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = {
                            Text(
                                stringResource(
                                    if (prompt.authenticatorApp) {
                                        R.string.biometric_reauth_code
                                    } else {
                                        R.string.login_two_factor_recovery_code_label
                                    }
                                )
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth().testTag("biometric-reauth-code")
                    )
                }
                if (prompt.hasPasskey) {
                    OutlinedButton(
                        onClick = { onSubmitWithPasskey(password) },
                        enabled = password.isNotEmpty() && !isBusy,
                        modifier = Modifier.fillMaxWidth().buttonFocusRing()
                    ) {
                        Text(stringResource(R.string.settings_two_factor_proof_use_passkey))
                    }
                }
                val failure = prompt.errorRes?.let { stringResource(it) }
                    ?: prompt.error?.localizedMessage()
                failure?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(password, code) },
                enabled = ready && !isBusy,
                modifier = Modifier.testTag("biometric-reauth-confirm").buttonFocusRing()
            ) {
                Text(stringResource(R.string.biometric_reauth_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, enabled = !isBusy, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.settings_cancel))
            }
        }
    )
}
