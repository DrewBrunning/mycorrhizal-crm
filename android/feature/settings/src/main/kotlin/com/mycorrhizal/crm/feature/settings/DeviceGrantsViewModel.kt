package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.DeviceGrantRepository
import com.mycorrhizal.crm.domain.repository.DeviceGrantSummary
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DeviceGrantsUiState(
    val devices: List<DeviceGrantSummary> = emptyList(),
    val isLoading: Boolean = false,
    /** Id of the device whose single revoke call is in flight, if any. */
    val revokingId: Long? = null,
    val isRevokingAll: Boolean = false,
    /** How many devices the last revoke-all call actually revoked, shown once. */
    val revokedAllCount: Int? = null,
    /** A transient load/revoke error, shown and then cleared. */
    val error: ApiError? = null
)

/**
 * Issue #3301: the Settings management list for biometric-login device grants
 * (issue #722). Mirrors web's DeviceGrantsSettings.tsx: list the account's
 * enrolled devices, revoke one, or revoke every device after a lost/stolen
 * phone. Every mutation re-loads the list so revoked rows disappear from the
 * server's authoritative response.
 */
@HiltViewModel
class DeviceGrantsViewModel @Inject constructor(private val repository: DeviceGrantRepository) :
    ViewModel() {

    private val _uiState = MutableStateFlow(DeviceGrantsUiState())
    val uiState: StateFlow<DeviceGrantsUiState> = _uiState.asStateFlow()

    init {
        load()
    }

    fun load() {
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            repository.listDeviceGrants()
                .onSuccess { devices ->
                    _uiState.update { it.copy(isLoading = false, devices = devices) }
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = e.toApiError()
                        )
                    }
                }
        }
    }

    fun revoke(device: DeviceGrantSummary) {
        if (_uiState.value.revokingId != null || _uiState.value.isRevokingAll) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    revokingId = device.id,
                    error = null,
                    revokedAllCount = null
                )
            }
            repository.revokeDeviceGrant(device.id)
                .onSuccess {
                    _uiState.update { it.copy(revokingId = null) }
                    load()
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            revokingId = null,
                            error = e.toApiError()
                        )
                    }
                }
        }
    }

    fun revokeAll() {
        if (_uiState.value.isRevokingAll || _uiState.value.revokingId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRevokingAll = true, error = null, revokedAllCount = null) }
            repository.revokeAllDeviceGrants()
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            isRevokingAll = false,
                            revokedAllCount = _uiState.value.devices.size
                        )
                    }
                    load()
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            isRevokingAll = false,
                            error = e.toApiError()
                        )
                    }
                }
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null) }
    }

    fun onRevokedAllCountShown() {
        _uiState.update { it.copy(revokedAllCount = null) }
    }
}
