package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.WebhookRepository
import com.mycorrhizal.crm.model.network.Webhook
import com.mycorrhizal.crm.model.network.WebhookCreateResponse
import com.mycorrhizal.crm.model.network.WebhookDelivery
import com.mycorrhizal.crm.model.network.WebhookInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.mayHaveBeenApplied
import com.mycorrhizal.crm.network.toApiError
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * A failed test delivery: the server's own [serverText] when it sent one, else
 * the HTTP [statusCode] (null when no response came back). The screen words the
 * fallback itself, in the UI language (issue #2920).
 */
data class DeliveryFailure(val serverText: String?, val statusCode: Int?)

/** The open add/edit form: [webhook] is null for a new one, [error] is why its save failed. */
data class WebhookEditorState(val webhook: Webhook?, val error: ApiError? = null)

data class WebhooksUiState(
    val webhooks: List<Webhook> = emptyList(),
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    /** The open editor; only a successful save or a cancel closes it (issue #4433). */
    val editor: WebhookEditorState? = null,
    /** Ids currently running a test. */
    val testingIds: Set<Int> = emptySet(),
    /** Ids whose delivery history is expanded. */
    val expandedIds: Set<Int> = emptySet(),
    /** Deliveries to show per webhook id: test results and/or the fetched history. */
    val deliveries: Map<Int, List<WebhookDelivery>> = emptyMap(),
    /** Ids whose history was fetched; a test result alone does not count. */
    val deliveriesLoadedIds: Set<Int> = emptySet(),
    /** The just-created webhook whose secret is on screen (one-shot dialog). */
    val createdWebhook: WebhookCreateResponse? = null,
    /** A transient action error (test/delete/save/load), shown and then cleared. */
    val error: ApiError? = null,
    /** Issue #2629: the last list load failed (cleared when a load starts); shown with Retry. */
    val loadError: ApiError? = null,
    /** A test delivery the server reports as failed (not a request error). */
    val deliveryFailure: DeliveryFailure? = null,
    /** A transient action success message (test). */
    val message: String? = null,
    /** A create got no definite answer, so its secret may be lost (issue #4039). */
    val createUnconfirmed: Boolean = false
)

@HiltViewModel
class WebhooksViewModel @Inject constructor(private val repository: WebhookRepository) :
    ViewModel() {

    private val _uiState = MutableStateFlow(WebhooksUiState())
    val uiState: StateFlow<WebhooksUiState> = _uiState.asStateFlow()

    /** A newer list request (or a mutation's follow-up) supersedes an older one. */
    private var loadToken = 0L

    /** Ids whose history request is in flight. */
    private val historyRequests = mutableSetOf<Int>()

    init {
        load()
    }

    fun load() {
        _uiState.update { it.copy(error = null, deliveryFailure = null, message = null) }
        fetch()
    }

    /** Reads the list, keeping any action error or message already on screen. */
    private fun fetch() {
        val token = ++loadToken
        _uiState.update { it.copy(isLoading = true, loadError = null) }
        viewModelScope.launch {
            repository.list()
                .onSuccess { list ->
                    if (token != loadToken) return@onSuccess
                    _uiState.update { it.copy(isLoading = false, webhooks = list) }
                }
                .onFailure { e ->
                    if (token != loadToken) return@onFailure
                    val error = e.toApiError()
                    _uiState.update { it.copy(isLoading = false, error = error, loadError = error) }
                }
        }
    }

    fun openEditor(webhook: Webhook?) {
        _uiState.update { it.copy(editor = WebhookEditorState(webhook)) }
    }

    /** Ignored while saving, so a refusal cannot arrive after the form is gone. */
    fun closeEditor() {
        _uiState.update { if (it.isSaving) it else it.copy(editor = null) }
    }

    fun save(input: WebhookInput, editingId: Int?) {
        if (_uiState.value.isSaving) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSaving = true,
                    editor = it.editor?.copy(error = null),
                    error = null,
                    deliveryFailure = null,
                    message = null
                )
            }
            if (editingId == null) {
                repository.create(input)
                    .onSuccess { created ->
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                editor = null,
                                webhooks = listOf(created.toWebhook()) + it.webhooks,
                                createdWebhook = created
                            )
                        }
                        fetch()
                    }
                    .onFailure { e ->
                        val error = e.toApiError()
                        if (error.mayHaveBeenApplied()) {
                            // Saving again could add a second webhook, so the form closes.
                            _uiState.update {
                                it.copy(isSaving = false, editor = null, error = error)
                            }
                            warnAndReload()
                        } else {
                            showSaveError(error)
                        }
                    }
            } else {
                repository.update(editingId, input)
                    .onSuccess { updated ->
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                editor = null,
                                webhooks = it.webhooks.map { w ->
                                    if (w.id ==
                                        editingId
                                    ) {
                                        updated
                                    } else {
                                        w
                                    }
                                }
                            )
                        }
                        fetch()
                    }
                    .onFailure { e -> showSaveError(e.toApiError()) }
            }
        }
    }

    /** Inside the editor when one is open, else above the list. */
    private fun showSaveError(error: ApiError) {
        _uiState.update {
            if (it.editor == null) {
                it.copy(isSaving = false, error = error)
            } else {
                it.copy(isSaving = false, editor = it.editor.copy(error = error))
            }
        }
    }

    /** Re-reads the list so a webhook nobody has the secret of can be deleted. */
    private fun warnAndReload() {
        _uiState.update { it.copy(createUnconfirmed = true) }
        // Not load(), which would drop the error just reported.
        fetch()
    }

    fun dismissCreateUnconfirmed() {
        _uiState.update { it.copy(createUnconfirmed = false) }
    }

    fun delete(webhook: Webhook) {
        viewModelScope.launch {
            _uiState.update { it.copy(error = null, deliveryFailure = null, message = null) }
            repository.delete(webhook.id)
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            webhooks = it.webhooks.filterNot { w -> w.id == webhook.id },
                            deliveries = it.deliveries - webhook.id,
                            deliveriesLoadedIds = it.deliveriesLoadedIds - webhook.id,
                            expandedIds = it.expandedIds - webhook.id
                        )
                    }
                    fetch()
                }
                .onFailure { e ->
                    _uiState.update { it.copy(error = e.toApiError()) }
                }
        }
    }

    fun test(webhook: Webhook) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    testingIds = it.testingIds + webhook.id,
                    error = null,
                    deliveryFailure = null,
                    message = null
                )
            }
            repository.test(webhook.id)
                .onSuccess { delivery ->
                    val success = delivery.statusCode?.let { it in 200..299 } == true
                    _uiState.update {
                        it.copy(
                            testingIds = it.testingIds - webhook.id,
                            deliveries = it.deliveries.merge(webhook.id, listOf(delivery)),
                            expandedIds = it.expandedIds + webhook.id,
                            message = if (success) delivery.statusCode?.toString() else null,
                            error = null,
                            deliveryFailure = if (success) {
                                null
                            } else {
                                DeliveryFailure(delivery.error, delivery.statusCode)
                            }
                        )
                    }
                    loadHistory(webhook.id)
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            testingIds = it.testingIds - webhook.id,
                            error = e.toApiError()
                        )
                    }
                }
        }
    }

    fun toggleDeliveries(webhookId: Int) {
        val expanded = _uiState.value.expandedIds.contains(webhookId)
        _uiState.update {
            it.copy(
                expandedIds = if (expanded) {
                    it.expandedIds - webhookId
                } else {
                    it.expandedIds +
                        webhookId
                }
            )
        }
        if (!expanded) loadHistory(webhookId)
    }

    /** Fetches the delivery history once; a failed request is retried on the next call. */
    private fun loadHistory(webhookId: Int) {
        if (webhookId in _uiState.value.deliveriesLoadedIds) return
        if (!historyRequests.add(webhookId)) return
        viewModelScope.launch {
            repository.deliveries(webhookId)
                .onSuccess { list ->
                    _uiState.update {
                        it.copy(
                            deliveries = it.deliveries.merge(webhookId, list),
                            deliveriesLoadedIds = it.deliveriesLoadedIds + webhookId
                        )
                    }
                }
                .onFailure { e ->
                    // Delivery history is a secondary surface — a failed load
                    // shows the row's own inline error, not the whole screen's.
                    _uiState.update { it.copy(error = e.toApiError()) }
                }
            historyRequests.remove(webhookId)
        }
    }

    fun dismissCreatedWebhook() {
        _uiState.update { it.copy(createdWebhook = null) }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null, deliveryFailure = null, message = null) }
    }
}

/** Adds [more] to a webhook's deliveries, each id once, newest first (ids only grow). */
private fun Map<Int, List<WebhookDelivery>>.merge(
    webhookId: Int,
    more: List<WebhookDelivery>
): Map<Int, List<WebhookDelivery>> = this + (
    webhookId to (get(webhookId).orEmpty() + more)
        .distinctBy { it.id }
        .sortedByDescending { it.id }
    )

private fun WebhookCreateResponse.toWebhook(): Webhook = Webhook(
    id = id,
    name = name,
    url = url,
    events = events,
    isActive = isActive,
    createdAt = createdAt,
    includeSensitive = includeSensitive
)
