package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.model.network.FIELD_TYPES
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.FormScaffold
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.menuItemFocusRing
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.isServerFeatureSupported

/**
 * Issue #830: the field-definition create/edit form — a full screen (not an `AlertDialog`, unlike
 * `TagNameDialog`) since this has ~10 fields, matching `ReminderFormScreen`'s established shape
 * for a form this size. Fields/validation/constraint-building are a direct port of web's
 * `FieldDefinitionDialog` (`frontend/src/components/FieldDefinitionDialog.tsx`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FieldDefinitionFormScreen(
    onSaved: () -> Unit,
    onBack: () -> Unit,
    onDeleted: () -> Unit = onSaved,
    viewModel: FieldDefinitionFormViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnSaved = rememberUpdatedState(onSaved)
    val currentOnDeleted = rememberUpdatedState(onDeleted)

    LaunchedEffect(events) {
        when (events) {
            FieldDefinitionFormEvent.Saved -> {
                viewModel.onEventShown()
                currentOnSaved.value()
            }

            FieldDefinitionFormEvent.Deleted -> {
                viewModel.onEventShown()
                currentOnDeleted.value()
            }

            null -> Unit
        }
    }

    val migration = state.migration
    val inReviewOrDone = migration != null && migration.step != MigrationStep.Define
    FormScaffold(
        title = when {
            migration?.step == MigrationStep.Review ->
                stringResource(R.string.settings_custom_fields_migrate_review_title)

            migration?.step == MigrationStep.Done ->
                stringResource(R.string.settings_custom_fields_migrate_done_title)

            migration != null -> stringResource(
                R.string.settings_custom_fields_migrate_define_title
            )

            state.isEdit -> stringResource(R.string.settings_custom_fields_edit_title)

            else -> stringResource(R.string.settings_custom_fields_new_title)
        },
        // Back from a migration step only steps back (or, once applied, closes); it never writes.
        onBack = when (migration?.step) {
            MigrationStep.Done -> viewModel::keepOldField
            null -> onBack
            else -> viewModel::cancelMigration
        },
        saveLabel = when (migration?.step) {
            MigrationStep.Define -> stringResource(R.string.settings_custom_fields_migrate_continue)

            MigrationStep.Review -> stringResource(R.string.settings_custom_fields_migrate_apply)

            else -> if (state.isEdit) {
                stringResource(R.string.action_save)
            } else {
                stringResource(R.string.action_create)
            }
        },
        isSaving = state.isSaving || migration?.isApplying == true,
        onSave = viewModel::save,
        snackbarHostState = snackbarHostState,
        saveEnabled = migration?.step != MigrationStep.Review || migration.canApply,
        isDirty = state.isDirty && migration == null,
        entityLabel = stringResource(R.string.entity_custom_field),
        showSaveBar = migration?.step != MigrationStep.Done
    ) { padding ->
        if (inReviewOrDone) {
            FieldMigrationContent(
                state = state,
                onAddMapping = viewModel::addMappingRow,
                onUpdateMapping = viewModel::updateMappingRow,
                onRemoveMapping = viewModel::removeMappingRow,
                onRefreshPreview = viewModel::refreshPreview,
                onConfirmChange = viewModel::onMigrationConfirmChange,
                onRetireOld = viewModel::retireOldField,
                onKeepOld = viewModel::keepOldField,
                modifier = Modifier.padding(padding)
            )
            return@FormScaffold
        }
        FieldDefinitionFormContent(
            state = state,
            onLabelChange = viewModel::onLabelChange,
            onKeyChange = viewModel::onKeyChange,
            onTargetChange = viewModel::onTargetChange,
            onTypeChange = viewModel::onTypeChange,
            onMultiChange = viewModel::onMultiChange,
            onMinChange = viewModel::onMinChange,
            onMaxChange = viewModel::onMaxChange,
            onMaxLengthChange = viewModel::onMaxLengthChange,
            onPatternChange = viewModel::onPatternChange,
            onAddEnumValue = viewModel::addEnumValue,
            onUpdateEnumValue = viewModel::updateEnumValue,
            onRemoveEnumValue = viewModel::removeEnumValue,
            onProjectionModeChange = viewModel::onProjectionModeChange,
            onVcardNameChange = viewModel::onVcardNameChange,
            onSensitivityChange = viewModel::onSensitivityChange,
            onGroupChange = viewModel::onGroupChange,
            onDelete = viewModel::delete,
            onMigrate = viewModel::startMigration,
            modifier = Modifier.padding(padding)
        )
    }

    val errorMessage = state.errorRes?.let { stringResource(it) } ?: state.error?.localizedMessage()
    errorMessage?.let { message ->
        LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
            viewModel.onErrorShown()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FieldDefinitionFormContent(
    state: FieldDefinitionFormState,
    onLabelChange: (String) -> Unit,
    onKeyChange: (String) -> Unit,
    onTypeChange: (String) -> Unit,
    onMultiChange: (Boolean) -> Unit,
    onMinChange: (String) -> Unit,
    onMaxChange: (String) -> Unit,
    onMaxLengthChange: (String) -> Unit,
    onPatternChange: (String) -> Unit,
    onAddEnumValue: () -> Unit,
    onUpdateEnumValue: (Int, String) -> Unit,
    onRemoveEnumValue: (Int) -> Unit,
    onProjectionModeChange: (String) -> Unit,
    onVcardNameChange: (String) -> Unit,
    onSensitivityChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    onTargetChange: (String) -> Unit = {},
    onGroupChange: (String) -> Unit = {},
    onDelete: () -> Unit = {},
    onMigrate: () -> Unit = {}
) {
    if (state.isLoading) {
        LoadingSkeleton(modifier = modifier.fillMaxSize())
        return
    }

    var targetExpanded by remember { mutableStateOf(false) }
    var typeExpanded by remember { mutableStateOf(false) }
    var projectionExpanded by remember { mutableStateOf(false) }
    var sensitivityExpanded by remember { mutableStateOf(false) }
    var groupExpanded by remember { mutableStateOf(false) }
    var advancedExpanded by remember { mutableStateOf(state.projectionMode == "vcard") }
    var confirmingDelete by remember { mutableStateOf(false) }
    // ADR 0046: from v1.9.0 the delete call retires the field and keeps its values; a v1.8.x
    // server hard-deletes it with every saved value, so say so instead of promising a restore.
    val retires = isServerFeatureSupported(ServerFeature.CUSTOM_FIELD_LIFECYCLE)

    // An existing vCard-projected field opens with Advanced expanded, and choosing vCard
    // projection later keeps the vCard property name reachable.
    LaunchedEffect(state.projectionMode) {
        if (state.projectionMode == "vcard") advancedExpanded = true
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        state.migration?.let { MigrationDefineBanner(it.oldLabel) }
        if (state.migration == null) {
            state.guardedEditRefusal?.let { GuardedEditRefusalCard(it, onMigrate) }
        }
        // Issue #2527: entity-targeted fields need `/entities` (v1.7.0). Older servers only know
        // contact fields, so there is nothing to choose.
        if (isServerFeatureSupported(ServerFeature.ENTITIES)) {
            ExposedDropdownMenuBox(
                expanded = targetExpanded,
                onExpandedChange = { targetExpanded = it && !state.isKeyLocked }
            ) {
                ThemedOutlinedTextField(
                    value = stringResource(fieldTargetLabelRes(state.target)),
                    onValueChange = {},
                    readOnly = true,
                    enabled = !state.isKeyLocked,
                    label = { Text(stringResource(R.string.settings_custom_fields_applies_to)) },
                    supportingText = if (state.isKeyLocked) {
                        { Text(stringResource(R.string.settings_custom_fields_applies_to_hint)) }
                    } else {
                        null
                    },
                    trailingIcon = {
                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = targetExpanded)
                    },
                    modifier = Modifier.fillMaxWidth().menuAnchor(
                        ExposedDropdownMenuAnchorType.PrimaryNotEditable
                    )
                )
                ExposedDropdownMenu(
                    expanded = targetExpanded,
                    onDismissRequest = { targetExpanded = false }
                ) {
                    FIELD_TARGETS.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(stringResource(fieldTargetLabelRes(option))) },
                            onClick = {
                                onTargetChange(option)
                                targetExpanded = false
                            },
                            modifier = Modifier.menuItemFocusRing()
                        )
                    }
                }
            }
        }
        ThemedOutlinedTextField(
            value = state.label,
            onValueChange = onLabelChange,
            label = { Text(stringResource(R.string.settings_custom_fields_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        ThemedOutlinedTextField(
            value = state.key,
            onValueChange = onKeyChange,
            enabled = !state.isKeyLocked,
            label = { Text(stringResource(R.string.settings_custom_fields_key)) },
            supportingText = { Text(stringResource(R.string.settings_custom_fields_key_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        GroupField(
            value = state.group,
            suggestions = state.groupSuggestions,
            expanded = groupExpanded,
            onExpandedChange = { groupExpanded = it },
            onValueChange = onGroupChange,
            hint = stringResource(
                if (state.target == FIELD_TARGET_CONTACT) {
                    R.string.settings_custom_fields_group_hint
                } else {
                    R.string.settings_custom_fields_group_hint_entity
                }
            )
        )

        ExposedDropdownMenuBox(expanded = typeExpanded, onExpandedChange = { typeExpanded = it }) {
            ThemedOutlinedTextField(
                value = stringResource(fieldTypeLabelRes(state.type)),
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.settings_custom_fields_type)) },
                trailingIcon = {
                    ExposedDropdownMenuDefaults.TrailingIcon(
                        expanded = typeExpanded
                    )
                },
                modifier = Modifier.fillMaxWidth().menuAnchor(
                    ExposedDropdownMenuAnchorType.PrimaryNotEditable
                )
            )
            ExposedDropdownMenu(
                expanded = typeExpanded,
                onDismissRequest = { typeExpanded = false }
            ) {
                FIELD_TYPES.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(stringResource(fieldTypeLabelRes(option))) },
                        onClick = {
                            onTypeChange(option)
                            typeExpanded = false
                        },
                        modifier = Modifier.menuItemFocusRing()
                    )
                }
            }
        }

        ListItem(
            modifier = Modifier.focusRing(placement = FocusRingPlacement.Inside).toggleable(
                value = state.multi,
                onValueChange = onMultiChange,
                role = Role.Switch
            ),
            trailingContent = {
                Switch(
                    checked = state.multi,
                    onCheckedChange = null,
                    modifier = Modifier.focusRing(shape = CircleShape)
                )
            }
        ) { Text(stringResource(R.string.settings_custom_fields_multi)) }

        when (state.type) {
            "string", "text" -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ThemedOutlinedTextField(
                    value = state.maxLength,
                    onValueChange = onMaxLengthChange,
                    label = { Text(stringResource(R.string.settings_custom_fields_max_length)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                ThemedOutlinedTextField(
                    value = state.pattern,
                    onValueChange = onPatternChange,
                    label = { Text(stringResource(R.string.settings_custom_fields_pattern)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            "number" -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ThemedOutlinedTextField(
                    value = state.min,
                    onValueChange = onMinChange,
                    label = { Text(stringResource(R.string.settings_custom_fields_min)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                ThemedOutlinedTextField(
                    value = state.max,
                    onValueChange = onMaxChange,
                    label = { Text(stringResource(R.string.settings_custom_fields_max)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            "enum" -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.settings_custom_fields_enum_values),
                    style = MaterialTheme.typography.titleSmall
                )
                state.enumValues.forEachIndexed { index, value ->
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        ThemedOutlinedTextField(
                            value = value,
                            onValueChange = { onUpdateEnumValue(index, it) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        AccessibleIconButton(onClick = { onRemoveEnumValue(index) }) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = stringResource(
                                    R.string.settings_custom_fields_remove_value
                                )
                            )
                        }
                    }
                }
                TextButton(onClick = onAddEnumValue, modifier = Modifier.buttonFocusRing()) {
                    Icon(
                        Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 4.dp)
                    )
                    Text(stringResource(R.string.settings_custom_fields_add_value))
                }
            }
        }

        // Entity definitions never project into a vCard, so there is nothing advanced to set.
        if (state.canProject) {
            SettingsNavigationRow(
                title = stringResource(R.string.settings_custom_fields_advanced),
                onClick = { advancedExpanded = !advancedExpanded },
                supporting = stringResource(R.string.settings_custom_fields_advanced_hint)
            )
            if (advancedExpanded) {
                ExposedDropdownMenuBox(
                    expanded = projectionExpanded,
                    onExpandedChange = { projectionExpanded = it }
                ) {
                    ThemedOutlinedTextField(
                        value = if (state.projectionMode == "vcard") {
                            stringResource(R.string.settings_custom_fields_projection_vcard)
                        } else {
                            stringResource(R.string.settings_custom_fields_projection_internal)
                        },
                        onValueChange = {},
                        readOnly = true,
                        label = {
                            Text(
                                stringResource(R.string.settings_custom_fields_projection)
                            )
                        },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(
                                expanded = projectionExpanded
                            )
                        },
                        modifier = Modifier.fillMaxWidth().menuAnchor(
                            ExposedDropdownMenuAnchorType.PrimaryNotEditable
                        )
                    )
                    ExposedDropdownMenu(
                        expanded = projectionExpanded,
                        onDismissRequest = { projectionExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        R.string.settings_custom_fields_projection_internal
                                    )
                                )
                            },
                            onClick = {
                                onProjectionModeChange(
                                    "internal"
                                )
                                projectionExpanded = false
                            },
                            modifier = Modifier.menuItemFocusRing()
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(R.string.settings_custom_fields_projection_vcard)
                                )
                            },
                            onClick = {
                                onProjectionModeChange("vcard")
                                projectionExpanded = false
                            },
                            modifier = Modifier.menuItemFocusRing()
                        )
                    }
                }
                if (state.projectionMode == "vcard") {
                    ThemedOutlinedTextField(
                        value = state.vcardName,
                        onValueChange = onVcardNameChange,
                        label = {
                            Text(
                                stringResource(R.string.settings_custom_fields_vcard_name)
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        ExposedDropdownMenuBox(
            expanded = sensitivityExpanded,
            onExpandedChange = { sensitivityExpanded = it }
        ) {
            ThemedOutlinedTextField(
                value = stringResource(sensitivityLabelRes(state.sensitivity)),
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.settings_custom_fields_sensitivity)) },
                trailingIcon = {
                    ExposedDropdownMenuDefaults.TrailingIcon(
                        expanded = sensitivityExpanded
                    )
                },
                modifier = Modifier.fillMaxWidth().menuAnchor(
                    ExposedDropdownMenuAnchorType.PrimaryNotEditable
                )
            )
            ExposedDropdownMenu(
                expanded = sensitivityExpanded,
                onDismissRequest = { sensitivityExpanded = false }
            ) {
                listOf("normal", "private", "secret").forEach { option ->
                    DropdownMenuItem(
                        text = { Text(stringResource(sensitivityLabelRes(option))) },
                        onClick = {
                            onSensitivityChange(option)
                            sensitivityExpanded = false
                        },
                        modifier = Modifier.menuItemFocusRing()
                    )
                }
            }
        }
        if (state.isEdit && state.migration == null) {
            OutlinedButton(
                onClick = { confirmingDelete = true },
                enabled = !state.isDeleting,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("delete-field-definition").buttonFocusRing()
            ) {
                if (state.isDeleting) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 8.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                }
                Text(
                    stringResource(
                        if (retires) {
                            R.string.settings_custom_fields_retire_button
                        } else {
                            R.string.settings_custom_fields_delete_button
                        }
                    ),
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }

    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = {
                Text(
                    stringResource(
                        if (retires) {
                            R.string.settings_custom_fields_retire_title
                        } else {
                            R.string.settings_custom_fields_delete_title
                        }
                    )
                )
            },
            text = {
                Text(
                    stringResource(
                        if (retires) {
                            R.string.settings_custom_fields_retire_confirm
                        } else {
                            R.string.settings_custom_fields_delete_confirm
                        },
                        state.label
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !state.isDeleting,
                    onClick = {
                        confirmingDelete = false
                        onDelete()
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(
                        stringResource(
                            if (retires) {
                                R.string.settings_custom_fields_retire_action
                            } else {
                                R.string.action_delete
                            }
                        ),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmingDelete = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

/**
 * ADR 0046 guarded-edit refusal: the translated reason (with the incompatible count where the
 * server sent one, never a value) plus the way forward — create a new field, then retire this one.
 * Announced politely so TalkBack reads it when a save is refused.
 */
@Composable
private fun GuardedEditRefusalCard(refusal: ApiError, onMigrate: () -> Unit) {
    val details = refusal.guardedEditDetails()
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("guarded-edit-refusal")
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(text = refusal.localizedMessage(), style = MaterialTheme.typography.bodyMedium)
            Text(
                text = stringResource(R.string.settings_custom_fields_migrate_refusal_hint),
                style = MaterialTheme.typography.bodyMedium
            )
            if (details.count > 0) {
                Text(
                    text = pluralStringResource(
                        R.plurals.settings_custom_fields_migrate_existing_values,
                        details.count,
                        details.count
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (details.entityIds.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.settings_custom_fields_migrate_sample_ids,
                        details.entityIds.joinToString(", ")
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Button(
                onClick = onMigrate,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("migrate-to-new-field")
                    .buttonFocusRing()
            ) {
                Text(stringResource(R.string.settings_custom_fields_migrate_action))
            }
        }
    }
}

/** The define step's banner: what is being migrated and that nothing changes until confirmed. */
@Composable
private fun MigrationDefineBanner(oldLabel: String) {
    Text(
        text = stringResource(R.string.settings_custom_fields_migrate_define_hint, oldLabel),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.testTag("migration-define-hint")
    )
}

/**
 * Issue #1731: the optional "Group" field — free text with the user's existing labels as
 * suggestions (an editable exposed dropdown). Only suggestions that match what's typed are
 * listed, and the menu stays closed when there is nothing to suggest.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupField(
    value: String,
    suggestions: List<String>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onValueChange: (String) -> Unit,
    hint: String
) {
    val matches = suggestions.filter { it != value && it.contains(value.trim(), ignoreCase = true) }
    ExposedDropdownMenuBox(
        expanded = expanded && matches.isNotEmpty(),
        onExpandedChange = onExpandedChange
    ) {
        ThemedOutlinedTextField(
            value = value,
            onValueChange = {
                onValueChange(it)
                onExpandedChange(true)
            },
            label = { Text(stringResource(R.string.settings_custom_fields_group)) },
            supportingText = { Text(hint) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().menuAnchor(
                ExposedDropdownMenuAnchorType.PrimaryEditable
            )
        )
        ExposedDropdownMenu(
            expanded = expanded && matches.isNotEmpty(),
            onDismissRequest = { onExpandedChange(false) }
        ) {
            matches.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        onValueChange(option)
                        onExpandedChange(false)
                    },
                    modifier = Modifier.menuItemFocusRing()
                )
            }
        }
    }
}
