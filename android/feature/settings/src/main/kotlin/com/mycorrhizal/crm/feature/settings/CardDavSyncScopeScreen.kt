package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.DropdownOption
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LabelledDropdown
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

private const val MODE_ALL = "all"
private const val MODE_INCLUDE = "include"
private const val MODE_EXCLUDE = "exclude"

/**
 * Issue #3900: Settings > Integrations > CardDAV sync scope (ADR 0041, web parity:
 * `CardDAVSyncScopeSettings.tsx`). Saving a narrower scope deletes the removed contacts on the
 * device's next sync, so Save asks first when fewer contacts would sync. An unknown mode from a
 * newer server shows no mode selected and can still be replaced with All contacts. Leaving with
 * unsaved changes does not prompt, matching the web app.
 */
@Composable
fun CardDavSyncScopeScreen(
    onBack: () -> Unit,
    viewModel: CardDavSyncScopeViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    CardDavSyncScopeContent(
        state = state,
        onBack = onBack,
        onRetry = viewModel::load,
        onModeSelected = viewModel::setMode,
        onToggleCircle = viewModel::toggleCircle,
        onDefaultCircle = viewModel::setDefaultCircle,
        onSave = viewModel::save,
        onConfirmSave = viewModel::confirmSave,
        onCancelSave = viewModel::cancelSave
    )
}

@Composable
fun CardDavSyncScopeContent(
    state: CardDavSyncScopeUiState,
    onBack: () -> Unit = {},
    onRetry: () -> Unit = {},
    onModeSelected: (String) -> Unit = {},
    onToggleCircle: (String) -> Unit = {},
    onDefaultCircle: (String?) -> Unit = {},
    onSave: () -> Unit = {},
    onConfirmSave: () -> Unit = {},
    onCancelSave: () -> Unit = {}
) {
    val loadError = state.loadError
    SettingsScaffold(
        title = stringResource(R.string.settings_carddav_scope_title),
        onBack = onBack
    ) { padding ->
        when {
            state.isLoading -> Box(
                modifier = padding.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }

            loadError != null -> ErrorState(
                error = loadError,
                onRetry = onRetry,
                modifier = padding.fillMaxSize()
            )

            else -> SettingsColumn(modifier = padding) {
                CardDavSyncScopeForm(
                    state = state,
                    onModeSelected = onModeSelected,
                    onToggleCircle = onToggleCircle,
                    onDefaultCircle = onDefaultCircle,
                    onSave = onSave,
                    onConfirmSave = onConfirmSave,
                    onCancelSave = onCancelSave
                )
            }
        }
    }
}

@Composable
private fun CardDavSyncScopeForm(
    state: CardDavSyncScopeUiState,
    onModeSelected: (String) -> Unit,
    onToggleCircle: (String) -> Unit,
    onDefaultCircle: (String?) -> Unit,
    onSave: () -> Unit,
    onConfirmSave: () -> Unit,
    onCancelSave: () -> Unit
) {
    val editable = !state.isSaving
    val allLabel = stringResource(R.string.settings_carddav_scope_mode_all)
    val includeLabel = stringResource(R.string.settings_carddav_scope_mode_include)
    val excludeLabel = stringResource(R.string.settings_carddav_scope_mode_exclude)
    val noDefaultLabel = stringResource(R.string.settings_carddav_scope_no_default_circle)
    val modeOptions = listOf(
        DropdownOption(MODE_ALL, allLabel),
        DropdownOption(MODE_INCLUDE, includeLabel),
        DropdownOption(MODE_EXCLUDE, excludeLabel)
    )
    val modeValue = when (state.mode) {
        MODE_ALL -> allLabel

        MODE_INCLUDE -> includeLabel

        MODE_EXCLUDE -> excludeLabel

        // A mode from a newer server is shown as no selection rather than mislabelled.
        else -> ""
    }
    val circleMode = state.mode == MODE_INCLUDE || state.mode == MODE_EXCLUDE
    val includedIds = state.selectedIds
    val allowedDefaultCircles = state.circles.filter { circle ->
        if (state.mode == MODE_INCLUDE) {
            circle.id in includedIds
        } else {
            circle.id !in includedIds
        }
    }
    val defaultOptions: List<DropdownOption<String?>> = buildList {
        if (state.mode == MODE_EXCLUDE) {
            add(DropdownOption<String?>(null, noDefaultLabel))
        }
        allowedDefaultCircles.forEach { add(DropdownOption<String?>(it.id, it.name)) }
    }
    val defaultValue = state.defaultCircleId?.let { id ->
        state.circles.firstOrNull { it.id == id }?.name
    } ?: noDefaultLabel

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = stringResource(R.string.settings_carddav_scope_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        LabelledDropdown(
            label = stringResource(R.string.settings_carddav_scope_mode_label),
            valueText = modeValue,
            options = modeOptions,
            onSelect = onModeSelected,
            enabled = editable
        )
        if (circleMode) {
            Text(
                text = stringResource(
                    if (state.mode == MODE_INCLUDE) {
                        R.string.settings_carddav_scope_included_circles
                    } else {
                        R.string.settings_carddav_scope_excluded_circles
                    }
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { heading() }
            )
            if (state.circles.isEmpty()) {
                EmptyState(title = stringResource(R.string.settings_carddav_scope_no_circles))
            } else {
                state.circles.forEach { circle ->
                    ScopeCircleToggleRow(
                        circle = circle,
                        checked = circle.id in state.selectedIds,
                        enabled = editable,
                        onToggle = { onToggleCircle(circle.id) }
                    )
                }
                // The sentence is text so it can wrap; only a short label fits the outline (#4602).
                Text(
                    text = stringResource(R.string.settings_carddav_scope_default_circle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LabelledDropdown(
                    label = stringResource(R.string.settings_carddav_scope_default_circle_short),
                    valueText = defaultValue,
                    options = defaultOptions,
                    onSelect = onDefaultCircle,
                    enabled = editable
                )
            }
        }
        state.warningRes.forEach { warningRes ->
            Text(
                text = stringResource(warningRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        if (state.hasCounts) {
            Text(
                text = stringResource(
                    R.string.settings_carddav_scope_counts,
                    state.inScopeCount,
                    state.totalCount
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Text(
            text = stringResource(R.string.settings_carddav_scope_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        state.saveError?.let { error ->
            Text(
                text = error.localizedMessage(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Assertive }
            )
        }
        state.messageRes?.let { messageRes ->
            Text(
                text = stringResource(messageRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        Button(
            onClick = onSave,
            enabled = state.canSave && !state.isSaving,
            modifier = Modifier.fillMaxWidth().buttonFocusRing()
        ) {
            if (state.isSaving) {
                CircularProgressIndicator(
                    modifier = Modifier.padding(end = 8.dp).size(18.dp),
                    strokeWidth = 2.dp,
                    color = LocalContentColor.current
                )
            }
            Text(stringResource(R.string.settings_carddav_scope_save))
        }
    }

    state.removalCount?.let { removed ->
        AlertDialog(
            onDismissRequest = onCancelSave,
            text = {
                Text(
                    pluralStringResource(
                        R.plurals.settings_carddav_scope_confirm_removal,
                        removed,
                        removed
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmSave,
                    modifier = Modifier.buttonFocusRing()
                ) {
                    // The question ends in "Continue?", so reuse the existing Continue button.
                    Text(stringResource(R.string.settings_passkeys_add_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onCancelSave,
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
        )
    }
}

/** A labelled checkbox whose whole row toggles (one 48dp+ target, one TalkBack node). */
@Composable
private fun ScopeCircleToggleRow(
    circle: Circle,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .focusRing(placement = FocusRingPlacement.Row)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onToggle() }
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.focusRing()
        )
        Text(
            text = circle.name,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}
