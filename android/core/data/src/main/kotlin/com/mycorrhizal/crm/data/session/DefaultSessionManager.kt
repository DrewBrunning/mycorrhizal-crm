package com.mycorrhizal.crm.data.session

import com.mycorrhizal.crm.domain.profile.LOCAL_PROFILE_LABEL
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.profile.defaultProfileLabel
import com.mycorrhizal.crm.domain.profile.normalizedServerUrl
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.HeldInteractions
import com.mycorrhizal.crm.domain.repository.OutboxOwnership
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.LeftBehind
import com.mycorrhizal.crm.network.LOCAL_SERVER_SENTINEL_URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * In-memory-backed [SessionManager] used by unit tests and as the base for
 * the production Android implementation. Holds the active profile's JWT and
 * server URL in memory; persistence is delegated to the injected [TokenStorage]
 * and [SessionPrefsStorage] so the class itself is a plain JVM object.
 *
 * ADR 0028 Decision 1: the server URL and its credential are no longer a single
 * global pair — they are one entry in a profile list, one of which is active at
 * a time. A legacy install (single `server_url` + `jwt`) is migrated in place on
 * [init] into one Remote profile, with no re-login.
 */
class DefaultSessionManager(
    private val tokenStorage: TokenStorage,
    private val prefsStorage: SessionPrefsStorage,
    private val localDataCleaner: SessionDataCleaner = NoopSessionDataCleaner,
    private val sessionTeardown: SessionTeardown = NoopSessionTeardown,
    // The pending_interactions outbox — counted for the switch confirmation and
    // drained (best-effort) before a switch. Optional so the many JVM tests
    // that only exercise session state need not build a Room-backed repo.
    private val pendingInteractions: PendingInteractionRepository? = null,
    private val outboxDrainer: OutboxDrainer = NoopOutboxDrainer,
    // Issue #3453: tags the outbox with its owner around a session expiry.
    private val outboxOwnership: OutboxOwnership? = null,
    // Per-profile non-JWT secrets (device grant, OIDC pending) — migrated off
    // the legacy slots and dropped when a profile is removed. Default no-op.
    private val profileSecretStorage: ProfileSecretStorage = NoopProfileSecretStorage,
    // Issue #2065: held across every identity transition so the outbox flusher
    // cannot run between a switch's drain and its wipe.
    private val transitionGate: SessionTransitionGate = SessionTransitionGate(),
    // Issue #4340: an account move's pause belongs to the profile it started on.
    private val outboxHold: OutboxHold = OutboxHold(),
    // ADR 0052: the queue's rows of other owners, on a sign-in.
    private val queueCleanup: QueueOwnerCleanup = NoopQueueOwnerCleanup,
    // ADR 0052: sends the queued notes and activities before a switch.
    private val queueDrainer: QueueDrainer = NoopQueueDrainer,
    // Deterministic injection points for tests.
    private val newProfileId: () -> String = { UUID.randomUUID().toString() },
    private val labelForUrl: (String) -> String = ::defaultProfileLabel,
    // Issue #4326: null counts the outbox alone (the unit-test default).
    private val dataAtRiskSource: DataAtRiskSource? = null
) : SessionManager {

    // Issue #2050: BaseUrlInterceptor and AuthInterceptor read these fields at
    // different points in the OkHttp chain, from different threads. Volatile
    // gives each read current visibility; the identity transitions below swap
    // them in an order that fails closed (no bearer) rather than pairing a new
    // origin with a previous profile's token.
    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var cachedProfiles: List<ServerProfile> = emptyList()

    @Volatile
    private var cachedActiveProfileId: String? = null

    // Issue #4177: the wipe still owed after one that threw; persisted with the profiles.
    private var pendingWipe: PendingWipe? = null

    // Issue #4419: set while removing other owners' queue rows is still owed; names the only
    // owner whose rows may stay. Nobody owns the queue meanwhile. Persisted with the profiles.
    private var pendingQueueOwner: String? = null

    // Issue #4316: the question about kept rows recorded for another address, and whose
    // rows they are. Whether it was answered "Not the same" lives on the profile.
    private val heldState = MutableStateFlow<HeldInteractions?>(null)
    private var heldOwnerKey: String? = null

    private val sessionState = MutableStateFlow(SessionState())
    private val profilesState = MutableStateFlow<List<ServerProfile>>(emptyList())
    private val activeProfileState = MutableStateFlow<ServerProfile?>(null)
    private val hydrated = kotlinx.coroutines.CompletableDeferred<Unit>()
    private val clearingSession = AtomicBoolean(false)

    // Issue #2051: every transition that establishes, replaces or ends the
    // active session advances this epoch. A grant refresh or Local re-mint
    // captures the epoch when its 401 arrives and may only write while the
    // epoch is unchanged, so a refresh that outlives logout cannot resurrect
    // the session.
    private val sessionEpoch = AtomicLong(0L)

    // Serializes session-identity transitions and guarded token writes, so a
    // refresh's check-then-write cannot interleave with clearSession's wipe.
    private val stateMutex = Mutex()

    // Issue #2065: transitions take the outbox gate first, then stateMutex (the
    // flusher only ever takes the gate, so the order cannot deadlock).
    private suspend fun <T> transition(block: suspend () -> T): T = transitionGate.mutex.withLock {
        stateMutex.withLock {
            val activeBefore = cachedActiveProfileId
            try {
                block()
            } finally {
                // Issue #4340: a move's pause must not follow the user to another
                // profile, even when the transition throws after the change.
                if (cachedActiveProfileId != activeBefore) outboxHold.release()
            }
        }
    }

    /** Load the profile list, migrate a legacy install if needed, surface initial state. */
    suspend fun init() {
        stateMutex.withLock {
            val snapshot = prefsStorage.loadProfiles()
            cachedProfiles = snapshot.profiles
            pendingWipe = snapshot.pendingWipe
            pendingQueueOwner = snapshot.pendingQueueOwner
            cachedActiveProfileId =
                snapshot.activeProfileId?.takeIf { id -> cachedProfiles.any { it.id == id } }

            // ADR 0028 Decision 1: a pre-profiles install (server_url + jwt in the
            // legacy slots) becomes one active Remote profile, no re-login.
            if (cachedProfiles.isEmpty()) {
                migrateLegacyInstall()
            }

            cachedToken = cachedActiveProfileId?.let { tokenStorage.load(it) }
            // Issue #4177: a stored token is not used on top of another account's data.
            val owed = pendingWipe
            if (cachedToken != null && owed != null && wipeCache(owed) != null) cachedToken = null
            retryOwedQueueCleanup()
            refreshProfiles()
            refreshState()
            hydrated.complete(Unit)
        }
    }

    /**
     * Moves a legacy `server_url` + `jwt` (+ device grant, OIDC pending) onto a
     * freshly-minted Remote profile. No-op on a fresh install or when there is
     * no legacy server URL to anchor a profile to.
     */
    private suspend fun migrateLegacyInstall() {
        val legacyUrl = prefsStorage.loadServerUrl()?.trim()?.takeIf { it.isNotBlank() } ?: return

        val id = newProfileId()
        val profile = ServerProfile(
            id = id,
            kind = ServerProfileKind.Remote(legacyUrl),
            label = labelForUrl(legacyUrl)
        )
        cachedProfiles = listOf(profile)
        cachedActiveProfileId = id
        persistProfiles()
        // The legacy key has been folded into the profile list — drop it so a
        // later boot cannot re-migrate a stale copy.
        prefsStorage.save(null)

        tokenStorage.loadLegacy()?.let { tokenStorage.save(id, it) }
        tokenStorage.clearLegacy()
        profileSecretStorage.migrateLegacy(id)
    }

    override suspend fun awaitHydrated() {
        hydrated.await()
    }

    override fun bearerToken(): String? = cachedToken

    override fun baseUrl(): String = profileBaseUrl(activeProfileSync()).orEmpty()

    override fun observeSession(): Flow<SessionState> = sessionState

    /** Raw server URL flow for callers that need the current value. */
    fun serverUrlFlow(): Flow<String?> = sessionState.map { it.serverUrl }

    override suspend fun serverUrl(): String? = profileBaseUrl(activeProfile())

    override suspend fun token(): String? = cachedToken

    override suspend fun profiles(): List<ServerProfile> = cachedProfiles

    override fun observeProfiles(): Flow<List<ServerProfile>> = profilesState

    override suspend fun activeProfile(): ServerProfile? =
        cachedProfiles.find { it.id == cachedActiveProfileId }

    override fun observeActiveProfile(): Flow<ServerProfile?> = activeProfileState

    override suspend fun activeProfileId(): String? = cachedActiveProfileId

    override suspend fun setServerUrl(serverUrl: String) {
        stateMutex.withLock {
            val trimmed = serverUrl.trim().trimEnd('/')
            // Issue #3148: the Auth screen persists every keystroke, so emptying
            // the field must not erase the remembered server (or mint a profile
            // with no URL). Forgetting a server is the explicit removeProfile.
            if (trimmed.isEmpty()) return@withLock
            val active = activeProfile()
            if (active == null) {
                // No profile yet: the first URL typed on the Auth screen creates
                // one (the login that follows persists its token onto it).
                val profile = ServerProfile(
                    id = newProfileId(),
                    kind = ServerProfileKind.Remote(trimmed),
                    label = labelForUrl(trimmed)
                )
                cachedProfiles = cachedProfiles + profile
                cachedActiveProfileId = profile.id
                persistProfiles()
                refreshProfiles()
                refreshState()
                return@withLock
            }
            // An existing active profile: re-point it in place. The label is the
            // user's (possibly renamed) metadata — editing the URL must not
            // silently rewrite it. The one exception (issue #1769): a label that
            // still equals the auto-derived label of the previous URL was never
            // renamed, so it follows the URL (the Auth screens call this on every
            // keystroke, so the first character would otherwise stick as the label).
            if (active.remoteUrl != trimmed) {
                val previousUrl = active.remoteUrl
                val labelIsDerived = previousUrl != null && active.label == labelForUrl(previousUrl)
                cachedProfiles = cachedProfiles.map { profile ->
                    if (profile.id == active.id) {
                        profile.copy(
                            kind = ServerProfileKind.Remote(trimmed),
                            label = if (labelIsDerived) labelForUrl(trimmed) else profile.label,
                            // ADR 0052: the new address has not advertised anything yet.
                            idempotencyRetentionHours = null
                        )
                    } else {
                        profile
                    }
                }
                forgetHeld()
                persistProfiles()
                refreshProfiles()
                refreshState()
            }
        }
    }

    override suspend fun setSession(serverUrl: String, token: String, state: SessionState) {
        withContext(NonCancellable) {
            transition {
                // Issue #4173: a different live token is another sign-in. End that
                // session as an expiry would, so its unsent rows wait for their owner.
                if (cachedToken != null && cachedToken != token) {
                    endSessionLocked(keepServerUrl = true, retainOutbox = true)
                }
                requireNoPendingWipe()
                installSession(serverUrl, token, state)
            }
        }
    }

    override suspend fun setSessionIfCurrent(
        expectedGeneration: Long,
        expectedBearer: String,
        serverUrl: String,
        state: SessionState
    ): Boolean = withContext(NonCancellable) {
        transition {
            val current = sessionEpoch.get() == expectedGeneration && cachedToken == expectedBearer
            if (current) installSession(serverUrl, expectedBearer, state)
            current
        }
    }

    /** Caller holds the transition. */
    private suspend fun installSession(serverUrl: String, token: String, state: SessionState) {
        // A full session implies an active profile; if the Auth screen somehow
        // skipped setServerUrl (or a Local profile was active), anchor one now.
        val activeId = cachedActiveProfileId ?: run {
            val profile = ServerProfile(
                id = newProfileId(),
                kind = ServerProfileKind.Remote(serverUrl.trim().trimEnd('/')),
                label = labelForUrl(serverUrl.trim().trimEnd('/'))
            )
            cachedProfiles = cachedProfiles + profile
            cachedActiveProfileId = profile.id
            profile.id
        }

        // Issue #2051: an interactive login is a new session identity, so a
        // refresh that started before it cannot overwrite its token.
        sessionEpoch.incrementAndGet()
        cachedToken = token
        // ADR 0052: stored before the token, so a process killed here cannot leave the
        // new token beside the previous user's ownership of the queue.
        if (state.userId == null) {
            updateProfile(activeId) { it.copy(awaitingUser = true) }
            persistProfiles()
        }
        tokenStorage.save(activeId, token)
        forgetHeld()
        // Issue #4327: a sign-in asks about held items again.
        updateProfile(activeId) { it.copy(heldQuestionDismissed = false) }
        state.userId?.let { adoptSignedInUser(activeId, it) }
        persistProfiles()
        refreshProfiles()
        sessionState.value = state.copy(
            serverUrl = profileBaseUrl(activeProfileSync()),
            isLoggedIn = true,
            isApiToken = isApiTokenToken(token)
        )
    }

    /**
     * Issue #3453: records [userId] as the profile's signed-in user and settles the
     * outbox rows retained across an expiry — the same user's become live again, any
     * other user's are deleted. Caller holds [stateMutex]; persisting is the caller's.
     */
    private suspend fun adoptSignedInUser(profileId: String, userId: Int) {
        updateProfile(profileId) { it.copy(lastUserId = userId, awaitingUser = false) }
        val ownerKey = outboxOwnerKey(profileId, userId)
        outboxOwnership?.adoptOwner(ownerKey, liveServerAddress())
        // Issue #4419: an owed removal runs first, with its own owner. While it keeps failing
        // it stays as it is: replacing its owner would keep the rows that must go.
        if (settleOwedQueueCleanup()) removeOtherQueueOwners(ownerKey)
        publishHeld(ownerKey)
    }

    /** Owes the removal until it has succeeded, a cancelled one included. */
    private suspend fun removeOtherQueueOwners(ownerKey: String) {
        pendingQueueOwner = ownerKey
        settleOwedQueueCleanup()
    }

    /** Runs the owed removal, if any. Returns whether nothing is owed any more. */
    private suspend fun settleOwedQueueCleanup(): Boolean {
        val owed = pendingQueueOwner ?: return true
        bestEffort("Could not remove another user's unsent items") {
            queueCleanup.removeOtherOwners(owed)
            pendingQueueOwner = null
        }
        return pendingQueueOwner == null
    }

    /**
     * Issue #4419: the retry at start. The last signed-in user may not be the one the removal
     * was owed to (their own could not run behind it), so theirs runs afterwards.
     */
    private suspend fun retryOwedQueueCleanup() {
        val owed = pendingQueueOwner ?: return
        if (!settleOwedQueueCleanup()) return
        val profile = activeProfileSync()?.takeUnless { it.awaitingUser }
        val current = profile?.lastUserId?.let { outboxOwnerKey(profile.id, it) }
        if (current != null && current != owed) removeOtherQueueOwners(current)
        persistProfiles()
    }

    private fun updateProfile(id: String, change: (ServerProfile) -> ServerProfile) {
        cachedProfiles = cachedProfiles.map { if (it.id == id) change(it) else it }
    }

    /** Logs and swallows a failure that must not break the session transition around it. */
    private suspend fun bestEffort(warning: String, block: suspend () -> Unit) {
        runCatching { block() }.onFailure {
            if (it is CancellationException) throw it
            logger.log(Level.WARNING, warning, it)
        }
    }

    private suspend fun forgetQueueNotices(profileId: String) =
        bestEffort("Could not remove a profile's notices") {
            queueCleanup.forgetProfile(profileId)
        }

    private fun liveServerAddress() =
        normalizedServerUrl(profileBaseUrl(activeProfileSync()).orEmpty())

    /** Publishes the next group kept for [ownerKey]. */
    private suspend fun publishHeld(ownerKey: String) {
        // Issue #4316: failing to read the held rows must not break sign-in.
        val rows = runCatching { outboxOwnership?.held(ownerKey) }
            .onFailure {
                if (it is CancellationException) throw it
                logger.log(Level.WARNING, "Could not read the kept unsent rows", it)
            }
            .getOrNull()
        heldOwnerKey = ownerKey
        heldState.value =
            rows?.let { HeldInteractions(it.count, it.serverUrl, liveServerAddress()) }
    }

    private fun forgetHeld() {
        heldState.value = null
        heldOwnerKey = null
    }

    private fun outboxOwnerKey(profileId: String, userId: Int) = "$profileId:$userId"

    override suspend fun setProfileIfCurrent(
        profile: ProfileUpdate,
        expectedGeneration: Long
    ): Boolean = stateMutex.withLock {
        if (!isCurrent(expectedGeneration)) return@withLock false
        val activeId = cachedActiveProfileId ?: return@withLock false
        profile.userId?.let {
            adoptSignedInUser(activeId, it)
            persistProfiles()
            refreshProfiles()
        }
        val current = sessionState.value
        sessionState.value = current.copy(
            userId = profile.userId ?: current.userId,
            username = profile.username ?: current.username,
            // Issue #1767: null means "unchanged" like every other field. A
            // partial update (language, date format, enabled fields) must not
            // clear the admin flag; only a fetched user states it explicitly.
            isAdmin = profile.isAdmin ?: current.isAdmin,
            language = profile.language ?: current.language,
            dateFormat = profile.dateFormat ?: current.dateFormat,
            enabledContactFields = profile.enabledContactFields ?: current.enabledContactFields,
            timeFormat = profile.timeFormat ?: current.timeFormat
        )
        true
    }

    override suspend fun setSelfContactIfCurrent(
        vcardUid: String?,
        expectedGeneration: Long
    ): Boolean = stateMutex.withLock {
        if (!isCurrent(expectedGeneration)) return@withLock false
        sessionState.value = sessionState.value.copy(selfContactVCardUid = vcardUid)
        true
    }

    /** Whether [generation] still names the logged-in session. Caller holds [stateMutex]. */
    private fun isCurrent(generation: Long): Boolean =
        sessionEpoch.get() == generation && cachedToken != null

    override fun sessionGeneration(): Long = sessionEpoch.get()

    override suspend fun setTokenIfCurrent(token: String, expectedGeneration: Long): Boolean =
        stateMutex.withLock {
            if (!isCurrent(expectedGeneration)) return@withLock false
            val activeId = cachedActiveProfileId ?: return@withLock false
            cachedToken = token
            tokenStorage.save(activeId, token)
            true
        }

    // Ending a session is not cancellable: the user's confirmation must hold even when the
    // screen that asked is left (which cancels its scope) while the teardown is still waiting
    // on the network. The teardown's own runCatching would otherwise swallow the cancellation
    // and the next suspending write would throw before the token was dropped.
    override suspend fun clearSession(keepServerUrl: Boolean, retainOutbox: Boolean) {
        withContext(NonCancellable) { endSession(keepServerUrl, retainOutbox) }
    }

    override suspend fun clearSessionIfCurrent(
        expectedGeneration: Long,
        expectedBearer: String,
        retainOutbox: Boolean
    ): Boolean = withContext(NonCancellable) {
        endSession(keepServerUrl = true, retainOutbox = retainOutbox) {
            sessionEpoch.get() == expectedGeneration && cachedToken == expectedBearer
        }
    }

    override suspend fun clearDeletedAccountSession(profileId: String?): Boolean =
        withContext(NonCancellable) {
            endSession(keepServerUrl = true, retainOutbox = false, runTeardown = false) {
                cachedActiveProfileId == profileId
            }
        }

    /** [applies] is asked once the lock is held; when it says no, nothing is touched. */
    private suspend fun endSession(
        keepServerUrl: Boolean,
        retainOutbox: Boolean,
        runTeardown: Boolean = true,
        applies: () -> Boolean = { true }
    ): Boolean = transition {
        if (!applies()) return@transition false
        endSessionLocked(keepServerUrl, retainOutbox, runTeardown)
        true
    }

    /** Caller holds the transition. */
    private suspend fun endSessionLocked(
        keepServerUrl: Boolean,
        retainOutbox: Boolean,
        runTeardown: Boolean = true
    ) {
        // Issue #2051: keep the clearing guard up for the whole teardown and
        // wipe, not just the teardown call. A 401 that arrives after the
        // teardown step but before the token is dropped must not start a
        // refresh that writes a credential into a session being ended.
        clearingSession.set(true)
        try {
            // Issue #957: run the authenticated teardown step (FCM
            // deregistration, server-side session revoke) BEFORE the bearer
            // below is dropped — both need to reach the server as this session,
            // and any request after this point goes out with no Authorization
            // header. Skipped entirely when there is no session to tear down
            // (already logged out, or a redundant/racing clearSession call), so
            // a repeat call makes no network request. Best-effort: a teardown
            // failure must never block the local clear below.
            if (runTeardown && cachedToken != null) {
                runCatching { sessionTeardown.beforeClear() }
            }

            // Advance the epoch and drop the token under the same lock that
            // guards a refresh's check-then-write: a device-grant refresh or
            // Local re-mint that captured the old epoch is rejected instead of
            // persisting a fresh credential after this logout.
            sessionEpoch.incrementAndGet()
            val ownerKey = if (retainOutbox && keepServerUrl) tagOutboxWithOwner() else null
            if (!retainOutbox) {
                // Explicit sign-out: forget who was signed in (privacy), like the outbox.
                cachedActiveProfileId?.let { id ->
                    cachedProfiles = cachedProfiles.map {
                        if (it.id == id) it.copy(lastUserId = null) else it
                    }
                }
            }
            cachedToken = null
            forgetHeld()
            cachedActiveProfileId?.let { tokenStorage.clear(it) }
            // Issue #723: logout keeps the server profile (issue #723 / ADR 0028):
            // it is non-credential device config, so the login screen can pre-fill
            // it. `keepServerUrl = false` means "forget this server", which now
            // removes the active profile and its per-profile secrets entirely.
            if (!keepServerUrl) {
                val removedId = cachedActiveProfileId
                cachedProfiles = cachedProfiles.filterNot { it.id == removedId }
                cachedActiveProfileId = cachedProfiles.firstOrNull()?.id
                if (removedId != null) {
                    profileSecretStorage.clear(removedId)
                    forgetQueueNotices(removedId)
                }
            }
            // Issue #4177: signed out, persisted and published BEFORE the wipe, so a
            // wipe that throws cannot leave the session looking live.
            persistProfiles()
            refreshProfiles()
            refreshState()
            // Issue #385: purge the offline PII mirror + image cache on logout /
            // account removal so a dropped session leaves no contact data on disk.
            // ADR 0052: only a sign-out or a forgotten server erases the queue. An owed
            // wipe that covers more than this one needs wins.
            val needed = when {
                !retainOutbox || !keepServerUrl -> PendingWipe.FULL
                ownerKey != null -> PendingWipe.KEEP_OUTBOX
                else -> PendingWipe.KEEP_QUEUE
            }
            val wiped = wipeCache(maxOf(needed, pendingWipe ?: needed)) == null
            // Issue #2065: forgetting the server promotes another profile; load
            // its credential rather than leaving it active but token-less.
            if (!keepServerUrl && wiped) loadActiveToken()
        } finally {
            clearingSession.set(false)
        }
    }

    /**
     * Issue #3453: an expired session keeps its unsynced outbox, tagged with the
     * owner. Returns null, retaining nothing, when the owner is unknown, the rows
     * cannot be tagged (issue #4177), or a wipe that removes them is still owed (the
     * rows on disk may be another account's). Caller holds the transition, before the
     * session state is replaced.
     */
    private suspend fun tagOutboxWithOwner(): String? {
        if (pendingWipe == PendingWipe.FULL || pendingWipe == PendingWipe.KEEP_QUEUE) return null
        val profile = activeProfileSync() ?: return null
        val userId = sessionState.value.userId ?: profile.lastUserId ?: return null
        val ownerKey = outboxOwnerKey(profile.id, userId)
        val failure = runCatching {
            outboxOwnership?.assignOwner(ownerKey, liveServerAddress())
        }.exceptionOrNull()
        if (failure == null) return ownerKey
        if (failure is CancellationException) throw failure
        logger.log(Level.WARNING, "Could not tag the unsent rows with their owner", failure)
        return null
    }

    /**
     * Issue #4177: runs one cache wipe. A failure is recorded as owed and returned
     * rather than thrown; success settles what was owed. Caller holds [stateMutex].
     */
    private suspend fun wipeCache(kind: PendingWipe): Throwable? {
        val failure = runCatching {
            when (kind) {
                PendingWipe.FULL -> localDataCleaner.clear()
                PendingWipe.KEEP_QUEUE -> localDataCleaner.clearKeepingQueue()
                PendingWipe.KEEP_OUTBOX -> localDataCleaner.clearKeepingOutbox()
            }
        }.exceptionOrNull()
        if (failure is CancellationException) throw failure
        val owed = if (failure == null) null else maxOf(kind, pendingWipe ?: kind)
        val queueOwnerBefore = pendingQueueOwner
        if (failure != null) {
            logger.log(Level.WARNING, "Could not wipe the cached data; will retry", failure)
        } else if (kind == PendingWipe.FULL) {
            // Issue #4419: the queue is gone with everything else.
            pendingQueueOwner = null
        }
        if (owed != pendingWipe || pendingQueueOwner != queueOwnerBefore) {
            pendingWipe = owed
            persistProfiles()
        }
        return failure
    }

    /**
     * Issue #4177: nobody signs in on top of data that should be gone. Retries an
     * owed wipe and throws [PendingWipeException] when it fails again.
     */
    private suspend fun requireNoPendingWipe() {
        val owed = pendingWipe ?: return
        wipeCache(owed)?.let { throw PendingWipeException(it) }
    }

    /**
     * Issue #4413: wipes the profile being left, then releases it, while its session is still
     * in place. A failed wipe refuses the transition and owes nothing: the session stays, so
     * the data is still its user's, and a later wipe would delete what they save meanwhile.
     */
    private suspend fun wipeAndReleaseActiveProfile() {
        wipeOrRefuse { localDataCleaner.clear() }
        // Issue #4419: the queue is gone with everything else.
        pendingQueueOwner = null
        releaseActiveProfile()
        // Issue #2065: the release can wait on the network; drop what was cached meanwhile.
        wipeOrRefuse { localDataCleaner.clearLateWrites() }
    }

    private suspend fun wipeOrRefuse(wipe: suspend () -> Unit) {
        val failure = runCatching { wipe() }.exceptionOrNull() ?: return
        if (failure is CancellationException) throw failure
        logger.log(Level.WARNING, "Could not wipe the cached data", failure)
        throw PendingWipeException(failure)
    }

    /** Loads the active profile's stored credential and publishes the resulting state. */
    private suspend fun loadActiveToken() {
        cachedToken = cachedActiveProfileId?.let { tokenStorage.load(it) }
        refreshState()
    }

    override fun isClearingSession(): Boolean = clearingSession.get()

    // --- ADR 0028 Decision 1: server profiles ---------------------------------

    override suspend fun addRemoteProfile(label: String, url: String): ServerProfile {
        val trimmed = url.trim().trimEnd('/')
        val profile = ServerProfile(
            id = newProfileId(),
            kind = ServerProfileKind.Remote(trimmed),
            label = label.ifBlank { labelForUrl(trimmed) }
        )
        cachedProfiles = cachedProfiles + profile
        persistProfiles()
        refreshProfiles()
        return profile
    }

    override suspend fun activateLocalProfile(token: String): ServerProfile =
        transition { activateLocalProfileLocked(token) }

    override suspend fun activateLocalProfileIfCurrent(
        token: String,
        expectedGeneration: Long
    ): ServerProfile? = transition {
        if (sessionEpoch.get() != expectedGeneration || cachedToken == null) {
            return@transition null
        }
        activateLocalProfileLocked(token)
    }

    private suspend fun activateLocalProfileLocked(token: String): ServerProfile {
        requireNoPendingWipe()
        val existing = cachedProfiles.find { it.kind is ServerProfileKind.Local }
        val profile = existing ?: ServerProfile(
            id = newProfileId(),
            kind = ServerProfileKind.Local,
            label = LOCAL_PROFILE_LABEL
        )
        // The Room mirror belongs to the profile being left (a cache), just as on any
        // switch; the Local server's own files are untouched.
        if (cachedActiveProfileId != null && cachedActiveProfileId != profile.id) {
            wipeAndReleaseActiveProfile()
        }
        if (existing == null) {
            cachedProfiles = cachedProfiles + profile
        }
        // Issue #2050: clear the previous profile's bearer before the origin can
        // change, so a request racing the swap sees no token rather than the
        // previous profile's credential against the new origin.
        cachedToken = null
        cachedActiveProfileId = profile.id
        // Issue #2051: a Local activation is a new session identity.
        sessionEpoch.incrementAndGet()
        forgetHeld()
        cachedToken = token
        tokenStorage.save(profile.id, token)
        persistProfiles()
        refreshProfiles()
        // serverUrl is the sentinel so the root's compatibility/capability check
        // fetches /health over the local socket, exactly as a Remote profile
        // fetches its server's.
        sessionState.value = SessionState(
            serverUrl = LOCAL_SERVER_SENTINEL_URL,
            isLoggedIn = true,
            isApiToken = isApiTokenToken(token)
        )
        return profile
    }

    override suspend fun renameProfile(id: String, label: String) {
        if (label.isBlank()) return
        val current = cachedProfiles.find { it.id == id } ?: return
        cachedProfiles = cachedProfiles.map {
            if (it.id == id) {
                it.copy(
                    label = label.trim()
                )
            } else {
                it
            }
        }
        persistProfiles()
        refreshProfiles()
        // Keep the active-profile flow in sync when the active one was renamed.
        if (current.id == cachedActiveProfileId) {
            activeProfileState.value = cachedProfiles.find { it.id == id }
        }
    }

    // Not cancellable, as clearSession is (issue #4026): the teardown revokes the server
    // session, so a removal the user confirmed must also finish locally.
    override suspend fun removeProfile(id: String) {
        withContext(NonCancellable) {
            transition {
                if (cachedProfiles.none { it.id == id }) return@transition
                val wasActive = id == cachedActiveProfileId

                // Revoke the session while it is still the active bearer (the teardown
                // step's requests read bearerToken()). Only possible for the active
                // profile — a non-active profile's token is dropped without a server
                // round-trip (there is no bearer to authenticate one).
                if (wasActive && cachedToken != null) {
                    clearingSession.set(true)
                    try {
                        runCatching { sessionTeardown.beforeClear() }
                    } finally {
                        clearingSession.set(false)
                    }
                }

                tokenStorage.clear(id)
                profileSecretStorage.clear(id)
                forgetQueueNotices(id)
                cachedProfiles = cachedProfiles.filterNot { it.id == id }
                if (wasActive) {
                    // Issue #2051: ending the active session advances the epoch so a
                    // refresh in flight for it cannot write into the next profile.
                    sessionEpoch.incrementAndGet()
                    cachedToken = null
                    forgetHeld()
                    cachedActiveProfileId = cachedProfiles.firstOrNull()?.id
                }
                // Issue #4177: persisted and published before the wipe, which may throw.
                persistProfiles()
                refreshProfiles()
                if (wasActive) {
                    refreshState()
                    // Issue #2065: the remaining profile becomes active, so its stored
                    // credential must be loaded now — switchProfile early-returns for
                    // the already-active id and would never do it.
                    if (wipeCache(PendingWipe.FULL) == null) loadActiveToken()
                }
            }
        }
    }

    override suspend fun queueOwner(): QueueOwner? = stateMutex.withLock { queueOwnerLocked() }

    /** Caller holds [stateMutex]. */
    private fun queueOwnerLocked(): QueueOwner? {
        // Issue #4419: rows another user's sign-in should have removed may still be there.
        if (pendingQueueOwner != null) return null
        val profile = activeProfileSync()?.takeIf { cachedToken != null && !it.archived }
        val remote = profile?.kind as? ServerProfileKind.Remote ?: return null
        val userId = sessionState.value.userId
            ?: profile.lastUserId.takeUnless { profile.awaitingUser }
            ?: return null
        return QueueOwner(
            ownerKey = outboxOwnerKey(profile.id, userId),
            serverUrl = normalizedServerUrl(remote.url),
            retentionHours = profile.idempotencyRetentionHours
        )
    }

    /** ADR 0052: the queue's view of the session for a transition that holds [stateMutex]. */
    private val lockedQueueSession = object : QueueSession {
        override suspend fun owner(): QueueOwner? = queueOwnerLocked()

        override suspend fun recordRetention(profileId: String, serverUrl: String, hours: Int?) =
            recordRetentionLocked(profileId, serverUrl, hours)
    }

    override suspend fun pendingInteractionCount(): Int = pendingInteractions?.unsynced()?.size ?: 0

    override suspend fun unsentInteractionCount(): Int =
        pendingInteractionCount() + (outboxOwnership?.retainedCount() ?: 0)

    override fun observeHeldInteractions(): Flow<HeldInteractions?> = heldState

    override suspend fun resolveHeldInteractions(sameServer: Boolean) {
        // The answer holds even when the screen that gave it is left.
        withContext(NonCancellable) {
            transition {
                val held = heldState.value ?: return@transition
                val ownerKey = heldOwnerKey ?: return@transition
                val failure = runCatching {
                    if (sameServer) {
                        outboxOwnership?.releaseHeld(ownerKey, held.oldServerUrl)
                    } else {
                        outboxOwnership?.deleteHeld(ownerKey, held.oldServerUrl)
                    }
                }.exceptionOrNull()
                if (failure == null) {
                    publishHeld(ownerKey)
                } else {
                    // The rows stay held; the next sign-in asks again.
                    logger.log(Level.WARNING, "Could not settle the kept unsent rows", failure)
                    forgetHeld()
                }
            }
        }
    }

    override fun observeHeldQuestionDismissed(): Flow<Boolean> =
        activeProfileState.map { it?.heldQuestionDismissed == true }

    override suspend fun dismissHeldQuestion() {
        stateMutex.withLock {
            val activeId = cachedActiveProfileId ?: return@withLock
            updateProfile(activeId) { it.copy(heldQuestionDismissed = true) }
            persistProfiles()
            refreshProfiles()
        }
    }

    override suspend fun dataAtRisk(): DataAtRisk =
        // The owner is read without stateMutex: switchProfile calls this while holding it,
        // and a stale answer only changes whether "Send now" is offered.
        dataAtRiskSource?.count(queueOwnerLocked())
            ?: unsentInteractionCount().let { DataAtRisk(0, it, 0, sendable = it) }

    override suspend fun drainOutbox(): Int = transition { drainBestEffort() }

    /** Sends what it can to the active profile and returns how many rows are left. */
    private suspend fun drainBestEffort(): Int {
        if (pendingInteractionCount() > 0) runCatching { outboxDrainer.drain() }
        bestEffort("Could not send the unsent notes and activities") {
            queueDrainer.drain(lockedQueueSession)
        }
        return unsentInteractionCount()
    }

    override suspend fun switchProfile(
        id: String,
        discardPending: Boolean,
        drainFirst: Boolean
    ): SwitchProfileResult = transition {
        val target = cachedProfiles.find { it.id == id }
            ?: return@transition SwitchProfileResult.Switched
        if (id == cachedActiveProfileId) return@transition SwitchProfileResult.Switched
        requireNoPendingWipe()

        // 1. Best-effort drain (ADR 0028 Decision 1). A no-op drainer leaves
        //    the rows in place and routes to the confirmation below.
        //    Issue #4340: a caller that has already exported passes drainFirst
        //    = false, so nothing more reaches the profile being left.
        if (drainFirst) drainBestEffort()
        if (!discardPending) {
            val risk = dataAtRisk()
            if (risk.any) return@transition SwitchProfileResult.NeedsConfirmation(risk)
        }

        // 2. The Room mirror is a cache owned by the profile being left.
        wipeAndReleaseActiveProfile()
        forgetHeld()

        // 3. Load the target token BEFORE changing the origin, then swap the
        //    pair with the old bearer cleared first. Issue #2050: a request
        //    racing this swap can see no bearer, but never the new origin
        //    paired with the previous profile's token.
        val newToken = tokenStorage.load(id)
        cachedToken = null
        cachedActiveProfileId = id
        // Issue #2051: a refresh that started for the previous profile must
        // not write its token into the newly active one.
        sessionEpoch.incrementAndGet()
        cachedToken = newToken
        persistProfiles()
        refreshProfiles()

        // 4. Re-emit the session: MainViewModel re-runs the compatibility gate
        //    because the server URL changed.
        sessionState.value = SessionState(
            serverUrl = profileBaseUrl(target),
            isLoggedIn = !newToken.isNullOrBlank(),
            isApiToken = isApiTokenToken(newToken)
        )
        SwitchProfileResult.Switched
    }

    override suspend fun saveProfileToken(id: String, token: String) {
        stateMutex.withLock {
            if (cachedProfiles.none { it.id == id }) return@withLock
            tokenStorage.save(id, token)
            // The active profile's in-memory bearer must follow its stored one.
            if (id == cachedActiveProfileId) cachedToken = token
        }
    }

    override suspend fun setProfileArchived(
        id: String,
        archived: Boolean,
        leftBehind: LeftBehind?
    ) {
        val current = cachedProfiles.find { it.id == id } ?: return
        // Only the on-device store has data that can be "moved"; a Remote
        // profile is never a read-only archive.
        if (current.kind !is ServerProfileKind.Local) return
        if (current.archived == archived) return
        cachedProfiles = cachedProfiles.map {
            if (it.id == id) {
                it.copy(
                    archived = archived,
                    leftBehind = leftBehind.takeIf { archived }
                )
            } else {
                it
            }
        }
        persistProfiles()
        refreshProfiles()
    }

    override suspend fun recordIdempotencyRetention(
        profileId: String,
        serverUrl: String,
        hours: Int?
    ) {
        stateMutex.withLock { recordRetentionLocked(profileId, serverUrl, hours) }
    }

    /** Caller holds [stateMutex]. */
    private suspend fun recordRetentionLocked(profileId: String, serverUrl: String, hours: Int?) {
        val profile = cachedProfiles.find { it.id == profileId } ?: return
        if (profileBaseUrl(profile) != serverUrl) return
        val known = hours?.takeIf { it >= 0 }
        if (profile.idempotencyRetentionHours == known) return
        // A cancelled caller must not leave the in-memory list ahead of the stored one.
        withContext(NonCancellable) {
            cachedProfiles = cachedProfiles.map {
                if (it.id == profileId) it.copy(idempotencyRetentionHours = known) else it
            }
            persistProfiles()
            refreshProfiles()
        }
    }

    override fun isActiveProfileArchived(): Boolean = activeProfileSync()?.archived == true

    // --- internals ------------------------------------------------------------

    /**
     * Issue #4032: best-effort, with the profile being left still active. The
     * clearing guard keeps a 401 on these requests from starting a token refresh.
     */
    private suspend fun releaseActiveProfile() {
        if (cachedToken == null) return
        clearingSession.set(true)
        try {
            runCatching { sessionTeardown.beforeProfileSwitch() }
        } finally {
            clearingSession.set(false)
        }
    }

    private suspend fun persistProfiles() {
        prefsStorage.saveProfiles(
            ProfilesSnapshot(
                profiles = cachedProfiles,
                activeProfileId = cachedActiveProfileId,
                pendingWipe = pendingWipe,
                pendingQueueOwner = pendingQueueOwner
            )
        )
    }

    private fun refreshProfiles() {
        profilesState.value = cachedProfiles
        activeProfileState.value = activeProfileSync()
    }

    private fun activeProfileSync(): ServerProfile? =
        cachedProfiles.find { it.id == cachedActiveProfileId }

    /**
     * The origin a profile's requests are addressed to: the Remote URL, or the
     * sentinel host the profile-aware transport routes over the embedded Unix
     * socket for a [ServerProfileKind.Local] profile.
     */
    private fun profileBaseUrl(profile: ServerProfile?): String? = when (val kind = profile?.kind) {
        is ServerProfileKind.Remote -> kind.url
        ServerProfileKind.Local -> LOCAL_SERVER_SENTINEL_URL
        null -> null
    }

    private fun refreshState() {
        sessionState.value = SessionState(
            serverUrl = profileBaseUrl(activeProfileSync()),
            isLoggedIn = !cachedToken.isNullOrBlank(),
            isApiToken = isApiTokenToken(cachedToken)
        )
    }

    private fun isApiTokenToken(token: String?): Boolean =
        token?.startsWith(SessionState.API_TOKEN_PREFIX) == true

    private companion object {
        /** java.util.logging reaches logcat and keeps this class runnable on a plain JVM. */
        private val logger = Logger.getLogger("DefaultSessionManager")
    }
}
