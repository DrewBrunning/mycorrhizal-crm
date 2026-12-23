package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.SystemStatusRepository
import com.mycorrhizal.crm.model.network.SystemStatusResponse
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Issue #3903: Settings > Administration > System status. [status] is the last successful
 * snapshot and stays on screen while a refresh runs or fails; [error] is the latest failure.
 */
data class SystemStatusUiState(
    val status: SystemStatusResponse? = null,
    val isLoading: Boolean = false,
    val error: ApiError? = null
)

@HiltViewModel
class SystemStatusViewModel @Inject constructor(private val repository: SystemStatusRepository) :
    ViewModel() {

    private val _uiState = MutableStateFlow(SystemStatusUiState())
    val uiState: StateFlow<SystemStatusUiState> = _uiState.asStateFlow()

    init {
        load()
    }

    /**
     * Reads the current snapshot. A tap while a request is already running sends nothing, and
     * a failure keeps the previously shown values while offering Retry.
     */
    fun load() {
        if (_uiState.value.isLoading) return
        _uiState.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            repository.get().fold(
                onSuccess = { snapshot ->
                    _uiState.update {
                        it.copy(status = snapshot, isLoading = false, error = null)
                    }
                },
                onFailure = { failure ->
                    _uiState.update {
                        it.copy(isLoading = false, error = failure.toApiError())
                    }
                }
            )
        }
    }
}
