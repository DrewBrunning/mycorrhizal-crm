package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.NotificationSettingsRepository
import com.mycorrhizal.crm.model.network.NotificationConfig
import com.mycorrhizal.crm.model.network.NotificationConfigInput
import com.mycorrhizal.crm.model.network.NotificationHealth
import com.mycorrhizal.crm.model.network.NotificationReasonParams
import com.mycorrhizal.crm.model.network.NotificationReenableRequest
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.network.toApiErrorOrUnknown
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotificationChannelsUiState(
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    /**
     * True once a config load has succeeded. Until then the editable fields are blank defaults,
     * and saving them (a full-config PUT) would clear what the server has stored (#4178).
     */
    val configLoaded: Boolean = false,
    val loadError: ApiError? = null,
    val saveError: ApiError? = null,
    /** Last test outcome keyed by channel ("ntfy"/"gotify"); null = not tested since last change. */
    val testResult: Map<String, NotificationTestOutcome> = emptyMap(),
    val testingChannel: String? = null,
    // ntfy
    val ntfyUrl: String = "",
    /** Last URL loaded from or saved to the server; a different URL needs the token re-entered. */
    val ntfySavedUrl: String = "",
    val ntfyTopic: String = "",
    val ntfyHasToken: Boolean = false,
    /** Write-only: what the user typed this session. Empty on save keeps the stored token. */
    val ntfyToken: String = "",
    /** The user asked to remove the stored token; applied on the next save. */
    val clearNtfyToken: Boolean = false,
    val notifyNtfy: Boolean = false,
    // gotify
    val gotifyUrl: String = "",
    val gotifySavedUrl: String = "",
    val gotifyHasToken: Boolean = false,
    val notifyGotify: Boolean = false,
    /** Write-only: what the user typed this session. Empty on save keeps the stored token. */
    val gotifyToken: String = "",
    // push (browsers and phones)
    val notifyPush: Boolean = false,
    /**
     * Delivery health (#3157). Null until loaded, and stays null against a server that
     * predates the endpoint — the section is simply absent then, never an error.
     */
    val health: NotificationHealth? = null,
    /** Key of the row being re-enabled (channel, or "push:kind:id" for a device). */
    val reenablingKey: String? = null,
    val reenableOutcome: ReenableOutcome? = null
)

/** Result of the last Re-enable. [key] is the channel/device key the UI localizes. */
data class ReenableOutcome(
    val key: String,
    val ok: Boolean,
    val error: ApiError? = null,
    /** Health-row reason class from the server; the UI translates it. */
    val reason: String? = null,
    val reasonParams: NotificationReasonParams? = null
)

/** Row key for [NotificationChannelsUiState.reenablingKey]. */
fun healthKey(channel: String, kind: String? = null, id: Int? = null): String =
    if (kind == null) channel else "$channel:$kind:$id"

/** [reason] is the server's health-row reason class (translated in the UI); [error] is a failed request. */
data class NotificationTestOutcome(
    val ok: Boolean,
    val error: ApiError? = null,
    val reason: String? = null,
    val reasonParams: NotificationReasonParams? = null
)

@HiltViewModel
class NotificationChannelsViewModel @Inject constructor(
    private val repository: NotificationSettingsRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(NotificationChannelsUiState())
    val uiState: StateFlow<NotificationChannelsUiState> = _uiState.asStateFlow()

    /** Only the newest delivery-health request may apply its answer (#4180). */
    private var healthRequest = 0

    init {
        load()
        loadHealth()
    }

    /** Refresh delivery health. A failure (older server: 404) leaves the section hidden. */
    fun loadHealth() {
        val request = ++healthRequest
        viewModelScope.launch {
            repository.health().onSuccess { h ->
                if (request == healthRequest) _uiState.update { it.copy(health = h) }
            }
        }
    }

    /**
     * Re-enable a failing/disabled channel (or one push device): the server clears the
     * failure state, sends a test and returns the refreshed health.
     */
    fun reenable(channel: String, deviceKind: String? = null, deviceId: Int? = null) {
        if (_uiState.value.reenablingKey != null) return
        val key = healthKey(channel, deviceKind, deviceId)
        viewModelScope.launch {
            _uiState.update { it.copy(reenablingKey = key, reenableOutcome = null) }
            repository.reenable(NotificationReenableRequest(channel, deviceKind, deviceId))
                .onSuccess { r ->
                    // This snapshot is newer than any health read still in flight.
                    if (r.health != null) healthRequest++
                    _uiState.update {
                        it.copy(
                            reenablingKey = null,
                            health = r.health ?: it.health,
                            reenableOutcome = ReenableOutcome(
                                key = key,
                                ok = r.ok,
                                reason = r.reason,
                                reasonParams = r.reasonParams
                            )
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            reenablingKey = null,
                            reenableOutcome = ReenableOutcome(key, false, error = e.toApiError())
                        )
                    }
                }
        }
    }

    fun load() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, loadError = null) }
            repository.config()
                .onSuccess { config ->
                    applySavedConfig(config)
                    _uiState.update { it.copy(isLoading = false, configLoaded = true) }
                }
                .onFailure { e ->
                    _uiState.update { it.copy(isLoading = false, loadError = e.toApiError()) }
                }
        }
    }

    fun onNtfyUrlChange(value: String) = _uiState.update {
        it.copy(
            ntfyUrl = value,
            testResult = emptyMap()
        )
    }
    fun onNtfyTopicChange(value: String) = _uiState.update {
        it.copy(
            ntfyTopic = value,
            testResult = emptyMap()
        )
    }
    fun onNtfyTokenChange(value: String) = _uiState.update {
        it.copy(
            ntfyToken = value,
            clearNtfyToken = false,
            testResult = emptyMap()
        )
    }
    fun onClearNtfyToken() = _uiState.update {
        it.copy(
            ntfyToken = "",
            clearNtfyToken = true,
            testResult = emptyMap()
        )
    }
    fun onNotifyNtfyChange(value: Boolean) = _uiState.update {
        it.copy(
            notifyNtfy = value,
            testResult = emptyMap()
        )
    }
    fun onGotifyUrlChange(value: String) = _uiState.update {
        it.copy(
            gotifyUrl = value,
            testResult = emptyMap()
        )
    }
    fun onGotifyTokenChange(value: String) = _uiState.update {
        it.copy(
            gotifyToken = value,
            testResult = emptyMap()
        )
    }
    fun onNotifyGotifyChange(value: Boolean) = _uiState.update {
        it.copy(
            notifyGotify = value,
            testResult = emptyMap()
        )
    }

    fun onNotifyPushChange(value: Boolean) = _uiState.update {
        it.copy(
            notifyPush = value,
            testResult = emptyMap()
        )
    }

    /** Save the current channel config (URLs + toggles, push included). An empty gotify token keeps the stored one. */
    fun save() {
        if (!canWrite()) return
        val input = _uiState.value.toInput()
        _uiState.update { it.copy(isSaving = true, saveError = null) }
        viewModelScope.launch {
            repository.save(input)
                .onSuccess { config ->
                    applySavedConfig(config)
                    _uiState.update { it.copy(isSaving = false) }
                    // A changed URL/token clears that channel's failure state
                    // server-side (#3411); reload health so the card shows it.
                    loadHealth()
                }
                .onFailure { e ->
                    _uiState.update { it.copy(isSaving = false, saveError = e.toApiError()) }
                }
        }
    }

    /** Save and Test both PUT the full config: never before it is loaded, never two at once. */
    private fun canWrite(): Boolean {
        val s = _uiState.value
        return s.configLoaded && !s.isSaving && s.testingChannel == null
    }

    private fun NotificationChannelsUiState.toInput() = NotificationConfigInput(
        ntfyUrl = ntfyUrl.trim().ifBlank { null },
        ntfyTopic = ntfyTopic.trim().ifBlank { null },
        ntfyToken = if (clearNtfyToken) null else ntfyToken.trim().ifBlank { null },
        clearNtfyToken = if (clearNtfyToken) true else null,
        gotifyUrl = gotifyUrl.trim().ifBlank { null },
        gotifyToken = gotifyToken.trim().ifBlank { null },
        notifyNtfy = notifyNtfy,
        notifyGotify = notifyGotify,
        notifyPush = notifyPush
    )

    /** Show what the server now has, and drop the write-only token input. */
    private fun applySavedConfig(config: NotificationConfig) = _uiState.update {
        it.copy(
            ntfyUrl = config.ntfyUrl,
            ntfySavedUrl = config.ntfyUrl,
            ntfyTopic = config.ntfyTopic,
            ntfyHasToken = config.ntfyHasToken,
            notifyNtfy = config.notifyNtfy,
            gotifyUrl = config.gotifyUrl,
            gotifySavedUrl = config.gotifyUrl,
            gotifyHasToken = config.gotifyHasToken,
            notifyGotify = config.notifyGotify,
            notifyPush = config.notifyPush,
            // The token is write-only — clear what the user typed
            // so it never lingers in state (mirrors web).
            gotifyToken = "",
            ntfyToken = "",
            clearNtfyToken = false
        )
    }

    /**
     * Test a channel. The web saves before testing so the test uses what the
     * user is looking at (not stale stored config); mirror that. If the save
     * itself fails, that failure IS the test result — testing against stale
     * stored config would report a misleading success.
     */
    fun test(channel: String) {
        if (!canWrite()) return
        val input = _uiState.value.toInput()
        _uiState.update { it.copy(testingChannel = channel, saveError = null) }
        viewModelScope.launch {
            val saved = repository.save(input)
            if (saved.isFailure) {
                _uiState.update {
                    it.copy(
                        testingChannel = null,
                        testResult = it.testResult + (
                            channel to NotificationTestOutcome(
                                ok = false,
                                error = saved.exceptionOrNull().toApiErrorOrUnknown()
                            )
                            )
                    )
                }
                return@launch
            }
            saved.onSuccess { config ->
                applySavedConfig(config)
                loadHealth()
            }
            repository.test(channel)
                .onSuccess { result ->
                    _uiState.update {
                        it.copy(
                            testingChannel = null,
                            testResult = it.testResult + (
                                channel to NotificationTestOutcome(
                                    ok = result.ok,
                                    reason = result.reason,
                                    reasonParams = result.reasonParams
                                )
                                )
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            testingChannel = null,
                            testResult = it.testResult + (
                                channel to NotificationTestOutcome(
                                    ok = false,
                                    error = e.toApiError()
                                )
                                )
                        )
                    }
                }
        }
    }

    fun onSaveErrorShown() {
        // With no config loaded the load error is what offers Retry, so it stays.
        _uiState.update {
            it.copy(saveError = null, loadError = it.loadError.takeUnless { _ -> it.configLoaded })
        }
    }
}
