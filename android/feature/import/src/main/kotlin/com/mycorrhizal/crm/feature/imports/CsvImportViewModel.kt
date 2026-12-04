package com.mycorrhizal.crm.feature.imports

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.CircleInput
import com.mycorrhizal.crm.model.network.ColumnMapping
import com.mycorrhizal.crm.model.network.ImportConfirmRequest
import com.mycorrhizal.crm.model.network.ImportPreviewRequest
import com.mycorrhizal.crm.model.network.ImportPreviewResponse
import com.mycorrhizal.crm.model.network.ImportResult
import com.mycorrhizal.crm.model.network.ImportRowEdit
import com.mycorrhizal.crm.model.network.ImportUploadResponse
import com.mycorrhizal.crm.model.network.RowImportAction
import com.mycorrhizal.crm.model.network.Tag
import com.mycorrhizal.crm.model.network.TagInput
import com.mycorrhizal.crm.network.ApiClient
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

enum class CsvImportStep { PICK, MAPPING, PREVIEW, RESULT }

data class CsvImportUiState(
    val step: CsvImportStep = CsvImportStep.PICK,
    val fileName: String? = null,
    val upload: ImportUploadResponse? = null,
    /** csv_column -> contact_field ("" means "Ignore this column"), seeded from [ImportUploadResponse.suggestedMappings]. */
    val columnFields: Map<String, String> = emptyMap(),
    val preview: ImportPreviewResponse? = null,
    /** row_index -> "skip" | "add" | "update", same contract as VcfImportUiState.rowActions. */
    val rowActions: Map<Int, String> = emptyMap(),
    /** Issue #2186: row_index -> the user's fix for a row that failed validation. */
    val rowEdits: Map<Int, ImportRowEdit> = emptyMap(),
    val result: ImportResult? = null,
    /** Issue #2135: circles/tags offered for fixed assignment, and the user's selection. */
    val circles: List<Circle> = emptyList(),
    val tags: List<Tag> = emptyList(),
    val selectedCircleIds: Set<String> = emptySet(),
    val selectedTagIds: Set<String> = emptySet(),
    val isLoading: Boolean = false,
    @StringRes val errorRes: Int? = null,
    val error: ApiError? = null
)

/**
 * Issue #834: CSV-file import — pick a `.csv` file, map its columns to
 * contact fields (backend-suggested defaults, editable), review the
 * resulting preview rows (mirrors [VcfImportViewModel]'s review/confirm
 * halves via the shared [ImportReviewStep]), confirm. The one step VCF
 * doesn't need: CSV upload returns column headers + suggested mappings
 * rather than a preview directly, so a mapping round-trip
 * (`previewCsvImport`) sits between upload and review — mirrors the
 * CSV branch of web's `ImportContactsDialog.tsx`.
 */
@HiltViewModel
class CsvImportViewModel @Inject constructor(private val apiClient: ApiClient) : ViewModel() {

    private val canceller = ImportSessionCanceller(apiClient)

    private val _uiState = MutableStateFlow(CsvImportUiState())
    val uiState: StateFlow<CsvImportUiState> = _uiState.asStateFlow()

    /** Mirrors [VcfImportViewModel.onFileTooLarge] for the provider-declared-size probe. */
    fun onFileTooLarge() {
        _uiState.update { it.copy(errorRes = R.string.import_csv_error_too_large, error = null) }
    }

    /** Client-side gate matching `backend/services/import_service.go`'s `MaxCSVSize`. */
    fun onFilePicked(fileName: String, bytes: ByteArray) {
        if (_uiState.value.isLoading) return
        if (bytes.isEmpty()) {
            _uiState.update {
                it.copy(
                    errorRes = R.string.import_csv_error_invalid_file,
                    error = null
                )
            }
            return
        }
        if (bytes.size > MAX_CSV_SIZE_BYTES) {
            _uiState.update {
                it.copy(
                    errorRes = R.string.import_csv_error_too_large,
                    error = null
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    errorRes = null,
                    error = null,
                    fileName = fileName
                )
            }
            apiClient.uploadCsvImport(bytes, fileName).foldApiError(
                onSuccess = { upload ->
                    val fields = upload.suggestedMappings.associate {
                        it.csvColumn to
                            it.contactField
                    }
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            step = CsvImportStep.MAPPING,
                            upload = upload,
                            columnFields = fields
                        )
                    }
                    loadAssignables()
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    private fun loadAssignables() {
        viewModelScope.launch {
            apiClient.listCircles().foldApiError(
                onSuccess = { page -> _uiState.update { it.copy(circles = page.circles) } },
                onError = { /* the picker is optional; the import works without it */ }
            )
            apiClient.listTags().foldApiError(
                onSuccess = { page -> _uiState.update { it.copy(tags = page.tags) } },
                onError = { /* the picker is optional; the import works without it */ }
            )
        }
    }

    fun toggleCircle(id: String) {
        _uiState.update { it.copy(selectedCircleIds = it.selectedCircleIds.toggled(id)) }
    }

    fun toggleTag(id: String) {
        _uiState.update { it.copy(selectedTagIds = it.selectedTagIds.toggled(id)) }
    }

    /** Creates a circle inline (web's "Create \"name\"" option) and selects it. */
    fun createCircle(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            apiClient.createCircle(CircleInput(trimmed)).foldApiError(
                onSuccess = { circle ->
                    _uiState.update {
                        it.copy(
                            circles = it.circles + circle,
                            selectedCircleIds = it.selectedCircleIds + circle.id
                        )
                    }
                },
                onError = { error -> _uiState.update { it.copy(error = error) } }
            )
        }
    }

    fun createTag(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            apiClient.createTag(TagInput(trimmed)).foldApiError(
                onSuccess = { tag ->
                    _uiState.update {
                        it.copy(
                            tags = it.tags + tag,
                            selectedTagIds = it.selectedTagIds + tag.id
                        )
                    }
                },
                onError = { error -> _uiState.update { it.copy(error = error) } }
            )
        }
    }

    private fun Set<String>.toggled(id: String): Set<String> = if (id in
        this
    ) {
        this - id
    } else {
        this + id
    }

    fun setColumnField(csvColumn: String, contactField: String) {
        _uiState.update { it.copy(columnFields = it.columnFields + (csvColumn to contactField)) }
    }

    /** Submits the current column mapping and requests the preview. Columns mapped to "" (Ignore) are dropped. */
    fun submitMapping() {
        val upload = _uiState.value.upload ?: return
        if (_uiState.value.isLoading) return
        val mappings = upload.suggestedMappings.mapNotNull { suggested ->
            val field = _uiState.value.columnFields[suggested.csvColumn].orEmpty()
            if (field.isBlank()) {
                null
            } else {
                ColumnMapping(
                    csvColumn = suggested.csvColumn,
                    contactField = field,
                    group = suggested.group
                )
            }
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            apiClient.previewCsvImport(
                ImportPreviewRequest(
                    sessionId = upload.sessionId,
                    mappings = mappings,
                    assignCircleIds = _uiState.value.selectedCircleIds.toList().ifEmpty { null },
                    assignTagIds = _uiState.value.selectedTagIds.toList().ifEmpty { null }
                )
            ).foldApiError(
                onSuccess = { preview ->
                    val actions = preview.rows.associate { row ->
                        row.rowIndex to
                            if (row.validationErrors.isNotEmpty()) "skip" else row.suggestedAction
                    }
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            step = CsvImportStep.PREVIEW,
                            preview = preview,
                            rowActions = actions
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /** No-op for a row with validation errors until it has a saved fix — then it decides like any
     *  other row (issue #2186). */
    fun setRowAction(rowIndex: Int, action: String) {
        val row = _uiState.value.preview?.rows?.find { it.rowIndex == rowIndex } ?: return
        if (row.validationErrors.isNotEmpty() && rowIndex !in _uiState.value.rowEdits) return
        _uiState.update { it.copy(rowActions = it.rowActions + (rowIndex to action)) }
    }

    /**
     * Issue #2186: keep an errored row with the user's fix. The server re-validates at confirm
     * and reports a row that is still invalid in the result, so saving only selects "add".
     * Ignored for a row that has no validation errors.
     */
    fun saveRowEdit(edit: ImportRowEdit) {
        val row = _uiState.value.preview?.rows?.find { it.rowIndex == edit.rowIndex } ?: return
        if (row.validationErrors.isEmpty() && !edit.repairsDroppedDate()) return
        _uiState.update {
            it.copy(
                rowEdits = it.rowEdits + (edit.rowIndex to edit),
                rowActions = it.rowActions + (edit.rowIndex to "add")
            )
        }
    }

    /** "Resolve all as merged": every valid row takes its suggested action. */
    fun resolveAll() {
        val preview = _uiState.value.preview ?: return
        _uiState.update { state ->
            val next = state.rowActions.toMutableMap()
            preview.rows.forEach { row ->
                if (row.validationErrors.isEmpty()) next[row.rowIndex] = row.suggestedAction
            }
            state.copy(rowActions = next)
        }
    }

    fun confirm() {
        val preview = _uiState.value.preview ?: return
        if (_uiState.value.isLoading) return
        canceller.confirmStarted()
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            val actions = _uiState.value.rowActions.map { (rowIndex, action) ->
                RowImportAction(
                    rowIndex,
                    action
                )
            }
            apiClient.confirmImport(
                ImportConfirmRequest(
                    sessionId = preview.sessionId,
                    actions = actions,
                    assignCircleIds = _uiState.value.selectedCircleIds.toList().ifEmpty { null },
                    assignTagIds = _uiState.value.selectedTagIds.toList().ifEmpty { null },
                    rowEdits = activeRowEdits()
                )
            ).foldApiError(
                onSuccess = { result ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            step = CsvImportStep.RESULT,
                            result = result
                        )
                    }
                },
                onError = { error ->
                    if (error is ApiError.Client) canceller.confirmRefused()
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /** Only the fixes for rows still being imported; null (omitted) when there are none. */
    private fun activeRowEdits(): List<ImportRowEdit>? = _uiState.value.let { state ->
        state.rowEdits.values.filter { state.rowActions[it.rowIndex] != "skip" }.ifEmpty { null }
    }

    /**
     * Issues #2664 / #2734: discards the unconfirmed server session (the upload's, which the
     * preview echoes). Called from [onCleared], so it runs however the screen is left; also safe to
     * call directly. Never blocks or surfaces an error.
     */
    fun cancel() {
        val state = _uiState.value
        canceller.cancel(viewModelScope, state.preview?.sessionId ?: state.upload?.sessionId)
    }

    override fun onCleared() {
        cancel()
    }

    fun onErrorShown() {
        _uiState.update { it.copy(errorRes = null, error = null) }
    }

    companion object {
        const val MAX_CSV_SIZE_BYTES = 20 * 1024 * 1024
    }
}
