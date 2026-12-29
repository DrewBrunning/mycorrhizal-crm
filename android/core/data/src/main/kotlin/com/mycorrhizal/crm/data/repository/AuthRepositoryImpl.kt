package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.session.PendingWipeException
import com.mycorrhizal.crm.data.session.ProfileUpdate
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.DeviceGrantRepository
import com.mycorrhizal.crm.domain.repository.LoginOutcome
import com.mycorrhizal.crm.domain.repository.PasswordlessPasskeyChallenge
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.AuthConfig
import com.mycorrhizal.crm.model.network.MessageResponse
import com.mycorrhizal.crm.model.network.PasswordStrength
import com.mycorrhizal.crm.model.network.TwoFactorConfirmResponse
import com.mycorrhizal.crm.model.network.TwoFactorSetupResponse
import com.mycorrhizal.crm.model.network.TwoFactorStatusResponse
import com.mycorrhizal.crm.model.network.UserProfile
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.LoginResult
import com.mycorrhizal.crm.network.NO_PENDING_TWO_FACTOR_BODY
import com.mycorrhizal.crm.network.toApiError
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

/**
 * Online-first auth: login exchanges credentials for a JWT (captured from the
 * httpOnly cookie), then fetches the profile to validate the token and learn
 * user metadata.
 */
class AuthRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val sessionManager: SessionManager,
    // v1.8.0 follow-up: a password/API-token/passkey login as a different
    // account must not leave the previous account's biometric grant on this
    // install. Device-grant login adopts/matches its owner and is a no-op.
    private val deviceGrantRepository: DeviceGrantRepository
) : AuthRepository {

    /**
     * The transient `2fa_pending` challenge from the last 2FA step-1 login.
     * Held in memory ONLY, for the in-flight login between [login] and
     * [complete2faLogin] — never persisted (a credential by another name: it
     * proves a correct password was just typed).
     */
    private var pending2faCookie: String? = null

    /** Writes of the "me" pointer, so [refreshProfile] can tell that one overlapped its read. */
    private val selfContactWritesStarted = AtomicInteger()
    private val selfContactWritesInFlight = AtomicInteger()

    override suspend fun login(identifier: String, password: String): Result<LoginOutcome> {
        val result = apiClient.login(identifier, password)
        val login = result.getOrElse { return Result.failure(it.toApiError()) }

        // N8 (#814): a 2FA account's password step returns no session — just a
        // `2fa_pending` challenge to exchange via complete2faLogin. Mirror web
        // auth.ts loginUser, which does not treat this as a completed login.
        if (login.twoFactorRequired) {
            val pending = login.pending2faCookie
            if (pending.isNullOrBlank()) {
                return Result.failure(
                    ApiError.Parse("2FA required but no pending challenge was returned")
                )
            }
            pending2faCookie = pending
            return Result.success(LoginOutcome.TwoFactorRequired(login.methods))
        }
        pending2faCookie = null

        val token = login.token
        if (token == null || token.isBlank()) {
            return Result.failure(ApiError.Parse("Login succeeded but no auth token was returned"))
        }

        return persistSessionWithProfileFetch(token)
            .map { LoginOutcome.SessionEstablished }
    }

    override suspend fun complete2faLogin(code: String): Result<Unit> {
        val pending = pending2faCookie
        if (pending.isNullOrBlank()) {
            // No in-flight challenge (login never ran, or a previous attempt
            // consumed/expired it) — the server would reject anyway.
            return Result.failure(
                ApiError.Client(401, NO_PENDING_TWO_FACTOR_BODY)
            )
        }

        return finishSecondFactor(apiClient.complete2faLogin(code.trim(), pending))
    }

    override suspend fun beginPasskeyLogin(): Result<String> {
        val pending = pending2faCookie
        if (pending.isNullOrBlank()) {
            return Result.failure(
                ApiError.Client(401, NO_PENDING_TWO_FACTOR_BODY)
            )
        }
        val options = apiClient.webauthnLoginBegin(pending).getOrElse { error ->
            // Same as a wrong-challenge code: an expired/consumed challenge is
            // gone for good and only a fresh password step can mint another.
            clearPendingOn401(error)
            return Result.failure(error.toApiError())
        }
        return Result.success(options)
    }

    override suspend fun completePasskeyLogin(assertionJson: String): Result<Unit> {
        val pending = pending2faCookie
        if (pending.isNullOrBlank()) {
            return Result.failure(
                ApiError.Client(401, NO_PENDING_TWO_FACTOR_BODY)
            )
        }
        // Unlike a wrong TOTP code, a 401 here can mean "assertion rejected" with
        // the challenge still valid (a retry re-runs /login/begin, which itself
        // 401s and clears the pending state if the challenge really is gone), so
        // only a real session outcome consumes it.
        return finishSecondFactor(
            apiClient.webauthnLoginFinish(assertionJson, pending),
            clearOn401 = false
        )
    }

    override suspend fun beginPasswordlessPasskeyLogin(): Result<PasswordlessPasskeyChallenge> {
        val begin = apiClient.webauthnPasswordlessLoginBegin().getOrElse { error ->
            return Result.failure(error.toApiError())
        }
        return Result.success(
            PasswordlessPasskeyChallenge(begin.ceremonyToken, begin.optionsJson)
        )
    }

    override suspend fun completePasswordlessPasskeyLogin(
        challenge: PasswordlessPasskeyChallenge,
        assertionJson: String
    ): Result<Unit> {
        val login = apiClient.webauthnPasswordlessLoginFinish(
            challenge.ceremonyToken,
            assertionJson
        ).getOrElse { error ->
            return Result.failure(error.toApiError())
        }
        val token = login.token
        if (token == null || token.isBlank()) {
            return Result.failure(ApiError.Parse("Login succeeded but no auth token was returned"))
        }
        return persistSessionWithProfileFetch(token)
    }

    /**
     * The shared tail of every 2FA step-2 ([complete2faLogin] and
     * [completePasskeyLogin]): turn the finished login into a persisted
     * session, so the two factors cannot diverge on how a session is stored.
     */
    private suspend fun finishSecondFactor(
        result: Result<LoginResult>,
        clearOn401: Boolean = true
    ): Result<Unit> {
        val login = result.getOrElse { error ->
            // A 401 on the code step means the challenge was consumed/expired/
            // disabled — the pending state is gone for good, so the caller must
            // restart at step 1 rather than retry the same code.
            if (clearOn401) clearPendingOn401(error)
            return Result.failure(error.toApiError())
        }
        pending2faCookie = null

        val token = login.token
        if (token == null || token.isBlank()) {
            return Result.failure(ApiError.Parse("Login succeeded but no auth token was returned"))
        }

        return persistSessionWithProfileFetch(token)
    }

    private fun clearPendingOn401(error: Throwable) {
        val apiError = error as? ApiError
        if (apiError is ApiError.Client && apiError.code == 401) {
            pending2faCookie = null
        }
    }

    override suspend fun loginWithDeviceGrant(deviceToken: String): Result<Unit> {
        val token = apiClient.exchangeDeviceSession(deviceToken).getOrElse { error ->
            return Result.failure(error.toApiError())
        }
        if (token.isBlank()) {
            return Result.failure(ApiError.Parse("Device grant exchange returned no token"))
        }
        // The server links the session of a grant exchange itself.
        return persistSessionWithProfileFetch(token, linkGrant = false)
    }

    override suspend fun loginWithApiToken(token: String): Result<Unit> =
        persistSessionWithProfileFetch(token, linkGrant = false)

    /**
     * Issue #965: exchange the Android OIDC deep-link code + on-device PKCE
     * verifier for a session JWT. The session is NOT persisted here — the
     * caller (MainActivity's OIDC-return handler) owns the cookie-less native
     * flow and persists it after this succeeds, mirroring how it already
     * handled the raw token before.
     */
    override suspend fun completeOidcNativeLogin(
        code: String,
        codeVerifier: String
    ): Result<String> = apiClient.exchangeOidcNativeCode(code, codeVerifier)
        .fold(
            onSuccess = { token -> Result.success(token) },
            onFailure = { Result.failure(it.toApiError()) }
        )

    override suspend fun getTwoFactorStatus(): Result<TwoFactorStatusResponse> =
        apiClient.getTwoFactorStatus().fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(it.toApiError()) }
        )

    override suspend fun setupTwoFactor(proof: SecondFactorProof?): Result<TwoFactorSetupResponse> =
        apiClient.setupTwoFactor(
            code = (proof as? SecondFactorProof.Code)?.code?.trim(),
            assertionJson = (proof as? SecondFactorProof.Assertion)?.json
        ).fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(it.toApiError()) }
        )

    override suspend fun confirmTwoFactor(code: String): Result<TwoFactorConfirmResponse> {
        val generation = sessionManager.sessionGeneration()
        val result = apiClient.confirmTwoFactor(code.trim())
        val body = result.getOrElse { return Result.failure(it.toApiError()) }
        // token_version was bumped: swap in the re-issued session token so this
        // session isn't invalidated by the very mutation that just succeeded.
        body.reissuedToken?.let { sessionManager.setTokenIfCurrent(it, generation) }
        return Result.success(body.value)
    }

    override suspend fun disableTwoFactor(code: String): Result<MessageResponse> {
        val generation = sessionManager.sessionGeneration()
        val result = apiClient.disableTwoFactor(code.trim())
        val body = result.getOrElse { return Result.failure(it.toApiError()) }
        body.reissuedToken?.let { sessionManager.setTokenIfCurrent(it, generation) }
        return Result.success(body.value)
    }

    override suspend fun regenerateRecoveryCodes(
        proof: SecondFactorProof
    ): Result<TwoFactorConfirmResponse> {
        val generation = sessionManager.sessionGeneration()
        val result = apiClient.regenerateRecoveryCodes(
            code = (proof as? SecondFactorProof.Code)?.code?.trim(),
            assertionJson = (proof as? SecondFactorProof.Assertion)?.json
        )
        val body = result.getOrElse { return Result.failure(it.toApiError()) }
        body.reissuedToken?.let { sessionManager.setTokenIfCurrent(it, generation) }
        return Result.success(body.value)
    }

    override suspend fun getAuthConfig(): Result<AuthConfig> {
        val result = apiClient.getAuthConfig()
        return result.fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(it.toApiError()) }
        )
    }

    override suspend fun register(username: String, email: String, password: String): Result<Unit> {
        val result = apiClient.register(username, email, password)
        return result.fold(
            onSuccess = { Result.success(Unit) },
            onFailure = { Result.failure(it.toApiError()) }
        )
    }

    override suspend fun checkPasswordStrength(password: String): Result<PasswordStrength> {
        val result = apiClient.checkPasswordStrength(password)
        return result.fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(it.toApiError()) }
        )
    }

    override suspend fun requestPasswordReset(email: String): Result<String> {
        val result = apiClient.requestPasswordReset(email)
        return result.fold(
            onSuccess = { message -> Result.success(message.message ?: "") },
            onFailure = { Result.failure(it.toApiError()) }
        )
    }

    override suspend fun confirmPasswordReset(token: String, password: String): Result<Unit> {
        val result = apiClient.confirmPasswordReset(token, password)
        return result.fold(
            onSuccess = { Result.success(Unit) },
            onFailure = { Result.failure(it.toApiError()) }
        )
    }

    override suspend fun fetchCurrentUser(): Result<UserProfile> = apiClient.currentUser()

    override suspend fun updateLanguage(language: String): Result<Unit> {
        val generation = sessionManager.sessionGeneration()
        val result = apiClient.updateLanguage(language)
        result.getOrElse { return Result.failure(it.toApiError()) }
        // Merge into the session so observeSession() re-emits and every screen
        // that reads SessionState.language picks up the change immediately.
        sessionManager.setProfileIfCurrent(ProfileUpdate(language = language), generation)
        return Result.success(Unit)
    }

    override suspend fun updateDateFormat(dateFormat: String): Result<Unit> {
        val generation = sessionManager.sessionGeneration()
        val result = apiClient.updateDateFormat(dateFormat)
        result.getOrElse { return Result.failure(it.toApiError()) }
        sessionManager.setProfileIfCurrent(ProfileUpdate(dateFormat = dateFormat), generation)
        return Result.success(Unit)
    }

    override suspend fun updateTimeFormat(timeFormat: String): Result<Unit> {
        val generation = sessionManager.sessionGeneration()
        val result = apiClient.updateTimeFormat(timeFormat)
        result.getOrElse { return Result.failure(it.toApiError()) }
        sessionManager.setProfileIfCurrent(ProfileUpdate(timeFormat = timeFormat), generation)
        return Result.success(Unit)
    }

    override suspend fun refreshProfile(): Result<Boolean> {
        val writes = selfContactWritesStarted.get()
        val writing = selfContactWritesInFlight.get() > 0
        val generation = sessionManager.sessionGeneration()
        val user = apiClient.currentUser().getOrElse { return Result.failure(it.toApiError()) }
        val outdated = writing || writes != selfContactWritesStarted.get()
        if (outdated) return Result.success(false)
        // The pointer first, so an observer that sees the profile arrive also sees its contact.
        sessionManager.setSelfContactIfCurrent(user.selfContactVCardUid, generation)
        val applied = sessionManager.setProfileIfCurrent(
            ProfileUpdate(
                userId = user.id.takeIf { it != 0 },
                username = user.username,
                isAdmin = user.isAdmin,
                language = user.language,
                dateFormat = user.dateFormat,
                enabledContactFields = user.enabledContactFields,
                timeFormat = user.timeFormat
            ),
            generation
        )
        return Result.success(applied)
    }

    override suspend fun updateSelfContact(vcardUid: String?): Result<Unit> {
        selfContactWritesStarted.incrementAndGet()
        selfContactWritesInFlight.incrementAndGet()
        try {
            return writeSelfContact(vcardUid)
        } finally {
            selfContactWritesInFlight.decrementAndGet()
        }
    }

    private suspend fun writeSelfContact(vcardUid: String?): Result<Unit> {
        val generation = sessionManager.sessionGeneration()
        val result = apiClient.updateSelfContact(vcardUid)
        result.getOrElse { return Result.failure(it.toApiError()) }
        // setProfileIfCurrent's merge treats a null field as "unchanged" — wrong here,
        // since clearing the pointer (null) is a real target state, not an
        // absent one. setSelfContactIfCurrent always overwrites.
        sessionManager.setSelfContactIfCurrent(vcardUid, generation)
        return Result.success(Unit)
    }

    override suspend fun getEnabledContactFields(): Result<List<String>?> {
        val result = apiClient.getEnabledContactFields()
        val response = result.getOrElse { return Result.failure(it.toApiError()) }
        return Result.success(response.enabledContactFields)
    }

    override suspend fun getFavoriteCountries(): Result<List<String>> {
        val result = apiClient.getFavoriteCountries()
        val response = result.getOrElse { return Result.failure(it.toApiError()) }
        return Result.success(response.favoriteCountries)
    }

    override suspend fun updateEnabledContactFields(fields: List<String>): Result<List<String>> {
        val generation = sessionManager.sessionGeneration()
        val result = apiClient.updateEnabledContactFields(fields)
        val response = result.getOrElse { return Result.failure(it.toApiError()) }
        // The PATCH response's list is always concrete (possibly empty), never
        // null, so setProfileIfCurrent's `profile.X ?: current.X` merge is safe here —
        // unlike selfContactVCardUid, there is no "clear to null" case to
        // worry about; see AuthRepository.updateEnabledContactFields's doc.
        val stored = response.enabledContactFields.orEmpty()
        sessionManager.setProfileIfCurrent(
            ProfileUpdate(enabledContactFields = stored),
            generation
        )
        return Result.success(stored)
    }

    override suspend fun getHideEmptyFields(): Result<Boolean> {
        val result = apiClient.getEnabledContactFields()
        val response = result.getOrElse { return Result.failure(it.toApiError()) }
        return Result.success(response.hideEmptyFields)
    }

    override suspend fun updateHideEmptyFields(hideEmpty: Boolean): Result<Boolean> {
        val result = apiClient.updateHideEmptyFields(hideEmpty)
        val response = result.getOrElse { return Result.failure(it.toApiError()) }
        return Result.success(response.hideEmptyFields)
    }

    override suspend fun updateDavPasswordPolicy(allow: Boolean): Result<Boolean> =
        apiClient.updateDavPasswordPolicy(allow).fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(it.toApiError()) }
        )

    override suspend fun changePassword(
        currentPassword: String,
        newPassword: String
    ): Result<Unit> {
        val result = apiClient.changePassword(currentPassword, newPassword)
        return result.fold(
            onSuccess = { Result.success(Unit) },
            onFailure = { Result.failure(it.toApiError()) }
        )
    }

    override suspend fun deleteAccount(
        currentPassword: String?,
        proof: SecondFactorProof?,
        promoteUserId: Long?,
        oidcReauthProof: String?,
        oidcReauthCodeVerifier: String?
    ): Result<Unit> {
        // Read before the request: the app can switch servers while it is in flight.
        val profileId = sessionManager.activeProfileId()
        val result = apiClient.deleteAccount(
            currentPassword,
            (proof as? SecondFactorProof.Code)?.code?.trim()?.takeIf { it.isNotEmpty() },
            promoteUserId,
            oidcReauthProof?.takeIf { it.isNotBlank() },
            oidcReauthCodeVerifier?.takeIf { it.isNotBlank() },
            (proof as? SecondFactorProof.Assertion)?.json
        ).fold(
            onSuccess = { Result.success(Unit) },
            onFailure = { Result.failure(it.toApiError()) }
        )
        if (result.isSuccess) {
            // Issue #3898: logout keeps a biometric grant, but this account no longer exists.
            runCatching {
                profileId?.let { deviceGrantRepository.clearStoredGrantAfterAccountDeletion(it) }
            }
        }
        return result
    }

    override suspend fun endSessionKeepingUnsent() {
        sessionManager.clearSession(retainOutbox = true)
    }

    override suspend fun logout() {
        sessionManager.clearSession()
    }

    override fun observeSession(): Flow<SessionState> = sessionManager.observeSession()

    /**
     * The shared tail of both interactive-login steps ([login] and
     * [complete2faLogin]): persist the token, then fetch the profile.
     *
     * Bug fix (found via coverage analysis, this failure branch had zero
     * test coverage at any of its 3 call sites): a failed profile fetch used
     * to leave the just-set token in place with an empty [SessionState].
     * [DefaultSessionManager.setSession] unconditionally sets `isLoggedIn =
     * true`, and that flag alone drives navigation (`MainViewModel`/
     * `MycorrhizalApp`'s `rootSurface`) — so the app would silently navigate
     * into the main UI with no username/isAdmin/language/dateFormat, at the
     * same moment this function returns a failure the login screen displays
     * as an error. Callers saw a contradiction: an error banner *and* being
     * logged in. On this failure we now roll the session back to logged-out
     * before returning, so a failed login stays failed everywhere.
     */
    private suspend fun persistSessionWithProfileFetch(
        token: String,
        linkGrant: Boolean = true
    ): Result<Unit> = try {
        establishSession(token, linkGrant)
    } catch (e: PendingWipeException) {
        // Issue #4177: the previous account's data is still on disk, so nobody signs in.
        Result.failure(e.toApiError())
    }

    private suspend fun establishSession(token: String, linkGrant: Boolean): Result<Unit> {
        // Persist the token BEFORE the profile fetch: the OkHttp stack's
        // AuthInterceptor reads bearerToken() synchronously, so currentUser()
        // below would otherwise go out with no Authorization header (and come
        // back 401 "Authorization token required") — the password flow had this
        // exact ordering bug while loginWithApiToken, which sets the session
        // first, did not.
        sessionManager.setSession(
            serverUrl = sessionManager.serverUrl().orEmpty(),
            token = token,
            state = SessionState()
        )
        // Issue #4283: the profile fetch can outlive this session.
        val generation = sessionManager.sessionGeneration()

        val profileResult = apiClient.currentUser()
        val profile = profileResult.getOrElse { error ->
            // Roll back the half-established session: leaving isLoggedIn=true
            // with an empty profile would let the app navigate into the main
            // UI despite this function reporting failure.
            // Issue #3453: this rollback is not a sign-out; a retained outbox waiting for
            // the same user's login must survive a transient profile-fetch failure.
            sessionManager.clearSessionIfCurrent(generation, token, retainOutbox = true)
            return Result.failure(error.toApiError())
        }
        persistSession(generation, token, profile, linkGrant)
        return Result.success(Unit)
    }

    /** Does nothing once the session is no longer the one [token] established (issue #4283). */
    private suspend fun persistSession(
        generation: Long,
        token: String,
        profile: UserProfile,
        linkGrant: Boolean
    ) {
        if (sessionManager.sessionGeneration() != generation ||
            sessionManager.bearerToken() != token
        ) {
            return
        }
        if (profile.id != 0) {
            deviceGrantRepository.clearIfOwnedByOtherUser(profile.id)
        }
        val written = sessionManager.setSessionIfCurrent(
            expectedGeneration = generation,
            expectedBearer = token,
            serverUrl = sessionManager.serverUrl().orEmpty(),
            state = SessionState(
                userId = profile.id.takeIf { it != 0 },
                username = profile.username,
                isAdmin = profile.isAdmin,
                language = profile.language,
                dateFormat = profile.dateFormat,
                selfContactVCardUid = profile.selfContactVCardUid,
                enabledContactFields = profile.enabledContactFields,
                timeFormat = profile.timeFormat
            )
        )
        // Issue #4049: only after the owner check, so another account's grant is never sent.
        if (written && linkGrant && profile.id != 0) {
            deviceGrantRepository.linkStoredGrantToCurrentSession()
        }
    }
}
