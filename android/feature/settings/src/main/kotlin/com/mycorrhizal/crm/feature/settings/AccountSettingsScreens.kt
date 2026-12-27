package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

/**
 * Settings > Account (issue #1759): who you are signed in as, the server, and the security
 * entries that belong to the account. Changing the password is its own screen
 * ([ChangePasswordScreen]); the rest open the screens that already existed.
 */
@Composable
fun AccountSettingsScreen(
    onBack: () -> Unit,
    onOpenContact: (Int) -> Unit = {},
    onServers: () -> Unit = {},
    onChangePassword: () -> Unit = {},
    onTwoFactor: () -> Unit = {},
    onPasskeys: () -> Unit = {},
    onApiTokens: () -> Unit = {},
    onSessions: () -> Unit = {},
    onAssistantActivity: () -> Unit = {},
    onDeleteAccount: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
    davPasswordViewModel: DavPasswordViewModel? = null,
    selfContactViewModel: SelfContactViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val selfContactState by selfContactViewModel.uiState.collectAsStateWithLifecycle()
    val gating = rememberSettingsGating()
    // A contact may be marked, cleared or renamed on its own page; re-read when coming back.
    // Where a read can undo a clear (servers before #3987), only what is on screen is refreshed.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        selfContactViewModel.refresh(readProfile = gating.selfContactClearSupported)
    }
    // Issue #4239: re-read on return too, since another server profile may be signed in by then.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshHasPassword() }
    val davViewModel: DavPasswordViewModel?
    val davState: DavPasswordUiState
    if (gating.davPasswordPolicySupported) {
        // Created only when the row can exist, so a hidden row makes no credential-route calls.
        val vm = davPasswordViewModel ?: hiltViewModel<DavPasswordViewModel>()
        davViewModel = vm
        val collected by vm.uiState.collectAsStateWithLifecycle()
        // Returning from Two-factor or Passkeys changes the account's factors; re-read on resume.
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }
        davState = collected
    } else {
        davViewModel = null
        davState = DavPasswordUiState(isAvailable = false)
    }
    SettingsScaffold(
        title = stringResource(R.string.settings_group_account),
        onBack = onBack
    ) { padding ->
        AccountSettingsContent(
            state = state,
            onOpenContact = onOpenContact,
            onServers = onServers,
            onChangePassword = onChangePassword,
            onTwoFactor = onTwoFactor,
            onPasskeys = onPasskeys,
            onApiTokens = onApiTokens,
            onSessions = onSessions,
            onAssistantActivity = onAssistantActivity,
            onDeleteAccount = onDeleteAccount,
            selfContactState = selfContactState,
            onSelfContactClear = selfContactViewModel::clear,
            davPasswordState = davState,
            onDavPasswordChange = { allowed -> davViewModel?.setAllowed(allowed) },
            modifier = padding
        )
    }
}

@Composable
fun AccountSettingsContent(
    state: SettingsUiState,
    modifier: Modifier = Modifier,
    onOpenContact: (Int) -> Unit = {},
    onServers: () -> Unit = {},
    onChangePassword: () -> Unit = {},
    onTwoFactor: () -> Unit = {},
    onPasskeys: () -> Unit = {},
    onApiTokens: () -> Unit = {},
    onSessions: () -> Unit = {},
    onAssistantActivity: () -> Unit = {},
    onDeleteAccount: () -> Unit = {},
    selfContactState: SelfContactUiState = SelfContactUiState(),
    onSelfContactClear: () -> Unit = {},
    davPasswordState: DavPasswordUiState = DavPasswordUiState(),
    onDavPasswordChange: (Boolean) -> Unit = {}
) {
    val gating = rememberSettingsGating()
    SettingsColumn(modifier = modifier) {
        // #208: section titles carry heading semantics so TalkBack's heading navigation finds them.
        SettingsSectionHeader(stringResource(R.string.settings_session))
        // Issue #3897: which contact is you; the first row of the Session section.
        SelfContactSection(
            state = selfContactState,
            onOpenContact = onOpenContact,
            onClear = onSelfContactClear,
            clearSupported = gating.selfContactClearSupported
        )
        val dash = stringResource(R.string.settings_value_placeholder)
        SettingsInfoRow(stringResource(R.string.settings_server), state.session.serverUrl ?: dash)
        SettingsInfoRow(stringResource(R.string.settings_username), state.session.username ?: dash)
        SettingsInfoRow(
            stringResource(R.string.settings_admin),
            if (state.session.isAdmin) {
                stringResource(
                    R.string.settings_yes
                )
            } else {
                stringResource(R.string.settings_no)
            }
        )
        // ADR 0028 Decision 1: manage/toggle server profiles.
        SettingsNavigationRow(stringResource(R.string.settings_servers_title), onClick = onServers)

        SettingsSectionHeader(stringResource(R.string.settings_security))
        // Issue #4239: an OIDC-provisioned account has no local password to change.
        if (state.hasPassword) {
            SettingsNavigationRow(
                stringResource(R.string.settings_password_title),
                onClick = onChangePassword
            )
        }
        // N8 (issue #814): TOTP two-factor enrollment/management (web parity).
        // Issue #1263: absent on a deployment that does not offer 2FA.
        if (gating.twoFactorSupported) {
            SettingsNavigationRow(
                stringResource(R.string.settings_two_factor_title),
                onClick = onTwoFactor
            )
        }
        // Issue #1293 / ADR 0034: passkeys, offered only through an open gate (Remote profile +
        // server capability + Credential Manager on this device). An OIDC-provisioned account still
        // sees the entry and gets the server-worded refusal on the screen, exactly like the TOTP
        // screen.
        if (state.passkeysAvailable) {
            SettingsNavigationRow(
                stringResource(R.string.settings_passkeys_title),
                onClick = onPasskeys
            )
        }
        // Issue #3896: active server-side sessions. The embedded single-profile server has no
        // sessions, and the session routes refuse API-token sign-ins (403), so hide the row there.
        if (gating.sessionsSupported && !state.session.isApiToken) {
            SettingsNavigationRow(
                stringResource(R.string.settings_sessions_title),
                onClick = onSessions
            )
        }
        // Issue #3895 (backend #2010): CardDAV/CalDAV account-password policy. Directly above API
        // tokens so the two-factor notice's "Create an app password below" points at that row.
        if (gating.davPasswordPolicySupported && davPasswordState.isAvailable) {
            DavPasswordSection(
                state = davPasswordState,
                onCheckedChange = onDavPasswordChange
            )
        }
        // Issue #413's Android follow-up (#573): API token management.
        if (gating.apiTokensSupported) {
            SettingsNavigationRow(
                stringResource(R.string.settings_api_tokens_title),
                onClick = onApiTokens
            )
        }
        // #3354 / ADR 0047 section 5: read-only history of what MCP assistants did.
        if (gating.assistantActivitySupported) {
            SettingsNavigationRow(
                stringResource(R.string.assistant_activity_title),
                onClick = onAssistantActivity
            )
        }
        // Issue #3898: self-service account deletion (ADR 0020). The on-device server has only
        // local profiles, deleted under Servers; keep this last so later rows stay above it.
        // The server refuses API tokens here, as it does for sessions.
        if (gating.deleteAccountSupported && !state.session.isApiToken) {
            SettingsNavigationRow(
                stringResource(R.string.settings_delete_account_title),
                onClick = onDeleteAccount,
                destructive = true
            )
        }
    }
}

@Composable
private fun SelfContactSection(
    state: SelfContactUiState,
    onOpenContact: (Int) -> Unit,
    onClear: () -> Unit,
    clearSupported: Boolean
) {
    val contact = state.contact
    val value = when {
        contact != null -> contact.displayName
        state.isLoading -> null
        else -> stringResource(R.string.settings_self_contact_none)
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (contact != null) {
                            Modifier
                                .focusRing(placement = FocusRingPlacement.Row)
                                .clickable(role = Role.Button) { onOpenContact(contact.id) }
                        } else {
                            Modifier
                        }
                    )
                    .padding(vertical = 4.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_self_contact_title),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (value != null) {
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // The hint tells people to mark a contact, so it is only for an unset pointer.
                if (!state.isSet && !state.isLoading) {
                    Text(
                        text = stringResource(R.string.settings_self_contact_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (state.isSet && clearSupported) {
                TextButton(
                    onClick = onClear,
                    enabled = !state.isClearing,
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.note_clear_contact))
                }
            }
        }
        state.messageRes?.let { res ->
            SettingsHelperText(
                text = stringResource(res),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        state.error?.let { error ->
            SettingsHelperText(
                text = error.localizedMessage(),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
            )
        }
    }
}

@Composable
private fun DavPasswordSection(state: DavPasswordUiState, onCheckedChange: (Boolean) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        val label = stringResource(R.string.settings_dav_password_toggle)
        if (state.isLoading && !state.hasLoaded) {
            // Nothing has been read yet, and an "off" switch would claim otherwise.
            DavPasswordLoadingRow(label)
        } else {
            SettingsToggleRow(
                label = label,
                checked = state.checked,
                onCheckedChange = onCheckedChange,
                enabled = state.canToggle
            )
        }
        SettingsHelperText(
            if (state.hasSecondFactor) {
                stringResource(R.string.settings_dav_password_two_factor_notice)
            } else {
                stringResource(R.string.settings_dav_password_description)
            }
        )
        state.messageRes?.let { res ->
            SettingsHelperText(
                text = stringResource(res),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        state.error?.let { error ->
            SettingsHelperText(
                text = error.localizedMessage(),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
            )
        }
    }
}

@Composable
private fun DavPasswordLoadingRow(label: String) {
    val loading = stringResource(R.string.a11y_state_loading)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .semantics(mergeDescendants = true) { stateDescription = loading }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f).padding(end = 16.dp)
        )
        CircularProgressIndicator(modifier = Modifier.size(24.dp))
    }
}

/**
 * Settings > Account > Change password (issue #1759): the form that used to sit inline on the
 * Settings page. A successful change invalidates every JWT server-side, so the session is cleared
 * and [onLoggedOut] hands over to the login screen.
 */
@Composable
fun ChangePasswordScreen(
    onBack: () -> Unit,
    onLoggedOut: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val currentOnLoggedOut = rememberUpdatedState(onLoggedOut)

    LaunchedEffect(events) {
        when (events) {
            // A password change invalidated every JWT; the session is cleared and the login
            // screen takes over (see onLoggedOut).
            SettingsEvent.PasswordChanged -> {
                viewModel.onEventShown()
                currentOnLoggedOut.value()
            }

            else -> Unit
        }
    }

    SettingsScaffold(
        title = stringResource(R.string.settings_password_title),
        onBack = onBack
    ) { padding ->
        ChangePasswordContent(
            state = state,
            onChangePassword = viewModel::changePassword,
            modifier = padding
        )
    }
}

@Composable
fun ChangePasswordContent(
    state: SettingsUiState,
    modifier: Modifier = Modifier,
    onChangePassword: (String, String, String) -> Unit = { _, _, _ -> }
) {
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }

    SettingsColumn(modifier = modifier) {
        state.passwordErrorRes?.let { res ->
            SettingsHelperText(
                text = stringResource(res),
                color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
            )
        }
        state.passwordError?.let { error ->
            SettingsHelperText(
                text = error.localizedMessage(),
                color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
            )
        }
        ThemedOutlinedTextField(
            value = currentPassword,
            onValueChange = { currentPassword = it },
            label = { Text(stringResource(R.string.settings_password_current)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        ThemedOutlinedTextField(
            value = newPassword,
            onValueChange = { newPassword = it },
            label = { Text(stringResource(R.string.settings_password_new)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        ThemedOutlinedTextField(
            value = confirmPassword,
            onValueChange = { confirmPassword = it },
            label = { Text(stringResource(R.string.settings_password_confirm)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        val changingPasswordLabel = stringResource(R.string.a11y_state_saving)
        // #1760: a disabled button says what enables it, both as visible helper text and as the
        // button's TalkBack state description.
        val canChangePassword = newPassword.isNotBlank() && confirmPassword.isNotBlank()
        val passwordHint = stringResource(R.string.settings_password_change_hint)
        OutlinedButton(
            onClick = {
                onChangePassword(currentPassword, newPassword, confirmPassword)
                currentPassword = ""
                newPassword = ""
                confirmPassword = ""
            },
            enabled = !state.isChangingPassword && canChangePassword,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    if (state.isChangingPassword) {
                        stateDescription = changingPasswordLabel
                    } else if (!canChangePassword) {
                        stateDescription = passwordHint
                    }
                }.buttonFocusRing()
        ) {
            if (state.isChangingPassword) {
                CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp))
            }
            Text(stringResource(R.string.settings_password_change_button))
        }
        if (!canChangePassword && !state.isChangingPassword) {
            SettingsHelperText(passwordHint, modifier = Modifier.testTag("password-disabled-hint"))
        }
    }
}
