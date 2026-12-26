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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationPreview
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

private val MinTarget = 48.dp

/**
 * Issue #3377: the review and done steps of the custom-field migration (ADR 0046 decision 2),
 * mirroring web's `MigrateFieldDialog`. Stateless: the preview is read-only counts and bounded
 * record ids (never stored values), apply needs the explicit confirmation of a current preview,
 * and the preview result and the completion are polite live regions so TalkBack announces them.
 */
@Composable
fun FieldMigrationContent(
    state: FieldDefinitionFormState,
    onAddMapping: () -> Unit,
    onUpdateMapping: (Int, String, String) -> Unit,
    onRemoveMapping: (Int) -> Unit,
    onRefreshPreview: () -> Unit,
    onConfirmChange: (Boolean) -> Unit,
    onRetireOld: () -> Unit,
    onKeepOld: () -> Unit,
    modifier: Modifier = Modifier
) {
    val migration = state.migration ?: return
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (migration.step == MigrationStep.Done) {
            DoneStep(state, migration, onRetireOld, onKeepOld)
        } else {
            ReviewStep(
                state,
                migration,
                onAddMapping,
                onUpdateMapping,
                onRemoveMapping,
                onRefreshPreview,
                onConfirmChange
            )
        }
    }
}

@Composable
private fun ReviewStep(
    state: FieldDefinitionFormState,
    migration: FieldMigrationState,
    onAddMapping: () -> Unit,
    onUpdateMapping: (Int, String, String) -> Unit,
    onRemoveMapping: (Int) -> Unit,
    onRefreshPreview: () -> Unit,
    onConfirmChange: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(
                R.string.settings_custom_fields_migrate_review_intro,
                migration.oldLabel,
                state.label
            ),
            style = MaterialTheme.typography.bodyMedium
        )

        Text(
            stringResource(R.string.settings_custom_fields_migrate_mapping_title),
            style = MaterialTheme.typography.titleSmall
        )
        Text(
            stringResource(R.string.settings_custom_fields_migrate_mapping_hint),
            style = MaterialTheme.typography.bodySmall
        )
        migration.rows.forEachIndexed { index, row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ThemedOutlinedTextField(
                    value = row.from,
                    onValueChange = { onUpdateMapping(row.id, it, row.to) },
                    label = {
                        Text(
                            stringResource(R.string.settings_custom_fields_migrate_old_value)
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                ThemedOutlinedTextField(
                    value = row.to,
                    onValueChange = { onUpdateMapping(row.id, row.from, it) },
                    label = {
                        Text(
                            stringResource(R.string.settings_custom_fields_migrate_new_value)
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                AccessibleIconButton(onClick = { onRemoveMapping(row.id) }) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = stringResource(
                            R.string.settings_custom_fields_migrate_remove_mapping,
                            index + 1
                        )
                    )
                }
            }
        }
        TextButton(
            onClick = onAddMapping,
            modifier = Modifier.defaultMinSize(minHeight = MinTarget).buttonFocusRing()
        ) {
            Icon(
                Icons.Outlined.Add,
                contentDescription = null,
                modifier = Modifier.padding(end = 4.dp)
            )
            Text(stringResource(R.string.settings_custom_fields_migrate_add_mapping))
        }

        Text(
            stringResource(R.string.settings_custom_fields_migrate_preview_title),
            style = MaterialTheme.typography.titleSmall
        )
        PreviewSummary(migration)
        OutlinedButton(
            onClick = onRefreshPreview,
            enabled = !migration.isPreviewing && !migration.isApplying,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = MinTarget)
                .testTag("migration-refresh-preview")
                .buttonFocusRing()
        ) {
            Text(stringResource(R.string.settings_custom_fields_migrate_refresh_preview))
        }

        val preview = migration.preview
        if (preview != null && migration.previewCurrent) {
            val confirmText = stringResource(
                R.string.settings_custom_fields_migrate_confirm,
                preview.migrated,
                preview.dropped
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = MinTarget)
                    .testTag("migration-confirm")
                    .focusRing(placement = FocusRingPlacement.Row)
                    .toggleable(
                        value = migration.confirmed,
                        enabled = !migration.isApplying,
                        role = Role.Checkbox,
                        onValueChange = onConfirmChange
                    )
            ) {
                Checkbox(
                    checked = migration.confirmed,
                    onCheckedChange = null,
                    modifier = Modifier.focusRing(shape = CircleShape)
                )
                Text(confirmText, modifier = Modifier.padding(start = 8.dp))
            }
        }

        migration.error?.let { error ->
            Column(
                modifier = Modifier
                    .testTag("migration-error")
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }
            ) {
                Text(
                    stringResource(
                        if (migration.errorIsApply) {
                            R.string.settings_custom_fields_migrate_apply_error
                        } else {
                            R.string.settings_custom_fields_migrate_preview_error
                        }
                    ),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    error.localizedMessage(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        if (migration.isApplying) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.padding(end = 8.dp),
                    strokeWidth = 2.dp
                )
                Text(stringResource(R.string.settings_custom_fields_migrate_applying))
            }
        }
    }
}

@Composable
private fun PreviewSummary(migration: FieldMigrationState) {
    val preview = migration.preview
    when {
        migration.isPreviewing -> Text(
            stringResource(R.string.settings_custom_fields_migrate_previewing),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )

        preview != null && migration.previewCurrent -> Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .testTag("migration-preview")
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
        ) {
            Text(
                stringResource(
                    R.string.settings_custom_fields_migrate_preview_counts,
                    preview.totalValues,
                    preview.migrated,
                    preview.dropped
                ),
                style = MaterialTheme.typography.bodyMedium
            )
            preview.dropReasons.orEmpty().entries.sortedBy { it.key }.forEach { (code, count) ->
                Text(
                    pluralStringResource(
                        R.plurals.settings_custom_fields_migrate_drop_reason_line,
                        count,
                        count,
                        stringResource(dropReasonRes(code))
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            SampleLine(
                R.string.settings_custom_fields_migrate_migrated_examples,
                preview.migratedIds()
            )
            SampleLine(
                R.string.settings_custom_fields_migrate_dropped_examples,
                preview.droppedIds()
            )
        }

        preview != null -> Text(
            stringResource(R.string.settings_custom_fields_migrate_preview_stale),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("migration-preview-stale")
        )

        else -> Unit
    }
}

private fun FieldDefinitionMigrationPreview.migratedIds(): List<String> =
    sampleMigratedEntityIds.orEmpty().take(MIGRATION_MAX_SAMPLE_IDS)

private fun FieldDefinitionMigrationPreview.droppedIds(): List<String> =
    sampleDroppedEntityIds.orEmpty().take(MIGRATION_MAX_SAMPLE_IDS)

@Composable
private fun SampleLine(res: Int, ids: List<String>) {
    if (ids.isEmpty()) return
    Text(stringResource(res, ids.joinToString(", ")), style = MaterialTheme.typography.bodySmall)
}

private fun dropReasonRes(code: String): Int = when (code) {
    MIGRATION_DROP_INVALID_VALUE -> R.string.settings_custom_fields_migrate_drop_reason_invalid_value
    MIGRATION_DROP_MULTIPLE_VALUES -> R.string.settings_custom_fields_migrate_drop_reason_multiple_values
    else -> R.string.settings_custom_fields_migrate_drop_reason_other
}

@Composable
private fun DoneStep(
    state: FieldDefinitionFormState,
    migration: FieldMigrationState,
    onRetireOld: () -> Unit,
    onKeepOld: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        var confirmingRetire by remember { mutableStateOf(false) }
        val result = migration.result
        Text(
            stringResource(
                R.string.settings_custom_fields_migrate_applied_summary,
                result?.newDefinition?.label ?: state.label,
                result?.migrated ?: 0,
                result?.dropped ?: 0
            ),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier
                .testTag("migration-applied")
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        Text(
            stringResource(
                R.string.settings_custom_fields_migrate_retire_offer_body,
                migration.oldLabel
            ),
            style = MaterialTheme.typography.bodyMedium
        )
        Button(
            onClick = { confirmingRetire = true },
            enabled = !migration.isRetiring,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = MinTarget)
                .testTag("migration-retire-old")
                .buttonFocusRing()
        ) {
            Text(stringResource(R.string.settings_custom_fields_migrate_retire_old))
        }
        OutlinedButton(
            onClick = onKeepOld,
            enabled = !migration.isRetiring,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = MinTarget)
                .testTag("migration-keep-old")
                .buttonFocusRing()
        ) {
            Text(stringResource(R.string.settings_custom_fields_migrate_keep_old))
        }

        if (confirmingRetire) {
            // The same retire confirmation the edit screen uses (#3378).
            AlertDialog(
                onDismissRequest = { confirmingRetire = false },
                title = { Text(stringResource(R.string.settings_custom_fields_retire_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.settings_custom_fields_retire_confirm,
                            migration.oldLabel
                        )
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmingRetire = false
                            onRetireOld()
                        },
                        modifier = Modifier.defaultMinSize(minHeight = MinTarget).buttonFocusRing()
                    ) {
                        Text(
                            stringResource(R.string.settings_custom_fields_retire_action),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { confirmingRetire = false },
                        modifier = Modifier.defaultMinSize(minHeight = MinTarget).buttonFocusRing()
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            )
        }
    }
}
