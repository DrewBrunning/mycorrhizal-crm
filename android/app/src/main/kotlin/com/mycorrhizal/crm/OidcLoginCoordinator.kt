package com.mycorrhizal.crm

import android.util.Log
import com.mycorrhizal.crm.data.session.OidcPendingRequestStore
import com.mycorrhizal.crm.data.session.PendingWipeException
import com.mycorrhizal.crm.data.session.ProfileUpdate
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.DeviceGrantRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** The outcome of handling an OIDC native-return deep link. */
internal enum class OidcCallbackOutcome {
    /** The URI was not this app's OIDC callback; nothing happened. */
    Ignored,

    /** The callback was rejected (or the exchange failed); show the error. */
    Failed,

    /** The session was redeemed and persisted. */
    Succeeded
}

/**
 * Issue #965: the orchestration behind the Android OIDC native flow, factored
 * out of [MainActivity] so the security-critical decisions are unit-testable
 * without an Activity:
 *
 *  - only a callback whose `state` matches a request *this app* started is
 *    redeemed, and only while that request is within its TTL;
 *  - the callback's single-use code is redeemed with the PKCE verifier that
 *    never left the device, so an interceptor of the interceptable
 *    `mycorrhizal://` redirect gets nothing usable;
 *  - the browser is opened with only the state + S256 challenge, never the
 *    verifier.
 */
internal class OidcLoginCoordinator(
    private val sessionManager: SessionManager,
    private val authRepository: AuthRepository,
    private val pendingStore: OidcPendingRequestStore,
    private val launchBrowser: (String) -> Unit,
    // v1.8.0 follow-up: OIDC is another interactive login path; signing in as
    // a different account must drop the previous account's local grant.
    private val deviceGrantRepository: DeviceGrantRepository,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {

    /**
     * Generate a fresh state nonce + PKCE verifier, persist them, and open the
     * backend's OIDC login URL with only the state and the S256 challenge.
     */
    suspend fun start(serverUrl: String) {
        val state = OidcPkce.generateState()
        val verifier = OidcPkce.generateVerifier()
        // ADR 0028 Decision 1: the pending request is per-profile. The Auth
        // screen's URL field has already created/updated the active profile,
        // but anchor it here too so a direct SSO tap is never profile-less.
        sessionManager.setServerUrl(serverUrl)
        val profileId = sessionManager.activeProfileId()
            ?: return
        pendingStore.save(profileId, state, verifier)
        // The verifier never goes in the URL — only its one-way S256 hash.
        val url = serverUrl.trim().trimEnd('/') +
            "/api/v1/auth/oidc/login?client=android" +
            "&state=" + encode(state) +
            "&code_challenge=" + encode(OidcPkce.challenge(verifier)) +
            "&code_challenge_method=S256"
        launchBrowser(url)
    }

    /**
     * Handle a deep link already parsed by [parseOidcReturn]. [result] is null
     * when the URI is not this app's OIDC callback.
     */
    suspend fun onCallback(result: OidcReturn?): OidcCallbackOutcome = when (result) {
        null -> OidcCallbackOutcome.Ignored

        is OidcReturn.Failure -> {
            // Best-effort clear so a later callback cannot match a stale
            // pending state; the flow is over either way.
            sessionManager.activeProfileId()?.let { pendingStore.clear(it) }
            OidcCallbackOutcome.Failed
        }

        is OidcReturn.Success -> redeem(result)

        // Issue #4028/#4051: re-authentication returns belong to the separate
        // account-deletion flow and must never touch sign-in state.
        is OidcReturn.ReauthSuccess, is OidcReturn.ReauthFailure ->
            OidcCallbackOutcome.Ignored
    }

    private suspend fun redeem(result: OidcReturn.Success): OidcCallbackOutcome {
        // A cold-start return reads the persisted session asynchronously at
        // startup; without awaiting it the server URL could still be null.
        sessionManager.awaitHydrated()
        val serverUrl = sessionManager.serverUrl()
        if (serverUrl.isNullOrBlank()) return OidcCallbackOutcome.Failed
        val profileId = sessionManager.activeProfileId() ?: return OidcCallbackOutcome.Failed

        // Accept only a callback bound to a live request this app started. The
        // pending request is consumed whatever the outcome.
        val pending = pendingStore.load(profileId)
        pendingStore.clear(profileId)
        // Issue #4173: someone signed in since the request started. Their session
        // stays, the code is not exchanged and there is no error to show.
        if (sessionManager.token() != null) return OidcCallbackOutcome.Ignored
        if (pending == null ||
            pending.isExpired(nowMillis()) ||
            !OidcPkce.verifyState(pending.state, result.state)
        ) {
            return OidcCallbackOutcome.Failed
        }

        val generationBeforeExchange = sessionManager.sessionGeneration()
        val token = authRepository
            .completeOidcNativeLogin(result.code, pending.codeVerifier)
            .getOrElse { return OidcCallbackOutcome.Failed }

        // Issue #4173: the same again, for whatever happened during the exchange.
        if (sessionManager.token() != null ||
            sessionManager.activeProfileId() != profileId ||
            sessionManager.sessionGeneration() != generationBeforeExchange
        ) {
            return OidcCallbackOutcome.Ignored
        }

        try {
            sessionManager.setSession(
                serverUrl = serverUrl,
                token = token,
                state = SessionState(language = result.language, dateFormat = result.dateFormat)
            )
        } catch (e: PendingWipeException) {
            Log.w(TAG, "OIDC sign-in refused", e)
            return OidcCallbackOutcome.Failed
        }
        val generation = sessionManager.sessionGeneration()

        // Validate the JWT against the server and enrich the profile the way a
        // normal login does; a stale/expired token never flips to logged-in.
        val profile = authRepository.fetchCurrentUser()
        return profile.fold(
            onSuccess = { user ->
                // Issue #4283: the grant calls act on the session in use, so skip them once
                // that is no longer the one this return established.
                if (user.id != 0 && isStillSignedIn(generation, token)) {
                    deviceGrantRepository.clearIfOwnedByOtherUser(user.id)
                }
                val applied = sessionManager.setProfileIfCurrent(
                    ProfileUpdate(
                        userId = user.id.takeIf { it != 0 },
                        username = user.username,
                        isAdmin = user.isAdmin,
                        // Issue #4442: the return link does not carry it.
                        timeFormat = user.timeFormat
                    ),
                    generation
                )
                // Issue #4049: only after the owner check, as for a password sign-in.
                if (applied && user.id != 0) {
                    deviceGrantRepository.linkStoredGrantToCurrentSession()
                }
                OidcCallbackOutcome.Succeeded
            },
            onFailure = {
                sessionManager.clearSessionIfCurrent(generation, token, retainOutbox = true)
                OidcCallbackOutcome.Failed
            }
        )
    }

    private fun isStillSignedIn(generation: Long, token: String): Boolean =
        sessionManager.sessionGeneration() == generation && sessionManager.bearerToken() == token

    private companion object {
        const val TAG = "OidcLoginCoordinator"
    }

    private fun encode(value: String): String =
        // The String-charset overload (API 1); the Charset overload is API 33.
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
}
