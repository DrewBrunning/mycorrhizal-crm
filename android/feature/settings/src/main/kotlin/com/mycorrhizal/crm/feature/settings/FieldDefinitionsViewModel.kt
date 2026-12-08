package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.FieldDefinitionRepository
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.model.network.activeOnly
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Issue #830: Settings → Data → Custom fields, the list half. Mirrors `TagsViewModel`'s shape. */
data class FieldDefinitionsUiState(
    /** ACTIVE definitions in display order — the only ones that can be reordered. */
    val definitions: List<FieldDefinition> = emptyList(),
    /** ADR 0046: retired definitions (values kept); restorable or purgeable. */
    val retired: List<FieldDefinition> = emptyList(),
    /** The definition a restore/purge is in flight for; blocks any second lifecycle action. */
    val busyId: String? = null,
    /** A one-shot success announcement for the snackbar. */
    val notice: FieldLifecycleNotice? = null,
    val isLoading: Boolean = false,
    val error: ApiError? = null,
    val isReordering: Boolean = false
)

/** One-shot success messages for restore/purge; carry the label, never values. */
sealed interface FieldLifecycleNotice {
    data class Restored(val label: String) : FieldLifecycleNotice
    data class Purged(val label: String) : FieldLifecycleNotice
}

@HiltViewModel
class FieldDefinitionsViewModel @Inject constructor(
    private val repository: FieldDefinitionRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(FieldDefinitionsUiState())
    val uiState: StateFlow<FieldDefinitionsUiState> = _uiState.asStateFlow()

    fun load() {
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            repository.list(includeRetired = true).foldApiError(
                onSuccess = { definitions ->
                    val (retired, active) = definitions.partition { it.isRetired }
                    _uiState.update {
                        it.copy(isLoading = false, definitions = active, retired = retired)
                    }
                },
                onError = { error ->
                    _uiState.update { it.copy(isLoading = false, error = error) }
                }
            )
        }
    }

    fun onNoticeShown() {
        _uiState.update { it.copy(notice = null) }
    }

    /** Restore a retired definition: it returns at the end of the active order (ADR 0046). */
    fun restore(id: String) {
        val definition = _uiState.value.retired.firstOrNull { it.id == id } ?: return
        if (_uiState.value.busyId != null) return
        // Claim the slot synchronously so two quick taps cannot both start a request.
        _uiState.update { it.copy(busyId = id, error = null) }
        viewModelScope.launch {
            repository.restore(id).foldApiError(
                onSuccess = { restored ->
                    _uiState.update {
                        it.copy(
                            busyId = null,
                            retired = it.retired.filterNot { r -> r.id == id },
                            definitions = it.definitions + restored.copy(retiredAt = null),
                            notice = FieldLifecycleNotice.Restored(definition.label.orEmpty())
                        )
                    }
                },
                onError = { error -> _uiState.update { it.copy(busyId = null, error = error) } }
            )
        }
    }

    /**
     * Permanently delete a retired definition and its values. [typedKey] is what the user typed in
     * the confirmation dialog; unless it equals the definition's key (after trimming) nothing is
     * sent, so a stray call can never purge. An active definition is never purged from here.
     */
    fun purge(id: String, typedKey: String) {
        val definition = _uiState.value.retired.firstOrNull { it.id == id } ?: return
        val key = definition.key.orEmpty()
        if (key.isEmpty() || typedKey.trim() != key) return
        if (_uiState.value.busyId != null) return
        // Claim the slot synchronously so two quick taps cannot both start a request.
        _uiState.update { it.copy(busyId = id, error = null) }
        viewModelScope.launch {
            repository.purge(id, key).foldApiError(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            busyId = null,
                            retired = it.retired.filterNot { r -> r.id == id },
                            notice = FieldLifecycleNotice.Purged(definition.label.orEmpty())
                        )
                    }
                },
                onError = { error -> _uiState.update { it.copy(busyId = null, error = error) } }
            )
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null) }
    }

    /** Move one step (-1 = up, +1 = down) — the TalkBack custom-action path. */
    fun move(id: String, direction: Int) = moveBy(id, direction)

    /**
     * Move [id] by [delta] positions and persist the full resulting order in one call
     * (issue #1210). This is what a completed drag calls with the number of rows crossed;
     * [move] is the one-step custom-action form. A clamped (boundary) move is a no-op, and a
     * reorder already in flight blocks another so two overlapping full-set calls can't race.
     */
    fun moveBy(id: String, delta: Int) {
        if (delta == 0 || _uiState.value.isReordering) return
        val ids = _uiState.value.definitions.map { it.id }.toMutableList()
        val index = ids.indexOf(id)
        if (index == -1) return
        val target = (index + delta).coerceIn(0, ids.lastIndex)
        if (target == index) return
        ids.removeAt(index)
        ids.add(target, id)

        viewModelScope.launch {
            _uiState.update { it.copy(isReordering = true, error = null) }
            repository.reorder(ids).foldApiError(
                onSuccess = { definitions ->
                    _uiState.update {
                        it.copy(isReordering = false, definitions = definitions.activeOnly())
                    }
                },
                onError = { error ->
                    _uiState.update { it.copy(isReordering = false, error = error) }
                }
            )
        }
    }
}
