package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.CardDavSyncScopeRepository
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.model.network.CardDavSyncScope
import com.mycorrhizal.crm.model.network.CardDavSyncScopeInput
import com.mycorrhizal.crm.model.network.CardDavSyncScopePreview
import com.mycorrhizal.crm.model.network.CardDavSyncScopeWarning
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.network.toApiErrorOrUnknown
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val MODE_ALL = "all"
private const val MODE_INCLUDE = "include"
private const val MODE_EXCLUDE = "exclude"
private const val PREVIEW_DEBOUNCE_MS = 250L

/**
 * Issue #3900: which contacts the CardDAV sync scope serves (ADR 0041, web parity:
 * `CardDAVSyncScopeSettings.tsx`). [hasCounts] is false while the on-screen selection has no
 * current preview count, so the screen hides the count line until the selection has one.
 */
data class CardDavSyncScopeUiState(
    val mode: String = MODE_ALL,
    val selectedIds: Set<String> = emptySet(),
    val defaultCircleId: String? = null,
    val circles: List<Circle> = emptyList(),
    val inScopeCount: Int = 0,
    val totalCount: Int = 0,
    val hasCounts: Boolean = false,
    val warningRes: List<Int> = emptyList(),
    /** Set while the removal confirmation dialog is open. */
    val removalCount: Int? = null,
    val canSave: Boolean = false,
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    /** The initial load failed; shown in place of the form, with Retry. */
    val loadError: ApiError? = null,
    /** A save failed; shown above the still-editable form. */
    val saveError: ApiError? = null,
    /** One-shot save success text as a string resource. */
    val messageRes: Int? = null
)

@HiltViewModel
class CardDavSyncScopeViewModel @Inject constructor(
    private val repository: CardDavSyncScopeRepository,
    private val circleRepository: CircleRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(CardDavSyncScopeUiState())
    val uiState: StateFlow<CardDavSyncScopeUiState> = _uiState.asStateFlow()

    private var loading = false
    private var saving = false

    /** Null after an unanswered save: the server may hold either scope. */
    private var savedMode: String? = MODE_ALL
    private var savedIds: Set<String> = emptySet()
    private var savedDefaultId: String? = null
    private var savedInScopeCount: Int = 0
    private var savedTotalCount: Int = 0
    private var savedWarningRes: List<Int> = emptyList()
    private var knownIds: Set<String> = emptySet()

    private var previewJob: Job? = null
    private var previewGeneration = 0

    /** The scope waiting for the confirmation dialog's answer. */
    private var pendingInput: CardDavSyncScopeInput? = null

    init {
        load()
    }

    fun load() {
        if (loading || saving) return
        loading = true
        invalidatePreview()
        pendingInput = null
        _uiState.update {
            it.copy(
                isLoading = true,
                canSave = false,
                removalCount = null,
                loadError = null,
                saveError = null,
                messageRes = null
            )
        }
        viewModelScope.launch {
            try {
                coroutineScope {
                    val scopeDeferred = async { repository.get() }
                    val circlesDeferred = async { circleRepository.listAll() }
                    val scopeResult = scopeDeferred.await()
                    val circlesResult = circlesDeferred.await()
                    val scope = scopeResult.getOrNull()
                    val circles = circlesResult.getOrNull()
                    if (scope == null || circles == null) {
                        val error = (
                            scopeResult.exceptionOrNull() ?: circlesResult.exceptionOrNull()
                            ).toApiErrorOrUnknown()
                        _uiState.update {
                            it.copy(isLoading = false, canSave = false, loadError = error)
                        }
                    } else {
                        knownIds = circles.map { it.id }.toSet()
                        // The server keeps ids of circles deleted since the scope was saved and
                        // refuses to save an unknown id; there is no row to untick one with, so
                        // drop it here rather than counting it as an unsaved change.
                        val storedIds = cleanIds(scope.mode, scope.circleIds)
                        val storedDefault = sanitizeDefault(
                            scope.mode,
                            storedIds,
                            scope.defaultCircleId
                        )
                        val storedWarnings = warningResources(scope.warnings)
                        savedMode = scope.mode
                        savedIds = storedIds
                        savedDefaultId = storedDefault
                        savedInScopeCount = scope.inScopeCount
                        savedTotalCount = scope.totalCount
                        savedWarningRes = storedWarnings
                        _uiState.value = CardDavSyncScopeUiState(
                            mode = scope.mode,
                            selectedIds = storedIds,
                            defaultCircleId = storedDefault,
                            circles = circles,
                            inScopeCount = scope.inScopeCount,
                            totalCount = scope.totalCount,
                            hasCounts = true,
                            warningRes = storedWarnings,
                            removalCount = null,
                            canSave = false,
                            isLoading = false,
                            isSaving = false,
                            loadError = null,
                            saveError = null,
                            messageRes = null
                        )
                    }
                }
            } finally {
                loading = false
            }
        }
    }

    fun setMode(mode: String) {
        if (!canEdit() || _uiState.value.mode == mode) return
        val state = _uiState.value
        val selected = if (mode == MODE_ALL) emptySet() else state.selectedIds
        val default = sanitizeDefault(mode, selected, state.defaultCircleId)
        applyEdit { it.copy(mode = mode, selectedIds = selected, defaultCircleId = default) }
    }

    fun toggleCircle(id: String) {
        if (!canEdit() || id !in knownIds) return
        val state = _uiState.value
        if (state.mode != MODE_INCLUDE && state.mode != MODE_EXCLUDE) return
        val selected = if (id in state.selectedIds) {
            state.selectedIds - id
        } else {
            state.selectedIds + id
        }
        val default = when (state.mode) {
            MODE_INCLUDE -> state.defaultCircleId?.takeIf { it in selected }
                ?: state.circles.firstOrNull { it.id in selected }?.id

            MODE_EXCLUDE -> state.defaultCircleId?.takeIf { it !in selected }

            else -> state.defaultCircleId
        }
        applyEdit { it.copy(selectedIds = selected, defaultCircleId = default) }
    }

    fun setDefaultCircle(id: String?) {
        if (!canEdit()) return
        val state = _uiState.value
        if (state.mode != MODE_INCLUDE && state.mode != MODE_EXCLUDE) return
        if (id == state.defaultCircleId) return
        if (id != null) {
            if (id !in knownIds) return
            if (state.mode == MODE_INCLUDE && id !in state.selectedIds) return
            if (state.mode == MODE_EXCLUDE && id in state.selectedIds) return
        } else if (state.mode == MODE_INCLUDE) {
            // Include mode always needs a default circle.
            return
        }
        applyEdit { it.copy(defaultCircleId = id) }
    }

    fun save() {
        val state = _uiState.value
        if (saving || state.removalCount != null || !state.canSave) return
        invalidatePreview()
        checkAndSave(inputFor(state), confirmedRemoval = 0)
    }

    fun confirmSave() {
        val input = pendingInput ?: return
        val confirmed = _uiState.value.removalCount ?: return
        if (saving) return
        checkAndSave(input, confirmed)
    }

    /**
     * Previews [input] and saves it, unless more contacts would be removed than the
     * [confirmedRemoval] the user has agreed to; then it asks instead. Runs again on
     * confirmation, because the scope can change on another client while the dialog is open.
     */
    // detekt(TooGenericExceptionCaught): a save boundary maps any failure to the editable error state.
    @Suppress("TooGenericExceptionCaught")
    private fun checkAndSave(input: CardDavSyncScopeInput, confirmedRemoval: Int) {
        pendingInput = null
        saving = true
        _uiState.update {
            it.copy(
                isSaving = true,
                canSave = false,
                removalCount = null,
                saveError = null,
                messageRes = null
            )
        }
        viewModelScope.launch {
            try {
                val previewResult = repository.preview(input)
                val preview = previewResult.getOrNull()
                if (preview == null) {
                    failSave(previewResult.exceptionOrNull().toApiErrorOrUnknown())
                    return@launch
                }
                // Save cancelled any pending live preview, so show this one's counts.
                _uiState.update {
                    it.copy(
                        inScopeCount = preview.inScopeCount,
                        totalCount = preview.totalCount,
                        hasCounts = true,
                        warningRes = warningResources(preview.warnings)
                    )
                }
                val removedResult = removedBySaving(preview)
                val removed = removedResult.getOrNull()
                if (removed == null) {
                    failSave(removedResult.exceptionOrNull().toApiErrorOrUnknown())
                    return@launch
                }
                if (removed > confirmedRemoval) {
                    pendingInput = input
                    saving = false
                    _uiState.update { current ->
                        val updated = current.copy(isSaving = false, removalCount = removed)
                        updated.copy(canSave = canSave(updated))
                    }
                    return@launch
                }
                performSave(input)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                failSave(failure.toApiError())
            }
        }
    }

    /**
     * How many contacts saving the previewed scope would remove. An older server does not say, so
     * there it is the drop in the number served compared with the scope stored now; that misses
     * contacts swapped for the same number of others.
     */
    private suspend fun removedBySaving(preview: CardDavSyncScopePreview): Result<Int> =
        preview.removedCount?.let { Result.success(it) }
            ?: repository.get().map { it.inScopeCount - preview.inScopeCount }

    fun cancelSave() {
        if (_uiState.value.removalCount == null) return
        pendingInput = null
        _uiState.update { current ->
            val updated = current.copy(removalCount = null, saveError = null)
            updated.copy(canSave = canSave(updated))
        }
    }

    private suspend fun performSave(input: CardDavSyncScopeInput) {
        val previousMode = savedMode
        // Only a refusal proves nothing was stored. After anything else, a thrown failure
        // included, the server may hold either scope, so every valid choice can be saved.
        savedMode = null
        val result = repository.save(input)
        val stored = result.getOrNull()
        if (stored == null) {
            val error = result.exceptionOrNull().toApiErrorOrUnknown()
            if (error is ApiError.Client) savedMode = previousMode
            failSave(error)
        } else {
            completeSave(stored)
        }
    }

    private fun completeSave(stored: CardDavSyncScope) {
        pendingInput = null
        saving = false
        invalidatePreview()
        val storedIds = cleanIds(stored.mode, stored.circleIds)
        val storedDefault = sanitizeDefault(stored.mode, storedIds, stored.defaultCircleId)
        val storedWarnings = warningResources(stored.warnings)
        savedMode = stored.mode
        savedIds = storedIds
        savedDefaultId = storedDefault
        savedInScopeCount = stored.inScopeCount
        savedTotalCount = stored.totalCount
        savedWarningRes = storedWarnings
        _uiState.update { current ->
            val updated = current.copy(
                mode = stored.mode,
                selectedIds = storedIds,
                defaultCircleId = storedDefault,
                inScopeCount = stored.inScopeCount,
                totalCount = stored.totalCount,
                hasCounts = true,
                warningRes = storedWarnings,
                removalCount = null,
                isSaving = false,
                saveError = null,
                messageRes = R.string.settings_carddav_scope_save_success
            )
            updated.copy(canSave = canSave(updated))
        }
    }

    private fun failSave(error: ApiError) {
        pendingInput = null
        saving = false
        _uiState.update { current ->
            val updated = current.copy(
                isSaving = false,
                removalCount = null,
                saveError = error,
                messageRes = null
            )
            updated.copy(canSave = canSave(updated))
        }
    }

    private fun applyEdit(transform: (CardDavSyncScopeUiState) -> CardDavSyncScopeUiState) {
        val base = transform(_uiState.value).copy(
            removalCount = null,
            saveError = null,
            messageRes = null
        )
        invalidatePreview()
        if (isDirty(base)) {
            val edited = base.copy(
                inScopeCount = 0,
                totalCount = 0,
                hasCounts = false,
                warningRes = emptyList()
            )
            _uiState.value = edited.copy(canSave = canSave(edited))
            schedulePreview(edited)
        } else {
            // Back at the saved selection: show the saved counts again, not a stale preview.
            val restored = base.copy(
                inScopeCount = savedInScopeCount,
                totalCount = savedTotalCount,
                hasCounts = true,
                warningRes = savedWarningRes
            )
            _uiState.value = restored.copy(canSave = canSave(restored))
        }
    }

    private fun schedulePreview(state: CardDavSyncScopeUiState) {
        val input = inputFor(state)
        val generation = previewGeneration
        previewJob = viewModelScope.launch {
            delay(PREVIEW_DEBOUNCE_MS)
            if (generation != previewGeneration) return@launch
            val result = repository.preview(input)
            if (generation != previewGeneration) return@launch
            result.fold(
                onSuccess = { preview ->
                    _uiState.update { current ->
                        val updated = current.copy(
                            inScopeCount = preview.inScopeCount,
                            totalCount = preview.totalCount,
                            hasCounts = true,
                            warningRes = warningResources(preview.warnings)
                        )
                        updated.copy(canSave = canSave(updated))
                    }
                },
                onFailure = {
                    _uiState.update { current ->
                        val updated = current.copy(
                            inScopeCount = 0,
                            totalCount = 0,
                            hasCounts = false,
                            warningRes = emptyList()
                        )
                        updated.copy(canSave = canSave(updated))
                    }
                }
            )
        }
    }

    private fun invalidatePreview() {
        previewJob?.cancel()
        previewJob = null
        previewGeneration++
    }

    private fun inputFor(state: CardDavSyncScopeUiState): CardDavSyncScopeInput =
        when (state.mode) {
            MODE_ALL -> CardDavSyncScopeInput(MODE_ALL, emptyList(), null)

            else -> CardDavSyncScopeInput(
                state.mode,
                state.selectedIds.sorted(),
                state.defaultCircleId
            )
        }

    private fun cleanIds(mode: String, ids: List<String>): Set<String> =
        if (mode == MODE_ALL) emptySet() else ids.filter { it in knownIds }.toSet()

    private fun sanitizeDefault(mode: String, ids: Set<String>, id: String?): String? =
        when (mode) {
            MODE_INCLUDE -> id?.takeIf { it in ids }
            MODE_EXCLUDE -> id?.takeIf { it !in ids }
            else -> null
        }

    private fun warningResources(warnings: List<CardDavSyncScopeWarning>): List<Int> =
        warnings.mapNotNull { warning ->
            when (warning.code) {
                "scope_empty" -> R.string.settings_carddav_scope_warnings_scope_empty

                "default_circle_missing" ->
                    R.string.settings_carddav_scope_warnings_default_circle_missing

                "exclusion_empty" -> R.string.settings_carddav_scope_warnings_exclusion_empty

                // A warning from a newer server is not shown, neither its code nor its text.
                else -> null
            }
        }

    private fun canEdit(): Boolean {
        val state = _uiState.value
        return !state.isLoading &&
            !state.isSaving &&
            state.loadError == null &&
            state.removalCount == null
    }

    private fun isDirty(state: CardDavSyncScopeUiState): Boolean = state.mode != savedMode ||
        state.selectedIds != savedIds ||
        state.defaultCircleId != savedDefaultId

    private fun isValid(state: CardDavSyncScopeUiState): Boolean = when (state.mode) {
        MODE_ALL -> true

        MODE_INCLUDE -> state.selectedIds.isNotEmpty() &&
            state.defaultCircleId != null &&
            state.defaultCircleId in state.selectedIds

        MODE_EXCLUDE -> state.selectedIds.isNotEmpty() &&
            (state.defaultCircleId == null || state.defaultCircleId !in state.selectedIds)

        else -> false
    }

    private fun canSave(state: CardDavSyncScopeUiState): Boolean = !state.isLoading &&
        !state.isSaving &&
        state.loadError == null &&
        state.removalCount == null &&
        isValid(state) &&
        isDirty(state)
}
