package com.mycorrhizal.crm.feature.shares

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.ShareGrantRepository
import com.mycorrhizal.crm.model.network.IncomingShareGrant
import com.mycorrhizal.crm.model.network.ShareBlock
import com.mycorrhizal.crm.model.network.ShareGrantStatuses
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import com.mycorrhizal.crm.network.toApiError
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A confirmation the user must accept before a destructive recipient action runs. */
sealed interface SharedWithMePrompt {
    val grant: IncomingShareGrant

    /** Decline a pending grant (the sender can see it was declined). */
    data class Decline(override val grant: IncomingShareGrant) : SharedWithMePrompt

    /** Decline and block the sender: ends all their grants and hides future ones. */
    data class Block(override val grant: IncomingShareGrant) : SharedWithMePrompt

    /** Stop receiving a pending or active grant. */
    data class Leave(override val grant: IncomingShareGrant) : SharedWithMePrompt
}

data class SharedWithMeUiState(
    val grants: List<IncomingShareGrant> = emptyList(),
    val blocks: List<ShareBlock> = emptyList(),
    val isLoading: Boolean = false,
    /** A failed load: the screen shows a retry, never previously loaded rows. */
    val loadError: ApiError? = null,
    /** A failed action, shown once as a snackbar. */
    val actionError: ApiError? = null,
    val prompt: SharedWithMePrompt? = null,
    val busy: Boolean = false,
    /** Non-null while the server has another page of grants. */
    val nextCursor: String? = null,
    val loadingMore: Boolean = false,
    val loadMoreError: ApiError? = null
)

/**
 * ADR 0042 decisions 7-8 (recipient side): the "Shared with me" list with accept, decline, leave,
 * block and unblock. Nothing is accepted implicitly; destructive actions are confirmation-gated;
 * state lives only in memory and a failed reload drops the rows instead of keeping stale ones.
 */
@HiltViewModel
class SharedWithMeViewModel @Inject constructor(
    private val repository: ShareGrantRepository,
    private val shareGrantChanges: ShareGrantChanges = ShareGrantChanges()
) : ViewModel() {

    private val _uiState = MutableStateFlow(SharedWithMeUiState())
    val uiState: StateFlow<SharedWithMeUiState> = _uiState.asStateFlow()

    init {
        load()
    }

    /** Set when a mutation finished while a load was already in flight; see [reloadAfterChange]. */
    private var reloadPending = false

    fun load() {
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, loadError = null) }
            do {
                reloadPending = false
                val incoming = repository.listIncoming()
                val blocks = repository.blocks()
                // A mutation landed while these reads were in flight: they may predate the
                // change, so drop them and read again instead of showing them.
                if (reloadPending) continue
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        grants = incoming.getOrNull()?.shareGrants.orEmpty().inDisplayOrder(),
                        blocks = blocks.getOrNull().orEmpty(),
                        loadError =
                            (incoming.exceptionOrNull() ?: blocks.exceptionOrNull())?.toApiError(),
                        nextCursor = incoming.getOrNull()?.nextCursor?.takeIf { cursor ->
                            cursor.isNotBlank()
                        },
                        loadMoreError = null
                    )
                }
            } while (reloadPending)
        }
    }

    /** Appends the next page of grants; the backend caps a page at 100. */
    fun loadMore() {
        if (_uiState.value.isLoading || _uiState.value.loadingMore) return
        val cursor = _uiState.value.nextCursor ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(loadingMore = true, loadMoreError = null) }
            repository.listIncoming(cursor).foldApiError(
                onSuccess = { page ->
                    _uiState.update {
                        it.copy(
                            loadingMore = false,
                            grants = (it.grants + page.shareGrants).inDisplayOrder(),
                            nextCursor = page.nextCursor?.takeIf { next -> next.isNotBlank() }
                        )
                    }
                },
                onError = { error ->
                    _uiState.update { it.copy(loadingMore = false, loadMoreError = error) }
                }
            )
        }
    }

    /**
     * Reloads after a mutation. When a load is already in flight it is queued behind it
     * (the in-flight read may predate the change), never skipped.
     */
    private fun reloadAfterChange() {
        if (_uiState.value.isLoading) reloadPending = true else load()
    }

    fun accept(grant: IncomingShareGrant) = runAction { repository.accept(grant.id) }

    fun requestDecline(grant: IncomingShareGrant) = openPrompt(SharedWithMePrompt.Decline(grant))

    fun requestBlock(grant: IncomingShareGrant) = openPrompt(SharedWithMePrompt.Block(grant))

    fun requestLeave(grant: IncomingShareGrant) = openPrompt(SharedWithMePrompt.Leave(grant))

    private fun openPrompt(prompt: SharedWithMePrompt) {
        if (_uiState.value.prompt != null) return
        _uiState.update { it.copy(prompt = prompt) }
    }

    fun dismissPrompt() {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(prompt = null) }
    }

    fun confirmPrompt() {
        val prompt = _uiState.value.prompt ?: return
        runAction {
            when (prompt) {
                is SharedWithMePrompt.Decline -> repository.decline(prompt.grant.id, block = false)
                is SharedWithMePrompt.Block -> block(prompt.grant)
                is SharedWithMePrompt.Leave -> repository.leave(prompt.grant.id)
            }
        }
    }

    // An accepted grant has nothing to decline; block by sender id (issue #2745).
    private suspend fun block(grant: IncomingShareGrant): Result<Any> =
        if (grant.status == ShareGrantStatuses.PENDING) {
            repository.decline(grant.id, block = true)
        } else {
            repository.blockSender(grant.fromUserId)
        }

    fun unblock(block: ShareBlock) = runAction { repository.unblock(block.userId) }

    fun onActionErrorShown() {
        _uiState.update { it.copy(actionError = null) }
    }

    /** Runs one mutation, then always reloads: the row may have changed under us. */
    private fun runAction(call: suspend () -> Result<Any>) {
        if (_uiState.value.busy) return
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, actionError = null) }
            call().foldApiError(
                onSuccess = { _uiState.update { it.copy(busy = false, prompt = null) } },
                onError = { error ->
                    _uiState.update { it.copy(busy = false, prompt = null, actionError = error) }
                }
            )
            // Accept, decline, block, leave and unblock all move the pending count.
            shareGrantChanges.notifyChanged()
            reloadAfterChange()
        }
    }
}

/**
 * Issue #2656: one deterministic order whatever order the server returns — pending first (they
 * need a decision), then newest first, with the id as the final tie-break so two loads of the
 * same data never reshuffle. An unparseable or missing date sorts as the oldest.
 */
internal fun List<IncomingShareGrant>.inDisplayOrder(): List<IncomingShareGrant> = sortedWith(
    compareBy<IncomingShareGrant> { it.status != ShareGrantStatuses.PENDING }
        .thenByDescending { grant ->
            grant.createdAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
                ?: Instant.EPOCH
        }
        .thenBy { it.id }
)
