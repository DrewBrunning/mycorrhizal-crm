package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.BirthdayFilterRepository
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.model.network.BirthdayFilter
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.network.toApiErrorOrUnknown
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val MODE_ALL = "all"
private const val MODE_INCLUDE = "include"
private const val MODE_EXCLUDE = "exclude"

/**
 * Issue #3899: Settings > Tracking & notifications > Birthday reminders (web parity:
 * `BirthdayFilterSettings.tsx`). [selectedIds] excludes saved circles that no longer exist, so
 * a filter naming a deleted circle opens with nothing to save and the next save omits it.
 */
data class BirthdayFilterUiState(
    val mode: String = MODE_ALL,
    val selectedIds: Set<String> = emptySet(),
    val circles: List<Circle> = emptyList(),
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
class BirthdayFilterViewModel @Inject constructor(
    private val repository: BirthdayFilterRepository,
    private val circleRepository: CircleRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(BirthdayFilterUiState())
    val uiState: StateFlow<BirthdayFilterUiState> = _uiState.asStateFlow()

    private var loading = false
    private var saving = false

    /** The mode the server holds; null after a save whose outcome is unknown. */
    private var savedMode: String? = MODE_ALL
    private var savedIds: Set<String> = emptySet()
    private var knownIds: Set<String> = emptySet()

    init {
        load()
    }

    fun load() {
        if (loading || saving) return
        loading = true
        _uiState.update {
            it.copy(
                isLoading = true,
                canSave = false,
                loadError = null,
                saveError = null,
                messageRes = null
            )
        }
        viewModelScope.launch {
            try {
                coroutineScope {
                    val filterDeferred = async { repository.get() }
                    val circlesDeferred = async { circleRepository.listAll() }
                    val filterResult = filterDeferred.await()
                    val circlesResult = circlesDeferred.await()
                    val filter = filterResult.getOrNull()
                    val circles = circlesResult.getOrNull()
                    if (filter == null || circles == null) {
                        val error = (
                            filterResult.exceptionOrNull() ?: circlesResult.exceptionOrNull()
                            ).toApiErrorOrUnknown()
                        _uiState.update {
                            it.copy(isLoading = false, canSave = false, loadError = error)
                        }
                    } else {
                        knownIds = circles.map { it.id }.toSet()
                        // The server keeps ids of circles deleted since the filter was saved, and
                        // refuses to save an unknown id; there is no row to untick it with, so
                        // drop it here rather than counting it as a change.
                        val storedIds = filter.circleIds.filter { it in knownIds }.toSet()
                        savedMode = filter.mode
                        savedIds = storedIds
                        _uiState.value = BirthdayFilterUiState(
                            mode = filter.mode,
                            selectedIds = storedIds,
                            circles = circles,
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
        updateState { state ->
            state.copy(
                mode = mode,
                selectedIds = if (mode == MODE_ALL) emptySet() else state.selectedIds,
                saveError = null,
                messageRes = null
            )
        }
    }

    fun toggleCircle(id: String) {
        if (!canEdit() || id !in knownIds) return
        val state = _uiState.value
        if (state.mode != MODE_INCLUDE && state.mode != MODE_EXCLUDE) return
        updateState {
            it.copy(
                selectedIds = if (id in it.selectedIds) {
                    it.selectedIds - id
                } else {
                    it.selectedIds + id
                },
                saveError = null,
                messageRes = null
            )
        }
    }

    fun save() {
        val state = _uiState.value
        if (saving || !state.canSave) return
        saving = true
        _uiState.update {
            it.copy(isSaving = true, canSave = false, saveError = null, messageRes = null)
        }
        val sending = BirthdayFilter(
            mode = state.mode,
            circleIds = if (state.mode == MODE_ALL) emptyList() else state.selectedIds.sorted()
        )
        viewModelScope.launch {
            try {
                repository.save(sending).fold(
                    onSuccess = { stored ->
                        // The server's stored filter is what the screen must show next; it may
                        // have normalised the order or replaced the value.
                        val storedIds = stored.circleIds.filter { it in knownIds }.toSet()
                        savedMode = stored.mode
                        savedIds = storedIds
                        _uiState.update { current ->
                            updateSaved(
                                current.copy(
                                    mode = stored.mode,
                                    selectedIds = storedIds,
                                    isSaving = false,
                                    saveError = null,
                                    messageRes = R.string.settings_birthday_filter_save_success
                                )
                            )
                        }
                    },
                    onFailure = { failure ->
                        val error = failure.toApiError()
                        // Only a refusal proves nothing was stored. After anything else the
                        // server may hold either filter, so every valid choice can be saved.
                        if (error !is ApiError.Client) savedMode = null
                        _uiState.update { current ->
                            updateSaved(
                                current.copy(
                                    isSaving = false,
                                    saveError = error,
                                    messageRes = null
                                )
                            )
                        }
                    }
                )
            } finally {
                saving = false
            }
        }
    }

    private fun canEdit(): Boolean {
        val state = _uiState.value
        return !state.isLoading && !state.isSaving && state.loadError == null
    }

    private fun updateState(transform: (BirthdayFilterUiState) -> BirthdayFilterUiState) {
        _uiState.update { current -> updateSaved(transform(current)) }
    }

    private fun updateSaved(state: BirthdayFilterUiState): BirthdayFilterUiState =
        state.copy(canSave = canSave(state))

    private fun canSave(state: BirthdayFilterUiState): Boolean {
        if (state.isLoading || state.isSaving || state.loadError != null) return false
        val valid = when (state.mode) {
            MODE_ALL -> true
            MODE_INCLUDE, MODE_EXCLUDE -> state.selectedIds.isNotEmpty()
            else -> false
        }
        val dirty = state.mode != savedMode || state.selectedIds != savedIds
        return valid && dirty
    }
}
