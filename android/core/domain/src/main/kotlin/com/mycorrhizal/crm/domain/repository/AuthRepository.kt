package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.AuthConfig
import com.mycorrhizal.crm.model.network.MessageResponse
import com.mycorrhizal.crm.model.network.PasswordStrength
import com.mycorrhizal.crm.model.network.TwoFactorConfirmResponse
import com.mycorrhizal.crm.model.network.TwoFactorSetupResponse
import com.mycorrhizal.crm.model.network.TwoFactorStatusResponse
import com.mycorrhizal.crm.model.network.UserProfile
import kotlinx.coroutines.flow.Flow

/** Describes the current session state exposed to the UI. */
data class SessionState(
    val serverUrl: String? = null,
    val isLoggedIn: Boolean = false,
    val userId: Int? = null,
    val username: String? = null,
    val isAdmin: Boolean = false,
    val language: String? = null,
    val dateFormat: String? = null,
    /**
     * The caller's "Me" contact pointer (T90, `users.self_contact_vcard_uid`)
     * — web parity for issue #831: drives the "You" badge and the
     * mark/unmark-as-me menu item everywhere a contact is shown. Null means
     * no contact is currently marked.
     */
    val selfContactVCardUid: String? = null,
    /**
     * Issue #832 (web parity): the caller's stored `enabled_contact_fields`
     * list — null means never configured. Contact detail/form screens must
     * resolve this via `ContactFieldKey.resolveEnabledFields` rather than
     * reading it raw.
     */
    val enabledContactFields: List<String>? = null,
    /**
     * True when this session was established with a `mycorrhizal_` API token rather than an
     * interactive sign-in. The server refuses credential and session-management routes to API
     * tokens (403 `auth_interactive_session_required`), so surfaces that manage them hide
     * themselves (issue #3896; mirrors the DAV password policy row, #3895).
     */
    val isApiToken: Boolean = false,
    /** The account's `time_format` token (`auto`, `12h`, `24h`); null is `auto` (issue #4442). */
    val timeFormat: String? = null
) {
    companion object {
        /** Prefix of an API token accepted by POST /auth/login; see LoginViewModel's validation. */
        const val API_TOKEN_PREFIX = "mycorrhizal_"
    }
}

/**
 * Outcome of the password step of interactive login (mirrors web
 * `auth.ts loginUser`): for a 2FA account the password alone never mints a
 * session.
 */
sealed interface LoginOutcome {
    /** A real session was issued (no 2FA on the account). */
    data object SessionEstablished : LoginOutcome

    /**
     * The account has 2FA enabled — complete the login with a TOTP/recovery
     * code via [AuthRepository.complete2faLogin] before any session exists.
     */
    data class TwoFactorRequired(
        /** Issue #1293: enrolled second-factor tokens from the login response; null from an older server. */
        val methods: List<String>? = null
    ) : LoginOutcome
}

/**
 * Passwordless discoverable-passkey challenge (discussion #2355): the one-use
 * server ceremony token plus the raw PublicKeyCredentialRequestOptions JSON.
 * Both are transient; neither is persisted.
 */
data class PasswordlessPasskeyChallenge(val ceremonyToken: String, val optionsJson: String)

/**
 * Authentication and session management.
 */
interface AuthRepository {
    /**
     * Login with username/email + password. Returns [LoginOutcome] so the
     * caller can tell a real session from a 2FA challenge that still needs
     * [complete2faLogin]; on success the returned JWT is stored.
     */
    suspend fun login(identifier: String, password: String): Result<LoginOutcome>

    /**
     * Step 2 of interactive login for a 2FA account: exchanges the transient
     * `2fa_pending` challenge captured by the preceding [login] plus a TOTP or
     * recovery code for a real session (the same persist + profile-fetch path
     * [login] uses). The challenge value lives in memory only, for the
     * in-flight login. Failures keep their HTTP status: 400 invalid code,
     * 401 missing/expired challenge (which clears the pending state, so the
     * caller must restart at step 1), 429 account lockout.
     */
    suspend fun complete2faLogin(code: String): Result<Unit>

    /**
     * Issue #1293 (passkey alternative to [complete2faLogin]): POST
     * /webauthn/login/begin for the in-flight 2FA login. Returns the server's
     * raw PublicKeyCredentialRequestOptions JSON. The `2fa_pending` challenge
     * stays private to the repository. 401 (expired / consumed) clears the
     * pending state, so the caller must restart at step 1; 409 means no passkey
     * is registered / the RP is not configured.
     */
    suspend fun beginPasskeyLogin(): Result<String>

    /**
     * Issue #1293: POST /webauthn/login/finish with the authenticator's
     * assertion JSON, then persist the session through EXACTLY the path
     * [complete2faLogin] uses (persist token, then profile fetch, rolling back
     * on a failed fetch). A rejected assertion (401) leaves the pending
     * challenge in place so the user can retry or fall back to a code; a
     * success or a failed profile fetch consumes it.
     */
    suspend fun completePasskeyLogin(assertionJson: String): Result<Unit>

    /**
     * Discussion #2355: begin a passwordless, client-side discoverable passkey
     * login. No password or `2fa_pending` challenge is involved; the returned
     * challenge carries the one-use ceremony token and the raw assertion
     * options. The server resolves the account from the credential.
     */
    suspend fun beginPasswordlessPasskeyLogin(): Result<PasswordlessPasskeyChallenge>

    /**
     * Discussion #2355: complete the passwordless ceremony and persist the
     * session through exactly the same path as [login] / [completePasskeyLogin]
     * (persist token, then profile fetch, rolling back on a failed fetch).
     */
    suspend fun completePasswordlessPasskeyLogin(
        challenge: PasswordlessPasskeyChallenge,
        assertionJson: String
    ): Result<Unit>

    /**
     * Issue #722 / discussion #2355 follow-up: turn possession of an enrolled
     * device grant — presented only after the local biometric/device-credential
     * prompt succeeded — into a real session. This is the login-screen
     * re-auth path, distinct from [DeviceGrantRepository.exchangeDeviceSession],
     * which refreshes an existing session past JWT expiry.
     */
    suspend fun loginWithDeviceGrant(deviceToken: String): Result<Unit>

    /** Authenticate with a `mycorrhizal_` API token (no password; bypasses 2FA). */
    suspend fun loginWithApiToken(token: String): Result<Unit>

    /**
     * Issue #965: redeem the short-lived code from the Android OIDC
     * `mycorrhizal://oidc/callback` deep link, using the PKCE verifier kept on
     * device, for a freshly-minted session JWT. Returns just the token — the
     * caller persists the session and fetches the profile, exactly as for
     * [login]. A stolen deep link carries the code but not the verifier, so it
     * cannot be redeemed.
     */
    suspend fun completeOidcNativeLogin(code: String, codeVerifier: String): Result<String>

    // M26: account creation + password reset.

    /**
     * GET /auth/oidc/config — public. RegisterScreen calls this to show a
     * "registration disabled" notice up front rather than only via the
     * eventual 403 on submit.
     */
    suspend fun getAuthConfig(): Result<AuthConfig>

    /** POST /register — creates the account. Does NOT authenticate; call [login] after. */
    suspend fun register(username: String, email: String, password: String): Result<Unit>

    /** POST /check-password-strength — server-side entropy/score for the register form. */
    suspend fun checkPasswordStrength(password: String): Result<PasswordStrength>

    /** POST /password-reset/request — anti-enumeration: the same message for known and unknown emails. */
    suspend fun requestPasswordReset(email: String): Result<String>

    /** POST /password-reset/confirm — resets the password with the emailed token. */
    suspend fun confirmPasswordReset(token: String, password: String): Result<Unit>

    /** Fetch the current user profile from the server (validates the token). */
    suspend fun fetchCurrentUser(): Result<UserProfile>

    /** PATCH the server language pref and update the in-session profile so `observeSession()` re-emits. */
    suspend fun updateLanguage(language: String): Result<Unit>

    /** PATCH the server date-format pref and update the in-session profile so `observeSession()` re-emits. */
    suspend fun updateDateFormat(dateFormat: String): Result<Unit>

    /** PATCH the server time-format pref; like [updateDateFormat]. */
    suspend fun updateTimeFormat(timeFormat: String): Result<Unit>

    /**
     * PATCH /users/me/self-contact (T90, issue #831 Android parity) — sets or
     * clears the caller's "Me" contact pointer, and updates the in-session
     * profile so `observeSession()` re-emits (mirrors [updateLanguage] /
     * [updateDateFormat]). A null [vcardUid] clears the pointer; a non-null
     * one must resolve to a non-deleted contact the caller owns (the server
     * 404s otherwise).
     */
    suspend fun updateSelfContact(vcardUid: String?): Result<Unit>

    /**
     * Reads GET /users/me again and applies it to the session (issue #3897), so a "me" pointer
     * changed elsewhere, or a profile a restored session never got, is picked up. The answer is
     * dropped when an [updateSelfContact] overlapped the read or the session changed meanwhile.
     * Success is true when the answer was applied, false when it was dropped.
     */
    suspend fun refreshProfile(): Result<Boolean>

    /**
     * GET /users/enabled-contact-fields (issue #832 Android parity) — the raw
     * stored value ("Contact field settings" screen), NOT merged into the
     * session (pure read, mirrors [fetchCurrentUser]). Null means the user
     * has never configured this; callers must resolve it via
     * `resolveEnabledFields` rather than treating null/empty the same way.
     */
    suspend fun getEnabledContactFields(): Result<List<String>?>

    /**
     * GET /users/favorite-countries (#3206, #3205) — the ordered ISO 3166-1 alpha-2 favourites the
     * address country picker lists first. A pure read; an account that never set any gets an empty list.
     */
    suspend fun getFavoriteCountries(): Result<List<String>>

    /**
     * PATCH /users/enabled-contact-fields (issue #832 Android parity) — the
     * same route web's ContactFieldSettings uses. Updates the in-session
     * profile so `observeSession()` re-emits for the contact detail/form
     * screens (mirrors [updateLanguage] / [updateDateFormat]). Returns the
     * server's echoed-back list on success.
     */
    suspend fun updateEnabledContactFields(fields: List<String>): Result<List<String>>

    /**
     * Issue #1997: the account-wide hide-empty default, carried on the same
     * `GET /users/enabled-contact-fields` response. A per-contact override
     * wins over it.
     */
    suspend fun getHideEmptyFields(): Result<Boolean>

    /**
     * PATCH /users/hide-empty-fields (issue #1997) — the account-wide
     * hide-empty default. Returns the stored value.
     */
    suspend fun updateHideEmptyFields(hideEmpty: Boolean): Result<Boolean>

    /**
     * PATCH /users/dav-password-policy (issue #3895, backend #2010) — whether
     * the account password may sign in to CardDAV/CalDAV. Returns the stored
     * value; the server refuses 409 while a second factor is enrolled.
     */
    suspend fun updateDavPasswordPolicy(allow: Boolean): Result<Boolean>

    /**
     * POST /users/change-password. On success the server bumps TokenVersion,
     * invalidating every JWT (including this session's), so the caller must
     * re-login — the web re-issues a cookie, bearer-token Android cannot.
     * A wrong current password surfaces the server's 400 message.
     */
    suspend fun changePassword(currentPassword: String, newPassword: String): Result<Unit>

    /**
     * DELETE /account (ADR 0020, issues #3898/#4028/#4051) — permanently delete
     * the signed-in account and all its data. A password account re-proves
     * [currentPassword]; a password-less (OIDC) account sends the fresh
     * re-authentication [oidcReauthProof] and PKCE [oidcReauthCodeVerifier]
     * instead (with [currentPassword] null). When 2FA is enabled a live
     * authenticator code is also required. A sole admin with other accounts
     * gets [com.mycorrhizal.crm.network.ApiError.AccountDeletionRequiresPromotion]
     * and retries with [promoteUserId]. Nothing local is cleared unless this succeeds.
     */
    suspend fun deleteAccount(
        currentPassword: String?,
        proof: SecondFactorProof?,
        promoteUserId: Long?,
        oidcReauthProof: String?,
        oidcReauthCodeVerifier: String?
    ): Result<Unit>

    // --- N8 two-factor management (issue #158, web parity #814). ---
    // Authenticated `/users/2fa/*`; mirrors web `frontend/src/api/users.ts`.
    // Nothing 2FA-related is persisted on the device beyond the session token.

    /** GET /users/2fa/status — whether 2FA is enabled. */
    suspend fun getTwoFactorStatus(): Result<TwoFactorStatusResponse>

    /**
     * POST /users/2fa/setup — mints a pending TOTP secret (409 if already enabled; 403 for OIDC accounts).
     * A passkey-only account already holds a second factor, so [proof] is
     * required for it (issue #1337; 400 = missing/wrong, 429 = locked out);
     * the first factor passes null.
     */
    suspend fun setupTwoFactor(proof: SecondFactorProof? = null): Result<TwoFactorSetupResponse>

    /**
     * POST /users/2fa/confirm — enables 2FA and returns the ten one-time
     * recovery codes (plaintext, shown exactly once). Bumps token_version:
     * the re-issued session token is stored so the current session survives.
     */
    suspend fun confirmTwoFactor(code: String): Result<TwoFactorConfirmResponse>

    /**
     * POST /users/2fa/disable — disables 2FA with a live code. Also bumps
     * token_version; the re-issued session token is stored.
     */
    suspend fun disableTwoFactor(code: String): Result<MessageResponse>

    /**
     * POST /users/2fa/recovery-codes/regenerate — replaces unused codes with a
     * fresh set, returned plaintext exactly once. Gated on a live [proof]: a TOTP or
     * recovery code, or (issue #1354) an assertion from a passkey.
     */
    suspend fun regenerateRecoveryCodes(proof: SecondFactorProof): Result<TwoFactorConfirmResponse>

    /** Clear the stored session (token + cached prefs). */
    suspend fun logout()

    /**
     * ADR 0052: ends a session whose token the server no longer accepts (a password change) the
     * way an expiry does, so unsent data stays for the same user's next sign-in.
     */
    suspend fun endSessionKeepingUnsent()

    /** Current session state. */
    fun observeSession(): Flow<SessionState>
}
