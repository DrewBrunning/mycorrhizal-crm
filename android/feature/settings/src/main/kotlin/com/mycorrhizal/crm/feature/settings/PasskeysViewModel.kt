package com.mycorrhizal.crm.feature.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.passkey.PasskeyAvailability
import com.mycorrhizal.crm.data.passkey.PasskeyCredentialClient
import com.mycorrhizal.crm.data.passkey.PasskeyResult
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.PasskeyRepository
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.model.network.WebAuthnCredential
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.mayHaveBeenApplied
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Passkey enrollment and management (issue #1293 / ADR 0034, web parity
 * `PasskeySettings.tsx`). Mirrors [TwoFactorViewModel]'s shape:
 *  - list → add (register begin → Credential Manager → register finish) →
 *    per-credential remove, gated on a live second-factor proof;
 *  - recovery codes minted with the account's FIRST second factor are shown
 *    exactly once ([PasskeysUiState.recoveryCodes]);
 *  - a user cancel is silent, an OIDC-provisioned account (403 at register
 *    begin) and a server that isn't associated with this app are persistent
 *    "cannot enroll" states rather than repeating errors.
 *
 * Adding a passkey always needs the account password (#3554, issue #4530), and
 * once the account holds a passkey or a confirmed authenticator app also a live
 * proof (issue #1337): a code, or an assertion from an existing passkey
 * ([addPasskeyWithExistingPasskey]). The password is passed straight through to
 * the request and is never part of [PasskeysUiState].
 *
 * A removal proof is either a TOTP/recovery code, or an assertion from ANOTHER
 * passkey ([PasskeyRepository.beginProof] passes the removed id as `exclude_id`,
 * #1317); the second route is only offered when another passkey exists and the
 * ceremony gate is open.
 *
 * The [Context] parameters are Activity contexts for the provider UI; they are
 * used for the duration of one call and never stored.
 */
@HiltViewModel
class PasskeysViewModel @Inject constructor(
    private val passkeyRepository: PasskeyRepository,
    private val passkeyClient: PasskeyCredentialClient,
    private val authRepository: AuthRepository,
    private val passkeyAvailability: PasskeyAvailability
) : ViewModel() {

    private val _uiState = MutableStateFlow(PasskeysUiState())
    val uiState: StateFlow<PasskeysUiState> = _uiState.asStateFlow()

    init {
        load()
    }

    fun load() {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(loading = true, error = null, errorRes = null) }
        viewModelScope.launch {
            val available = passkeyAvailability.isAvailable()
            // Only decides whether the add dialog asks for a proof; the server
            // enforces it either way, so a failed lookup is not fatal. It stays
            // null (unknown), which is not the answer "off" (issue #4434).
            val totpEnabled = authRepository.getTwoFactorStatus().getOrNull()?.enabled
            passkeyRepository.listPasskeys()
                .onSuccess { list ->
                    _uiState.update {
                        it.copy(
                            loading = false,
                            available = available,
                            passkeys = list,
                            totpEnabled = totpEnabled
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            loading = false,
                            available = available,
                            error = e.toApiError()
                        )
                    }
                }
        }
    }

    /** Open the "add a passkey" (name) dialog. */
    fun startAdd() {
        val state = _uiState.value
        if (state.busy || !state.canAdd) return
        _uiState.update { it.copy(adding = true, error = null, errorRes = null, messageRes = null) }
    }

    fun dismissAdd() {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(adding = false, error = null, errorRes = null) }
    }

    /**
     * Run the whole enrollment ceremony. A blank [name] lets the server choose a
     * default label. A no-op without [currentPassword]. When the account is
     * known to hold a second factor ([PasskeysUiState.codeRequired]) a non-blank
     * [proofCode] (TOTP or recovery code) is required too, and it is a no-op
     * without one. While that is unknown the code is optional.
     */
    fun addPasskey(
        context: Context,
        name: String,
        proofCode: String = "",
        currentPassword: String = ""
    ) {
        val state = _uiState.value
        if (state.busy || !state.canAdd || currentPassword.isEmpty()) return
        if (state.codeRequired && proofCode.isBlank()) return
        val code = proofCode.trim().takeIf { state.needsAddProof && it.isNotEmpty() }
        runAdd(context, name, currentPassword) { code?.let(SecondFactorProof::Code) }
    }

    /**
     * Enroll with the proof taken from an EXISTING passkey (issue #1337): the
     * proof ceremony ([PasskeyRepository.beginProof] over all passkeys) runs
     * first, then the enrollment. No-op when [PasskeysUiState.canProveAddWithPasskey]
     * is false (the option is hidden then).
     */
    fun addPasskeyWithExistingPasskey(
        context: Context,
        name: String,
        currentPassword: String = ""
    ) {
        val state = _uiState.value
        if (state.busy || !state.canAdd || !state.canProveAddWithPasskey) return
        if (currentPassword.isEmpty()) return
        runAdd(context, name, currentPassword, proofOwed = true) {
            proveWithExistingPasskey(context)
        }
    }

    /** Ceremony for the add-proof: null when it did not produce a proof (state already updated). */
    private suspend fun proveWithExistingPasskey(context: Context): SecondFactorProof? {
        val options = passkeyRepository.beginProof().getOrElse { e ->
            _uiState.update { it.copy(busy = false, error = e.toApiError()) }
            return null
        }
        return when (val ceremony = passkeyClient.getPasskey(context, options)) {
            is PasskeyResult.Success -> SecondFactorProof.Assertion(ceremony.json)

            PasskeyResult.Cancelled -> {
                _uiState.update { it.copy(busy = false) }
                null
            }

            PasskeyResult.NoMatchingPasskey -> {
                _uiState.update {
                    it.copy(
                        busy = false,
                        errorRes = R.string.settings_passkeys_no_other_here
                    )
                }
                null
            }

            PasskeyResult.NotAssociated -> {
                _uiState.update {
                    it.copy(
                        busy = false,
                        errorRes = R.string.settings_passkeys_not_associated
                    )
                }
                null
            }

            PasskeyResult.NoProvider -> {
                _uiState.update {
                    it.copy(
                        busy = false,
                        errorRes = R.string.settings_passkeys_no_provider
                    )
                }
                null
            }

            PasskeyResult.AlreadyRegistered, is PasskeyResult.Failed -> {
                _uiState.update {
                    it.copy(
                        busy = false,
                        errorRes = R.string.settings_passkeys_invalid_proof
                    )
                }
                null
            }
        }
    }

    private fun runAdd(
        context: Context,
        name: String,
        currentPassword: String,
        proofOwed: Boolean = false,
        obtainProof: suspend () -> SecondFactorProof?
    ) {
        _uiState.update { it.copy(busy = true, error = null, errorRes = null, messageRes = null) }
        viewModelScope.launch {
            val proof = obtainProof()
            // A proof is owed but the passkey ceremony produced none (cancelled or
            // failed): proveWithExistingPasskey already published why.
            if (proof == null && proofOwed) return@launch
            val begun = passkeyRepository.beginRegistration(name, proof, currentPassword)
            val options = begun.getOrElse { e ->
                onAddBeginFailed(e, proofSent = proof != null)
                return@launch
            }
            when (val ceremony = passkeyClient.createPasskey(context, options)) {
                is PasskeyResult.Success -> finishAdd(ceremony.json)

                PasskeyResult.Cancelled -> _uiState.update { it.copy(busy = false, adding = false) }

                PasskeyResult.NotAssociated ->
                    _uiState.update {
                        it.copy(
                            busy = false,
                            adding = false,
                            blockedRes = R.string.settings_passkeys_not_associated
                        )
                    }

                PasskeyResult.NoProvider ->
                    _uiState.update {
                        it.copy(
                            busy = false,
                            adding = false,
                            blockedRes = R.string.settings_passkeys_no_provider
                        )
                    }

                PasskeyResult.AlreadyRegistered ->
                    _uiState.update {
                        it.copy(
                            busy = false,
                            errorRes = R.string.settings_passkeys_already_registered
                        )
                    }

                PasskeyResult.NoMatchingPasskey, is PasskeyResult.Failed ->
                    _uiState.update {
                        it.copy(
                            busy = false,
                            errorRes = R.string.settings_passkeys_add_error
                        )
                    }
            }
        }
    }

    private suspend fun finishAdd(attestationJson: String) {
        val registered = passkeyRepository.finishRegistration(attestationJson).getOrElse { e ->
            onFinishFailed(e.toApiError())
            return
        }
        val refreshed = passkeyRepository.listPasskeys().getOrNull()
        _uiState.update { state ->
            state.copy(
                busy = false,
                adding = false,
                passkeys = refreshed ?: state.passkeys,
                recoveryCodes = registered.recoveryCodes.takeIf { it.isNotEmpty() },
                messageRes = R.string.settings_passkeys_add_success
            )
        }
    }

    private fun onFinishFailed(error: ApiError) {
        if (!error.mayHaveBeenApplied()) {
            _uiState.update { it.copy(busy = false, error = error) }
            return
        }
        // The passkey may be registered: warn and re-read the list (issue #4039).
        _uiState.update {
            val lost = if (it.codeRequired) LostPasskey.ADDED else LostPasskey.ADDED_FIRST
            it.copy(busy = false, adding = false, lostAdd = lost)
        }
        load()
    }

    private fun onAddBeginFailed(error: Throwable, proofSent: Boolean) {
        val apiError = error.toApiError()
        if (apiError.isWrongPassword()) {
            // Not a rejected proof: the dialog shows it on the password field (issue #4530).
            _uiState.update { it.copy(busy = false, error = apiError) }
        } else if (apiError is ApiError.Client && apiError.code == HTTP_BAD_REQUEST && proofSent) {
            // The proof was rejected (wrong code or failed assertion): localized copy, dialog stays open.
            _uiState.update {
                it.copy(
                    busy = false,
                    errorRes = R.string.settings_passkeys_invalid_proof
                )
            }
        } else if (apiError is ApiError.Client && apiError.code == HTTP_FORBIDDEN) {
            // The backend's oidcUserErr: an identity-provider account cannot enroll.
            // Persistent, like the TOTP screen's server-worded 403 — but it also
            // withdraws the Add action rather than offering a button that can only fail.
            _uiState.update {
                it.copy(busy = false, adding = false, blockedText = apiError.body)
            }
        } else {
            // The server says the account holds a factor after all: the dialog now
            // requires the code, keeping what was typed (issue #4434).
            val codeDemanded = !proofSent && apiError.isMissingCode()
            _uiState.update {
                it.copy(
                    busy = false,
                    error = apiError,
                    totpEnabled = if (codeDemanded) true else it.totpEnabled
                )
            }
        }
    }

    /** Ask to remove [credential]; opens the proof dialog. */
    fun requestRemove(credential: WebAuthnCredential) {
        if (_uiState.value.busy) return
        _uiState.update {
            it.copy(
                removing = credential,
                error = null,
                errorRes = null,
                messageRes = null
            )
        }
    }

    fun dismissRemove() {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(removing = null, error = null, errorRes = null) }
    }

    /** Remove the credential under [PasskeysUiState.removing], proven by a TOTP / recovery [code]. */
    fun removeWithCode(code: String) {
        val target = _uiState.value.removing ?: return
        if (_uiState.value.busy || code.isBlank()) return
        _uiState.update { it.copy(busy = true, error = null, errorRes = null) }
        viewModelScope.launch {
            passkeyRepository.removeWithCode(target.id, code.trim())
                .onSuccess { afterRemove(target) }
                .onFailure { e -> _uiState.update { it.copy(busy = false).withProofError(e) } }
        }
    }

    /**
     * Remove the credential under [PasskeysUiState.removing], proven by an
     * assertion from ANOTHER passkey. No-op when [PasskeysUiState.canProveWithPasskey]
     * is false (the option is hidden then).
     */
    fun removeWithAnotherPasskey(context: Context) {
        val state = _uiState.value
        val target = state.removing ?: return
        if (state.busy || !state.canProveWithPasskey) return
        _uiState.update { it.copy(busy = true, error = null, errorRes = null) }
        viewModelScope.launch {
            val options = passkeyRepository.beginProof(target.id).getOrElse { e ->
                _uiState.update { it.copy(busy = false).withProofError(e) }
                return@launch
            }
            when (val ceremony = passkeyClient.getPasskey(context, options)) {
                is PasskeyResult.Success ->
                    passkeyRepository.removeWithAssertion(target.id, ceremony.json)
                        .onSuccess { afterRemove(target) }
                        .onFailure { e ->
                            _uiState.update {
                                it.copy(
                                    busy = false
                                ).withProofError(e)
                            }
                        }

                PasskeyResult.Cancelled -> _uiState.update { it.copy(busy = false) }

                PasskeyResult.NoMatchingPasskey ->
                    _uiState.update {
                        it.copy(
                            busy = false,
                            errorRes = R.string.settings_passkeys_no_other_here
                        )
                    }

                PasskeyResult.NotAssociated ->
                    _uiState.update {
                        it.copy(
                            busy = false,
                            errorRes = R.string.settings_passkeys_not_associated
                        )
                    }

                PasskeyResult.NoProvider ->
                    _uiState.update {
                        it.copy(
                            busy = false,
                            errorRes = R.string.settings_passkeys_no_provider
                        )
                    }

                PasskeyResult.AlreadyRegistered, is PasskeyResult.Failed ->
                    _uiState.update {
                        it.copy(
                            busy = false,
                            errorRes = R.string.settings_passkeys_invalid_proof
                        )
                    }
            }
        }
    }

    private suspend fun afterRemove(removed: WebAuthnCredential) {
        val refreshed = passkeyRepository.listPasskeys().getOrNull()
        _uiState.update { state ->
            state.copy(
                busy = false,
                removing = null,
                passkeys = refreshed ?: state.passkeys.filterNot { it.id == removed.id },
                messageRes = R.string.settings_passkeys_remove_success
            )
        }
    }

    /** Dismiss the exactly-once recovery-codes dialog. */
    fun dismissRecoveryCodes() {
        _uiState.update { it.copy(recoveryCodes = null) }
    }

    fun dismissLostAdd() {
        _uiState.update { it.copy(lostAdd = null) }
    }

    fun onMessageShown() {
        _uiState.update { it.copy(messageRes = null) }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null, errorRes = null) }
    }

    /**
     * 400 is the backend's "proof rejected" (bad/missing code or a failed
     * assertion) → localized copy. 404 (unknown id) and 409 (no other passkey
     * remains) carry a specific server message, shown verbatim.
     */
    private fun PasskeysUiState.withProofError(error: Throwable): PasskeysUiState {
        val apiError = error.toApiError()
        return if (apiError is ApiError.Client && apiError.code == HTTP_BAD_REQUEST) {
            copy(errorRes = R.string.settings_passkeys_invalid_proof)
        } else {
            copy(error = error.toApiError())
        }
    }

    private companion object {
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_FORBIDDEN = 403
    }
}

/** A registration that got no definite answer; the first factor also mints recovery codes. */
enum class LostPasskey { ADDED, ADDED_FIRST }

data class PasskeysUiState(
    val loading: Boolean = true,
    /** The ceremony gate (server capability + device support); false hides Add and the passkey-proof route. */
    val available: Boolean = false,
    val passkeys: List<WebAuthnCredential> = emptyList(),
    /**
     * A confirmed authenticator app is enrolled (a second factor even with no
     * passkey); null when the lookup failed.
     */
    val totpEnabled: Boolean? = false,
    /** True while a network call or ceremony is in flight. */
    val busy: Boolean = false,
    /** The name dialog for a new passkey is open. */
    val adding: Boolean = false,
    /** The credential whose removal-proof dialog is open. */
    val removing: WebAuthnCredential? = null,
    /** Recovery codes minted with the account's first second factor — shown exactly once. */
    val recoveryCodes: List<String>? = null,
    /** Persistent "cannot enroll" reason (this server isn't associated / no provider on the device). */
    @StringRes val blockedRes: Int? = null,
    /** Persistent "cannot enroll" reason worded by the server (OIDC-provisioned account). */
    val blockedText: String? = null,
    /** A one-shot success line, shown then cleared. */
    @StringRes val messageRes: Int? = null,
    val error: ApiError? = null,
    @StringRes val errorRes: Int? = null,
    /** A passkey may have been added although this failed (issue #4039). */
    val lostAdd: LostPasskey? = null
) {
    /** Enrollment is offered only through an open gate and for an account that is not blocked. */
    val canAdd: Boolean get() = available && blockedRes == null && blockedText == null

    /** Adding a further factor needs a live proof once the account holds any factor (issue #1337). */
    val codeRequired: Boolean get() = passkeys.isNotEmpty() || totpEnabled == true

    /** The add dialog asks for a proof; optional unless [codeRequired] (issue #4434). */
    val needsAddProof: Boolean get() = codeRequired || totpEnabled == null

    /** "Verify with an existing passkey" while adding: the gate is open and a passkey exists to answer. */
    val canProveAddWithPasskey: Boolean get() = available && adding && passkeys.isNotEmpty()

    /** "Verify with another passkey" needs the gate and at least one passkey besides the removed one. */
    val canProveWithPasskey: Boolean get() = available && removing != null && passkeys.size > 1
}
