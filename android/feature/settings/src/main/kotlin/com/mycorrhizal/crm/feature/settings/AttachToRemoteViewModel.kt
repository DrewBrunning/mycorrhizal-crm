package com.mycorrhizal.crm.feature.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.attach.AttachException
import com.mycorrhizal.crm.data.attach.AttachFailure
import com.mycorrhizal.crm.data.attach.AttachFinishResult
import com.mycorrhizal.crm.data.attach.AttachPreview
import com.mycorrhizal.crm.data.attach.AttachProgress
import com.mycorrhizal.crm.data.attach.AttachSignInResult
import com.mycorrhizal.crm.data.attach.AttachToRemoteCoordinator
import com.mycorrhizal.crm.data.passkey.PasskeyCredentialClient
import com.mycorrhizal.crm.data.passkey.PasskeyIssue
import com.mycorrhizal.crm.data.passkey.PasskeyResult
import com.mycorrhizal.crm.data.passkey.SecondFactorPrompt
import com.mycorrhizal.crm.data.passkey.offersPasskey
import com.mycorrhizal.crm.data.passkey.secondFactorPrompt
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.model.network.RowImportAction
import com.mycorrhizal.crm.model.network.SourceImportResult
import com.mycorrhizal.crm.model.util.Validators
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where the wizard is. Every step before [Done] leaves the Local profile active and writable. */
enum class AttachStep {
    Loading,
    Blocked,
    SignIn,
    TwoFactor,
    Working,

    /** Issue #4340: some calls and texts could not be sent to the source before the export. */
    UnsentItems,

    /** Export/upload/preview failed after sign-in; offers a resumable retry. */
    PrepareFailed,
    Review,
    Done
}

data class AttachUiState(
    val step: AttachStep = AttachStep.Loading,
    /** Remote profiles the user can pick instead of typing a URL. */
    val remoteProfiles: List<ServerProfile> = emptyList(),
    val progress: AttachProgress? = null,
    val preview: AttachPreview? = null,
    /** Per-row add/skip/update decisions, seeded from each row's suggested action. */
    val rowActions: Map<Int, String> = emptyMap(),
    val result: SourceImportResult? = null,
    /** The remote import has been applied; only the switch + archive remain. */
    val importApplied: Boolean = false,
    /** Unsynced Local interactions the final switch would drop; non-null shows the confirm dialog. */
    val pendingDiscardCount: Int? = null,
    /** Issue #4340: how many calls and texts the move will not include; set on [AttachStep.UnsentItems]. */
    val unsentCount: Int = 0,
    /** Issue #1293: how the 2FA step presents itself (code field always; passkey action when the gate is open). */
    val twoFactorPrompt: SecondFactorPrompt = SecondFactorPrompt.STANDARD,
    /** Set when a passkey attempt dropped the step to code-only at runtime, so the copy can say why. */
    val passkeyIssue: PasskeyIssue? = null,
    val twoFactorMethods: List<String>? = null,
    @StringRes val errorRes: Int? = null,
    val error: ApiError? = null
)

/**
 * ADR 0028 Decision 3 / issue #1265: the "Move this data to a server" wizard.
 * A thin adapter over [AttachToRemoteCoordinator], which owns the ordering and
 * the invariants (Local stays active until the final switch; the bundle stays in
 * memory; one Idempotency-Key per run). This class only maps step results onto
 * UI state, so it holds no policy of its own.
 */
@HiltViewModel
class AttachToRemoteViewModel @Inject constructor(
    private val coordinator: AttachToRemoteCoordinator,
    private val sessionManager: SessionManager,
    private val passkeyClient: PasskeyCredentialClient
) : ViewModel() {

    private val _uiState = MutableStateFlow(AttachUiState())
    val uiState: StateFlow<AttachUiState> = _uiState.asStateFlow()

    /** Issue #4340: remembered for the whole run, so a later retry does not ask again. */
    private var unsentAccepted = false

    init {
        viewModelScope.launch {
            coordinator.begin().fold(
                onSuccess = {
                    val remotes = sessionManager.profiles().filter {
                        it.kind is ServerProfileKind.Remote
                    }
                    _uiState.update { it.copy(step = AttachStep.SignIn, remoteProfiles = remotes) }
                },
                onFailure = {
                    _uiState.update {
                        it.copy(
                            step = AttachStep.Blocked,
                            errorRes = R.string.attach_error_not_local
                        )
                    }
                }
            )
        }
    }

    /**
     * Step 1: sign in to [existingProfileId] or, when null, a new profile for
     * [url]. Then straight on to export → upload → preview.
     */
    fun signIn(
        existingProfileId: String?,
        label: String,
        url: String,
        identifier: String,
        password: String
    ) {
        if (_uiState.value.step != AttachStep.SignIn) return
        if (existingProfileId == null && !Validators.isValidServerUrl(url.trim().trimEnd('/'))) {
            _uiState.update {
                it.copy(
                    errorRes = R.string.servers_add_invalid_url,
                    error = null
                )
            }
            return
        }
        if (identifier.isBlank() || password.isEmpty()) {
            _uiState.update {
                it.copy(
                    errorRes = R.string.attach_error_credentials,
                    error = null
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    step = AttachStep.Working,
                    errorRes = null,
                    error = null,
                    progress = null
                )
            }
            coordinator.signIn(existingProfileId, label, url, identifier.trim(), password).fold(
                onSuccess = { outcome -> onSignedIn(outcome) },
                onFailure = { failure ->
                    fail(
                        AttachStep.SignIn,
                        failure,
                        badCredentialsOn401 = true
                    )
                }
            )
        }
    }

    fun submitTwoFactor(code: String) {
        if (_uiState.value.step != AttachStep.TwoFactor || code.isBlank()) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    step = AttachStep.Working,
                    errorRes = null,
                    error = null
                )
            }
            coordinator.completeTwoFactor(code.trim()).fold(
                onSuccess = { outcome -> onSignedIn(outcome) },
                onFailure = { failure ->
                    fail(
                        AttachStep.TwoFactor,
                        failure,
                        badCredentialsOn401 = true
                    )
                }
            )
        }
    }

    /**
     * Issue #1293 / ADR 0034: the passkey alternative to [submitTwoFactor] for
     * the remote being attached. Same shape as the login screen's flow (begin →
     * Credential Manager → finish); [context] is the Activity for the provider
     * UI and is not retained. Cancel is silent; an association failure or a
     * missing provider drops the step to code-only with copy saying why.
     */
    fun usePasskey(context: Context) {
        val state = _uiState.value
        if (state.step != AttachStep.TwoFactor || !state.twoFactorPrompt.offersPasskey) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    step = AttachStep.Working,
                    errorRes = null,
                    error = null
                )
            }
            val options = coordinator.beginPasskey().getOrElse { failure ->
                fail(AttachStep.TwoFactor, failure)
                return@launch
            }
            when (val ceremony = passkeyClient.getPasskey(context, options)) {
                is PasskeyResult.Success -> coordinator.completePasskey(ceremony.json).fold(
                    onSuccess = { outcome -> onSignedIn(outcome) },
                    onFailure = { failure -> failPasskey(failure) }
                )

                PasskeyResult.Cancelled -> _uiState.update { it.copy(step = AttachStep.TwoFactor) }

                PasskeyResult.NoMatchingPasskey ->
                    _uiState.update {
                        it.copy(
                            step = AttachStep.TwoFactor,
                            errorRes = R.string.login_error_passkey_no_match
                        )
                    }

                PasskeyResult.NotAssociated -> degradePasskey(PasskeyIssue.NOT_ASSOCIATED)

                PasskeyResult.NoProvider -> degradePasskey(PasskeyIssue.NO_PROVIDER)

                PasskeyResult.AlreadyRegistered, is PasskeyResult.Failed ->
                    _uiState.update {
                        it.copy(
                            step = AttachStep.TwoFactor,
                            errorRes = R.string.login_error_passkey_failed
                        )
                    }
            }
        }
    }

    private fun degradePasskey(issue: PasskeyIssue) {
        _uiState.update {
            it.copy(
                step = AttachStep.TwoFactor,
                twoFactorPrompt = secondFactorPrompt(it.twoFactorMethods, passkeyAvailable = false),
                passkeyIssue = issue
            )
        }
    }

    private fun failPasskey(failure: Throwable) {
        val apiError = failure.toApiError()
        if (apiError is ApiError.Client && apiError.code == HTTP_TOO_MANY_REQUESTS) {
            fail(AttachStep.TwoFactor, failure)
        } else {
            _uiState.update {
                it.copy(
                    step = AttachStep.TwoFactor,
                    errorRes = R.string.login_error_passkey_failed,
                    error = null,
                    progress = null
                )
            }
        }
    }

    /** Issue #4340: try to send the waiting calls and texts again, then go on. */
    fun retryUnsent() = resumeFromUnsent(accept = false)

    /** Issue #4340: the user accepts that the waiting calls and texts are not moved. */
    fun continueWithoutUnsent() = resumeFromUnsent(accept = true)

    private fun resumeFromUnsent(accept: Boolean) {
        if (_uiState.value.step != AttachStep.UnsentItems) return
        if (accept) unsentAccepted = true
        // Leave the step before launching, so a second tap is ignored.
        _uiState.update { it.copy(step = AttachStep.Working) }
        viewModelScope.launch { prepare() }
    }

    /** Re-run the export/upload/preview steps after a failure; resumes where it stopped. */
    fun retryPrepare() {
        viewModelScope.launch { prepare() }
    }

    fun setRowAction(rowIndex: Int, action: String) {
        val row = _uiState.value.preview?.preview?.rows?.find { it.rowIndex == rowIndex } ?: return
        if (row.validationErrors.isNotEmpty()) return
        _uiState.update { it.copy(rowActions = it.rowActions + (rowIndex to action)) }
    }

    /** "Resolve all as merged" — every valid row takes its suggested action. */
    fun resolveAll() {
        val rows = _uiState.value.preview?.preview?.rows ?: return
        _uiState.update { state ->
            val next = state.rowActions.toMutableMap()
            rows.forEach { row ->
                if (row.validationErrors.isEmpty()) {
                    next[row.rowIndex] =
                        row.suggestedAction
                }
            }
            state.copy(rowActions = next)
        }
    }

    /** Step 5: apply the reviewed decisions on the remote, then switch and archive Local. */
    fun confirm() {
        if (_uiState.value.step != AttachStep.Review) return
        val actions = _uiState.value.rowActions.map { (index, action) ->
            RowImportAction(
                index,
                action
            )
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    step = AttachStep.Working,
                    errorRes = null,
                    error = null
                )
            }
            if (_uiState.value.importApplied) {
                // The remote import already ran (the switch was declined or
                // failed): finishing must not re-post the confirm.
                finish(discardPending = false)
                return@launch
            }
            coordinator.confirm(
                actions
            ) { progress -> _uiState.update { it.copy(progress = progress) } }.fold(
                onSuccess = { result ->
                    _uiState.update { it.copy(result = result, importApplied = true) }
                    finish(discardPending = false)
                },
                onFailure = { failure -> fail(AttachStep.Review, failure) }
            )
        }
    }

    /** The user agreed to drop the unsent Local interactions named in the dialog. */
    fun confirmDiscardAndFinish() {
        _uiState.update { it.copy(pendingDiscardCount = null, step = AttachStep.Working) }
        viewModelScope.launch { finish(discardPending = true) }
    }

    fun dismissDiscard() {
        // The import is already applied, so the only remaining action is
        // finishing; the Review step's button now does exactly that.
        _uiState.update { it.copy(pendingDiscardCount = null, step = AttachStep.Review) }
    }

    /** Leave the wizard before the switch: drop the remote session and the in-memory bundle. */
    fun cancel() {
        viewModelScope.launch { coordinator.cancel() }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(errorRes = null, error = null) }
    }

    override fun onCleared() {
        // The bundle must not outlive the wizard. close() is synchronous and
        // idempotent; the remote session (if any) expires server-side.
        coordinator.close()
    }

    private suspend fun onSignedIn(outcome: AttachSignInResult) {
        when (outcome) {
            is AttachSignInResult.TwoFactorRequired -> _uiState.update {
                it.copy(
                    step = AttachStep.TwoFactor,
                    twoFactorMethods = outcome.methods,
                    passkeyIssue = null,
                    twoFactorPrompt = secondFactorPrompt(
                        outcome.methods,
                        passkeyAvailable =
                            outcome.serverOffersPasskeys && passkeyClient.isSupported()
                    )
                )
            }

            AttachSignInResult.SignedIn -> prepare()
        }
    }

    private suspend fun prepare() {
        _uiState.update {
            it.copy(
                step = AttachStep.Working,
                errorRes = null,
                error = null,
                progress = null
            )
        }
        val unsent = runCatching { coordinator.sendUnsent() }.getOrElse { failure ->
            if (failure is CancellationException) throw failure
            fail(AttachStep.PrepareFailed, failure)
            return
        }
        if (unsent > 0 && !unsentAccepted) {
            _uiState.update { it.copy(step = AttachStep.UnsentItems, unsentCount = unsent) }
            return
        }
        coordinator.prepare { progress -> _uiState.update { it.copy(progress = progress) } }.fold(
            onSuccess = { attachPreview ->
                val seeded = attachPreview.preview.rows.associate { row ->
                    row.rowIndex to
                        if (row.validationErrors.isEmpty()) row.suggestedAction else "skip"
                }
                _uiState.update {
                    it.copy(
                        step = AttachStep.Review,
                        preview = attachPreview,
                        rowActions = seeded,
                        progress = null
                    )
                }
            },
            onFailure = { failure -> fail(AttachStep.PrepareFailed, failure) }
        )
    }

    private suspend fun finish(discardPending: Boolean) {
        runCatching { coordinator.finish(discardPending) }.fold(
            onSuccess = { outcome ->
                when (outcome) {
                    AttachFinishResult.Done -> _uiState.update {
                        it.copy(
                            step = AttachStep.Done,
                            progress = null
                        )
                    }

                    is AttachFinishResult.NeedsConfirmation -> _uiState.update {
                        it.copy(
                            step = AttachStep.Review,
                            pendingDiscardCount = outcome.pendingCount
                        )
                    }
                }
            },
            onFailure = { failure -> fail(AttachStep.Review, failure) }
        )
    }

    /**
     * Back to [step] with an error line. Every failure path leaves Local active:
     * nothing before [finish] activates or archives anything.
     */
    private fun fail(step: AttachStep, failure: Throwable, badCredentialsOn401: Boolean = false) {
        val apiError = failure.toApiError()
        if (badCredentialsOn401 && apiError is ApiError.Client &&
            apiError.code == HTTP_UNAUTHORIZED
        ) {
            // ApiError's generic 401 text is "Session expired"; on a login attempt it means wrong credentials.
            _uiState.update {
                it.copy(
                    step = step,
                    error = null,
                    errorRes = R.string.attach_error_bad_credentials,
                    progress = null
                )
            }
            return
        }
        // Issue #2920: a coordinator failure shows its translated line; any other
        // exception goes through ApiError (an unknown one is "Something went
        // wrong"). A Throwable's own message is English and never shown.
        val attachRes = (failure as? AttachException)?.failure?.messageRes()
        _uiState.update {
            it.copy(
                step = step,
                error = apiError.takeIf { attachRes == null },
                errorRes = attachRes,
                progress = null
            )
        }
    }

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_TOO_MANY_REQUESTS = 429
    }
}

/** The translated line for each coordinator failure (issue #2920). */
@StringRes
internal fun AttachFailure.messageRes(): Int = when (this) {
    AttachFailure.NotLocalProfile -> R.string.attach_error_not_local
    AttachFailure.NotRemoteProfile -> R.string.attach_error_not_remote
    AttachFailure.AlreadyArchived -> R.string.attach_error_already_archived
    AttachFailure.NoSession -> R.string.attach_error_no_session
    AttachFailure.NoPendingTwoFactor -> R.string.error_client_no_pending_two_factor
    AttachFailure.NotSignedIn -> R.string.attach_error_not_signed_in
    AttachFailure.NothingToConfirm -> R.string.attach_error_nothing_to_confirm
    AttachFailure.NoLocalProfile -> R.string.attach_error_no_local_profile
    AttachFailure.TimedOut -> R.string.attach_error_timed_out
    AttachFailure.ImportFailed -> R.string.attach_error_import_failed
}
