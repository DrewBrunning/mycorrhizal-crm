package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.model.network.ContactSubscription
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.RowAction
import com.mycorrhizal.crm.ui.components.RowOverflowMenu
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

private const val MAX_NAME_CHARS = 100
private const val MAX_URL_CHARS = 2048
private const val MAX_USERNAME_CHARS = 200
private const val MAX_PASSWORD_CHARS = 500

/** Limits are counted in Unicode code points because that is what the server validates. */
private fun String.codePointSize(): Int = codePointCount(0, length)

/**
 * One CardDAV address book (issue #3901): its sync health, password state and
 * the Edit / Sync now / Delete menu. Web parity: `ContactSyncSettings.tsx`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ContactSubscriptionRow(
    subscription: ContactSubscription,
    syncing: Boolean,
    deleting: Boolean,
    onSync: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            // Wraps, so a long name moves the labels below it instead of squeezing them out.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = subscription.name,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
                if (!subscription.syncEnabled) {
                    Text(
                        text = stringResource(R.string.settings_calendar_sync_disabled),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
                if (subscription.hasPassword) {
                    Text(
                        text = stringResource(R.string.settings_contact_sync_password_set),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
            }
            // Two lines, so a long URL never hides when it last synced (#4602).
            Text(
                text = subscription.url,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = lastSyncedLine(subscription.lastSyncedAt),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SyncHealthSection(
                consecutiveFailures = subscription.consecutiveFailures,
                incidentFirstFailureAt = subscription.incidentFirstFailureAt,
                lastSuccessAt = subscription.lastSuccessAt,
                lastSyncStatus = subscription.lastSyncStatus,
                lastRunStats = subscription.lastRunStats,
                terminalFailureAt = subscription.terminalFailureAt,
                terminalReason = subscription.terminalReason,
                terminalReasonParams = subscription.terminalReasonParams,
                includeArchived = true
            )
            if (subscription.pendingConflicts > 0) {
                Text(
                    text = pluralStringResource(
                        R.plurals.settings_contact_sync_pending_conflicts,
                        subscription.pendingConflicts,
                        subscription.pendingConflicts
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        RowOverflowMenu(
            rowName = subscription.name,
            actions = listOf(
                RowAction(
                    label = stringResource(R.string.action_edit),
                    onClick = onEdit,
                    enabled = !deleting
                ),
                RowAction(
                    label = stringResource(R.string.settings_contact_sync_sync_now),
                    onClick = onSync,
                    enabled = !syncing && !deleting
                ),
                RowAction(
                    label = stringResource(R.string.action_delete),
                    onClick = onDelete,
                    destructive = true,
                    enabled = !deleting
                )
            )
        )
    }
}

/**
 * Add/edit form for a CardDAV address book (issue #3901). Nothing here is saved instance state:
 * the fields are [ContactEditorState.draft], which lasts as long as the form and no longer. The
 * typed password lives only in this composition's `remember` state — never `rememberSaveable`,
 * never the view model — so it is lost when the screen is recreated, and the form says so.
 * "Clear password" is offered only when the server says a password is stored;
 * turning it on empties and disables the password field so both are never sent.
 */
@Suppress("LongMethod")
@Composable
internal fun ContactSubscriptionEditorDialog(
    editor: ContactEditorState,
    onConfirm: (ContactSubscriptionForm) -> Unit,
    onDismiss: () -> Unit
) {
    val initial = editor.subscription
    val hasPassword = initial?.hasPassword ?: false
    val draft = editor.draft
    var password by remember(draft) { mutableStateOf("") }
    val passwordLost = draft.passwordTyped && password.isEmpty()

    val nameLabel = stringResource(R.string.settings_contact_sync_name)
    val urlLabel = stringResource(R.string.settings_contact_sync_url)
    val usernameLabel = stringResource(R.string.settings_contact_sync_username)
    val passwordLabel = stringResource(R.string.settings_contact_sync_password)

    val trimmedName = draft.name.trim()
    val trimmedUrl = draft.url.trim()
    val trimmedUsername = draft.username.trim()
    val nameTooLong = trimmedName.codePointSize() > MAX_NAME_CHARS
    val urlTooLong = trimmedUrl.codePointSize() > MAX_URL_CHARS
    val usernameTooLong = trimmedUsername.codePointSize() > MAX_USERNAME_CHARS
    val passwordTooLong = password.codePointSize() > MAX_PASSWORD_CHARS
    val canSave = !editor.isSaving &&
        trimmedName.isNotEmpty() &&
        trimmedUrl.isNotEmpty() &&
        !nameTooLong &&
        !urlTooLong &&
        !usernameTooLong &&
        !passwordTooLong
    val insecureUrl = trimmedUrl.lowercase().startsWith("http://") &&
        (trimmedUsername.isNotEmpty() || password.isNotEmpty() || hasPassword)

    AlertDialog(
        onDismissRequest = { if (editor.canClose) onDismiss() },
        title = {
            Text(
                stringResource(
                    if (initial ==
                        null
                    ) {
                        R.string.settings_contact_sync_add_title
                    } else {
                        R.string.settings_contact_sync_edit_title
                    }
                )
            )
        },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_contact_sync_dialog_info),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ThemedOutlinedTextField(
                    value = draft.name,
                    onValueChange = { draft.name = it },
                    label = { Text(nameLabel) },
                    singleLine = true,
                    supportingText = if (nameTooLong) {
                        { LimitWarning(nameLabel, MAX_NAME_CHARS) }
                    } else {
                        null
                    }
                )
                ThemedOutlinedTextField(
                    value = draft.url,
                    onValueChange = { draft.url = it },
                    label = { Text(urlLabel) },
                    singleLine = true,
                    supportingText = {
                        Column {
                            Text(stringResource(R.string.settings_contact_sync_url_help))
                            if (urlTooLong) LimitWarning(urlLabel, MAX_URL_CHARS)
                        }
                    }
                )
                if (insecureUrl) {
                    Text(
                        text = stringResource(R.string.settings_contact_sync_insecure_url_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                ThemedOutlinedTextField(
                    value = draft.username,
                    onValueChange = { draft.username = it },
                    label = { Text(usernameLabel) },
                    singleLine = true,
                    supportingText = {
                        Column {
                            Text(
                                stringResource(R.string.settings_contact_sync_credentials_optional)
                            )
                            if (usernameTooLong) LimitWarning(usernameLabel, MAX_USERNAME_CHARS)
                        }
                    }
                )
                ThemedOutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        draft.passwordTyped = it.isNotEmpty()
                    },
                    label = { Text(passwordLabel) },
                    enabled = !draft.clearPassword,
                    singleLine = true,
                    secure = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supportingText = if (hasPassword || passwordLost || passwordTooLong) {
                        {
                            Column {
                                if (hasPassword) {
                                    Text(
                                        stringResource(R.string.settings_contact_sync_password_keep)
                                    )
                                }
                                if (passwordLost) {
                                    Text(
                                        text = stringResource(
                                            R.string.settings_contact_sync_password_lost
                                        ),
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                if (passwordTooLong) {
                                    LimitWarning(passwordLabel, MAX_PASSWORD_CHARS)
                                }
                            }
                        }
                    } else {
                        null
                    }
                )
                if (hasPassword) {
                    SettingsToggleRow(
                        label = stringResource(R.string.settings_contact_sync_clear_password),
                        checked = draft.clearPassword,
                        onCheckedChange = { checked ->
                            draft.clearPassword = checked
                            if (checked) {
                                password = ""
                                draft.passwordTyped = false
                            }
                        }
                    )
                }
                SettingsToggleRow(
                    label = stringResource(R.string.settings_contact_sync_auto_sync),
                    checked = draft.syncEnabled,
                    onCheckedChange = { draft.syncEnabled = it }
                )
                editor.error?.let { error ->
                    Text(
                        text = error.localizedMessage(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Assertive
                        }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        ContactSubscriptionForm(
                            name = draft.name,
                            url = draft.url,
                            username = draft.username,
                            password = password,
                            clearPassword = draft.clearPassword,
                            syncEnabled = draft.syncEnabled
                        )
                    )
                },
                enabled = canSave,
                modifier = Modifier.buttonFocusRing()
            ) {
                if (editor.isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 4.dp),
                        strokeWidth = 2.dp
                    )
                }
                Text(stringResource(R.string.settings_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = editor.canClose,
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.settings_cancel)) }
        }
    )
}

@Composable
private fun LimitWarning(label: String, max: Int) {
    Text(
        text = stringResource(R.string.error_reason_validation_max, label, max.toString()),
        color = MaterialTheme.colorScheme.error
    )
}

@Composable
internal fun ContactSubscriptionDeleteDialog(
    subscription: ContactSubscription,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_contact_sync_delete_title)) },
        text = {
            Text(
                stringResource(
                    R.string.settings_contact_sync_delete_confirm,
                    subscription.name
                )
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.action_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.settings_cancel))
            }
        }
    )
}
