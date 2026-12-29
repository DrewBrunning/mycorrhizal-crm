package com.mycorrhizal.crm.feature.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.local.LocalServerHost
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.PendingWipeException
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.data.session.SwitchProfileResult
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.repository.BundleBackupRepository
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import com.mycorrhizal.crm.model.util.Validators
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which destructive action the data-loss dialog is asking about. */
enum class ServerDataLoss { Switch, Remove, DeleteLocalData }

data class ServersUiState(
    val profiles: List<ServerProfile> = emptyList(),
    val activeProfileId: String? = null,
    val isBusy: Boolean = false,
    @StringRes val errorRes: Int? = null,
    val dataLossAction: ServerDataLoss = ServerDataLoss.Switch
)

sealed interface ServersEvent {
    /** The active profile changed; the caller can leave the screen. */
    data object Switched : ServersEvent

    /** A profile was removed; the caller can leave the screen. */
    data object Removed : ServersEvent
}

/**
 * ADR 0028 Decision 1: the Settings "Servers" surface. Lists, adds, renames,
 * switches and removes server profiles. All the state and switching logic lives
 * in [SessionManager]; this is a thin, testable adapter.
 */
@HiltViewModel
class ServersViewModel @Inject constructor(
    private val sessionManager: SessionManager,
    private val localServerHost: LocalServerHost,
    private val bundleBackupRepository: BundleBackupRepository,
    private val dataLossGate: DataLossGate
) : ViewModel() {

    private val _uiState = MutableStateFlow(ServersUiState())
    val uiState: StateFlow<ServersUiState> = _uiState.asStateFlow()

    private val _events = Channel<ServersEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    init {
        viewModelScope.launch {
            combine(
                sessionManager.observeProfiles(),
                sessionManager.observeActiveProfile()
            ) { profiles, active -> profiles to active?.id }
                .collect { (profiles, activeId) ->
                    _uiState.update { it.copy(profiles = profiles, activeProfileId = activeId) }
                }
        }
    }

    /** ADR 0052: the confirmation before unsent data is deleted, or null. */
    val dataLoss: StateFlow<DataLossPrompt?> = dataLossGate.prompt

    fun onDataLoss(choice: DataLossChoice) {
        viewModelScope.launch { dataLossGate.answer(choice) }
    }

    /**
     * Switch to [profileId]. Asks first (through [dataLoss]) when that would delete unsent data.
     * Issue #2050: a second tap while a switch is already running is ignored —
     * two overlapping switches must never interleave profile IDs/credentials.
     */
    fun select(profileId: String) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(isBusy = true, errorRes = null) }
        viewModelScope.launch { activate(profileId, discardPending = false) }
    }

    /**
     * Add a Remote profile and make it active. A fresh profile has no token, so
     * the switch lands the app on the Auth screen to sign in for it.
     */
    fun addRemote(label: String, url: String) {
        val trimmed = url.trim().trimEnd('/')
        if (!Validators.isValidServerUrl(trimmed)) {
            _uiState.update { it.copy(errorRes = R.string.servers_add_invalid_url) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorRes = null) }
            val profile = sessionManager.addRemoteProfile(label.trim(), trimmed)
            _uiState.update { it.copy(isBusy = false) }
            activate(profile.id, discardPending = false)
        }
    }

    fun rename(profileId: String, label: String) {
        if (label.isBlank()) return
        viewModelScope.launch { sessionManager.renameProfile(profileId, label.trim()) }
    }

    /**
     * Remove a profile. A Remote profile's active session is revoked through the
     * existing teardown path by [SessionManager.removeProfile]. Removing the active
     * profile wipes the phone, so anything unsent is confirmed first.
     */
    fun remove(profileId: String) {
        viewModelScope.launch {
            guardRemoval(profileId, ServerDataLoss.Remove) { dropProfile(profileId) }
        }
    }

    /**
     * ADR 0028 Decision 1: a Local profile's destructive action. Unlike removing
     * a Remote profile (whose data lives on a server), this stops the embedded
     * server and deletes the only copy of the data — the store and its
     * Keystore-wrapped keys — then drops the profile. Callers gate it behind a
     * typed confirmation.
     */
    fun deleteLocalData(profileId: String) {
        viewModelScope.launch {
            guardRemoval(profileId, ServerDataLoss.DeleteLocalData) {
                localServerHost.deleteLocalData()
                dropProfile(profileId)
            }
        }
    }

    private suspend fun guardRemoval(
        profileId: String,
        action: ServerDataLoss,
        removal: suspend () -> Unit
    ) {
        val remove: suspend () -> Unit = {
            _uiState.update { it.copy(isBusy = true) }
            withContext(NonCancellable) { removal() }
            _uiState.update { it.copy(isBusy = false) }
            _events.send(ServersEvent.Removed)
        }
        // Only the active profile's removal wipes the phone.
        if (profileId != sessionManager.activeProfileId()) {
            remove()
        } else {
            _uiState.update { it.copy(dataLossAction = action) }
            dataLossGate.request { remove() }
        }
    }

    // Issue #4026: callers run this under NonCancellable. Leaving the screen clears this
    // view model, and a confirmed removal must not stop half way.
    private suspend fun dropProfile(profileId: String) {
        sessionManager.removeProfile(profileId)
        bundleBackupRepository.forget(profileId)
    }

    fun onErrorShown() {
        _uiState.update { it.copy(errorRes = null) }
    }

    private suspend fun activate(profileId: String, discardPending: Boolean) {
        _uiState.update { it.copy(isBusy = true, errorRes = null) }
        val result = try {
            sessionManager.switchProfile(profileId, discardPending)
        } catch (expected: PendingWipeException) {
            // Issue #4413: nothing was switched; the session manager logged the cause.
            _uiState.update {
                it.copy(isBusy = false, errorRes = R.string.servers_switch_wipe_failed)
            }
            return
        }
        when (result) {
            SwitchProfileResult.Switched -> {
                _uiState.update { it.copy(isBusy = false) }
                _events.send(ServersEvent.Switched)
            }

            is SwitchProfileResult.NeedsConfirmation -> {
                _uiState.update { it.copy(isBusy = false, dataLossAction = ServerDataLoss.Switch) }
                dataLossGate.show(result.risk) { discard -> activate(profileId, discard) }
            }
        }
    }
}
