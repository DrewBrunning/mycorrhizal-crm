package com.mycorrhizal.crm.feature.shares

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.model.network.ShareFieldSections
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.menuItemFocusRing
import com.mycorrhizal.crm.ui.components.selectionIndicator
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.isServerFeatureSupported

/**
 * M15: the "Share this contact" flow (mirrors web's ShareContactDialog) — pick
 * a recipient from the user directory, choose which fields to include (the
 * same T9 field-section picker with its sensitivity foot-gun guard), and send
 * a one-time filtered copy. Reached from ContactDetailScreen's menu.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareContactScreen(
    onBack: () -> Unit,
    // A standing share lands on "Shared by me" so the owner sees its pending status; by default
    // it behaves like the one-time flow and just goes back.
    onStandingShared: () -> Unit = onBack,
    viewModel: ShareContactViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnBack = rememberUpdatedState(onBack)
    val currentOnStandingShared = rememberUpdatedState(onStandingShared)
    var recipientExpanded by remember { mutableStateOf(false) }
    var showSensitiveConfirm by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    AccessibleIconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.shares_share_dialog_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                state.isLoading && state.recipients.isEmpty() -> LoadingSkeleton()

                // No other users on the instance (empty directory, no error): there is
                // nobody to share with — explain rather than showing an unusable form.
                state.recipients.isEmpty() && state.error != null && !state.recipientSearchMode ->
                    state.error?.let { error ->
                        ErrorState(error = error, onRetry = viewModel::load)
                    }

                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        // Issue #2527: Keep sharing needs `/share-grants*` (v1.7.0). Without it
                        // there is no choice to make: the one-time default stays.
                        if (isServerFeatureSupported(ServerFeature.SHARE_GRANTS)) {
                            ShareModeChooser(
                                mode = state.mode,
                                onModeChange = viewModel::setMode,
                                enabled = !state.isSharing
                            )
                        }

                        if (state.mode == ShareMode.ONE_TIME) {
                            Text(
                                text = stringResource(R.string.shares_share_dialog_description),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.shares_standing_pending_note),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            // Issue #2519: what keeping a share live means (web `liveNotice` and
                            // `noRecallNotice`).
                            Text(
                                text = stringResource(R.string.shares_standing_no_recall_notice),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = stringResource(R.string.shares_standing_live_notice),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        RecipientField(
                            recipients = state.recipients.map { it.username },
                            selectedRecipient = state.selectedRecipient?.username,
                            searchMode = state.recipientSearchMode,
                            query = state.recipientQuery,
                            onQueryChange = viewModel::setRecipientQuery,
                            supportingText = recipientSupportingText(
                                state.recipientSearchMode,
                                state.recipientQuery,
                                state.recipientSearchSettled,
                                state.recipients.isNotEmpty()
                            ),
                            expanded = recipientExpanded,
                            onExpandedChange = { recipientExpanded = it },
                            onSelect = { username ->
                                viewModel.selectRecipient(
                                    state.recipients.firstOrNull { it.username == username }?.id
                                )
                            }
                        )

                        Text(
                            text = stringResource(R.string.shares_fields_label),
                            style = MaterialTheme.typography.titleMedium
                        )
                        val lockedLabel = stringResource(R.string.a11y_share_field_locked)
                        ShareFieldSections.ALL.forEach { section ->
                            val checked = state.selectedSections.contains(section.token)
                            val locked = section.sensitive && !state.sensitiveRevealed
                            // #199: a bare Checkbox has no text of its own — the
                            // adjacent label Text was a separate, unassociated
                            // node, so TalkBack announced the checkbox with no
                            // name. Modifier.toggleable on the row merges the
                            // label into the checkbox's accessible name. When
                            // locked, `enabled = false` alone only announces
                            // "disabled" with no reason — stateDescription names
                            // the sensitivity lock instead of relying on the
                            // (contentDescription = null) lock icon alone.
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(OptionControlGap),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = MinOptionRowHeight)
                                    .focusRing(placement = FocusRingPlacement.Row)
                                    .selectionIndicator(checked && !locked)
                                    .toggleable(
                                        value = if (locked) false else checked,
                                        onValueChange = {
                                            viewModel.toggleSection(
                                                section.token,
                                                it
                                            )
                                        },
                                        enabled = !locked,
                                        role = Role.Checkbox
                                    )
                                    .semantics { if (locked) stateDescription = lockedLabel }
                            ) {
                                Checkbox(
                                    checked = if (locked) false else checked,
                                    onCheckedChange = null,
                                    enabled = !locked,
                                    modifier = Modifier.focusRing()
                                )
                                Text(
                                    text = stringResource(sectionLabelRes(section.token)),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (locked) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                if (locked) {
                                    Icon(
                                        imageVector = Icons.Outlined.Lock,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 4.dp)
                                    )
                                }
                            }
                        }

                        if (!state.sensitiveRevealed) {
                            OutlinedButton(
                                onClick = { showSensitiveConfirm = true },
                                modifier = Modifier.fillMaxWidth().buttonFocusRing()
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Lock,
                                    contentDescription = null
                                )
                                Text(
                                    stringResource(R.string.shares_reveal_button),
                                    modifier = Modifier.padding(start = 4.dp)
                                )
                            }
                        }

                        if (state.mode == ShareMode.STANDING) {
                            Text(
                                text = stringResource(R.string.shares_standing_private_notice),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            StandingExpiryChooser(
                                expiryDays = state.expiryDays,
                                onChange = viewModel::setExpiryDays
                            )
                            StandingPreviewCard(
                                preview = state.preview,
                                selectedSections = state.selectedSections
                            )
                        }

                        OutlinedButton(
                            onClick = viewModel::share,
                            enabled = state.canShare,
                            modifier = Modifier.fillMaxWidth().buttonFocusRing()
                        ) {
                            Text(shareButtonLabel(state))
                        }
                    }
                }
            }
        }
    }

    if (showSensitiveConfirm) {
        AlertDialog(
            onDismissRequest = { showSensitiveConfirm = false },
            title = { Text(stringResource(R.string.shares_reveal_title)) },
            text = {
                Text(
                    stringResource(
                        if (state.mode == ShareMode.STANDING) {
                            R.string.shares_standing_reveal_confirm
                        } else {
                            R.string.shares_reveal_confirm
                        }
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.revealSensitive()
                        showSensitiveConfirm = false
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.shares_reveal_confirm_button))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showSensitiveConfirm = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    val errorMessage = state.error?.localizedMessage() ?: state.errorRes?.let { stringResource(it) }
    errorMessage?.let { message ->
        LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
            viewModel.onErrorShown()
        }
    }

    LaunchedEffect(state.shared) {
        if (state.shared) {
            if (state.sharedStanding) currentOnStandingShared.value() else currentOnBack.value()
        }
    }
}

@Composable
private fun shareButtonLabel(state: ShareContactUiState): String = when {
    state.mode == ShareMode.STANDING && state.isSharing -> stringResource(
        R.string.shares_standing_sharing
    )

    state.mode == ShareMode.STANDING -> stringResource(R.string.shares_standing_share_button)

    state.isSharing -> stringResource(R.string.shares_sharing)

    else -> stringResource(R.string.shares_share_button)
}

/** The one-time vs standing choice (ADR 0042 decision 12). One-time is the default. */
@Composable
private fun ShareModeChooser(mode: ShareMode, onModeChange: (ShareMode) -> Unit, enabled: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.shares_mode_label),
            style = MaterialTheme.typography.titleMedium
        )
        ModeOption(
            label = stringResource(R.string.shares_mode_one_time),
            description = stringResource(R.string.shares_mode_one_time_desc),
            selected = mode == ShareMode.ONE_TIME,
            enabled = enabled,
            onSelect = { onModeChange(ShareMode.ONE_TIME) }
        )
        ModeOption(
            label = stringResource(R.string.shares_mode_standing),
            description = stringResource(R.string.shares_mode_standing_desc),
            selected = mode == ShareMode.STANDING,
            enabled = enabled,
            onSelect = { onModeChange(ShareMode.STANDING) }
        )
    }
}

@Composable
private fun ModeOption(
    label: String,
    description: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OptionControlGap),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinOptionRowHeight)
            .focusRing(placement = FocusRingPlacement.Row)
            .selectionIndicator(selected)
            .selectable(
                selected = selected,
                enabled = enabled,
                onClick = onSelect,
                role = Role.RadioButton
            )
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            modifier = Modifier.focusRing(shape = CircleShape)
        )
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Standing only: no expiry, or one of the presets. */
@Composable
internal fun StandingExpiryChooser(expiryDays: Int?, onChange: (Int?) -> Unit) {
    Column {
        Text(
            text = stringResource(R.string.shares_standing_expiry_label),
            style = MaterialTheme.typography.titleMedium
        )
        ExpiryOption(
            label = stringResource(R.string.shares_expiry_none),
            selected = expiryDays == null,
            onSelect = { onChange(null) }
        )
        EXPIRY_PRESET_DAYS.forEach { days ->
            ExpiryOption(
                label = pluralStringResource(R.plurals.shares_expiry_days, days, days),
                selected = expiryDays == days,
                onSelect = { onChange(days) }
            )
        }
    }
}

/**
 * The recipient picker. In `all` mode (the default) it is the read-only dropdown of every other
 * user. In `search` mode (inferred, issues #2787 / #2658) the field takes the typed username
 * prefix and the menu lists the matches; [supportingText] carries the "type at least 3 letters"
 * and "no matching users" messages.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecipientField(
    recipients: List<String>,
    selectedRecipient: String?,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (String) -> Unit,
    searchMode: Boolean = false,
    query: String = "",
    onQueryChange: (String) -> Unit = {},
    supportingText: String? = null
) {
    ExposedDropdownMenuBox(
        expanded = expanded && recipients.isNotEmpty(),
        onExpandedChange = onExpandedChange
    ) {
        ThemedOutlinedTextField(
            value = if (searchMode) query else selectedRecipient.orEmpty(),
            onValueChange = {
                onQueryChange(it)
                onExpandedChange(true)
            },
            readOnly = !searchMode,
            singleLine = true,
            label = { Text(stringResource(R.string.shares_recipient)) },
            supportingText = supportingText?.let { { Text(it) } },
            trailingIcon = {
                if (!searchMode) ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
            },
            modifier = Modifier.fillMaxWidth().menuAnchor(
                if (searchMode) {
                    ExposedDropdownMenuAnchorType.PrimaryEditable
                } else {
                    ExposedDropdownMenuAnchorType.PrimaryNotEditable
                }
            )
        )
        ExposedDropdownMenu(
            expanded = expanded && recipients.isNotEmpty(),
            onDismissRequest = { onExpandedChange(false) }
        ) {
            recipients.forEach { username ->
                DropdownMenuItem(
                    text = { Text(username) },
                    onClick = {
                        onSelect(username)
                        onExpandedChange(false)
                    },
                    modifier = Modifier.menuItemFocusRing()
                )
            }
        }
    }
}

/** The search-mode hint under the recipient field, or null when there is nothing to say. */
@Composable
internal fun recipientSupportingText(
    searchMode: Boolean,
    query: String,
    settled: Boolean,
    hasMatches: Boolean
): String? = when {
    !searchMode -> null

    query.trim().length < SHARE_SEARCH_MIN_CHARS ->
        stringResource(R.string.shares_recipient_search_hint)

    settled && !hasMatches -> stringResource(R.string.shares_recipient_no_match)

    else -> null
}

/** @StringRes label for a section token (mirrors the web's settings.exportFieldPicker.sections.*). */
@StringRes
fun sectionLabelRes(token: String): Int = when (token) {
    "emails" -> R.string.shares_section_emails
    "phones" -> R.string.shares_section_phones
    "addresses" -> R.string.shares_section_addresses
    "organizations" -> R.string.shares_section_organizations
    "anniversaries" -> R.string.shares_section_anniversaries
    "media" -> R.string.shares_section_media
    "online_services" -> R.string.shares_section_online_services
    "links" -> R.string.shares_section_links
    "notes" -> R.string.shares_section_notes
    "keywords" -> R.string.shares_section_keywords
    "related_to" -> R.string.shares_section_related_to
    "personal_info" -> R.string.shares_section_personal_info
    "speak_to_as" -> R.string.shares_section_speak_to_as
    "members" -> R.string.shares_section_members
    "languages" -> R.string.shares_section_languages
    "custom_fields" -> R.string.shares_section_custom_fields
    else -> R.string.shares_section_emails
}
