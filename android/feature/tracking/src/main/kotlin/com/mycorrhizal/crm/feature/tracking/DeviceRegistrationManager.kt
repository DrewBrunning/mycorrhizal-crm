package com.mycorrhizal.crm.feature.tracking

import android.content.Context
import android.os.Build
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesStore
import com.mycorrhizal.crm.domain.compat.ServerCapability
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.model.network.DeviceRegistrationInput
import com.mycorrhizal.crm.network.ApiClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * M5 §5a (issue #152): registers this install's FCM token with the server on
 * login (and on token refresh) and deletes the registration on logout.
 *
 * Graceful degradation is the whole point: when Firebase is unavailable (no
 * google-services.json, or Play Services absent on a de-Googled device) every
 * operation is a successful no-op, so the WorkManager polling workers remain
 * the sole push path and nothing logs an error or throws. The availability
 * guard runs BEFORE the token source is touched, and a token-fetch failure is
 * itself a degrade-to-polling no-op.
 */
@Singleton
class DeviceRegistrationManager @Inject constructor(
    private val apiClient: ApiClient,
    private val availability: FcmAvailability,
    private val store: DeviceRegistrationStore,
    @ApplicationContext private val context: Context,
    private val fcmToken: FcmTokenSource,
    private val serverCapabilities: ServerCapabilitiesStore,
    private val sessionManager: SessionManager
) {

    // Lets delete() see the id of a registration still in flight.
    private val inFlight = Mutex()

    /**
     * Registers the current FCM token (or [tokenOverride], from `onNewToken`)
     * as this user's device. No-op success when Firebase is unavailable, and —
     * issue #1263 / ADR 0028 Decision 2 — when the connected deployment does not
     * offer push at all (the embedded single-user store), so a local profile
     * never attempts an FCM registration the server would 404.
     *
     * The id is stored for the active profile's server (issue #4032). No-op when
     * no profile is configured.
     */
    suspend fun register(tokenOverride: String? = null): Result<Unit> =
        inFlight.withLock { registerLocked(tokenOverride) }

    private suspend fun registerLocked(tokenOverride: String?): Result<Unit> {
        sessionManager.awaitHydrated()
        val profile = sessionManager.activeProfile() ?: return Result.success(Unit)
        if (profile.kind is ServerProfileKind.Local) return Result.success(Unit)
        // Capabilities are resolved after a profile switch, so an embedded set here
        // is left over from the Local profile just left, not this server's.
        val capabilities = serverCapabilities.current()
        if (!capabilities.supports(ServerCapability.PUSH) && !capabilities.isEmbedded) {
            return Result.success(Unit)
        }
        if (!availability.isAvailable(context)) return Result.success(Unit)
        val token = tokenOverride
            ?: runCatching { fcmToken.token() }.getOrElse {
                // A device with Firebase present but the token fetch failing is
                // still better served by the polling workers than by crashing.
                return Result.success(Unit)
            }
        val owner = activeOwner() ?: return Result.success(Unit)
        val previousId = store.loadDeviceId(owner)
        val device = apiClient.registerDevice(
            DeviceRegistrationInput(
                token = token,
                client = CLIENT_FCM,
                deviceLabel = deviceLabel()
            )
        ).getOrElse { return Result.failure(it) }
        // A switch while the request was in flight leaves it unknown which server
        // answered; keeping or using the id could send it to the wrong one.
        if (activeOwner() != owner) return Result.success(Unit)
        store.saveDeviceId(owner, device.id)
        // A rotated token registers as a brand-new server-side row (the unique
        // key is (client, token), not this physical install — see migration
        // 000019's comment) — delete the old row so rotation replaces the
        // registration instead of accumulating one per rotation (ANDROID-04,
        // issue #481). Best-effort: a failed cleanup here doesn't fail the
        // overall registration, since the new token is already live, and a
        // row this misses is still pruned once FCM reports it dead
        // (pushNotificationSender's stale-token path server-side).
        if (previousId != null && previousId != device.id) {
            apiClient.deleteDevice(previousId)
        }
        return Result.success(Unit)
    }

    /**
     * Deletes this install's registration on the active profile's server. No-op
     * success when none is stored for it. Waits for a registration in flight,
     * but no longer than a teardown request may take.
     */
    suspend fun delete(): Result<Unit> {
        val wait = TimeUnit.SECONDS.toMillis(ApiClient.TEARDOWN_CALL_TIMEOUT_SECONDS)
        val locked = withTimeoutOrNull(wait) { inFlight.lock() } != null
        return try {
            deleteStored()
        } finally {
            if (locked) inFlight.unlock()
        }
    }

    private suspend fun deleteStored(): Result<Unit> {
        val owner = activeOwner() ?: return Result.success(Unit)
        val id = store.loadDeviceId(owner) ?: return Result.success(Unit)
        return apiClient.deleteDevice(id, ApiClient.TEARDOWN_CALL_TIMEOUT_SECONDS)
            .map { store.clearDeviceId(owner) }
    }

    // The origin too: the Auth screen can re-point a profile at another server.
    private suspend fun activeOwner(): String? =
        sessionManager.activeProfileId()?.let { "$it|${sessionManager.baseUrl()}" }

    private fun deviceLabel(): String = listOfNotNull(Build.MANUFACTURER, Build.MODEL)
        .distinct()
        .joinToString(" ")
        .ifBlank { "Android" }

    companion object {
        const val CLIENT_FCM = "fcm"
    }
}
