package com.mycorrhizal.crm.data.session

import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.HeldInteractions
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.LeftBehind
import com.mycorrhizal.crm.network.ArchivedProfileProvider
import com.mycorrhizal.crm.network.BaseUrlProvider
import com.mycorrhizal.crm.network.TokenProvider
import kotlinx.coroutines.flow.Flow

/**
 * Persists the bearer token, keyed by server-profile ID (ADR 0028 Decision 1:
 * credentials move from the single `jwt` entry to per-profile `jwt:<id>` slots
 * so switching profiles keeps each one's session isolated). Implementations
 * decide where the secrets live (EncryptedSharedPreferences in production,
 * in-memory in tests). The JWT is a credential — it must never be logged.
 *
 * [loadLegacy]/[clearLegacy] expose the pre-profiles single `jwt` slot purely
 * for the one-time in-place migration; nothing else may read them.
 */
interface TokenStorage {
    suspend fun save(profileId: String, token: String)
    suspend fun load(profileId: String): String?
    suspend fun clear(profileId: String)

    /** The pre-profiles `jwt` value, or null (already migrated / fresh install). */
    suspend fun loadLegacy(): String?

    /** Removes the pre-profiles `jwt` slot once it has been migrated. */
    suspend fun clearLegacy()
}

/**
 * The persisted profile list and which one is active. The list is ordered as
 * the user sees it; [activeProfileId] must name one of [profiles] (or be null
 * when there are none). [pendingWipe] (issue #4177) is set while a cache wipe
 * that failed still has to run; no token may be installed before it succeeds.
 * [pendingQueueOwner] (issue #4419) is set while removing other owners' queue rows
 * is still owed: the only owner key whose rows may stay.
 */
data class ProfilesSnapshot(
    val profiles: List<ServerProfile> = emptyList(),
    val activeProfileId: String? = null,
    val pendingWipe: PendingWipe? = null,
    val pendingQueueOwner: String? = null
)

/**
 * Which [SessionDataCleaner] wipe is still owed; a retry must be of the same kind.
 * Declared weakest first: each kind covers the ones before it.
 */
enum class PendingWipe {
    /** [SessionDataCleaner.clearKeepingOutbox]. */
    KEEP_OUTBOX,

    /** [SessionDataCleaner.clearKeepingQueue]. */
    KEEP_QUEUE,

    /** [SessionDataCleaner.clear]. */
    FULL
}

/**
 * Persists non-secret session preferences: the server profiles and the active
 * profile ID (ADR 0028 Decision 1 — "the profile list and active ID live in
 * DataStore (`session_prefs`)"). Plain DataStore is fine here — none of these
 * are credentials. [save]/[loadServerUrl] are the pre-profiles server URL,
 * retained only for the one-time migration.
 */
interface SessionPrefsStorage {
    suspend fun save(serverUrl: String?)
    suspend fun loadServerUrl(): String?

    suspend fun saveProfiles(snapshot: ProfilesSnapshot)
    suspend fun loadProfiles(): ProfilesSnapshot

    suspend fun clear()
}

/**
 * Issue #385: wipes locally-cached user data (the Room mirror, cached images)
 * when a session ends. Runs inside [SessionManager.clearSession] so logout and
 * account-removal (invalid-token) paths both purge offline PII from the device.
 * Default no-op keeps `DefaultSessionManager` a plain JVM object for tests.
 */
@JvmDefaultWithoutCompatibility
interface SessionDataCleaner {
    suspend fun clear()

    /**
     * Issue #3453: like [clear], but the unsynced `pending_interactions` rows
     * survive (they were already tagged with their owner by
     * `PendingInteractionRepository.assignOwner`). Used only for an
     * expiry-driven session end.
     */
    suspend fun clearKeepingOutbox()

    /**
     * ADR 0052, issue #4321: wipes the whole cache, including the interaction outbox,
     * and keeps only the queue of unsent notes and activities, whose rows carry their
     * own owner. For an expiry whose outbox rows could not be tagged.
     */
    suspend fun clearKeepingQueue()

    /**
     * Issue #4413: drops what was cached between [clear] and the switch away from the
     * profile it cleared. Unsent notes and activities carry their owner and stay.
     */
    suspend fun clearLateWrites() = Unit
}

/**
 * A cache wipe failed, so no session was installed: the previous account's data is still
 * on disk. Either a wipe owed from earlier failed again (issue #4177), or the wipe of a
 * switch or Local activation failed, which owes nothing (issue #4413).
 */
class PendingWipeException(cause: Throwable) :
    Exception("The previous account's cached data could not be removed", cause)

/** [SessionDataCleaner] that does nothing — the unit-test default. */
object NoopSessionDataCleaner : SessionDataCleaner {
    override suspend fun clear() = Unit
    override suspend fun clearKeepingOutbox() = Unit
    override suspend fun clearKeepingQueue() = Unit
}

/**
 * Issue #957: authenticated network cleanup that must run while the session
 * is STILL valid, immediately before [SessionManager.clearSession] drops the
 * bearer token — the one place a request that needs THIS session's own
 * bearer (FCM device deregistration, the server-side session revoke) can
 * still go out authenticated. A call that runs after the token is gone (the
 * original bug) has nothing to attach and 401s, which then had a second,
 * worse effect: that 401 raced a device-grant refresh and silently logged
 * the user back in (see [SessionManager.isClearingSession]).
 *
 * core:data only knows this interface — FCM deregistration lives in
 * feature:tracking, which core:data cannot depend on, so the real
 * implementation is composed and Hilt-bound one layer up (the app module).
 *
 * Best-effort by contract: a failure here must never block the local clear
 * the caller is waiting on — see [DefaultSessionManager.clearSession].
 */
fun interface SessionTeardown {
    suspend fun beforeClear()

    /**
     * Issue #4032: the active profile is about to change while its session stays
     * valid. Runs while its bearer and origin are still active, to drop what
     * must follow the profile in use (the push registration). Unlike
     * [beforeClear] it must not revoke the session: the user can switch back.
     */
    suspend fun beforeProfileSwitch() = Unit
}

/**
 * Resolves the real teardown on first use, which breaks the DI cycle between it
 * and [SessionManager]. Forwards every method: a lambda would silently drop the
 * ones with defaults.
 */
class LazySessionTeardown(private val delegate: () -> SessionTeardown) : SessionTeardown {
    override suspend fun beforeClear() = delegate().beforeClear()
    override suspend fun beforeProfileSwitch() = delegate().beforeProfileSwitch()
}

/** [SessionTeardown] that does nothing — the unit-test / no-binding default. */
object NoopSessionTeardown : SessionTeardown {
    override suspend fun beforeClear() = Unit
}

/**
 * A partial update to the signed-in user's profile fields (issue #1767). Every
 * field is nullable and null means "leave the session's current value alone",
 * so a caller that only knows the language cannot clear [isAdmin] by omission.
 * Full sign-in paths set the whole state via [SessionManager.setSession].
 */
data class ProfileUpdate(
    val userId: Int? = null,
    val username: String? = null,
    val isAdmin: Boolean? = null,
    val language: String? = null,
    val dateFormat: String? = null,
    val enabledContactFields: List<String>? = null,
    val timeFormat: String? = null
)

/** ADR 0052: who the queue of unsent notes and activities currently belongs to. */
data class QueueOwner(
    /** `<profileId>:<userId>`. */
    val ownerKey: String,
    /** The profile's address, as [com.mycorrhizal.crm.domain.profile.normalizedServerUrl]. */
    val serverUrl: String,
    /** How many hours the server keeps an idempotency key; null = not advertised. */
    val retentionHours: Int?
)

/**
 * What a sign-in does to the queue of other owners. A seam so [DefaultSessionManager]
 * stays a plain JVM object.
 */
interface QueueOwnerCleanup {
    /** Deletes every queue row not owned by [ownerKey], leaving each such owner a notice. */
    suspend fun removeOtherOwners(ownerKey: String)

    /** Drops the notices kept for a removed profile. */
    suspend fun forgetProfile(profileId: String)
}

/** [QueueOwnerCleanup] that does nothing — the unit-test default. */
object NoopQueueOwnerCleanup : QueueOwnerCleanup {
    override suspend fun removeOtherOwners(ownerKey: String) = Unit
    override suspend fun forgetProfile(profileId: String) = Unit
}

/**
 * Central session holder. Implements [TokenProvider] and [BaseUrlProvider]
 * from an in-memory cache so the synchronous OkHttp interceptors never touch
 * disk. The cache is hydrated at startup (see AppSessionManager).
 */
// Everything is compiled together, so no `DefaultImpls` compatibility stubs: they are
// dead bytecode for each defaulted parameter and count as uncovered.
@JvmDefaultWithoutCompatibility
interface SessionManager :
    TokenProvider,
    BaseUrlProvider,
    ArchivedProfileProvider {
    fun observeSession(): Flow<SessionState>
    suspend fun serverUrl(): String?
    suspend fun token(): String?

    /** Persist a configured server origin before first authentication. */
    suspend fun setServerUrl(serverUrl: String)

    /**
     * Persist a full session (server URL + bearer token + profile).
     *
     * Issue #4173: a live session holding a DIFFERENT token is ended first, as
     * an expiry would end it (teardown, cache wipe, unsent rows retained for
     * their owner). The same token is the second step of one sign-in and ends
     * nothing. Not cancellable, like [clearSession].
     *
     * Throws [PendingWipeException], installing nothing, when a cache wipe is
     * still owed and fails again. So do [switchProfile] and
     * [activateLocalProfile].
     */
    suspend fun setSession(serverUrl: String, token: String, state: SessionState)

    /**
     * [setSession] for the second step of a sign-in (issue #4283): writes only
     * while the session is still the one identified by [expectedGeneration] AND
     * still holds [expectedBearer], so a late answer cannot replace a newer
     * session. Checked and written under one lock. Returns false, writing
     * nothing, otherwise.
     */
    suspend fun setSessionIfCurrent(
        expectedGeneration: Long,
        expectedBearer: String,
        serverUrl: String,
        state: SessionState
    ): Boolean

    /**
     * Suspends until the persisted session has been hydrated into memory
     * (the async [DefaultSessionManager.init] at startup). Callers that must
     * read [serverUrl] or write a session before any user interaction — the
     * M5 OIDC cold-start deep link — await this first, or they'd read a null
     * URL and race the hydration write (review-pass fix).
     */
    suspend fun awaitHydrated()

    /**
     * Merge profile details (userId, admin, language, …) into the session, only
     * while it is still the one identified by [expectedGeneration] (issue #4172).
     * Callers read [sessionGeneration] before the request whose response they
     * apply. Returns false, writing nothing, when that session has ended.
     */
    suspend fun setProfileIfCurrent(profile: ProfileUpdate, expectedGeneration: Long): Boolean

    /**
     * Set the caller's "Me" contact pointer (T90, issue #831 Android parity)
     * in the session, replacing it outright rather than merging through
     * [setProfileIfCurrent] — unlike language/dateFormat, a null value here IS a
     * legitimate target state (the pointer cleared), so the merge's "null means
     * unchanged" semantics would make clearing it impossible. Guarded by
     * [expectedGeneration] like [setProfileIfCurrent].
     */
    suspend fun setSelfContactIfCurrent(vcardUid: String?, expectedGeneration: Long): Boolean

    /**
     * Monotonic epoch of the active session. It advances whenever the active
     * session is established, replaced, or ended (login, logout, profile
     * switch, Local activation, account removal), so a recovery operation that
     * started under an older epoch can be rejected instead of writing a
     * credential into the newer (or ended) session.
     */
    fun sessionGeneration(): Long

    /**
     * Store [token] only while the session is still the one identified by
     * [expectedGeneration] and is still logged in. A device-grant refresh that
     * resolves after logout (or after a profile switch) is discarded rather
     * than persisted; returns false in that case, leaving the current session
     * untouched.
     *
     * Also how the server's re-issued session token (after a token_version bump:
     * 2FA and passkey changes) replaces the current one, keeping the rest of the
     * session, so it survives its own mutation instead of 401ing. The generation
     * does not advance, so other in-flight responses of the session still apply.
     */
    suspend fun setTokenIfCurrent(token: String, expectedGeneration: Long): Boolean

    /**
     * Drop the session: bearer token, cached profile and (via the
     * [SessionDataCleaner]) the local data mirror. The server URL survives by
     * default (issue #723) — it is non-credential device config, not part of
     * the session, so logout leaves it in place and the login screen can
     * pre-fill it. Pass `keepServerUrl = false` only when the URL itself must
     * go too (an explicit "forget this server" action, if one is ever added).
     *
     * Issue #4177: a cache wipe that throws does not fail the call. The session
     * is over either way, and the wipe is retried before the next sign-in.
     *
     * Issue #3453: [retainOutbox] is for a session that EXPIRED (a failed 401
     * refresh) or a half-established login rolled back — not for an explicit
     * sign-out, which keeps wiping the outbox. The unsynced call/SMS rows stay,
     * tagged with the last signed-in user, and flush only when that same user
     * signs back in; any other user's login deletes them. It takes effect only
     * when the owner is known, otherwise the full wipe runs.
     */
    suspend fun clearSession(keepServerUrl: Boolean = true, retainOutbox: Boolean = false)

    /**
     * [clearSession] for a session that expired (issue #4171): clears only while
     * the session is still the one identified by [expectedGeneration] AND still
     * holds [expectedBearer], so a token re-issued meanwhile is not thrown away.
     * Checked and cleared under one lock. Returns whether it cleared.
     */
    suspend fun clearSessionIfCurrent(
        expectedGeneration: Long,
        expectedBearer: String,
        retainOutbox: Boolean
    ): Boolean

    /**
     * The explicit sign-out after the server deleted the account of [profileId] (issue #3898).
     * Clears only if that profile is still active once the session lock is held, so a switch or a
     * profile removal in progress cannot make it end another server's session. Returns whether it
     * cleared. No [SessionTeardown] runs: the server removed the account's sessions and devices
     * with it. Like [clearSession], it cannot be cancelled part-way.
     */
    suspend fun clearDeletedAccountSession(profileId: String?): Boolean

    /**
     * True while [clearSession] is actively running its authenticated
     * [SessionTeardown] step (issue #957). [SessionExpiryWiring] checks this
     * before attempting a device-grant refresh: a 401 that the teardown
     * step's own network calls trigger (the bearer they used is being
     * invalidated right now) must not race a refresh that would silently
     * resurrect the session already being torn down.
     */
    fun isClearingSession(): Boolean

    // --- ADR 0028 Decision 1: server profiles ---------------------------------

    /** The configured profiles, in display order. */
    suspend fun profiles(): List<ServerProfile>

    /** Emits the profile list whenever it changes. */
    fun observeProfiles(): Flow<List<ServerProfile>>

    /** The active profile, or null when none is configured. */
    suspend fun activeProfile(): ServerProfile?

    /** Emits the active profile (null when none is configured). */
    fun observeActiveProfile(): Flow<ServerProfile?>

    /** The active profile's ID, or null. */
    suspend fun activeProfileId(): String?

    /**
     * Create a new Remote profile and make it active. Used by "Add server" in
     * Settings and by the login flow when the typed URL does not match any
     * existing profile. The caller must have dealt with the previous profile's
     * outbox/Room first (a brand-new profile has none of the new profile's
     * data cached, but the previous profile's cache still has to go) — the
     * Servers screen routes both through [switchProfile].
     */
    suspend fun addRemoteProfile(label: String, url: String): ServerProfile

    /**
     * ADR 0028 Decision 2 / issue #1262: create a [ServerProfileKind.Local]
     * profile (or reuse the existing one), make it active, and store the session
     * token the embedded server just minted as its credential. A Local profile
     * is always logged in — there is no login surface. The previous profile's
     * Room mirror is cleared like any other switch.
     */
    suspend fun activateLocalProfile(token: String): ServerProfile

    /**
     * [activateLocalProfile] variant for 401 recovery: adopt [token] only while
     * the session is still the one identified by [expectedGeneration] and is
     * still logged in. Returns null when the epoch has moved (the user logged
     * out or switched profile while the embedded server was restarting), so a
     * stale re-mint cannot restore an ended session.
     */
    suspend fun activateLocalProfileIfCurrent(
        token: String,
        expectedGeneration: Long
    ): ServerProfile?

    /** Rename a profile (the label is non-secret UI metadata). */
    suspend fun renameProfile(id: String, label: String)

    /**
     * Remove a profile and its per-profile credentials. When the profile is
     * active, its session is first revoked through the authenticated
     * [SessionTeardown] path (issue #957 wiring) so the server stops honouring
     * it. If another profile remains it becomes active; otherwise the session
     * is left logged out with no active profile.
     */
    suspend fun removeProfile(id: String)

    /**
     * ADR 0052: null unless signed in on a Remote, non-archived profile with a known
     * user id. Takes the session lock, so it must not be called from inside a session
     * transition (a [SessionTeardown] step or an [OutboxDrainer]).
     */
    suspend fun queueOwner(): QueueOwner?

    /** Unsent interactions in the outbox — named in the switch confirmation. */
    suspend fun pendingInteractionCount(): Int

    /**
     * Issue #4316: every unsent call and text on this phone: the ones ready to sync plus
     * the ones kept across a session expiry. This is what a wipe would lose.
     */
    suspend fun unsentInteractionCount(): Int

    /**
     * Issue #4316: kept items waiting for the user to confirm the server address; null = none.
     * Answering "Not the same" does not clear it (issue #4327): see [observeHeldQuestionDismissed].
     */
    fun observeHeldInteractions(): Flow<HeldInteractions?>

    /** Issue #4316: true sends the held items to this server, false deletes them. */
    suspend fun resolveHeldInteractions(sameServer: Boolean)

    /** Issue #4327: true once the user answered "Not the same" since signing in. */
    fun observeHeldQuestionDismissed(): Flow<Boolean>

    /** Issue #4327: keep the items held and stop asking until the next sign-in. */
    suspend fun dismissHeldQuestion()

    /**
     * ADR 0052: what a wipe would delete, counted for every owner on this phone, rows kept
     * after an expiry included. Takes no session lock.
     */
    suspend fun dataAtRisk(): DataAtRisk

    /**
     * Switch the active profile (ADR 0028 Decision 1):
     *  1. attempt a best-effort outbox drain;
     *  2. if anything is still at risk ([dataAtRisk]) and [discardPending] is false,
     *     return [SwitchProfileResult.NeedsConfirmation] with the counts WITHOUT
     *     switching;
     *  3. otherwise clear the Room mirror ([SessionDataCleaner]), set the new
     *     profile active, and load its token — the session flow re-emits, which
     *     re-runs the compatibility gate for the new server.
     */
    suspend fun switchProfile(
        id: String,
        discardPending: Boolean = false,
        drainFirst: Boolean = true
    ): SwitchProfileResult

    /**
     * Issue #4340: send the outbox to the active profile now and return how many
     * interactions are still unsent.
     */
    suspend fun drainOutbox(): Int

    // --- ADR 0028 Decision 3 / issue #1265: attach-to-remote migration --------

    /**
     * Persist [token] as [id]'s credential WITHOUT activating the profile. The
     * attach wizard logs into a Remote profile while the Local one stays active;
     * the token must survive until the final switch, and an interrupted wizard
     * leaves it stored (a re-run simply logs in again and overwrites it).
     */
    suspend fun saveProfileToken(id: String, token: String)

    /**
     * Mark a profile a read-only archive (or clear the mark). Only a Local
     * profile can be archived. Takes effect on the very next request: the
     * network layer's write-blocking interceptor reads [isActiveProfileArchived].
     */
    suspend fun setProfileArchived(id: String, archived: Boolean, leftBehind: LeftBehind? = null)

    /** ADR 0052: saves what /health advertised; ignored when the profile is gone or re-pointed. */
    suspend fun recordIdempotencyRetention(profileId: String, serverUrl: String, hours: Int?)
}

/**
 * The outcome of [SessionManager.switchProfile]. [NeedsConfirmation] carries what
 * the user must agree to delete before the switch (and the wipe) proceeds.
 */
sealed interface SwitchProfileResult {
    data object Switched : SwitchProfileResult
    data class NeedsConfirmation(val risk: DataAtRisk) : SwitchProfileResult
}

/**
 * Attempts to flush the pending_interactions outbox before a profile switch.
 * core:data cannot reach the WorkManager worker that normally drains it (it
 * lives in feature:tracking), so the real implementation is composed one layer
 * up; the default is a no-op, which leaves the unsynced rows in place and makes
 * the caller show the discard confirmation — the "or show a confirmation" half
 * of ADR 0028 Decision 1.
 */
fun interface OutboxDrainer {
    /** Returns true when the outbox is empty after the attempt. */
    suspend fun drain(): Boolean
}

/**
 * ADR 0052: what a send of the queue of unsent notes and activities needs from the session. A
 * transition that drains holds the session lock, which is not reentrant, so it passes its own
 * lock-free version instead of [SessionManager.queueOwner].
 */
interface QueueSession {
    suspend fun owner(): QueueOwner?

    /** See [SessionManager.recordIdempotencyRetention]. */
    suspend fun recordRetention(profileId: String, serverUrl: String, hours: Int?)
}

/**
 * Sends the queue before a profile switch. Called while the caller holds the
 * [SessionTransitionGate], so the implementation must not take it.
 */
fun interface QueueDrainer {
    suspend fun drain(session: QueueSession)
}

/** [QueueDrainer] that sends nothing — the unit-test / no-binding default. */
object NoopQueueDrainer : QueueDrainer {
    override suspend fun drain(session: QueueSession) = Unit
}

/** [OutboxDrainer] that cannot drain — the unit-test / no-binding default. */
object NoopOutboxDrainer : OutboxDrainer {
    override suspend fun drain(): Boolean = false
}

/**
 * The per-profile credentials that are not the session JWT: the device-grant
 * token (issue #722) and the OIDC pending request (issue #965). [DefaultSessionManager]
 * needs to move the legacy single-profile slots onto the migrated profile and
 * drop them when a profile is removed; the stores themselves live in this same
 * package, but the seam keeps the manager a plain JVM object for tests.
 */
interface ProfileSecretStorage {
    /** Moves the pre-profiles device grant / OIDC pending slots onto [profileId]. */
    suspend fun migrateLegacy(profileId: String)

    /** Drops every per-profile secret for [profileId]. */
    suspend fun clear(profileId: String)
}

/** [ProfileSecretStorage] that does nothing — the unit-test / no-binding default. */
object NoopProfileSecretStorage : ProfileSecretStorage {
    override suspend fun migrateLegacy(profileId: String) = Unit
    override suspend fun clear(profileId: String) = Unit
}
