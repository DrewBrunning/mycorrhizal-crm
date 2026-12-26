package com.mycorrhizal.crm.domain.repository

import kotlinx.coroutines.flow.StateFlow

/**
 * The state of the fresh OIDC re-authentication a password-less account
 * (created by OIDC sign-in) needs before it can delete itself (issues
 * #4028/#4051, ADR 0020). Non-secret: the proof and PKCE verifier never enter
 * this status or the UI state.
 */
enum class OidcReauthStatus {
    /** No fresh re-authentication is confirmed for the active session. */
    Idle,

    /** The app sent the user to the provider and is waiting for the deep link. */
    Awaiting,

    /** A proof was returned for this session and can authorise one deletion. */
    Confirmed,

    /** The provider sign-in or its state binding failed; the user must start again. */
    Failed
}

/** A parsed re-authentication return from the `mycorrhizal://oidc/callback` deep link. */
sealed interface OidcReauthCallback {
    data class Success(val state: String, val code: String) : OidcReauthCallback
    data class Failure(val state: String, val error: String) : OidcReauthCallback
}

enum class OidcReauthCallbackOutcome {
    /** No pending re-authentication request matched; nothing changed. */
    Ignored,

    /** The return matched the pending request and a proof was stored. */
    Confirmed,

    /** The return was rejected, expired or mismatched; the pending request was consumed. */
    Failed
}

/** The secret material DELETE /account needs for a password-less account. Never put in UI state. */
data class OidcReauthProof(val proof: String, val codeVerifier: String)

/**
 * Orchestrates the Android fresh OIDC re-authentication for account deletion:
 * starts the server flow with a state + PKCE verifier persisted per profile
 * (separate from sign-in), binds the deep-link return to that pending request
 * and the current session, stores the proof until the deletion uses it, and
 * exposes only the non-secret [status] to the UI.
 */
interface OidcReauthRepository {
    val status: StateFlow<OidcReauthStatus>

    /** Reconciles [status] with the stored proof for the active profile and session. */
    suspend fun refresh()

    /** Starts a fresh re-authentication and returns the provider URL to open in a browser. */
    suspend fun start(): Result<String>

    /**
     * Handles a re-auth deep-link return. Never signs in and never changes the
     * session; consumes the live pending request whatever the outcome.
     */
    suspend fun onCallback(result: OidcReauthCallback): OidcReauthCallbackOutcome

    /** Returns the stored proof if it belongs to the active profile and current session, else null. */
    suspend fun proof(): OidcReauthProof?

    /** Drops any stored proof (for example after DELETE /account answers 400 oidc_reauth_proof). */
    suspend fun invalidateProof()

    /** Clears pending request and proof for [profileId] (null means the active profile). */
    suspend fun clear(profileId: String?)
}
