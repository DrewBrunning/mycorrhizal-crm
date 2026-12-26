package com.mycorrhizal.crm

import com.mycorrhizal.crm.data.session.OidcPendingRequestStore
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.OidcReauthCallback
import com.mycorrhizal.crm.domain.repository.OidcReauthCallbackOutcome
import com.mycorrhizal.crm.domain.repository.OidcReauthProof
import com.mycorrhizal.crm.domain.repository.OidcReauthRepository
import com.mycorrhizal.crm.domain.repository.OidcReauthStatus
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.toApiError
import java.security.MessageDigest
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Issues #4028/#4051: the Android half of the fresh OIDC re-authentication a
 * password-less account needs before deleting itself (ADR 0020). Mirrors
 * [OidcLoginCoordinator]'s security rules but is a SEPARATE flow on a SEPARATE
 * store slot and NEVER signs in or changes the session:
 *
 *  - start generates a state nonce + PKCE verifier, persists them per profile
 *    with a fingerprint of the session token that started the flow, then asks
 *    the server for the provider URL (with only the S256 challenge);
 *  - the deep link is accepted only when its `state` matches that live pending
 *    request, it is within the TTL, and the session token fingerprint still
 *    matches; the pending request is consumed whatever the outcome;
 *  - a successful return stores the short-lived proof with the same verifier
 *    and session binding until DELETE /account uses it (or a 400 says it is
 *    gone), so process death during the browser round trip is covered;
 *  - only the non-secret [status] is exposed; the proof and verifier never
 *    enter UI state.
 */
@Singleton
class OidcReauthCoordinator @Inject constructor(
    private val apiClient: ApiClient,
    private val sessionManager: SessionManager,
    private val pendingStore: OidcPendingRequestStore,
    private val clock: Clock
) : OidcReauthRepository {

    private val _status = MutableStateFlow(OidcReauthStatus.Idle)
    override val status: StateFlow<OidcReauthStatus> = _status.asStateFlow()

    override suspend fun refresh() {
        sessionManager.awaitHydrated()
        val profileId = sessionManager.activeProfileId() ?: run {
            _status.value = OidcReauthStatus.Idle
            return
        }
        val binding = sessionBinding()
        val record = pendingStore.loadReauthProof(profileId)
        if (record != null && binding != null && record.sessionBinding == binding) {
            _status.value = OidcReauthStatus.Confirmed
        } else {
            if (record != null) pendingStore.clearReauth(profileId)
            _status.value = OidcReauthStatus.Idle
        }
    }

    override suspend fun start(): Result<String> {
        sessionManager.awaitHydrated()
        val profileId = sessionManager.activeProfileId()
            ?: return Result.failure(IllegalStateException("No active server profile"))
        val binding = sessionBinding()
            ?: return Result.failure(IllegalStateException("No active session"))

        val state = OidcPkce.generateState()
        val verifier = OidcPkce.generateVerifier()
        // A new start replaces any previous pending request or proof for this profile.
        pendingStore.clearReauth(profileId)
        pendingStore.saveReauthPending(
            profileId = profileId,
            state = state,
            codeVerifier = verifier,
            sessionBinding = binding
        )
        _status.value = OidcReauthStatus.Awaiting

        return apiClient.startOidcReauth(
            state = state,
            codeChallenge = OidcPkce.challenge(verifier)
        ).fold(
            onSuccess = { response -> Result.success(response.authorizationUrl) },
            onFailure = { error ->
                pendingStore.clearReauth(profileId)
                _status.value = OidcReauthStatus.Idle
                Result.failure(error.toApiError())
            }
        )
    }

    override suspend fun onCallback(result: OidcReauthCallback): OidcReauthCallbackOutcome {
        sessionManager.awaitHydrated()
        val profileId = sessionManager.activeProfileId()
            ?: return OidcReauthCallbackOutcome.Ignored
        val pending = pendingStore.loadReauthPending(profileId)
            ?: return OidcReauthCallbackOutcome.Ignored
        // Whatever the outcome, this return consumes the pending request (and
        // any earlier proof) so a replay cannot match it later.
        pendingStore.clearReauth(profileId)

        val binding = sessionBinding()
        val returnedState = when (result) {
            is OidcReauthCallback.Success -> result.state
            is OidcReauthCallback.Failure -> result.state
        }
        val live = binding != null &&
            pending.sessionBinding == binding &&
            !pending.isExpired(clock.millis()) &&
            OidcPkce.verifyState(pending.state, returnedState)

        if (result is OidcReauthCallback.Success && live) {
            pendingStore.saveReauthProof(
                profileId = profileId,
                proof = result.code,
                codeVerifier = pending.codeVerifier,
                sessionBinding = pending.sessionBinding
            )
            _status.value = OidcReauthStatus.Confirmed
            return OidcReauthCallbackOutcome.Confirmed
        }
        _status.value = OidcReauthStatus.Failed
        return OidcReauthCallbackOutcome.Failed
    }

    override suspend fun proof(): OidcReauthProof? {
        sessionManager.awaitHydrated()
        val profileId = sessionManager.activeProfileId() ?: return null
        val binding = sessionBinding() ?: run {
            pendingStore.clearReauth(profileId)
            _status.value = OidcReauthStatus.Idle
            return null
        }
        val record = pendingStore.loadReauthProof(profileId) ?: return null
        if (record.sessionBinding != binding) {
            pendingStore.clearReauth(profileId)
            _status.value = OidcReauthStatus.Idle
            return null
        }
        _status.value = OidcReauthStatus.Confirmed
        return OidcReauthProof(record.proof, record.codeVerifier)
    }

    override suspend fun invalidateProof() {
        sessionManager.awaitHydrated()
        val profileId = sessionManager.activeProfileId() ?: return
        pendingStore.clearReauth(profileId)
        _status.value = OidcReauthStatus.Idle
    }

    override suspend fun clear(profileId: String?) {
        sessionManager.awaitHydrated()
        val activeId = sessionManager.activeProfileId()
        val target = profileId ?: activeId ?: return
        pendingStore.clearReauth(target)
        if (target == activeId) _status.value = OidcReauthStatus.Idle
    }

    /**
     * A one-way fingerprint of the current session token. The server binds the
     * proof to the JWT's session id, so a device-grant exchange (which swaps
     * the token without ending the profile) invalidates both the pending
     * request and any stored proof here too.
     */
    private suspend fun sessionBinding(): String? {
        val token = sessionManager.token()?.takeIf { it.isNotBlank() } ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(token.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
