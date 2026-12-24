package com.mycorrhizal.crm.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

/**
 * Issue #3898: Settings > Account > Delete account (web parity, ADR 0020). Confirms with the
 * current password and, when 2FA is enabled, a live code. If the account is the sole admin and
 * other users exist, the server's 409 candidates are listed and one must be promoted first; that
 * answer has already consumed the code, so the field is cleared for the next one. A successful
 * deletion clears the session through [SettingsEvent.LoggedOut]. Neither the arrow nor system
 * Back leaves while the request is in flight, because dropping the answer would drop the log-out.
 * It closes itself when the app has moved to another server profile.
 */
@Composable
fun DeleteAccountScreen(
    onBack: () -> Unit,
    onLoggedOut: () -> Unit,
    viewModel: DeleteAccountViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val currentOnLoggedOut = rememberUpdatedState(onLoggedOut)
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }

    LaunchedEffect(events) {
        when (events) {
            SettingsEvent.LoggedOut -> {
                viewModel.onEventShown()
                currentOnLoggedOut.value()
            }

            else -> Unit
        }
    }
    val currentOnBack = rememberUpdatedState(onBack)
    LaunchedEffect(state.accountChanged) {
        if (state.accountChanged) {
            password = ""
            code = ""
            currentOnBack.value()
        }
    }
    val codeFocus = remember { FocusRequester() }
    LaunchedEffect(state.codeResetKey) {
        if (state.codeResetKey > 0) {
            code = ""
            // After the 409, go to the field that now needs a new code, as web does.
            if (state.codeUsed && state.error == null) codeFocus.requestFocus()
        }
    }
    BackHandler(enabled = state.isDeleting) { }

    val editable = !state.isDeleting && !state.statusFailed && !state.accountChanged
    val canDelete = editable && !state.isLoading &&
        password.isNotEmpty() &&
        (!state.needsCode || code.trim().isNotEmpty()) &&
        (state.candidates.isEmpty() || state.newAdmin != null)

    SettingsScaffold(
        title = stringResource(R.string.settings_delete_account_title),
        onBack = { if (!state.isDeleting) onBack() },
        backEnabled = !state.isDeleting
    ) { padding ->
        SettingsColumn(modifier = padding) {
            Text(
                text = stringResource(R.string.settings_delete_account_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            ThemedOutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = {
                    Text(stringResource(R.string.settings_delete_account_current_password_label))
                },
                singleLine = true,
                enabled = editable,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
            if (state.needsCode) {
                ThemedOutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    label = {
                        Text(
                            stringResource(R.string.settings_delete_account_totp_code_label)
                        )
                    },
                    supportingText = {
                        if (state.codeUsed) {
                            Text(
                                text = stringResource(
                                    R.string.settings_delete_account_totp_code_again
                                ),
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                }
                            )
                        } else {
                            Text(stringResource(R.string.settings_delete_account_totp_code_help))
                        }
                    },
                    singleLine = true,
                    enabled = editable,
                    // Focus after the 409 must not raise the keyboard over the admin list.
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        showKeyboardOnFocus = !state.codeUsed
                    ),
                    modifier = Modifier.fillMaxWidth().focusRequester(codeFocus)
                )
            }
            if (state.candidates.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.settings_delete_account_promotion_notice),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                Text(
                    text = stringResource(R.string.settings_delete_account_promote_user_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(modifier = Modifier.selectableGroup()) {
                    state.candidates.forEach { candidate ->
                        val selected = state.newAdmin == candidate.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .focusRing(placement = FocusRingPlacement.Row)
                                .selectable(
                                    selected = selected,
                                    enabled = editable && !state.isLoading,
                                    onClick = { viewModel.chooseNewAdmin(candidate.id) },
                                    role = Role.RadioButton
                                )
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                enabled = editable && !state.isLoading,
                                modifier = Modifier.focusRing(shape = CircleShape)
                            )
                            Text(candidate.username, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
            state.error?.let { error ->
                Text(
                    text = error.localizedMessage(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }
            if (state.statusFailed) {
                TextButton(onClick = viewModel::loadStatus, modifier = Modifier.focusRing()) {
                    Text(stringResource(R.string.action_retry))
                }
            }
            OutlinedButton(
                onClick = { viewModel.delete(password, code) },
                enabled = canDelete,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.fillMaxWidth().focusRing()
            ) {
                if (state.isDeleting) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 8.dp).size(18.dp),
                        strokeWidth = 2.dp
                    )
                }
                Text(stringResource(R.string.settings_delete_account_confirm_button))
            }
        }
    }
}
