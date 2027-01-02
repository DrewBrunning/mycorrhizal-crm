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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
 * Issue #3899: Settings > Tracking & notifications > Birthday reminders (web parity:
 * `BirthdayFilterSettings.tsx`). The mode and circle rows are disabled while a save is in
 * flight; an unknown mode from a newer server shows no mode selected and can still be replaced
 * with All contacts. Leaving with unsaved changes does not prompt, matching the web app.
 */
@Composable
fun BirthdayFilterScreen(onBack: () -> Unit, viewModel: BirthdayFilterViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    BirthdayFilterContent(
        state = state,
        onBack = onBack,
        onRetry = viewModel::load,
        onModeSelected = viewModel::setMode,
        onToggleCircle = viewModel::toggleCircle,
        onSave = viewModel::save
    )
}

@Composable
fun BirthdayFilterContent(
    state: BirthdayFilterUiState,
    onBack: () -> Unit = {},
    onRetry: () -> Unit = {},
    onModeSelected: (String) -> Unit = {},
    onToggleCircle: (String) -> Unit = {},
    onSave: () -> Unit = {}
) {
    val loadError = state.loadError
    SettingsScaffold(
        title = stringResource(R.string.settings_birthday_filter_title),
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
                BirthdayFilterForm(
                    state = state,
                    onModeSelected = onModeSelected,
                    onToggleCircle = onToggleCircle,
                    onSave = onSave
                )
            }
        }
    }
}

@Composable
private fun BirthdayFilterForm(
    state: BirthdayFilterUiState,
    onModeSelected: (String) -> Unit,
    onToggleCircle: (String) -> Unit,
    onSave: () -> Unit
) {
    val editable = !state.isSaving
    val allLabel = stringResource(R.string.settings_birthday_filter_mode_all)
    val includeLabel = stringResource(R.string.settings_birthday_filter_mode_include)
    val excludeLabel = stringResource(R.string.settings_birthday_filter_mode_exclude)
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

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = stringResource(R.string.settings_birthday_filter_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        LabelledDropdown(
            label = stringResource(R.string.settings_birthday_filter_mode_label),
            valueText = modeValue,
            options = modeOptions,
            onSelect = onModeSelected,
            enabled = editable
        )
        if (state.mode == MODE_INCLUDE || state.mode == MODE_EXCLUDE) {
            Text(
                text = stringResource(
                    if (state.mode == MODE_INCLUDE) {
                        R.string.settings_birthday_filter_included_circles
                    } else {
                        R.string.settings_birthday_filter_excluded_circles
                    }
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { heading() }
            )
            if (state.circles.isEmpty()) {
                EmptyState(title = stringResource(R.string.settings_birthday_filter_no_circles))
            } else {
                state.circles.forEach { circle ->
                    CircleToggleRow(
                        circle = circle,
                        checked = circle.id in state.selectedIds,
                        enabled = editable,
                        onToggle = { onToggleCircle(circle.id) }
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.settings_birthday_filter_help),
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
            Text(stringResource(R.string.settings_birthday_filter_save))
        }
    }
}

/** A labelled checkbox whose whole row toggles (one 48dp+ target, one TalkBack node). */
@Composable
private fun CircleToggleRow(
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
