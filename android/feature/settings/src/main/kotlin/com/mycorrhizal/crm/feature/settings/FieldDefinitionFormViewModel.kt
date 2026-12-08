package com.mycorrhizal.crm.feature.settings

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.FieldDefinitionRepository
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.FIELD_GROUP_MAX_LENGTH
import com.mycorrhizal.crm.model.network.FieldConstraints
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.model.network.FieldDefinitionInput
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationInput
import com.mycorrhizal.crm.model.network.fieldGroupSuggestions
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val PROJECTION_INTERNAL = "internal"
private const val PROJECTION_VCARD = "vcard"
private const val PROJECTION_VCARD_PREFIX = "vcard:X-"
const val FIELD_SENSITIVITY_NORMAL = "normal"

/** What a custom field definition applies to (#2499; mirror of the backend `target` oneof). */
const val FIELD_TARGET_CONTACT = "contact"
val FIELD_TARGETS: List<String> = listOf(FIELD_TARGET_CONTACT, "organisation", "place", "pet")

/**
 * Issue #830: create/edit form state, direct port of web's `FieldDefinitionDialog`'s `FormState`
 * (`frontend/src/components/FieldDefinitionDialog.tsx:36-64`). [key] is disabled in the UI once
 * [isEdit] — the backend ignores a changed key on update anyway (see `FieldDefinitionInput`'s doc
 * comment), so the form never even offers to change it.
 */
data class FieldDefinitionFormState(
    val fieldDefinitionId: String? = null,
    val label: String = "",
    val key: String = "",
    /** "Applies to": contact or an entity kind; fixed once the definition exists. */
    val target: String = FIELD_TARGET_CONTACT,
    val type: String = "string",
    val multi: Boolean = false,
    val min: String = "",
    val max: String = "",
    val maxLength: String = "",
    val pattern: String = "",
    val enumValues: List<String> = emptyList(),
    val projectionMode: String = PROJECTION_INTERNAL,
    val vcardName: String = "",
    val sensitivity: String = FIELD_SENSITIVITY_NORMAL,
    /** Optional display-only group label (issue #1731); blank = ungrouped. */
    val group: String = "",
    /** The user's existing group labels, offered as suggestions (free entry still allowed). */
    val groupSuggestions: List<String> = emptyList(),
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val isDeleting: Boolean = false,
    @StringRes val errorRes: Int? = null,
    val error: ApiError? = null,
    /**
     * ADR 0046 guarded-edit refusal (type/multi locked once values exist, or constraints the
     * existing values would break). Kept apart from [error] so it stays on screen beside the
     * "create a new field" pointer instead of vanishing with a snackbar. Carries only the reason
     * code and the incompatible count, never a value.
     */
    val guardedEditRefusal: ApiError? = null,
    /**
     * Issue #3377 (ADR 0046 decision 2): the breaking-change migration in progress, or null.
     * While set, [key] and [target] are editable (they seed the NEW definition) and [isEdit] still
     * names the old one.
     */
    val migration: FieldMigrationState? = null,
    /** Issue #1751: the editable state the form opened with, for [isDirty]. */
    val baseline: FieldDefinitionFormState? = null
) {
    val isEdit: Boolean get() = fieldDefinitionId != null

    /** The key (and target) are fixed once a definition exists, except for a migration's new one. */
    val isKeyLocked: Boolean get() = isEdit && migration == null

    /** Only a contact definition may project into a vCard (ADR 0043 decision 5). */
    val canProject: Boolean get() = target == FIELD_TARGET_CONTACT

    val isDirty: Boolean get() = baseline != null && editableSnapshot() != baseline

    private fun editableSnapshot(): FieldDefinitionFormState = copy(
        groupSuggestions = emptyList(),
        isLoading = false,
        isSaving = false,
        isDeleting = false,
        errorRes = null,
        error = null,
        guardedEditRefusal = null,
        migration = null,
        baseline = null
    )

    fun snapshotForBaseline(): FieldDefinitionFormState = editableSnapshot()

    /** Validation order/messages mirror `FieldDefinitionDialog.tsx:122-138` exactly. */
    fun validate(): Int? = when {
        label.isBlank() -> R.string.settings_custom_fields_error_label_required

        group.trim().length > FIELD_GROUP_MAX_LENGTH -> R.string.settings_custom_fields_error_group_too_long

        !isKeyLocked && key.isBlank() -> R.string.settings_custom_fields_error_key_required

        type == "enum" && enumValues.none {
            it.isNotBlank()
        } -> R.string.settings_custom_fields_error_enum_required

        canProject && projectionMode == PROJECTION_VCARD && vcardName.isBlank() ->
            R.string.settings_custom_fields_error_vcard_name_required

        else -> null
    }

    /** Builds the request body — only the constraint fields relevant to [type] are populated,
     *  mirroring `FieldDefinitionDialog.tsx:140-153`'s conditional constraint-building exactly. */
    fun toInput(): FieldDefinitionInput {
        val constraints = FieldConstraints(
            min = if (type == "number") min.toDoubleOrNull() else null,
            max = if (type == "number") max.toDoubleOrNull() else null,
            maxLength = if (type == "string" || type == "text") maxLength.toIntOrNull() else null,
            pattern = if (type == "string" ||
                type == "text"
            ) {
                pattern.trim().ifBlank { null }
            } else {
                null
            },
            values = if (type == "enum") {
                enumValues.map { it.trim() }.filter { it.isNotBlank() }.ifEmpty { null }
            } else {
                null
            },
            multi = multi
        )
        val projection = if (canProject && projectionMode == PROJECTION_VCARD) {
            "$PROJECTION_VCARD_PREFIX${vcardName.trim()}"
        } else {
            "internal-only"
        }
        return FieldDefinitionInput(
            label = label.trim(),
            key = key.trim(),
            // Immutable server-side (rejected when changed), so an edit never sends it.
            target = if (isKeyLocked) null else target,
            type = type,
            constraints = constraints,
            projection = projection,
            sensitivity = sensitivity,
            // Always sent (never null) so an edit can't silently keep a group the user cleared:
            // the server treats an omitted key as "keep", "" as "clear".
            group = group.trim()
        )
    }

    /** Prefills the form from a loaded [definition] — the inverse of [toInput], mirroring
     *  `FieldDefinitionDialog.tsx:82-106`'s edit-mode `useEffect`. */
    fun fromDefinition(definition: FieldDefinition): FieldDefinitionFormState {
        val constraints = definition.constraints ?: FieldConstraints()
        val projection = definition.projection ?: "internal-only"
        return copy(
            fieldDefinitionId = definition.id,
            label = definition.label.orEmpty(),
            key = definition.key.orEmpty(),
            target = definition.target?.takeIf { it.isNotBlank() } ?: FIELD_TARGET_CONTACT,
            type = definition.type ?: "string",
            multi = constraints.multi,
            min = constraints.min?.let { formatConstraintNumber(it) } ?: "",
            max = constraints.max?.let { formatConstraintNumber(it) } ?: "",
            maxLength = constraints.maxLength?.toString() ?: "",
            pattern = constraints.pattern.orEmpty(),
            enumValues = constraints.values.orEmpty(),
            projectionMode = if (projection.startsWith(
                    "vcard:"
                )
            ) {
                PROJECTION_VCARD
            } else {
                PROJECTION_INTERNAL
            },
            vcardName = projection.removePrefix(PROJECTION_VCARD_PREFIX),
            sensitivity = definition.sensitivity ?: FIELD_SENSITIVITY_NORMAL,
            group = definition.group
        )
    }
}

/** Renders a constraint `Double` without a trailing ".0" for a whole number, matching how the
 *  user is expected to have typed it (mirrors `FieldDefinition.kt`'s `scalarValueDisplay`). */
private fun formatConstraintNumber(value: Double): String = if (value == Math.floor(
        value
    ) && !value.isInfinite()
) {
    value.toLong().toString()
} else {
    value.toString()
}

sealed interface FieldDefinitionFormEvent {
    data object Saved : FieldDefinitionFormEvent
    data object Deleted : FieldDefinitionFormEvent
}

@HiltViewModel
class FieldDefinitionFormViewModel @Inject constructor(
    private val repository: FieldDefinitionRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val fieldDefinitionId: String? = run {
        val raw: Any? = savedStateHandle["fieldDefinitionId"]
        (raw as? String)?.takeIf { it.isNotBlank() }
    }

    private val _uiState = MutableStateFlow(
        FieldDefinitionFormState(fieldDefinitionId = fieldDefinitionId)
            .let { it.copy(baseline = it.snapshotForBaseline()) }
    )
    val uiState: StateFlow<FieldDefinitionFormState> = _uiState.asStateFlow()

    private val _events = MutableStateFlow<FieldDefinitionFormEvent?>(null)
    val events: StateFlow<FieldDefinitionFormEvent?> = _events

    init {
        if (fieldDefinitionId != null) loadExisting(fieldDefinitionId)
        loadGroupSuggestions()
    }

    /** Best-effort: a failure just means no suggestions, free entry still works. */
    private fun loadGroupSuggestions() {
        viewModelScope.launch {
            repository.list().foldApiError(
                onSuccess = { definitions ->
                    _uiState.update {
                        it.copy(
                            groupSuggestions = fieldGroupSuggestions(definitions)
                        )
                    }
                },
                onError = { }
            )
        }
    }

    private fun loadExisting(id: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorRes = null, error = null) }
            repository.get(id).foldApiError(
                onSuccess = { definition ->
                    _uiState.update { state ->
                        val loaded = state.fromDefinition(definition).copy(isLoading = false)
                        loaded.copy(baseline = loaded.snapshotForBaseline())
                    }
                },
                onError = { error ->
                    _uiState.update { it.copy(isLoading = false, error = error) }
                }
            )
        }
    }

    fun onLabelChange(value: String) = _uiState.update { it.copy(label = value) }
    fun onKeyChange(value: String) =
        _uiState.update { if (it.isKeyLocked) it else it.copy(key = value) }
    fun onTargetChange(value: String) =
        _uiState.update { if (it.isKeyLocked) it else it.copy(target = value) }
    fun onTypeChange(value: String) = _uiState.update { it.copy(type = value) }
    fun onMultiChange(value: Boolean) = _uiState.update { it.copy(multi = value) }
    fun onMinChange(value: String) = _uiState.update { it.copy(min = value) }
    fun onMaxChange(value: String) = _uiState.update { it.copy(max = value) }
    fun onMaxLengthChange(value: String) = _uiState.update { it.copy(maxLength = value) }
    fun onPatternChange(value: String) = _uiState.update { it.copy(pattern = value) }
    fun onProjectionModeChange(value: String) = _uiState.update { it.copy(projectionMode = value) }
    fun onVcardNameChange(value: String) = _uiState.update { it.copy(vcardName = value) }
    fun onSensitivityChange(value: String) = _uiState.update { it.copy(sensitivity = value) }
    fun onGroupChange(value: String) = _uiState.update { it.copy(group = value) }

    fun addEnumValue() = _uiState.update { it.copy(enumValues = it.enumValues + "") }
    fun updateEnumValue(index: Int, value: String) = _uiState.update {
        it.copy(enumValues = it.enumValues.mapIndexed { i, v -> if (i == index) value else v })
    }
    fun removeEnumValue(index: Int) = _uiState.update {
        it.copy(enumValues = it.enumValues.filterIndexed { i, _ -> i != index })
    }

    fun onErrorShown() = _uiState.update { it.copy(errorRes = null, error = null) }

    fun save() {
        val state = _uiState.value
        if (state.isSaving) return
        when (state.migration?.step) {
            MigrationStep.Define -> return reviewMigration()
            MigrationStep.Review -> return applyMigration()
            MigrationStep.Done -> return
            null -> Unit
        }

        val problem = state.validate()
        if (problem != null) {
            _uiState.update { it.copy(errorRes = problem, error = null) }
            return
        }

        val input = state.toInput()
        _uiState.update {
            it.copy(isSaving = true, errorRes = null, error = null, guardedEditRefusal = null)
        }
        viewModelScope.launch {
            val result = if (state.fieldDefinitionId != null) {
                repository.update(state.fieldDefinitionId, input)
            } else {
                repository.create(input)
            }
            result.foldApiError(
                onSuccess = {
                    _uiState.update { it.copy(isSaving = false) }
                    _events.value = FieldDefinitionFormEvent.Saved
                },
                onError = { error ->
                    _uiState.update {
                        if (error.isGuardedEditRefusal()) {
                            it.copy(isSaving = false, guardedEditRefusal = error)
                        } else {
                            it.copy(isSaving = false, error = error)
                        }
                    }
                }
            )
        }
    }

    /**
     * Issue #1775: delete lives on the edit screen now, not as a per-row list action.
     * Emits [FieldDefinitionFormEvent.Deleted] so the caller can pop back; a failure keeps
     * the form open and surfaces the error like a save failure.
     */
    fun delete() {
        val id = _uiState.value.fieldDefinitionId ?: return
        if (_uiState.value.isDeleting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isDeleting = true, errorRes = null, error = null) }
            repository.delete(id).foldApiError(
                onSuccess = {
                    _uiState.update { it.copy(isDeleting = false) }
                    _events.value = FieldDefinitionFormEvent.Deleted
                },
                onError = { error ->
                    _uiState.update { it.copy(isDeleting = false, error = error) }
                }
            )
        }
    }

    // --- Issue #3377: breaking-change migration (ADR 0046 decision 2) -------------------------

    private fun updateMigration(transform: (FieldMigrationState) -> FieldMigrationState) =
        _uiState.update { state ->
            state.migration?.let { state.copy(migration = transform(it)) } ?: state
        }

    /**
     * Enters the define step from a refused guarded edit: the form keeps what the user typed, with
     * a suggested new key. Writes nothing.
     */
    fun startMigration() {
        val state = _uiState.value
        val oldId = state.fieldDefinitionId ?: return
        if (state.guardedEditRefusal == null || state.migration != null) return
        _uiState.update {
            it.copy(
                key = suggestMigrationKey(it.key),
                error = null,
                errorRes = null,
                migration = FieldMigrationState(
                    oldId = oldId,
                    oldLabel = state.label,
                    oldKey = state.key
                )
            )
        }
    }

    /**
     * Backs out one step, writing nothing. From review it returns to the define step; from define
     * it restores the old key and drops the migration, leaving the refused edit on screen.
     */
    fun cancelMigration() {
        val migration = _uiState.value.migration ?: return
        if (migration.isApplying || migration.isRetiring) return
        when (migration.step) {
            MigrationStep.Review -> updateMigration {
                it.copy(
                    step = MigrationStep.Define,
                    preview = null,
                    previewCurrent = false,
                    confirmed = false,
                    error = null
                )
            }

            MigrationStep.Define -> _uiState.update {
                it.copy(key = migration.oldKey, migration = null)
            }

            MigrationStep.Done -> Unit
        }
    }

    /** Validates the new definition, moves to review, and computes the first preview. */
    fun reviewMigration() {
        val state = _uiState.value
        if (state.migration?.step != MigrationStep.Define) return
        val problem = state.validate()
        if (problem != null) {
            _uiState.update { it.copy(errorRes = problem, error = null) }
            return
        }
        updateMigration { it.copy(step = MigrationStep.Review, error = null) }
        refreshPreview()
    }

    fun addMappingRow() = updateMigration {
        it.copy(
            rows = it.rows + MigrationMappingRow(it.nextRowId, "", ""),
            nextRowId = it.nextRowId + 1,
            previewCurrent = false,
            confirmed = false
        )
    }

    fun updateMappingRow(id: Int, from: String, to: String) = updateMigration {
        it.copy(
            rows = it.rows.map { row -> if (row.id == id) row.copy(from = from, to = to) else row },
            previewCurrent = false,
            confirmed = false
        )
    }

    fun removeMappingRow(id: Int) = updateMigration {
        it.copy(
            rows = it.rows.filterNot { row -> row.id == id },
            previewCurrent = false,
            confirmed = false
        )
    }

    fun onMigrationConfirmChange(confirmed: Boolean) = updateMigration {
        it.copy(confirmed = confirmed && it.previewCurrent)
    }

    private fun migrationInput(state: FieldDefinitionFormState): FieldDefinitionMigrationInput {
        val rows = state.migration?.rows.orEmpty()
        return FieldDefinitionMigrationInput(
            newDefinition = state.toInput(),
            mapping = buildMigrationMapping(
                rows,
                state.type,
                state.multi
            ).takeIf { it.isNotEmpty() }
        )
    }

    /** Read-only: asks the server what the migration would do. Never writes. */
    fun refreshPreview() {
        val state = _uiState.value
        val migration = state.migration ?: return
        if (migration.step != MigrationStep.Review || migration.isPreviewing ||
            migration.isApplying
        ) {
            return
        }
        val input = migrationInput(state)
        updateMigration {
            it.copy(isPreviewing = true, error = null, confirmed = false, previewCurrent = false)
        }
        viewModelScope.launch {
            repository.previewMigration(migration.oldId, input).foldApiError(
                onSuccess = { preview ->
                    updateMigration {
                        it.copy(isPreviewing = false, preview = preview, previewCurrent = true)
                    }
                },
                onError = { error ->
                    updateMigration {
                        it.copy(isPreviewing = false, error = error, errorIsApply = false)
                    }
                }
            )
        }
    }

    /**
     * Applies the migration. Only reachable after an explicit confirmation of a current preview;
     * a failure (including a server rollback) is shown and nothing is reported as applied.
     */
    fun applyMigration() {
        val state = _uiState.value
        val migration = state.migration ?: return
        if (!migration.canApply) return
        val input = migrationInput(state)
        updateMigration { it.copy(isApplying = true, error = null) }
        viewModelScope.launch {
            repository.migrate(migration.oldId, input).foldApiError(
                onSuccess = { result ->
                    updateMigration {
                        it.copy(isApplying = false, step = MigrationStep.Done, result = result)
                    }
                },
                onError = { error ->
                    updateMigration {
                        it.copy(isApplying = false, error = error, errorIsApply = true)
                    }
                }
            )
        }
    }

    /** After a successful apply: retire the old definition (the #3378 retire flow), then close. */
    fun retireOldField() {
        val migration = _uiState.value.migration ?: return
        if (migration.step != MigrationStep.Done || migration.isRetiring) return
        updateMigration { it.copy(isRetiring = true) }
        viewModelScope.launch {
            repository.delete(migration.oldId).foldApiError(
                onSuccess = {
                    updateMigration { it.copy(isRetiring = false) }
                    _events.value = FieldDefinitionFormEvent.Saved
                },
                onError = { error ->
                    updateMigration { it.copy(isRetiring = false) }
                    _uiState.update { it.copy(error = error) }
                }
            )
        }
    }

    /** After a successful apply: leave the old field as it is and close. */
    fun keepOldField() {
        if (_uiState.value.migration?.step != MigrationStep.Done) return
        _events.value = FieldDefinitionFormEvent.Saved
    }

    fun onEventShown() {
        _events.value = null
    }
}

/**
 * True for the two ADR 0046 refusals of an in-place edit: the type or multi setting is locked
 * because values exist, or a narrower constraint would invalidate [count] existing values.
 * Mirrors `ErrorReasonCode.CONTACT_FIELD_DEFINITION_SHAPE_IMMUTABLE` / `..._CONSTRAINTS_INCOMPATIBLE`.
 */
internal fun ApiError.isGuardedEditRefusal(): Boolean {
    val code = (this as? ApiError.Client)?.reason?.code
    return code == ErrorReasonCode.CONTACT_FIELD_DEFINITION_SHAPE_IMMUTABLE ||
        code == ErrorReasonCode.CONTACT_FIELD_DEFINITION_CONSTRAINTS_INCOMPATIBLE
}
