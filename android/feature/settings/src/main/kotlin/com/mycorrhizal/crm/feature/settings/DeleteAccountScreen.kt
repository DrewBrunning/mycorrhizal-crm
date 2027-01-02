package com.mycorrhizal.crm.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.DataLossDialog
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

/**
 * Issue #3898: Settings > Account > Delete account (web parity, ADR 0020). Confirms with the
 * current password and, when a second factor is enrolled, a live code or (#4377) a passkey. If the account is the sole admin and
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
    val dataLoss by viewModel.dataLoss.collectAsStateWithLifecycle()
    dataLoss?.let {
        DataLossDialog(
            prompt = it,
            confirmLabel = stringResource(R.string.settings_delete_account_action),
            plainTitle = stringResource(R.string.settings_delete_account_action),
            onChoice = viewModel::onDataLoss,
            plainBody = stringResource(R.string.settings_delete_account_description)
        )
    }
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
    // The passkey prompt is opened on this Activity context.
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    LaunchedEffect(state.reauthUrl) {
        val url = state.reauthUrl ?: return@LaunchedEffect
        viewModel.onReauthUrlShown()
        runCatching { uriHandler.openUri(url) }
    }
    val currentOnBack = rememberUpdatedState(onBack)
    LaunchedEffect(state.accountChanged) {
        if (state.accountChanged) {
            password = ""
            code = ""
            currentOnBack.value()
        }
    }
    LaunchedEffect(state.codeResetKey) {
        if (state.codeResetKey > 0) code = ""
    }
    BackHandler(enabled = state.isDeleting) { }

    DeleteAccountContent(
        state = state,
        password = password,
        code = code,
        onPasswordChange = { password = it },
        onCodeChange = { code = it },
        onBack = { if (!state.isDeleting) onBack() },
        onStartReauth = viewModel::startReauth,
        onDeleteWithPasskey = { viewModel.deleteWithPasskey(context, password) },
        onChooseNewAdmin = viewModel::chooseNewAdmin,
        onRetryStatus = viewModel::loadStatus,
        onDelete = { viewModel.delete(password, code) }
    )
}

@Suppress("LongMethod", "LongParameterList")
@Composable
fun DeleteAccountContent(
    state: DeleteAccountUiState,
    password: String = "",
    code: String = "",
    onPasswordChange: (String) -> Unit = {},
    onCodeChange: (String) -> Unit = {},
    onBack: () -> Unit = {},
    onStartReauth: () -> Unit = {},
    onDeleteWithPasskey: () -> Unit = {},
    onChooseNewAdmin: (Long) -> Unit = {},
    onRetryStatus: () -> Unit = {},
    onDelete: () -> Unit = {}
) {
    val editable = !state.isDeleting && !state.proving && !state.statusFailed &&
        !state.accountChanged
    // Everything but the second-factor proof.
    val canSubmit = editable && !state.isLoading &&
        (if (state.passwordless) state.reauthConfirmed else password.isNotEmpty()) &&
        (state.candidates.isEmpty() || state.newAdmin != null)
    val canDelete = canSubmit && (!state.needsCode || code.trim().isNotEmpty())

    SettingsScaffold(
        title = stringResource(R.string.settings_delete_account_title),
        onBack = onBack,
        backEnabled = !state.isDeleting
    ) { padding ->
        SettingsColumn(modifier = padding) {
            Text(
                text = stringResource(R.string.settings_delete_account_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!state.passwordless) {
                ThemedOutlinedTextField(
                    value = password,
                    onValueChange = onPasswordChange,
                    label = {
                        Text(
                            stringResource(R.string.settings_delete_account_current_password_label)
                        )
                    },
                    singleLine = true,
                    enabled = editable,
                    secure = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
            } else if (state.reauthConfirmed) {
                Text(
                    text = stringResource(R.string.settings_delete_account_reauth_done),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            } else {
                Text(
                    text = stringResource(
                        R.string.settings_delete_account_reauth_notice,
                        state.providerName
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                OutlinedButton(
                    onClick = onStartReauth,
                    enabled = editable && !state.isLoading && !state.reauthAwaiting,
                    modifier = Modifier.fillMaxWidth().buttonFocusRing()
                ) {
                    if (state.reauthAwaiting) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(end = 8.dp).size(18.dp),
                            strokeWidth = 2.dp
                        )
                    }
                    Text(
                        stringResource(
                            R.string.settings_delete_account_reauth_button,
                            state.providerName
                        )
                    )
                }
                state.reauthNotice?.let { notice ->
                    Text(
                        text = stringResource(
                            when (notice) {
                                ReauthNotice.Failed ->
                                    R.string.settings_delete_account_reauth_failed

                                ReauthNotice.Expired ->
                                    R.string.settings_delete_account_reauth_expired
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Assertive }
                    )
                }
            }
            if (state.needsCode) {
                ThemedOutlinedTextField(
                    value = code,
                    onValueChange = onCodeChange,
                    label = {
                        Text(
                            stringResource(
                                if (state.authenticatorApp) {
                                    R.string.settings_delete_account_totp_code_label
                                } else {
                                    R.string.login_two_factor_recovery_code_label
                                }
                            )
                        )
                    },
                    supportingText = { CodeSupportingText(state) },
                    singleLine = true,
                    enabled = editable,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (state.canProveWithPasskey) {
                OutlinedButton(
                    onClick = onDeleteWithPasskey,
                    enabled = canSubmit,
                    border = visibleBorder(canSubmit),
                    modifier = Modifier.fillMaxWidth().buttonFocusRing()
                ) {
                    Text(
                        stringResource(R.string.settings_two_factor_proof_use_passkey),
                        textAlign = TextAlign.Center
                    )
                }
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
                                    onClick = { onChooseNewAdmin(candidate.id) },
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
            val failure = state.errorRes?.let { stringResource(it) }
                ?: state.error?.localizedMessage()
            failure?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }
            if (state.statusFailed) {
                TextButton(onClick = onRetryStatus, modifier = Modifier.buttonFocusRing()) {
                    Text(stringResource(R.string.action_retry))
                }
            }
            OutlinedButton(
                onClick = onDelete,
                enabled = canDelete,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                border = visibleBorder(canDelete),
                modifier = Modifier.fillMaxWidth().buttonFocusRing()
            ) {
                if (state.isDeleting) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 8.dp).size(18.dp),
                        strokeWidth = 2.dp
                    )
                }
                Text(
                    stringResource(R.string.settings_delete_account_confirm_button),
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/** What the code field takes, or why it was just emptied. */
@Composable
private fun CodeSupportingText(state: DeleteAccountUiState) {
    if (state.codeUsed) {
        Text(
            text = stringResource(
                if (state.authenticatorApp) {
                    R.string.settings_delete_account_totp_code_again
                } else {
                    R.string.settings_delete_account_recovery_code_again
                }
            ),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
    } else {
        Text(
            stringResource(
                if (state.authenticatorApp) {
                    R.string.settings_delete_account_totp_code_help
                } else {
                    R.string.settings_delete_account_recovery_code_help
                }
            )
        )
    }
}

/** M3's disabled outline all but disappears, so the button reads as loose grey text (#4602). */
@Composable
private fun visibleBorder(enabled: Boolean): BorderStroke = BorderStroke(
    1.dp,
    if (enabled) {
        MaterialTheme.colorScheme.outline
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_BORDER_ALPHA)
    }
)

private const val DISABLED_BORDER_ALPHA = 0.38f
