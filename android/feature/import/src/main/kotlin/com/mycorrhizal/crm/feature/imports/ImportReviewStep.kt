package com.mycorrhizal.crm.feature.imports

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.model.network.ImportDiagnostic
import com.mycorrhizal.crm.model.network.ImportMergeDiff
import com.mycorrhizal.crm.model.network.ImportRowEdit
import com.mycorrhizal.crm.model.network.ImportRowPreview
import com.mycorrhizal.crm.model.util.DateFieldInput
import com.mycorrhizal.crm.model.util.DateFieldMode
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.DateField
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.contactFieldLabel
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.isServerFeatureSupported

/**
 * T96: the shared per-row merge-decision review step, used by the VCF, CSV, Meerkat, bundle and
 * device-contacts import screens. Each row shows the contact, its match/diff summary (what
 * "Merge" will change) and its decision: Keep / Skip for a row without a duplicate, Keep both /
 * Merge / Discard new for a duplicate (issue #2185). The chips under the header filter the list
 * to new rows, duplicates or errors (issue #2184). Error rows can be fixed in place when the
 * flow passes [onRowEditSave] (issue #2186; only the CSV/VCF/records confirm endpoints accept
 * `row_edits`). The confirm button reports the number of decisions that will be applied.
 */
@Composable
fun ImportReviewStep(
    rows: List<ImportRowPreview>,
    rowActions: Map<Int, String>,
    onRowActionChange: (Int, String) -> Unit,
    onResolveAll: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    rowEdits: Map<Int, ImportRowEdit> = emptyMap(),
    onRowEditSave: ((ImportRowEdit) -> Unit)? = null,
    fileDiagnostics: List<ImportDiagnostic> = emptyList()
) {
    var filter by rememberSaveable { mutableStateOf<ImportReviewFilter?>(null) }
    val conflictsRemaining = rows.count { row ->
        row.validationErrors.isEmpty() &&
            (row.duplicateMatch != null || row.batchDuplicateOf != null) &&
            (rowActions[row.rowIndex] ?: row.suggestedAction) == row.suggestedAction
    }
    val decisions = rows.count { it.validationErrors.isEmpty() || it.rowIndex in rowEdits }
    val visibleRows = rows.filter { it.matches(filter, rowEdits) }
    // Issue #2551: a server older than v1.7.0 ignores `row_edits` and imports the original
    // invalid row when its action is "add". Offer no fix form there, so errored rows stay
    // forced to skip.
    val rowEditsSupported = isServerFeatureSupported(ServerFeature.IMPORT_ROW_EDITS)
    val rowEditSave = onRowEditSave.takeIf { rowEditsSupported }
    // Issue #2720: a server older than v1.8.0 ignores the `birthday`/`anniversary` fields of a
    // row edit, so the date rows are offered only when it understands them.
    val dateEditsSupported = isServerFeatureSupported(ServerFeature.IMPORT_ROW_DATE_EDITS)

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = if (conflictsRemaining > 0) {
                pluralStringResource(
                    R.plurals.import_review_remaining,
                    conflictsRemaining,
                    conflictsRemaining
                )
            } else {
                stringResource(R.string.import_review_no_conflicts)
            },
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
        FileDiagnosticsNotice(fileDiagnostics)
        // Nothing to resolve without a duplicate row (issue #2630).
        if (rows.any { it.duplicateMatch != null || it.batchDuplicateOf != null }) {
            TextButton(
                onClick = onResolveAll,
                modifier = Modifier.padding(horizontal = 8.dp).buttonFocusRing()
            ) {
                Text(stringResource(R.string.import_resolve_all))
            }
        }
        FilterChips(
            rows = rows,
            rowEdits = rowEdits,
            selected = filter,
            onSelect = { picked -> filter = if (filter == picked) null else picked }
        )
        LazyColumn(modifier = Modifier.weight(1f).testTag("import-review-list")) {
            items(visibleRows, key = { it.rowIndex }) { row ->
                ImportRowCard(
                    row = row,
                    action = rowActions[row.rowIndex] ?: row.suggestedAction,
                    onActionChange = { action -> onRowActionChange(row.rowIndex, action) },
                    edit = rowEdits[row.rowIndex],
                    onEditSave = rowEditSave,
                    dateEditsSupported = dateEditsSupported
                )
            }
        }
        Button(
            onClick = onConfirm,
            modifier = Modifier.fillMaxWidth().padding(16.dp).buttonFocusRing()
        ) {
            Text(stringResource(R.string.import_apply_decisions, decisions))
        }
    }
}

/** Issue #2731: file-level notices (such as "read as Windows-1252") above the row list. */
@Composable
private fun FileDiagnosticsNotice(diagnostics: List<ImportDiagnostic>) {
    if (diagnostics.isEmpty()) return
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("import-file-diagnostic")
    ) {
        diagnostics.forEach { diagnostic ->
            Text(
                text = diagnostic.localizedText(),
                style = MaterialTheme.typography.bodySmall,
                color = if (diagnostic.severity == DIAGNOSTIC_WARN) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

/** Issue #2184: tapping a chip filters the list to that group; tapping it again clears it. */
@Composable
private fun FilterChips(
    rows: List<ImportRowPreview>,
    rowEdits: Map<Int, ImportRowEdit>,
    selected: ImportReviewFilter?,
    onSelect: (ImportReviewFilter) -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        listOf(
            Triple(ImportReviewFilter.NEW, R.string.import_filter_new, "import-filter-new"),
            Triple(
                ImportReviewFilter.DUPLICATES,
                R.string.import_filter_duplicates,
                "import-filter-duplicates"
            ),
            Triple(ImportReviewFilter.ERRORS, R.string.import_filter_errors, "import-filter-errors")
        ).forEach { (filter, label, tag) ->
            FilterChip(
                selected = selected == filter,
                onClick = { onSelect(filter) },
                label = {
                    Text(stringResource(label, rows.count { it.matches(filter, rowEdits) }))
                },
                modifier = Modifier.testTag(tag).focusRing()
            )
        }
    }
}

@Composable
private fun ImportRowCard(
    row: ImportRowPreview,
    action: String,
    onActionChange: (String) -> Unit,
    edit: ImportRowEdit?,
    onEditSave: ((ImportRowEdit) -> Unit)?,
    dateEditsSupported: Boolean
) {
    // Issue #2720: the dates this row's warnings say were dropped, repairable in the fix form.
    val dateConcepts = if (dateEditsSupported) row.dateWarningConcepts() else emptyList()
    val hasErrors = row.validationErrors.isNotEmpty()
    // Issue #2186: a saved fix re-enables the decision chips for an errored row.
    val fixed = hasErrors && edit != null
    // Issue #2610: no form for an error it cannot fix (birthday, unparseable card).
    val unfixable = hasErrors && !fixed && row.hasUnfixableError()
    // Local copies so the `when` branches can smart-cast (public API property
    // from another module cannot be smart-cast directly).
    val duplicateMatch = row.duplicateMatch
    val batchDuplicateOf = row.batchDuplicateOf
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        // Issue #2611: once a fix is saved the card shows the edited values.
        val shown = if (fixed) row.withEdit(edit) else row
        Text(shown.displayName(), style = MaterialTheme.typography.bodyLarge)
        val sub = listOfNotNull(
            shown.parsedContact["email"] as? String,
            shown.parsedContact["phone"] as? String
        )
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        if (sub.isNotEmpty()) {
            Text(
                text = sub,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        when {
            // Issue #2611: the stale error is hidden once fixed; "Fix saved" below says it is
            // checked again on import.
            fixed -> Unit

            hasErrors -> row.validationErrors.forEach { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }

            duplicateMatch != null -> {
                val existing = listOfNotNull(
                    duplicateMatch.existingFirstname,
                    duplicateMatch.existingLastname
                )
                    .joinToString(" ")
                    .ifBlank { "#${duplicateMatch.existingContactId}" }
                Text(
                    text = stringResource(
                        R.string.import_matches,
                        existing,
                        stringResource(reasonRes(duplicateMatch.matchReason))
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }

            batchDuplicateOf != null -> Text(
                text = stringResource(R.string.import_batch_duplicate_of, batchDuplicateOf + 1),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
            )

            else -> Text(
                text = stringResource(R.string.import_new_contact),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        row.diagnostics?.filterNot { it.isRepairedBy(edit) }?.forEach { diagnostic ->
            // Issue #2641: adapter notes (e.g. "name taken from email"). A warning (issue #2653:
            // an invalid birthday was dropped, the row still imports) is localized by concept and
            // is not an error, so it gets the tertiary colour; info is a plain note. Not live:
            // the row's own status line carries the announcement.
            Text(
                text = diagnostic.localizedText(),
                style = MaterialTheme.typography.labelMedium,
                color = if (diagnostic.severity == DIAGNOSTIC_WARN) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.testTag("import-row-diagnostic")
            )
        }
        if (unfixable) {
            Text(
                text = stringResource(R.string.import_row_unfixable),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (onEditSave != null && (hasErrors || dateConcepts.isNotEmpty())) {
            RowFixSection(
                row = row,
                edit = edit,
                dateConcepts = dateConcepts,
                nameFixable = hasErrors,
                onSave = onEditSave
            )
        }
        row.mergeDiff?.let { MergeDiffSummary(it) }
        // #2948: the decision chips wrap onto another line as whole words at large font sizes.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 4.dp)
        ) {
            val duplicate = row.isDuplicate()
            row.availableActions().forEach { value ->
                val label = when (value) {
                    "add" -> if (duplicate) R.string.import_action_keep_both else R.string.import_action_keep
                    "update" -> R.string.import_action_merge
                    else -> if (duplicate) R.string.import_action_discard else R.string.import_action_skip
                }
                FilterChip(
                    selected = action == value,
                    onClick = { if (!hasErrors || fixed) onActionChange(value) },
                    enabled = !hasErrors || fixed,
                    label = { Text(stringResource(label)) },
                    modifier = Modifier.focusRing()
                )
            }
        }
    }
}

/** Issue #2186: inline fix form for a row that failed validation. */
@Composable
private fun RowFixSection(
    row: ImportRowPreview,
    edit: ImportRowEdit?,
    dateConcepts: List<String>,
    nameFixable: Boolean,
    onSave: (ImportRowEdit) -> Unit
) {
    var fixing by rememberSaveable(row.rowIndex) { mutableStateOf(false) }
    if (!fixing) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { fixing = true }, modifier = Modifier.buttonFocusRing()) {
                Text(
                    stringResource(
                        when {
                            edit != null -> R.string.import_row_fix_edit
                            nameFixable -> R.string.import_row_fix
                            else -> R.string.import_row_fix_date
                        }
                    )
                )
            }
            if (edit != null) {
                Text(
                    text = stringResource(R.string.import_row_fix_saved),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        return
    }
    val original = FIX_FIELDS.associateWith { (row.parsedContact[it] as? String).orEmpty() }
    val draft = remember(row.rowIndex) {
        mutableStateOf(
            FIX_FIELDS.associateWith { key ->
                when (key) {
                    "firstname" -> edit?.firstname
                    "lastname" -> edit?.lastname
                    "email" -> edit?.email
                    else -> edit?.phone
                } ?: original.getValue(key)
            }
        )
    }
    // The warned date was dropped by the importer, so the field starts empty and only a typed
    // value is sent.
    val dateDraft = remember(row.rowIndex) {
        mutableStateOf(
            dateConcepts.associateWith { concept ->
                (if (concept == DATE_BIRTHDAY) edit?.birthday else edit?.anniversary).orEmpty()
            }
        )
    }
    // Issue #3268: the date field reports a complete valid value as it is typed.
    // Saving from this form must not accept a half-typed/invalid date, and the
    // error must stay visible instead of closing the form over it.
    val dateFormat = LocalDateFormat.current
    val dateValidity = remember(row.rowIndex) { mutableStateMapOf<String, Boolean>() }
    var attemptedSave by remember(row.rowIndex) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (nameFixable) {
            FIX_FIELDS.forEach { key ->
                ThemedOutlinedTextField(
                    value = draft.value.getValue(key),
                    onValueChange = { draft.value = draft.value + (key to it) },
                    label = { Text(stringResource(fixLabelRes(key))) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("import-fix-$key")
                )
            }
        }
        dateConcepts.forEach { concept ->
            val valid = dateValidity[concept] != false
            DateField(
                value = dateDraft.value.getValue(concept),
                onValueChange = { dateDraft.value = dateDraft.value + (concept to it) },
                label = stringResource(
                    if (concept ==
                        DATE_BIRTHDAY
                    ) {
                        R.string.import_field_birthday
                    } else {
                        R.string.import_field_anniversary
                    }
                ),
                mode = DateFieldMode.PARTIAL,
                testTag = "import-fix-$concept",
                modifier = Modifier.fillMaxWidth(),
                errorText = if (attemptedSave && !valid) {
                    stringResource(
                        R.string.date_field_error_invalid,
                        DateFieldInput.pattern(dateFormat, allowYearless = true)
                    )
                } else {
                    null
                },
                onValidityChange = { dateValidity[concept] = it }
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    attemptedSave = true
                    // Issue #3268: an invalid or half-typed date is rejected in
                    // place; the field shows why and the form stays open.
                    if (dateConcepts.any { dateValidity[it] == false }) return@Button
                    // Only the fields the user actually changed are sent; "" removes an entry.
                    val changed = FIX_FIELDS.filter {
                        nameFixable &&
                            draft.value.getValue(
                                it
                            ) != original.getValue(it)
                    }
                        .associateWith { draft.value.getValue(it) }
                    onSave(
                        ImportRowEdit(
                            rowIndex = row.rowIndex,
                            firstname = changed["firstname"],
                            lastname = changed["lastname"],
                            email = changed["email"],
                            phone = changed["phone"],
                            birthday = dateDraft.value[DATE_BIRTHDAY]?.takeIf { it.isNotBlank() },
                            anniversary = dateDraft.value[DATE_ANNIVERSARY]?.takeIf { it.isNotBlank() }
                        )
                    )
                    fixing = false
                },
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.import_row_fix_save)) }
            TextButton(
                onClick = { fixing = false },
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.action_cancel)) }
        }
    }
}

private const val DATE_BIRTHDAY = "birthday"
private const val DATE_ANNIVERSARY = "anniversary"

private val FIX_FIELDS = listOf("firstname", "lastname", "email", "phone")

private fun fixLabelRes(key: String): Int = when (key) {
    "firstname" -> R.string.import_field_firstname
    "lastname" -> R.string.import_field_lastname
    "email" -> R.string.import_field_email
    else -> R.string.import_field_phone
}

@Composable
private fun MergeDiffSummary(diff: ImportMergeDiff) {
    if (diff.updated.isEmpty() && diff.added.isEmpty()) {
        Text(
            text = stringResource(R.string.import_diff_none),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    Text(
        text = stringResource(R.string.import_diff_title),
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(top = 4.dp)
    )
    diff.added.forEach { added ->
        Text(
            text = stringResource(
                R.string.import_diff_added,
                stringResource(kindRes(added.kind)),
                added.value
            ),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    diff.updated.forEach { updated ->
        Text(
            text = stringResource(
                R.string.import_diff_updated,
                contactFieldLabel(updated.field, fallback = updated.label),
                updated.old.ifBlank { "\u2014" },
                updated.new
            ),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun reasonRes(reason: String?): Int = when (reason) {
    "email" -> R.string.import_reason_email
    "name" -> R.string.import_reason_name
    "phone" -> R.string.import_reason_phone
    else -> R.string.import_reason_name
}

private fun kindRes(kind: String): Int = when (kind) {
    "email" -> R.string.import_diff_kind_email
    "phone" -> R.string.import_diff_kind_phone
    "address" -> R.string.import_diff_kind_address
    "url" -> R.string.import_diff_kind_url
    "impp" -> R.string.import_diff_kind_impp
    "online_service" -> R.string.import_diff_kind_online_service
    else -> R.string.import_diff_kind_email
}

private fun ImportRowPreview.displayName(): String {
    val first = parsedContact["firstname"] as? String
    val last = parsedContact["lastname"] as? String
    return listOfNotNull(first, last).joinToString(" ").ifBlank { "#${rowIndex + 1}" }
}
