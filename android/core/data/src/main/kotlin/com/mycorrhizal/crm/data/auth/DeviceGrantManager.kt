package com.mycorrhizal.crm.data.auth

import com.mycorrhizal.crm.data.session.DeviceGrantTokenStorage
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.BiometricEnrollmentStatus
import com.mycorrhizal.crm.domain.repository.DeviceGrantCreated
import com.mycorrhizal.crm.domain.repository.DeviceGrantReauth
import com.mycorrhizal.crm.domain.repository.DeviceGrantRepository
import com.mycorrhizal.crm.domain.repository.DeviceGrantSummary
import com.mycorrhizal.crm.domain.repository.LocalAuthSettingsRepository
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.network.ApiClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Issue #722: the client half of fully biometric login — enroll this device
 * (mint a server grant and store it under the encrypted envelope), exchange
 * it for a fresh session when the stored JWT has expired, and remove it. The
 * grant is a long-lived credential; the biometric gate in front of the
 * authenticated tree is what keeps it usable only by its owner (see the ADR
 * for the "phone = have, biometric = are, server sees one possession factor"
 * framing).
 */
@Singleton
class DeviceGrantManager internal constructor(
    private val api: ApiClient,
    private val storage: DeviceGrantTokenStorage,
    private val settings: LocalAuthSettingsRepository,
    private val sessionManager: SessionManager,
    // Outlives the sign-in that starts a link, so the login never waits for it.
    private val linkScope: CoroutineScope
) : DeviceGrantRepository {

    @Inject
    constructor(
        api: ApiClient,
        storage: DeviceGrantTokenStorage,
        settings: LocalAuthSettingsRepository,
        sessionManager: SessionManager
    ) : this(
        api,
        storage,
        settings,
        sessionManager,
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    override suspend fun linkStoredGrantToCurrentSession() {
        // Best-effort: a sign-in must not fail because the grant could not be read.
        val link = runCatching { pendingLink() }.getOrNull() ?: return
        linkScope.launch {
            // A refusal (unknown grant, older server, offline) keeps the stored grant: the
            // session stays unlinked, and Active sessions says so.
            api.linkDeviceGrant(link.grant.token, link.grant.serverUrl, link.bearer).onSuccess {
                bindIfUnbound(link.grant)
            }
        }
    }

    private class UsableGrant(
        val profileId: String,
        val serverUrl: String,
        val token: String,
        val unbound: Boolean
    )

    private class PendingLink(val grant: UsableGrant, val bearer: String)

    /**
     * The active profile's stored grant, if it may be sent to that profile's server. Issue #4169:
     * a profile's URL can be edited in place, and the grant must not follow it to another server.
     * Null for the on-device server, no stored grant, or a grant enrolled elsewhere (which stays
     * stored, so changing the URL back makes it usable again). A grant with no recorded server was
     * stored by a released version and is accepted.
     */
    private suspend fun usableGrant(): UsableGrant? {
        val profile = sessionManager.activeProfile() ?: return null
        val serverUrl = profile.remoteUrl ?: return null
        val token = storage.loadToken(profile.id) ?: return null
        if (isEnrolledElsewhere(profile.id, serverUrl)) return null
        val unbound = storage.loadServerUrl(profile.id) == null
        return UsableGrant(profile.id, serverUrl, token, unbound)
    }

    private suspend fun isEnrolledElsewhere(profileId: String, serverUrl: String?): Boolean {
        val enrolledOn = storage.loadServerUrl(profileId) ?: return false
        return enrolledOn.trimEnd('/') != serverUrl?.trimEnd('/')
    }

    /** Records the server that just accepted an unbound grant, so a later URL edit is caught. */
    private suspend fun bindIfUnbound(grant: UsableGrant) {
        if (grant.unbound) storage.saveServerUrl(grant.profileId, grant.serverUrl.trimEnd('/'))
    }

    /**
     * Everything the link request needs, read now so a later profile switch cannot redirect it.
     * Null for an API-token sign-in or when there is no [usableGrant].
     */
    private suspend fun pendingLink(): PendingLink? {
        val bearer = sessionManager.bearerToken()
            ?.takeUnless { it.startsWith(SessionState.API_TOKEN_PREFIX) } ?: return null
        return usableGrant()?.let { PendingLink(it, bearer) }
    }

    /** The plaintext grant usable on the active profile's server, or null. */
    override suspend fun storedGrantToken(): String? = usableGrant()?.token

    /** Whether the active profile has a grant usable on its current server. */
    suspend fun isEnrolled(): Boolean = storedGrantToken() != null

    override suspend fun hasStoredGrantFor(serverUrl: String): Boolean {
        val profile = sessionManager.activeProfile() ?: return false
        val profileUrl = profile.remoteUrl?.trimEnd('/') ?: return false
        if (profileUrl != serverUrl.trimEnd('/')) return false
        return storedGrantToken() != null
    }

    override suspend fun clearIfOwnedByOtherUser(currentUserId: Int) {
        val profileId = activeProfileId() ?: return
        if (storage.loadToken(profileId) == null) return
        // Issue #4284: user ids are per server, so this one cannot be compared with the owner of a
        // grant enrolled elsewhere. Keep that grant and only re-open the enrollment offer.
        if (isEnrolledElsewhere(profileId, sessionManager.activeProfile()?.remoteUrl)) {
            settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.UNASKED)
            return
        }

        val ownerUserId = storage.loadOwnerUserId(profileId)
        if (ownerUserId == null) {
            // Grants stored before owner tracking have no comparable identity.
            // Adopt the signed-in account rather than deleting a credential the
            // user may still expect; subsequent account changes are detected.
            if (currentUserId != 0) storage.saveOwnerUserId(profileId, currentUserId)
            return
        }
        if (ownerUserId == currentUserId) return

        // Local clear only: the old account's session is gone, so this session
        // cannot revoke its server-side row. Removing the token here means it
        // can never be exchanged on this device again, and UNASKED lets the
        // post-login offer enroll the new account.
        storage.clear(profileId)
        settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.UNASKED)
    }

    /**
     * Issue #3898: after a successful self-service account deletion the local
     * grant now belongs to no account and must not be offered at login. Local
     * clear only — the deleted account's server row went with the cascade.
     */
    override suspend fun clearStoredGrantAfterAccountDeletion(profileId: String) {
        if (storage.loadToken(profileId) == null) return
        storage.clear(profileId)
        // The status is for the profile in use; leave it if that is another one by now.
        if (profileId == activeProfileId()) {
            settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.UNASKED)
        }
    }

    fun enrollmentStatus(): Flow<BiometricEnrollmentStatus> = settings.biometricEnrollmentStatus()

    /**
     * Enroll the active profile for biometric sign-in: mint a grant while the
     * caller is authenticated, store it securely, and mark the install ENROLLED.
     * The plaintext grant is only ever handled here, between the server response
     * and the encrypted store. [reauth] carries the password (and second-factor proof) Settings
     * collects; the post-login offer passes none and rides the server's window.
     */
    suspend fun enroll(label: String, reauth: DeviceGrantReauth? = null): Result<Unit> {
        val profileId = activeProfileId()
            ?: return Result.failure(IllegalStateException("No active server profile to enroll"))
        // Capture the owner while the enrolling session is still live: the
        // grant is a credential for THIS account, and a later login as another
        // account must not keep it usable.
        val ownerUserId = sessionManager.observeSession().first().userId
        val serverUrl = sessionManager.activeProfile()?.remoteUrl
        return createDeviceGrant(label, reauth).fold(
            onSuccess = { created ->
                storage.save(profileId, created.token, created.id)
                serverUrl?.let { storage.saveServerUrl(profileId, it) }
                if (ownerUserId != null && ownerUserId != 0) {
                    storage.saveOwnerUserId(profileId, ownerUserId)
                }
                settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.ENROLLED)
                Result.success(Unit)
            },
            onFailure = { Result.failure(it) }
        )
    }

    /**
     * Remove biometric sign-in from the active profile: revoke its server grant
     * (the lost-phone path revokes every grant if the id is somehow missing),
     * clear the local copy, and drop the status back to OPTED_OUT so the user
     * is not nagged at the next login — they can re-enroll from Settings.
     * A grant enrolled on another server is only cleared locally: its id would
     * name an unrelated grant on this one (issue #4169).
     */
    suspend fun removeEnrollment(): Result<Unit> {
        val profileId = activeProfileId()
            ?: return Result.failure(IllegalStateException("No active server profile to remove"))
        val serverUrl = sessionManager.activeProfile()?.remoteUrl
        val id = storage.loadGrantId(profileId)
        val revoke = when {
            isEnrolledElsewhere(profileId, serverUrl) -> Result.success(Unit)
            id != null -> api.revokeDeviceGrant(id)
            else -> api.revokeAllDeviceGrants().map {}
        }
        return revoke.fold(
            onSuccess = {
                storage.clear(profileId)
                settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.OPTED_OUT)
                Result.success(Unit)
            },
            onFailure = { Result.failure(it) }
        )
    }

    override suspend fun createDeviceGrant(
        label: String,
        reauth: DeviceGrantReauth?
    ): Result<DeviceGrantCreated> = api.createDeviceGrant(
        label,
        reauth?.password,
        (reauth?.proof as? SecondFactorProof.Code)?.code,
        (reauth?.proof as? SecondFactorProof.Assertion)?.json
    ).mapCatching { response ->
        val token = response.token
        if (token == null || token.isBlank()) {
            error("Server did not return a device grant token")
        } else {
            DeviceGrantCreated(
                id = response.id,
                label = response.label.orEmpty(),
                token = token
            )
        }
    }

    override suspend fun exchangeDeviceSession(deviceToken: String): Result<Unit> =
        exchangeIntoSession(deviceToken, sessionManager.sessionGeneration())

    private suspend fun exchangeIntoSession(deviceToken: String, generation: Long): Result<Unit> =
        api.exchangeDeviceSession(deviceToken).fold(
            onSuccess = { freshToken ->
                sessionManager.setTokenIfCurrent(freshToken, generation)
                Result.success(Unit)
            },
            onFailure = { Result.failure(it) }
        )

    /**
     * Bridge past an expired session: if this install holds a grant, exchange
     * it for a fresh JWT. Returns true only when a stored grant existed AND
     * the exchange succeeded (the session is now valid again). Callers that
     * get false fall back to the normal clear-to-login path. [generation] is
     * the epoch the triggering 401 was observed under; if the session ends or
     * switches while the exchange is in flight, the fresh token is discarded.
     */
    suspend fun refreshSessionFromStoredGrant(
        generation: Long = sessionManager.sessionGeneration()
    ): Boolean {
        val grant = usableGrant() ?: return false
        val exchanged = exchangeIntoSession(grant.token, generation).isSuccess
        if (exchanged) bindIfUnbound(grant)
        return exchanged
    }

    override suspend fun revokeAllDeviceGrants(): Result<Int> =
        api.revokeAllDeviceGrants().map { it.revoked ?: 0 }

    /** The account's enrolled devices, for the Settings management list. */
    override suspend fun listDeviceGrants(): Result<List<DeviceGrantSummary>> =
        api.listDeviceGrants().map { grants ->
            grants.map { grant ->
                DeviceGrantSummary(
                    id = grant.id,
                    label = grant.label.orEmpty(),
                    createdAt = grant.createdAt,
                    lastUsedAt = grant.lastUsedAt,
                    revokedAt = grant.revokedAt
                )
            }
        }

    /** Revoke one enrolled device; its next exchange fails closed server-side. */
    override suspend fun revokeDeviceGrant(id: Long): Result<Unit> = api.revokeDeviceGrant(id)

    /** The profile whose credential every per-profile grant operation targets. */
    private suspend fun activeProfileId(): String? = sessionManager.activeProfileId()
}
