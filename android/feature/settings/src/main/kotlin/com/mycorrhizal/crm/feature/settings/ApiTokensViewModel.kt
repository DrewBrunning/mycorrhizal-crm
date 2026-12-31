package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.ApiTokenRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.model.network.ApiToken
import com.mycorrhizal.crm.model.network.ApiTokenCreateResponse
import com.mycorrhizal.crm.model.network.ApiTokenInput
import com.mycorrhizal.crm.model.network.DEFAULT_API_TOKEN_EXPIRY_DAYS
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

/** A create (null [rotatedName]) or rotation that got no definite answer (issue #4039). */
data class LostAnswer(val rotatedName: String? = null)

data class ApiTokensUiState(
    val tokens: List<ApiToken> = emptyList(),
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val isRevokingAll: Boolean = false,
    /** Id of the token whose single revoke call is in flight, if any. */
    val revokingId: Int? = null,
    /** Id of the token whose rotate call is in flight, if any. */
    val rotatingId: Int? = null,
    /** The just-created or just-rotated token whose secret is on screen (one-shot dialog). */
    val revealedToken: ApiTokenCreateResponse? = null,
    /** True when [revealedToken] came from rotate rather than create -- swaps the dialog's copy. */
    val revealedIsRotation: Boolean = false,
    /** A transient action error (load/create/revoke/revoke-all/rotate), shown and then cleared. */
    val error: ApiError? = null,
    /** Issue #2629: the last list load failed (cleared when a load starts); shown with Retry. */
    val loadError: ApiError? = null,
    /** How many tokens the last revoke-all call actually revoked, shown and then cleared. */
    val revokedAllCount: Int? = null,
    /** A secret may have been issued without being shown; kept until dismissed. */
    val lostAnswer: LostAnswer? = null,
    /** The create dialog is up; only a successful or unanswered create, or the user, closes it. */
    val isCreateOpen: Boolean = false,
    /** Why the open create dialog's last save failed (issue #4432). */
    val createError: ApiError? = null,
    /** The signed-in server and user, for the DAV client details of a new token. */
    val serverUrl: String? = null,
    val username: String? = null
) {
    /** A create or rotation is in flight; there is one slot for its one-time secret. */
    val isIssuing: Boolean get() = isSaving || rotatingId != null

    val activeCount: Int get() = tokens.count { it.isActive() }
}

/** A token is usable when it hasn't been revoked and hasn't passed its expiry. */
fun ApiToken.isExpired(): Boolean {
    val expiresAt = expiresAt ?: return false
    return runCatching {
        java.time.Instant.parse(
            expiresAt
        ) <= java.time.Instant.now()
    }.getOrDefault(false)
}

fun ApiToken.isActive(): Boolean = revokedAt == null && !isExpired()

/**
 * API token list/create/revoke/revoke-all/rotate (issue #413's Android
 * follow-up, #573), mirroring web's SettingsPage.tsx API-token section.
 *
 * Unlike [WebhooksViewModel] (which patches its list in memory after a
 * mutation), every mutating call here re-[load]s the list afterward instead
 * of patching state locally. A revoke/rotate changes a token's status and
 * (for rotate) mints a whole new row; re-fetching keeps `revoked_at` and the
 * newly-issued row's timestamps as the server's authoritative values rather
 * than a client-fabricated guess -- the same choice web's SettingsPage.tsx
 * makes (`await fetchTokens()` after every mutation).
 */
@HiltViewModel
class ApiTokensViewModel @Inject constructor(
    private val repository: ApiTokenRepository,
    private val authRepository: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ApiTokensUiState())
    val uiState: StateFlow<ApiTokensUiState> = _uiState.asStateFlow()

    /** A newer list request (or a mutation's follow-up) supersedes an older one. */
    private var loadToken = 0L

    init {
        load()
        viewModelScope.launch {
            authRepository.observeSession().collect { session ->
                _uiState.update {
                    it.copy(serverUrl = session.serverUrl, username = session.username)
                }
            }
        }
    }

    fun openCreate() {
        _uiState.update { it.copy(isCreateOpen = true, createError = null) }
    }

    /** Not while saving: the answer carries a secret that is shown only once. */
    fun closeCreate() {
        if (_uiState.value.isSaving) return
        _uiState.update { it.copy(isCreateOpen = false, createError = null) }
    }

    fun load() {
        _uiState.update { it.copy(error = null) }
        fetch()
    }

    /** Reads the list, keeping any action error already on screen. */
    private fun fetch() {
        val token = ++loadToken
        _uiState.update { it.copy(isLoading = true, loadError = null) }
        viewModelScope.launch {
            repository.list()
                .onSuccess { list ->
                    if (token != loadToken) return@onSuccess
                    _uiState.update { it.copy(isLoading = false, tokens = list) }
                }
                .onFailure { e ->
                    if (token != loadToken) return@onFailure
                    val error = e.toApiError()
                    _uiState.update {
                        it.copy(isLoading = false, error = error, loadError = error)
                    }
                }
        }
    }

    /** A null [expiresInDays] asks for a token that never expires (CardDAV/CalDAV only). */
    fun create(
        name: String,
        expiresInDays: Int? = DEFAULT_API_TOKEN_EXPIRY_DAYS,
        scope: String? = null,
        scopes: List<String>? = null
    ) {
        if (_uiState.value.isIssuing || name.isBlank()) return
        require(scopes != null || scope != null) { "choose scopes or a legacy scope" }
        _uiState.update { it.copy(isSaving = true, error = null, createError = null) }
        viewModelScope.launch {
            val input = ApiTokenInput(
                name = name.trim(),
                expiresInDays = expiresInDays,
                scope = scope.takeIf { scopes == null },
                scopes = scopes,
                neverExpires = true.takeIf { expiresInDays == null }
            )
            repository.create(input)
                .onSuccess { created ->
                    _uiState.update {
                        it.copy(
                            isSaving = false,
                            isCreateOpen = false,
                            revealedToken = created,
                            revealedIsRotation = false
                        )
                    }
                    fetch()
                }
                .onFailure { e ->
                    val error = e.toApiError()
                    _uiState.update {
                        // An unanswered create closes the dialog, so that the warning is not
                        // followed by a second tap that makes a second token.
                        if (it.isCreateOpen && !error.mayHaveBeenApplied()) {
                            it.copy(isSaving = false, createError = error)
                        } else {
                            it.copy(isSaving = false, isCreateOpen = false, error = error)
                        }
                    }
                    onIssueFailure(error, LostAnswer())
                }
        }
    }

    fun revoke(token: ApiToken) {
        viewModelScope.launch {
            _uiState.update { it.copy(revokingId = token.id, error = null) }
            repository.revoke(token.id)
                .onSuccess {
                    _uiState.update { it.copy(revokingId = null) }
                    fetch()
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
        if (_uiState.value.isRevokingAll) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRevokingAll = true, error = null, revokedAllCount = null) }
            repository.revokeAll()
                .onSuccess { result ->
                    _uiState.update {
                        it.copy(
                            isRevokingAll = false,
                            revokedAllCount = result.revoked
                        )
                    }
                    fetch()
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

    fun rotate(token: ApiToken) {
        if (_uiState.value.isIssuing) return
        _uiState.update { it.copy(rotatingId = token.id, error = null) }
        viewModelScope.launch {
            repository.rotate(token.id)
                .onSuccess { result ->
                    _uiState.update {
                        it.copy(
                            rotatingId = null,
                            revealedToken = result,
                            revealedIsRotation = true
                        )
                    }
                    fetch()
                }
                .onFailure { e ->
                    val error = e.toApiError()
                    _uiState.update { it.copy(rotatingId = null, error = error) }
                    onIssueFailure(error, LostAnswer(rotatedName = token.name))
                }
        }
    }

    /**
     * A create or rotation may have gone through although it failed here: warn, and re-read
     * the list so the token can be revoked.
     */
    private fun onIssueFailure(error: ApiError, lost: LostAnswer) {
        if (!error.mayHaveBeenApplied()) return
        _uiState.update { it.copy(lostAnswer = lost) }
        // Not load(), which would drop the error just reported.
        fetch()
    }

    fun dismissLostAnswer() {
        _uiState.update { it.copy(lostAnswer = null) }
    }

    fun dismissRevealedToken() {
        _uiState.update { it.copy(revealedToken = null, revealedIsRotation = false) }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null) }
    }

    fun onRevokedAllCountShown() {
        _uiState.update { it.copy(revokedAllCount = null) }
    }
}
