package com.mycorrhizal.crm.data.session

import app.cash.turbine.test
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.HeldInteractions
import com.mycorrhizal.crm.domain.repository.HeldRows
import com.mycorrhizal.crm.domain.repository.OutboxOwnership
import com.mycorrhizal.crm.domain.repository.PendingInteraction
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.LeftBehind
import com.mycorrhizal.crm.network.LOCAL_SERVER_SENTINEL_URL
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultSessionManagerTest {

    /** Profile IDs are sequential so assertions are stable (no random UUIDs). */
    private class Ids {
        var next = 1
        fun new(): String = "profile-${next++}"
    }

    private fun manager(
        tokenStorage: FakeTokenStorage = FakeTokenStorage(),
        prefsStorage: SessionPrefsStorage = FakeSessionPrefsStorage(),
        cleaner: SessionDataCleaner = NoopSessionDataCleaner,
        teardown: SessionTeardown = NoopSessionTeardown,
        pending: PendingInteractionRepository? = null,
        ownership: OutboxOwnership? = null,
        drainer: OutboxDrainer = NoopOutboxDrainer,
        secrets: ProfileSecretStorage = NoopProfileSecretStorage,
        queueCleanup: QueueOwnerCleanup = NoopQueueOwnerCleanup,
        queueDrainer: QueueDrainer = NoopQueueDrainer
    ): DefaultSessionManager {
        val ids = Ids()
        return DefaultSessionManager(
            tokenStorage = tokenStorage,
            prefsStorage = prefsStorage,
            localDataCleaner = cleaner,
            sessionTeardown = teardown,
            pendingInteractions = pending,
            outboxOwnership = ownership,
            outboxDrainer = drainer,
            profileSecretStorage = secrets,
            queueCleanup = queueCleanup,
            queueDrainer = queueDrainer,
            newProfileId = ids::new
        )
    }

    private fun managerPair(): Pair<DefaultSessionManager, FakeTokenStorage> {
        val tokenStorage = FakeTokenStorage()
        return manager(tokenStorage = tokenStorage) to tokenStorage
    }

    @Test
    fun `clearing a deleted account's session does nothing once another profile is active`() =
        runTest {
            val (manager, tokens) = managerPair()
            manager.setSession("https://a.example", "jwt-a", SessionState())
            val deleted = manager.activeProfileId()
            val other = manager.addRemoteProfile("b", "https://b.example")
            manager.saveProfileToken(other.id, "jwt-b")
            manager.switchProfile(other.id)

            assertFalse(manager.clearDeletedAccountSession(deleted))

            assertEquals("jwt-b", manager.bearerToken())
            assertEquals("jwt-b", tokens.tokens[other.id])
        }

    @Test
    fun `clearing a deleted account's session signs it out without a teardown`() = runTest {
        var teardowns = 0
        val tokens = FakeTokenStorage()
        val manager = manager(tokenStorage = tokens, teardown = { teardowns++ })
        manager.setSession("https://a.example", "jwt-a", SessionState())

        assertTrue(manager.clearDeletedAccountSession(manager.activeProfileId()))

        assertNull(manager.bearerToken())
        assertTrue(tokens.tokens.isEmpty())
        assertEquals(0, teardowns)
    }

    @Test
    fun `bearerToken is empty before init`() {
        val (manager, _) = managerPair()
        assertNull(manager.bearerToken())
    }

    @Test
    fun `init hydrates the active profile token from storage`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        prefs.snapshot = ProfilesSnapshot(
            profiles = listOf(
                ServerProfile("p1", ServerProfileKind.Remote("https://a.example"), "a")
            ),
            activeProfileId = "p1"
        )
        tokenStorage.tokens["p1"] = "stored-jwt"
        val manager = manager(tokenStorage = tokenStorage, prefsStorage = prefs)
        manager.init()

        assertEquals("stored-jwt", manager.bearerToken())
        assertEquals("https://a.example", manager.baseUrl())
    }

    @Test
    fun `init migrates a legacy server_url plus jwt into one active Remote profile`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        prefs.serverUrl = "https://legacy.example.com"
        tokenStorage.legacy = "legacy-jwt"
        val manager = manager(tokenStorage = tokenStorage, prefsStorage = prefs)

        manager.init()

        // ADR 0028 Decision 1: an existing install becomes one Remote profile,
        // stays the active one, and keeps its token — no re-login.
        val profiles = manager.profiles()
        assertEquals(1, profiles.size)
        assertEquals(ServerProfileKind.Remote("https://legacy.example.com"), profiles.single().kind)
        assertEquals("legacy.example.com", profiles.single().label)
        assertEquals(profiles.single().id, manager.activeProfileId())
        assertEquals("legacy-jwt", manager.bearerToken())
        // The credential moved to the per-profile slot; the legacy slot is gone.
        assertNull(tokenStorage.legacy)
        assertEquals("legacy-jwt", tokenStorage.tokens[profiles.single().id])
    }

    @Test
    fun `init does not migrate a fresh install`() = runTest {
        val manager = manager()
        manager.init()

        assertTrue(manager.profiles().isEmpty())
        assertNull(manager.activeProfileId())
        assertNull(manager.bearerToken())
    }

    @Test
    fun `init moves the migrated profile's non-JWT secrets too`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        prefs.serverUrl = "https://legacy.example.com"
        tokenStorage.legacy = "legacy-jwt"
        val secrets = RecordingSecrets()
        val manager = manager(tokenStorage = tokenStorage, prefsStorage = prefs, secrets = secrets)

        manager.init()

        assertEquals(listOf(manager.activeProfileId()), secrets.migrated)
    }

    @Test
    fun `setSession persists token and flips isLoggedIn`() = runTest {
        val (manager, tokenStorage) = managerPair()
        manager.init()
        manager.setServerUrl("https://crm.example.com")
        manager.setSession(
            serverUrl = "https://crm.example.com",
            token = "jwt-1",
            state = SessionState(userId = 7, username = "alice")
        )

        assertEquals("jwt-1", manager.bearerToken())
        assertEquals("jwt-1", tokenStorage.tokens.values.single())
        assertEquals("https://crm.example.com", manager.baseUrl())
        val state = manager.observeSession().first()
        assertTrue(state.isLoggedIn)
        assertEquals(7, state.userId)
    }

    @Test
    fun `setSession anchors a profile when the login screen skipped setServerUrl`() = runTest {
        val (manager, tokenStorage) = managerPair()
        manager.init()

        manager.setSession("https://direct.example.com", "jwt-x", SessionState(userId = 1))

        assertEquals(1, manager.profiles().size)
        assertEquals("https://direct.example.com", manager.baseUrl())
        assertEquals("jwt-x", tokenStorage.tokens.values.single())
    }

    @Test
    fun `clearSession removes the token and profile but keeps the server url`() = runTest {
        val (manager, tokenStorage) = managerPair()
        manager.setSession(
            serverUrl = "https://crm.example.com",
            token = "jwt-1",
            state = SessionState(userId = 7, username = "alice")
        )
        manager.clearSession()

        assertNull(manager.bearerToken())
        assertTrue(tokenStorage.tokens.isEmpty())
        // Issue #723 / ADR 0028: the profile is non-credential device config —
        // logout keeps it so the login screen can pre-fill it.
        assertEquals("https://crm.example.com", manager.serverUrl())
        assertEquals("https://crm.example.com", manager.baseUrl())
        val state = manager.observeSession().first()
        assertFalse(state.isLoggedIn)
        assertEquals("https://crm.example.com", state.serverUrl)
    }

    @Test
    fun `clearing the login field after logout does not erase the remembered server (3148)`() =
        runTest {
            val (manager, _) = managerPair()
            manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
            manager.clearSession()

            // The login screen persists every keystroke; emptying the field is one.
            manager.setServerUrl("")

            assertEquals("https://crm.example.com", manager.serverUrl())
            assertEquals(1, manager.profiles().size)
        }

    @Test
    fun `a blank URL with no profile does not create one (3148)`() = runTest {
        val (manager, _) = managerPair()
        manager.setServerUrl("   ")
        assertTrue(manager.profiles().isEmpty())
    }

    @Test
    fun `clearSession keepServerUrl=false removes the active profile and its secrets`() = runTest {
        val (manager, tokenStorage) = managerPair()
        val secrets = RecordingSecrets()
        val managerWithSecrets = manager(tokenStorage = tokenStorage, secrets = secrets)
        managerWithSecrets.setSession(
            serverUrl = "https://crm.example.com",
            token = "jwt-1",
            state = SessionState(userId = 7, username = "alice")
        )
        val profileId = managerWithSecrets.activeProfileId()!!

        managerWithSecrets.clearSession(keepServerUrl = false)

        assertNull(managerWithSecrets.bearerToken())
        assertTrue(managerWithSecrets.profiles().isEmpty())
        assertNull(managerWithSecrets.serverUrl())
        assertEquals(listOf(profileId), secrets.cleared)
        assertEquals(SessionState(), managerWithSecrets.observeSession().first())
        // sanity: the plain manager variable is unused but keeps the helper honest
        assertTrue(manager.profiles().isEmpty())
    }

    @Test
    fun `forgetting the server promotes the remaining profile and loads its token`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val manager = manager(tokenStorage = tokenStorage)
        manager.init()
        manager.setServerUrl("https://one.example.com")
        manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))
        val two = manager.addRemoteProfile("Two", "https://two.example.com").id
        tokenStorage.tokens[two] = "jwt-two"

        manager.clearSession(keepServerUrl = false)

        assertEquals(two, manager.activeProfileId())
        assertEquals("jwt-two", manager.bearerToken())
        val state = manager.observeSession().first()
        assertTrue(state.isLoggedIn)
        assertEquals("https://two.example.com", state.serverUrl)
    }

    @Test
    fun `forgetting the server leaves a token-less remaining profile logged out`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val manager = manager(tokenStorage = tokenStorage)
        manager.init()
        manager.setServerUrl("https://one.example.com")
        manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))
        val two = manager.addRemoteProfile("Two", "https://two.example.com").id

        manager.clearSession(keepServerUrl = false)

        assertEquals(two, manager.activeProfileId())
        assertNull(manager.bearerToken())
        assertFalse(manager.observeSession().first().isLoggedIn)
    }

    @Test
    fun `clearSession keeps the server url across a process restart`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val prefsStorage = FakeSessionPrefsStorage()
        val first = manager(tokenStorage = tokenStorage, prefsStorage = prefsStorage)
        first.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        first.clearSession()

        // A fresh manager (new process) hydrates the retained profile — logout
        // must not force the user to re-type it after an app relaunch.
        val restarted = manager(tokenStorage = tokenStorage, prefsStorage = prefsStorage)
        restarted.init()
        assertEquals("https://crm.example.com", restarted.serverUrl())
        assertNull(restarted.bearerToken())
    }

    @Test
    fun `clearSession wipes cached user data through the session data cleaner`() = runTest {
        val cleaner = RecordingSessionDataCleaner()
        val manager = manager(cleaner = cleaner)
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        manager.clearSession()

        assertEquals(1, cleaner.clearCount)
    }

    @Test
    fun `clearSession does not require a session data cleaner`() = runTest {
        val manager = manager()
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        manager.clearSession()

        assertNull(manager.bearerToken())
    }

    private class RecordingSessionDataCleaner : SessionDataCleaner {
        var clearCount = 0
        override suspend fun clear() {
            clearCount++
        }

        override suspend fun clearKeepingOutbox() {
            clearCount++
        }
        override suspend fun clearKeepingQueue() {
            clearCount++
        }
    }

    private class RecordingSecrets : ProfileSecretStorage {
        val migrated = mutableListOf<String>()
        val cleared = mutableListOf<String>()
        override suspend fun migrateLegacy(profileId: String) {
            migrated += profileId
        }

        override suspend fun clear(profileId: String) {
            cleared += profileId
        }
    }

    // Issue #957 (finding #1): the FCM-deregistration bug was that
    // clearSession() dropped the bearer BEFORE the reactive listener that
    // deregisters the device ever ran, so the request went out unauthenticated
    // and 401ed. These pin the fix: SessionTeardown.beforeClear must see the
    // still-valid session, must run exactly once per real clear, must not run
    // again for a redundant/already-logged-out clear (no request to make), and
    // a teardown failure must never block the local clear itself.

    @Test
    fun `clearSession runs the teardown step while the session is still authenticated`() = runTest {
        var tokenSeenDuringTeardown: String? = null
        lateinit var manager: DefaultSessionManager
        manager = manager(
            teardown = SessionTeardown { tokenSeenDuringTeardown = manager.bearerToken() }
        )
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        manager.clearSession()

        assertEquals("jwt-1", tokenSeenDuringTeardown)
        assertNull("the token must still be dropped after teardown runs", manager.bearerToken())
    }

    @Test
    fun `a teardown failure does not block the local clear`() = runTest {
        val manager = manager(teardown = SessionTeardown { error("network unreachable") })
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        manager.clearSession()

        assertNull(
            "the local clear must still happen despite the teardown throwing",
            manager.bearerToken()
        )
        assertFalse(manager.observeSession().first().isLoggedIn)
    }

    @Test
    fun `clearSession on an already-logged-out session makes no teardown call`() = runTest {
        var calls = 0
        val manager = manager(teardown = SessionTeardown { calls++ })

        manager.clearSession()

        assertEquals("no active session means nothing to tear down", 0, calls)
    }

    @Test
    fun `a redundant clearSession call after a real one makes no second teardown call`() = runTest {
        var calls = 0
        val manager = manager(teardown = SessionTeardown { calls++ })
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        manager.clearSession()
        manager.clearSession()

        assertEquals(1, calls)
    }

    /** Writes like the real DataStore: a cancelled caller cannot complete them. */
    private class CancellablePrefsStorage(
        private val delegate: FakeSessionPrefsStorage = FakeSessionPrefsStorage()
    ) : SessionPrefsStorage by delegate {
        override suspend fun saveProfiles(snapshot: ProfilesSnapshot) {
            yield()
            delegate.saveProfiles(snapshot)
        }
    }

    @Test
    fun `a sign-out whose caller is cancelled mid-teardown still completes`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var serverSignedOut = false
        val teardown = object : SessionTeardown {
            override suspend fun beforeClear() {
                gate.await()
                serverSignedOut = true
            }
        }
        val tokenStorage = FakeTokenStorage()
        val manager = manager(
            tokenStorage = tokenStorage,
            prefsStorage = CancellablePrefsStorage(),
            teardown = teardown
        )
        manager.init()
        manager.setSession("https://crm.example", "jwt-1", SessionState(userId = 7))

        val caller = launch { manager.clearSession() }
        advanceUntilIdle()
        caller.cancel()
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue("the server-side teardown ran to its end", serverSignedOut)
        assertNull(manager.bearerToken())
        assertNull(tokenStorage.tokens[manager.activeProfileId()])
        assertFalse(manager.observeSession().first().isLoggedIn)
        assertFalse(manager.isClearingSession())
    }

    @Test
    fun `a sign-out cancelled while waiting for another transition still happens`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val teardown = object : SessionTeardown {
            override suspend fun beforeClear() = gate.await()
        }
        val manager = manager(prefsStorage = CancellablePrefsStorage(), teardown = teardown)
        manager.init()
        manager.setSession("https://crm.example", "jwt-1", SessionState(userId = 7))

        val first = launch { manager.clearSession(retainOutbox = true) }
        advanceUntilIdle()
        val waiting = launch { manager.clearSession(keepServerUrl = false) }
        advanceUntilIdle()
        waiting.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(first.isCompleted)
        assertTrue("the waiting call still ran", manager.profiles().isEmpty())
    }

    @Test
    fun `isClearingSession is true only for the duration of the teardown call`() = runTest {
        lateinit var manager: DefaultSessionManager
        var duringTeardown = false
        manager = manager(
            teardown = SessionTeardown { duringTeardown = manager.isClearingSession() }
        )
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        assertFalse("not clearing before logout", manager.isClearingSession())

        manager.clearSession()

        assertTrue("the flag must have been up while teardown ran", duringTeardown)
        assertFalse(
            "the flag must drop back down once clearSession returns",
            manager.isClearingSession()
        )
    }

    @Test
    fun `setServerUrl creates the first profile`() = runTest {
        val (manager, _) = managerPair()
        manager.setServerUrl("https://beta.example.com")

        assertEquals("https://beta.example.com", manager.baseUrl())
        assertEquals("https://beta.example.com", manager.serverUrl())
        assertEquals(1, manager.profiles().size)
        assertEquals("beta.example.com", manager.profiles().single().label)
    }

    @Test
    fun `setServerUrl re-points the active profile in place without duplicating it`() = runTest {
        val (manager, _) = managerPair()
        manager.setServerUrl("https://one.example.com")
        val originalId = manager.profiles().single().id

        manager.setServerUrl("https://two.example.com")

        assertEquals(1, manager.profiles().size)
        assertEquals(originalId, manager.profiles().single().id)
        assertEquals("https://two.example.com", manager.baseUrl())
    }

    @Test
    fun `setProfileIfCurrent merges profile without clearing login`() = runTest {
        val (manager, _) = managerPair()
        manager.setSession("https://crm.example.com", "jwt", SessionState(username = "alice"))
        manager.setProfileIfCurrent(
            ProfileUpdate(isAdmin = true, language = "de"),
            manager.sessionGeneration()
        )

        val state = manager.observeSession().first()
        assertTrue(state.isLoggedIn)
        assertTrue(state.isAdmin)
        assertEquals("de", state.language)
        assertEquals("alice", state.username)
    }

    // Issue #1767: AuthRepositoryImpl.updateLanguage / updateDateFormat /
    // getEnabledContactFields send a partial update; none may clear isAdmin
    // (or any other field they do not name).
    private suspend fun adminManager(): DefaultSessionManager {
        val (manager, _) = managerPair()
        manager.setSession("https://crm.example.com", "jwt", SessionState(language = "en"))
        manager.setProfileIfCurrent(
            ProfileUpdate(
                userId = 7,
                username = "alice",
                isAdmin = true,
                language = "en",
                dateFormat = "DMY",
                enabledContactFields = listOf("email")
            ),
            manager.sessionGeneration()
        )
        manager.setSelfContactIfCurrent("uid-me", manager.sessionGeneration())
        return manager
    }

    @Test
    fun `a language-only setProfileIfCurrent keeps isAdmin and every other field`() = runTest {
        val manager = adminManager()
        manager.setProfileIfCurrent(ProfileUpdate(language = "de"), manager.sessionGeneration())

        val state = manager.observeSession().first()
        assertTrue(state.isAdmin)
        assertEquals("de", state.language)
        assertEquals(7, state.userId)
        assertEquals("alice", state.username)
        assertEquals("DMY", state.dateFormat)
        assertEquals(listOf("email"), state.enabledContactFields)
        assertEquals("uid-me", state.selfContactVCardUid)
        assertTrue(state.isLoggedIn)
        assertEquals("https://crm.example.com", state.serverUrl)
    }

    @Test
    fun `a date-format-only setProfileIfCurrent keeps isAdmin`() = runTest {
        val manager = adminManager()
        manager.setProfileIfCurrent(ProfileUpdate(dateFormat = "MDY"), manager.sessionGeneration())

        val state = manager.observeSession().first()
        assertTrue(state.isAdmin)
        assertEquals("MDY", state.dateFormat)
        assertEquals("en", state.language)
    }

    // Issue #4442.
    @Test
    fun `a time-format-only setProfileIfCurrent keeps the rest, and any other update keeps it`() =
        runTest {
            val manager = adminManager()
            manager.setProfileIfCurrent(
                ProfileUpdate(timeFormat = "12h"),
                manager.sessionGeneration()
            )
            manager.setProfileIfCurrent(ProfileUpdate(language = "de"), manager.sessionGeneration())

            val state = manager.observeSession().first()
            assertEquals("12h", state.timeFormat)
            assertEquals("de", state.language)
            assertEquals("DMY", state.dateFormat)
            assertTrue(state.isAdmin)
        }

    @Test
    fun `an enabled-fields-only setProfileIfCurrent keeps isAdmin`() = runTest {
        val manager = adminManager()
        manager.setProfileIfCurrent(
            ProfileUpdate(enabledContactFields = listOf("phone")),
            manager.sessionGeneration()
        )

        val state = manager.observeSession().first()
        assertTrue(state.isAdmin)
        assertEquals(listOf("phone"), state.enabledContactFields)
    }

    @Test
    fun `an explicit isAdmin false still demotes`() = runTest {
        val manager = adminManager()
        manager.setProfileIfCurrent(ProfileUpdate(isAdmin = false), manager.sessionGeneration())

        assertFalse(manager.observeSession().first().isAdmin)
    }

    @Test
    fun `a non-admin stays non-admin across a partial update`() = runTest {
        val (manager, _) = managerPair()
        manager.setSession("https://crm.example.com", "jwt", SessionState())
        manager.setProfileIfCurrent(
            ProfileUpdate(username = "bob", isAdmin = false),
            manager.sessionGeneration()
        )
        manager.setProfileIfCurrent(ProfileUpdate(language = "fr"), manager.sessionGeneration())

        assertFalse(manager.observeSession().first().isAdmin)
    }

    // Issue #1769: the Auth screens call setServerUrl on every keystroke.
    @Test
    fun `typing a url one character at a time leaves a label derived from the final url`() =
        runTest {
            val (manager, _) = managerPair()
            val typed = "https://crm.example.com"
            for (i in 1..typed.length) manager.setServerUrl(typed.take(i))

            val profile = manager.profiles().single()
            assertEquals(typed, profile.remoteUrl)
            assertEquals("crm.example.com", profile.label)
        }

    @Test
    fun `a renamed profile keeps its label when its url is edited`() = runTest {
        val (manager, _) = managerPair()
        manager.setServerUrl("https://crm.example.com")
        val id = manager.profiles().single().id
        manager.renameProfile(id, "Work")

        manager.setServerUrl("https://crm.example.org")

        val profile = manager.profiles().single()
        assertEquals("https://crm.example.org", profile.remoteUrl)
        assertEquals("Work", profile.label)
    }

    // T90 / issue #831: setSelfContactIfCurrent always overwrites (unlike
    // setProfileIfCurrent's null-keeps-current merge), because clearing the pointer
    // to null IS a legitimate target state here.
    @Test
    fun `setSelfContactIfCurrent overwrites the pointer, including clearing it to null`() =
        runTest {
            val (manager, _) = managerPair()
            manager.setSession(
                "https://crm.example.com",
                "jwt",
                SessionState(selfContactVCardUid = "uid-1")
            )

            manager.setSelfContactIfCurrent("uid-2", manager.sessionGeneration())
            assertEquals("uid-2", manager.observeSession().first().selfContactVCardUid)

            manager.setSelfContactIfCurrent(null, manager.sessionGeneration())
            assertNull(manager.observeSession().first().selfContactVCardUid)
        }

    // Issue #814: a token_version bump (2FA confirm/disable) re-issues the
    // session as a fresh bearer token. setTokenIfCurrent swaps it in place — the
    // session stays logged in and the server URL/profile are untouched.
    @Test
    fun `setTokenIfCurrent replaces the token in place without disturbing the session`() = runTest {
        val (manager, tokenStorage) = managerPair()
        manager.setSession(
            serverUrl = "https://crm.example.com",
            token = "old-jwt",
            state = SessionState(userId = 7, username = "alice")
        )

        assertTrue(manager.setTokenIfCurrent("reissued-jwt", manager.sessionGeneration()))

        assertEquals("reissued-jwt", manager.bearerToken())
        assertEquals("reissued-jwt", tokenStorage.tokens.values.single())
        assertEquals("https://crm.example.com", manager.baseUrl())
        val state = manager.observeSession().first()
        assertTrue(state.isLoggedIn)
        assertEquals(7, state.userId)
        assertEquals("alice", state.username)
    }

    // Issue #2051: a refresh that started before logout must not persist its
    // fresh token into the ended session.
    @Test
    fun `a token write from an ended session generation is rejected`() = runTest {
        val (manager, tokenStorage) = managerPair()
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        val generation = manager.sessionGeneration()

        manager.clearSession()

        assertFalse(
            "a refresh from before logout must be discarded",
            manager.setTokenIfCurrent("resurrected-jwt", generation)
        )
        assertNull(manager.bearerToken())
        assertTrue("nothing may be persisted after logout", tokenStorage.tokens.isEmpty())
        assertFalse(manager.observeSession().first().isLoggedIn)
    }

    // Issue #2051: logging back in advances the epoch too, so a refresh from
    // the previous session cannot overwrite the fresh login token.
    @Test
    fun `a token write from before a subsequent login is rejected`() = runTest {
        val (manager, tokenStorage) = managerPair()
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        val generation = manager.sessionGeneration()
        manager.clearSession()
        manager.setSession("https://crm.example.com", "jwt-2", SessionState(userId = 7))

        assertFalse(manager.setTokenIfCurrent("stale-jwt", generation))
        assertEquals("jwt-2", manager.bearerToken())
        assertEquals("jwt-2", tokenStorage.tokens.values.single())
    }

    // Issue #2050/#2051: a refresh that started for the previous profile must
    // not overwrite the token of the profile that became active meanwhile.
    @Test
    fun `a token write from before a profile switch is rejected`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val manager = manager(tokenStorage = tokenStorage)
        manager.init()
        manager.setServerUrl("https://one.example.com")
        manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))
        val generation = manager.sessionGeneration()
        val two = manager.addRemoteProfile("Two", "https://two.example.com").id
        tokenStorage.tokens[two] = "jwt-two"

        manager.switchProfile(two)

        assertFalse(manager.setTokenIfCurrent("jwt-one-refreshed", generation))
        assertEquals("jwt-two", manager.bearerToken())
        assertEquals("jwt-two", tokenStorage.tokens[two])
        assertEquals("https://two.example.com", manager.baseUrl())
    }

    // The direct re-issue path (2FA / passkey token_version bump) has the same
    // durable not-logged-in guard: a response that lands after logout must not
    // resurrect the session.
    @Test
    fun `setTokenIfCurrent after logout is ignored`() = runTest {
        val (manager, tokenStorage) = managerPair()
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        manager.clearSession()

        assertFalse(
            manager.setTokenIfCurrent("resurrected-jwt", manager.sessionGeneration())
        )

        assertNull(manager.bearerToken())
        assertTrue("nothing may be persisted after logout", tokenStorage.tokens.isEmpty())
        assertFalse(manager.observeSession().first().isLoggedIn)
    }

    // Issue #4172: profile writes are bound to the session that started the request.
    @Test
    fun `profile and self-contact writes from an ended generation are refused`() = runTest {
        val (manager, _) = managerPair()
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        val generation = manager.sessionGeneration()
        manager.setSession(
            "https://crm.example.com",
            "jwt-2",
            SessionState(userId = 8, language = "fr", selfContactVCardUid = "uid-b")
        )
        val before = manager.observeSession().first()

        assertFalse(manager.setProfileIfCurrent(ProfileUpdate(userId = 7), generation))
        assertFalse(manager.setSelfContactIfCurrent("uid-a", generation))

        assertEquals(before, manager.observeSession().first())
        assertEquals(8, manager.activeProfile()?.lastUserId)
    }

    @Test
    fun `profile and self-contact writes after logout are refused`() = runTest {
        val (manager, _) = managerPair()
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        manager.clearSession()

        val generation = manager.sessionGeneration()
        assertFalse(manager.setProfileIfCurrent(ProfileUpdate(userId = 7), generation))
        assertFalse(manager.setSelfContactIfCurrent("uid-a", generation))

        assertNull(manager.observeSession().first().userId)
        assertNull(manager.observeSession().first().selfContactVCardUid)
        assertNull(manager.activeProfile()?.lastUserId)
    }

    // Issue #4171: an expiry clears only the session and bearer it was raised for.
    @Test
    fun `clearSessionIfCurrent requires both the generation and the bearer`() = runTest {
        val (manager, _) = managerPair()
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        val generation = manager.sessionGeneration()

        assertFalse(manager.clearSessionIfCurrent(generation - 1, "jwt-1", retainOutbox = true))
        assertFalse(manager.clearSessionIfCurrent(generation, "jwt-0", retainOutbox = true))
        assertEquals("jwt-1", manager.bearerToken())

        assertTrue(manager.clearSessionIfCurrent(generation, "jwt-1", retainOutbox = true))
        assertNull(manager.bearerToken())
        assertFalse(manager.observeSession().first().isLoggedIn)
    }

    // Issue #4283: a sign-in's late profile answer may only write its own session.
    @Test
    fun `setSessionIfCurrent requires both the generation and the bearer`() = runTest {
        val (manager, tokens) = managerPair()
        val url = "https://crm.example.com"
        manager.setSession(url, "jwt-1", SessionState())
        val generation = manager.sessionGeneration()
        val profile = SessionState(userId = 7, username = "alice")

        assertFalse(manager.setSessionIfCurrent(generation - 1, "jwt-1", url, profile))
        assertFalse(manager.setSessionIfCurrent(generation, "jwt-0", url, profile))
        assertEquals("jwt-1", manager.bearerToken())
        assertNull(manager.observeSession().first().username)

        assertTrue(manager.setSessionIfCurrent(generation, "jwt-1", url, profile))
        assertEquals("jwt-1", tokens.tokens[manager.activeProfileId()])
        assertEquals("alice", manager.observeSession().first().username)
        assertEquals(7, manager.observeSession().first().userId)
    }

    @Test
    fun `a local re-mint from an ended session generation is rejected`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val manager = manager(tokenStorage = tokenStorage)
        manager.activateLocalProfile("old-token")
        val generation = manager.sessionGeneration()

        manager.clearSession()

        assertNull(manager.activateLocalProfileIfCurrent("fresh-token", generation))
        assertNull(manager.bearerToken())
        assertTrue("nothing may be persisted after logout", tokenStorage.tokens.isEmpty())
        assertFalse(manager.observeSession().first().isLoggedIn)
    }

    // M5 §5: a cold-start OIDC deep link must await hydration before reading
    // the server URL / writing the session — otherwise it races the async
    // startup init() (review-pass fix).
    @Test
    fun `awaitHydrated suspends until init completes`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        prefs.snapshot = ProfilesSnapshot(
            profiles = listOf(
                ServerProfile("p1", ServerProfileKind.Remote("https://a.example"), "a")
            ),
            activeProfileId = "p1"
        )
        tokenStorage.tokens["p1"] = "stored-jwt"
        val manager = manager(tokenStorage = tokenStorage, prefsStorage = prefs)

        var hydrated = false
        async {
            manager.awaitHydrated()
            hydrated = true
        }

        advanceUntilIdle()
        assertFalse(hydrated)

        manager.init()
        advanceUntilIdle()

        assertTrue(hydrated)
        assertEquals("stored-jwt", manager.bearerToken())
    }

    // Issue #678: the session state machine must walk the full lifecycle —
    // logged-out → authenticated → (401) → logged-out → re-authenticated —
    // emitting the right SessionState at every step.
    @Test
    fun `session walks the full lifecycle state machine`() = runTest {
        val (manager, _) = managerPair()

        manager.observeSession().test {
            assertEquals(SessionState(), awaitItem())

            manager.setSession(
                serverUrl = "https://crm.example.com",
                token = "jwt-1",
                state = SessionState(userId = 7, username = "alice")
            )
            val authenticated = awaitItem()
            assertTrue(authenticated.isLoggedIn)
            assertEquals(7, authenticated.userId)
            assertEquals("alice", authenticated.username)

            manager.clearSession()
            val loggedOut = awaitItem()
            assertFalse(loggedOut.isLoggedIn)
            assertNull(loggedOut.userId)
            assertFalse("no stale username survives logout", loggedOut.username != null)
            assertEquals("https://crm.example.com", loggedOut.serverUrl)

            manager.setSession(
                serverUrl = "https://crm.example.com",
                token = "jwt-2",
                state = SessionState(userId = 7, username = "alice")
            )
            val reAuthenticated = awaitItem()
            assertTrue(reAuthenticated.isLoggedIn)
            assertEquals("jwt-2", manager.bearerToken())
            assertEquals("alice", reAuthenticated.username)
        }
    }

    // Issue #678: process-death restore — a fresh manager instance (a new
    // process) must hydrate the persisted token and surface the same
    // logged-in state the old instance held.
    @Test
    fun `a fresh instance restores the session after process death`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val prefsStorage = FakeSessionPrefsStorage()
        val first = manager(tokenStorage = tokenStorage, prefsStorage = prefsStorage)
        first.setSession(
            serverUrl = "https://crm.example.com",
            token = "jwt-1",
            state = SessionState(userId = 7, username = "alice")
        )

        val restarted = manager(tokenStorage = tokenStorage, prefsStorage = prefsStorage)
        restarted.init()

        assertEquals("jwt-1", restarted.bearerToken())
        assertEquals("https://crm.example.com", restarted.baseUrl())
        val state = restarted.observeSession().first()
        assertTrue(state.isLoggedIn)
    }

    @Test
    fun `a restored API-token session keeps its API-token marker`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val prefsStorage = FakeSessionPrefsStorage()
        val first = manager(tokenStorage = tokenStorage, prefsStorage = prefsStorage)
        first.setSession(
            serverUrl = "https://crm.example.com",
            token = "mycorrhizal_" + "abc123",
            state = SessionState(userId = 3, username = "bot")
        )
        assertTrue(first.observeSession().first().isApiToken)

        val restarted = manager(tokenStorage = tokenStorage, prefsStorage = prefsStorage)
        restarted.init()

        val state = restarted.observeSession().first()
        assertTrue(state.isLoggedIn)
        assertTrue(state.isApiToken)
    }

    @Test
    fun `an interactive JWT session is not marked as an API-token session`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val manager = manager(tokenStorage = tokenStorage)
        manager.setSession(
            serverUrl = "https://crm.example.com",
            token = "eyJhbGciOiJIUzI1NiJ9.payload.signature",
            state = SessionState(userId = 7, username = "alice")
        )

        assertFalse(manager.observeSession().first().isApiToken)
    }

    // --- ADR 0028 Decision 1: profiles, switching, isolation ------------------

    @Test
    fun `per-profile tokens are isolated across a switch`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        val manager = manager(tokenStorage = tokenStorage, prefsStorage = prefs)
        manager.init()

        manager.setServerUrl("https://one.example.com")
        val one = manager.activeProfileId()!!
        manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))

        val two = manager.addRemoteProfile("Two", "https://two.example.com").id
        assertEquals(SwitchProfileResult.Switched, manager.switchProfile(two))
        // The new profile has no credential yet: the app lands logged out.
        assertNull(manager.bearerToken())
        assertEquals("https://two.example.com", manager.baseUrl())
        manager.setSession("https://two.example.com", "jwt-two", SessionState(userId = 2))

        assertEquals("jwt-two", tokenStorage.tokens[two])
        assertEquals("jwt-one", tokenStorage.tokens[one])
        assertEquals("jwt-two", manager.bearerToken())

        // Switch back: profile one's token is still its own.
        assertEquals(SwitchProfileResult.Switched, manager.switchProfile(one))
        assertEquals("jwt-one", manager.bearerToken())
        assertEquals("https://one.example.com", manager.baseUrl())
    }

    @Test
    fun `switchProfile clears the Room mirror through the data cleaner`() = runTest {
        val cleaner = RecordingSessionDataCleaner()
        val manager = manager(cleaner = cleaner)
        manager.init()
        manager.setServerUrl("https://one.example.com")
        val one = manager.activeProfileId()!!
        val two = manager.addRemoteProfile("Two", "https://two.example.com").id

        assertEquals(SwitchProfileResult.Switched, manager.switchProfile(two))
        assertEquals(
            "switching must wipe the previous profile's cached mirror",
            1,
            cleaner.clearCount
        )

        manager.switchProfile(one)
        assertEquals(2, cleaner.clearCount)
    }

    @Test
    fun `switchProfile is a no-op for the already-active profile`() = runTest {
        val cleaner = RecordingSessionDataCleaner()
        val manager = manager(cleaner = cleaner)
        manager.init()
        manager.setServerUrl("https://one.example.com")
        val one = manager.activeProfileId()!!

        assertEquals(SwitchProfileResult.Switched, manager.switchProfile(one))
        assertEquals("no switch happened, so no cache wipe", 0, cleaner.clearCount)
    }

    @Test
    fun `switchProfile requires confirmation when the outbox is non-empty`() = runTest {
        val pending = FakePendingInteractions(unsyncedCount = 3)
        val cleaner = RecordingSessionDataCleaner()
        val manager = manager(cleaner = cleaner, pending = pending)
        manager.init()
        manager.setServerUrl("https://one.example.com")
        val one = manager.activeProfileId()!!
        val two = manager.addRemoteProfile("Two", "https://two.example.com").id

        // A no-op drainer cannot empty the outbox, so the confirmation is raised
        // and — crucially — nothing is switched or wiped yet.
        val result = manager.switchProfile(two)
        assertEquals(
            SwitchProfileResult.NeedsConfirmation(DataAtRisk(0, 3, 0, sendable = 3)),
            result
        )
        assertEquals(one, manager.activeProfileId())
        assertEquals(0, cleaner.clearCount)

        // Confirming the discard proceeds.
        assertEquals(
            SwitchProfileResult.Switched,
            manager.switchProfile(two, discardPending = true)
        )
        assertEquals(two, manager.activeProfileId())
        assertEquals(1, cleaner.clearCount)
    }

    @Test
    fun `switchProfile drains the outbox first when a drainer clears it`() = runTest {
        val pending = FakePendingInteractions(unsyncedCount = 2)
        val manager = manager(
            pending = pending,
            drainer = OutboxDrainer {
                pending.unsyncedCount = 0
                true
            }
        )
        manager.init()
        manager.setServerUrl("https://one.example.com")
        val two = manager.addRemoteProfile("Two", "https://two.example.com").id

        // The drain succeeded, so no confirmation is needed.
        assertEquals(SwitchProfileResult.Switched, manager.switchProfile(two))
        assertEquals(two, manager.activeProfileId())
    }

    @Test
    fun `removeProfile drops a non-active profile's credentials without a teardown`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val secrets = RecordingSecrets()
        var teardownCalls = 0
        val manager = manager(
            tokenStorage = tokenStorage,
            secrets = secrets,
            teardown = SessionTeardown { teardownCalls++ }
        )
        manager.init()
        manager.setServerUrl("https://one.example.com")
        val one = manager.activeProfileId()!!
        val two = manager.addRemoteProfile("Two", "https://two.example.com").id
        tokenStorage.tokens[two] = "jwt-two"

        manager.removeProfile(two)

        assertEquals(listOf(two), secrets.cleared)
        assertNull(tokenStorage.tokens[two])
        assertEquals(one, manager.activeProfileId())
        assertEquals("a non-active profile has no bearer to revoke with", 0, teardownCalls)
    }

    @Test
    fun `removeProfile revokes the active profile session through teardown`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val secrets = RecordingSecrets()
        var tokenSeenDuringTeardown: String? = null
        val manager = manager(
            tokenStorage = tokenStorage,
            secrets = secrets,
            teardown = SessionTeardown { tokenSeenDuringTeardown = managerHolder!!.bearerToken() }
        )
        managerHolder = manager
        manager.init()
        manager.setServerUrl("https://one.example.com")
        val one = manager.activeProfileId()!!
        manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))

        manager.removeProfile(one)

        assertEquals("jwt-one", tokenSeenDuringTeardown)
        assertEquals(listOf(one), secrets.cleared)
        assertTrue(manager.profiles().isEmpty())
        assertNull(manager.bearerToken())
    }

    @Test
    fun `a removal whose caller is cancelled mid-teardown still completes`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var serverSignedOut = false
        val teardown = object : SessionTeardown {
            override suspend fun beforeClear() {
                gate.await()
                serverSignedOut = true
            }
        }
        val tokenStorage = FakeTokenStorage()
        val secrets = RecordingSecrets()
        val prefs = FakeSessionPrefsStorage()
        val manager = manager(
            tokenStorage = tokenStorage,
            prefsStorage = CancellablePrefsStorage(prefs),
            teardown = teardown,
            secrets = secrets
        )
        manager.init()
        manager.setSession("https://crm.example", "jwt-1", SessionState(userId = 7))
        val removed = manager.activeProfileId()!!

        val caller = launch { manager.removeProfile(removed) }
        advanceUntilIdle()
        caller.cancel()
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue("the server-side teardown ran to its end", serverSignedOut)
        assertTrue(manager.profiles().isEmpty())
        assertTrue("the removal was persisted", prefs.snapshot.profiles.isEmpty())
        assertNull(manager.bearerToken())
        assertTrue(tokenStorage.tokens.isEmpty())
        assertEquals(listOf(removed), secrets.cleared)
        assertFalse(manager.observeSession().first().isLoggedIn)
        assertFalse(manager.isClearingSession())
    }

    @Test
    fun `a removal cancelled while waiting for another transition still happens`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val teardown = object : SessionTeardown {
            override suspend fun beforeClear() = gate.await()
        }
        val manager = manager(prefsStorage = CancellablePrefsStorage(), teardown = teardown)
        manager.init()
        manager.setSession("https://crm.example", "jwt-1", SessionState(userId = 7))
        val other = manager.addRemoteProfile("Two", "https://two.example.com").id

        val signOut = launch { manager.clearSession() }
        advanceUntilIdle()
        val waiting = launch { manager.removeProfile(other) }
        advanceUntilIdle()
        waiting.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(signOut.isCompleted)
        assertTrue(manager.profiles().none { it.id == other })
    }

    @Test
    fun `removing the active profile loads the next profile's token so it is usable without restart`() =
        runTest {
            val tokenStorage = FakeTokenStorage()
            val manager = manager(tokenStorage = tokenStorage)
            manager.init()
            manager.setServerUrl("https://one.example.com")
            val one = manager.activeProfileId()!!
            manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))
            val two = manager.addRemoteProfile("Two", "https://two.example.com").id
            tokenStorage.tokens[two] = "jwt-two"

            manager.removeProfile(one)

            assertEquals(two, manager.activeProfileId())
            assertEquals("jwt-two", manager.bearerToken())
            assertTrue(manager.observeSession().first().isLoggedIn)
            // The already-active early return in switchProfile must now be correct.
            assertEquals(SwitchProfileResult.Switched, manager.switchProfile(two))
            assertEquals("jwt-two", manager.bearerToken())
        }

    @Test
    fun `a flush holding the transition gate blocks a profile switch until it finishes`() =
        runTest {
            val gate = SessionTransitionGate()
            val cleared = mutableListOf<String>()
            val tokenStorage = FakeTokenStorage()
            val manager = DefaultSessionManager(
                tokenStorage = tokenStorage,
                prefsStorage = FakeSessionPrefsStorage(),
                localDataCleaner = object : SessionDataCleaner {
                    override suspend fun clear() {
                        cleared += "clear"
                    }

                    override suspend fun clearKeepingOutbox() {
                        cleared += "clear"
                    }
                    override suspend fun clearKeepingQueue() {
                        cleared += "clear"
                    }
                },
                transitionGate = gate
            )
            manager.init()
            manager.setServerUrl("https://one.example.com")
            manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))
            val two = manager.addRemoteProfile("Two", "https://two.example.com").id
            tokenStorage.tokens[two] = "jwt-two"

            gate.mutex.lock()
            val switching = async { manager.switchProfile(two) }
            advanceUntilIdle()
            assertTrue("switch must wait for the in-flight flush", switching.isActive)
            assertTrue(cleared.isEmpty())
            assertEquals("jwt-one", manager.bearerToken())

            gate.mutex.unlock()
            advanceUntilIdle()
            assertEquals(SwitchProfileResult.Switched, switching.await())
            assertEquals("jwt-two", manager.bearerToken())
        }

    private var managerHolder: DefaultSessionManager? = null

    @Test
    fun `renameProfile updates the label without touching credentials`() = runTest {
        val (manager, _) = managerPair()
        manager.setServerUrl("https://one.example.com")
        val one = manager.activeProfileId()!!
        manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))

        manager.renameProfile(one, "Home server")

        assertEquals("Home server", manager.profiles().single().label)
        assertEquals("jwt-one", manager.bearerToken())
    }

    @Test
    fun `observeProfiles and observeActiveProfile reflect mutations`() = runTest {
        val (manager, _) = managerPair()
        manager.init()

        assertTrue(manager.observeProfiles().first().isEmpty())
        assertNull(manager.observeActiveProfile().first())

        manager.setServerUrl("https://one.example.com")

        assertEquals(1, manager.observeProfiles().first().size)
        assertEquals("https://one.example.com", manager.observeActiveProfile().first()?.remoteUrl)
    }

    // --- ADR 0028 Decision 2 / issue #1262: Local profiles -------------------

    @Test
    fun `activateLocalProfile creates one Local profile and mints a sentinel session`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val manager = manager(tokenStorage = tokenStorage)
        manager.init()

        val profile = manager.activateLocalProfile("local-token")

        assertTrue(profile.kind is ServerProfileKind.Local)
        assertEquals("local-token", tokenStorage.tokens[profile.id])
        // The sentinel origin is what routes requests over the Unix socket and
        // drives the /health compatibility check for a Local profile.
        assertEquals(LOCAL_SERVER_SENTINEL_URL, manager.baseUrl())
        assertEquals(LOCAL_SERVER_SENTINEL_URL, manager.serverUrl())
        assertTrue(manager.observeSession().first().isLoggedIn)
        assertEquals(profile.id, manager.activeProfileId())
    }

    @Test
    fun `activating a Local profile twice reuses the same profile and refreshes its token`() =
        runTest {
            val tokenStorage = FakeTokenStorage()
            val manager = manager(tokenStorage = tokenStorage)
            manager.init()

            val first = manager.activateLocalProfile("token-one")
            val second = manager.activateLocalProfile("token-two")

            assertEquals(first.id, second.id)
            assertEquals(1, manager.profiles().size)
            // Each app start mints a fresh token; the stored credential tracks it.
            assertEquals("token-two", tokenStorage.tokens[first.id])
        }

    @Test
    fun `switching into a Local profile clears the previous profile's Room mirror`() = runTest {
        val cleaner = RecordingSessionDataCleaner()
        val manager = manager(cleaner = cleaner)
        manager.init()
        manager.setServerUrl("https://remote.example.com")
        manager.setSession("https://remote.example.com", "remote-jwt", SessionState(userId = 1))

        manager.activateLocalProfile("local-token")

        assertEquals(1, cleaner.clearCount)
        assertEquals(LOCAL_SERVER_SENTINEL_URL, manager.baseUrl())
    }

    @Test
    fun `switching from Local back to a Remote profile restores that URL`() = runTest {
        val manager = manager()
        manager.init()
        val remote = manager.addRemoteProfile("Remote", "https://remote.example.com")
        manager.setSession("https://remote.example.com", "remote-jwt", SessionState(userId = 1))

        manager.activateLocalProfile("local-token")
        assertEquals(LOCAL_SERVER_SENTINEL_URL, manager.baseUrl())

        manager.switchProfile(remote.id)

        assertEquals("https://remote.example.com", manager.baseUrl())
    }

    // --- Issue #4173: a second sign-in over a live session ----------------------

    @Test
    fun `setSession over a live session tears down the old session and clears its cache`() =
        runTest {
            val outbox = OwnerAwareOutbox(rows = 2)
            val cleaner = OutboxWipingCleaner(outbox)
            val bearersAtTeardown = mutableListOf<String?>()
            lateinit var manager: DefaultSessionManager
            manager = manager(
                cleaner = cleaner,
                teardown = { bearersAtTeardown += manager.bearerToken() },
                pending = outbox,
                ownership = outbox
            )
            manager.init()
            manager.setServerUrl("https://crm.example.com")
            manager.setSession("https://crm.example.com", "jwt-a", SessionState(userId = 7))

            manager.setSession("https://crm.example.com", "jwt-b", SessionState())

            assertEquals("the old session, still authenticated", listOf("jwt-a"), bearersAtTeardown)
            assertEquals(1, cleaner.keepingCalls)
            assertEquals("A's rows are not B's to send", 0, manager.pendingInteractionCount())
            assertEquals("jwt-b", manager.bearerToken())
            assertNull(manager.observeSession().first().userId)

            manager.setSession("https://crm.example.com", "jwt-b", SessionState(userId = 8))

            assertEquals(1, bearersAtTeardown.size)
            assertEquals(1, cleaner.keepingCalls)
            assertTrue("B's login deletes A's retained rows", outbox.owners.isEmpty())
        }

    @Test
    fun `the same user signing in over a live session keeps the unsent rows`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        val manager = manager(
            cleaner = OutboxWipingCleaner(outbox),
            pending = outbox,
            ownership = outbox
        )
        manager.init()
        manager.setServerUrl("https://crm.example.com")
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        manager.setSession("https://crm.example.com", "jwt-2", SessionState(userId = 7))

        assertEquals(2, manager.pendingInteractionCount())
    }

    @Test
    fun `setSession with the same token neither tears down nor wipes`() = runTest {
        var teardowns = 0
        val cleaner = RecordingSessionDataCleaner()
        val manager = manager(cleaner = cleaner, teardown = { teardowns++ })

        manager.setSession("https://crm.example.com", "jwt-1", SessionState())
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        assertEquals(0, teardowns)
        assertEquals(0, cleaner.clearCount)
        assertTrue(manager.observeSession().first().isLoggedIn)
    }

    // --- Issue #4177: a cache wipe that throws ----------------------------------

    private class ThrowingCleaner : SessionDataCleaner {
        override suspend fun clear(): Unit = throw IOException("disk")
        override suspend fun clearKeepingOutbox(): Unit = throw IOException("disk")
        override suspend fun clearKeepingQueue(): Unit = throw IOException("disk")
    }

    @Test
    fun `clearSession leaves in-memory session logged out even when the cache wipe throws`() =
        runTest {
            val manager = manager(cleaner = ThrowingCleaner())
            manager.setSession(
                "https://crm.example.com",
                "jwt-1",
                SessionState(userId = 7, username = "alice")
            )

            runCatching { manager.clearSession() }

            assertNull(manager.bearerToken())
            val state = manager.observeSession().first()
            assertFalse(state.isLoggedIn)
            assertNull(state.userId)
            assertNull(state.username)
        }

    @Test
    fun `clearSession does not throw when the cache wipe does`() = runTest {
        val manager = manager(cleaner = ThrowingCleaner())
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        manager.clearSession()

        assertNull(manager.bearerToken())
    }

    @Test
    fun `removeProfile keeps the session logged out and persists removal when the wipe throws`() =
        runTest {
            val prefs = FakeSessionPrefsStorage()
            val manager = manager(prefsStorage = prefs, cleaner = ThrowingCleaner())
            manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

            runCatching { manager.removeProfile(manager.activeProfileId()!!) }

            assertFalse(manager.observeSession().first().isLoggedIn)
            assertTrue(manager.observeProfiles().first().isEmpty())
            assertTrue(prefs.snapshot.profiles.isEmpty())
        }

    // --- Issue #3453: session expiry keeps the owner-tagged outbox --------------

    /** Outbox fake that models the owner tag: live rows (owner null) vs retained ones. */
    private class OwnerAwareOutbox(rows: Int) :
        PendingInteractionRepository,
        OutboxOwnership {
        val owners = MutableList<String?>(rows) { null }

        /** Issue #4316: the address each kept row was recorded for, by row index. */
        val addresses = mutableMapOf<Int, String?>()
        val live get() = owners.count { it == null }
        override suspend fun record(interaction: PendingInteraction) = Unit
        override suspend fun unsynced(): List<PendingInteraction> =
            owners.withIndex().filter { it.value == null }
                .map { row ->
                    PendingInteraction(id = row.index.toLong(), timestampMillis = 0, kind = "call")
                }

        override suspend fun markSynced(id: Long, syncedAt: String) = Unit
        override suspend fun deleteSynced() = Unit
        override suspend fun recordIfNew(interaction: PendingInteraction) = true
        override suspend fun setIdempotencyKey(id: Long, key: String) = Unit
        override suspend fun clearMatchedContact(id: Long, newKey: String) = Unit
        override suspend fun markFirstSent(id: Long, firstSentAt: Long, keyWindowHours: Int) = Unit
        override suspend fun clearFirstSent(id: Long) = Unit
        override suspend fun recordFailedAttempt(id: Long): Int = 0
        override suspend fun markFailedPermanently(id: Long) = Unit
        override suspend fun failedPermanentlyCount(): Int = 0
        override suspend fun assignOwner(ownerKey: String, serverUrl: String) {
            for (i in owners.indices) {
                if (owners[i] == null) {
                    owners[i] = ownerKey
                    addresses[i] = serverUrl
                }
            }
        }

        override suspend fun adoptOwner(ownerKey: String, serverUrl: String) {
            if (owners.any { it != null && it != ownerKey }) {
                owners.removeAll { it != null && it != ownerKey }
                addresses.clear()
            }
            releaseHeld(ownerKey, serverUrl)
        }

        override suspend fun retainedCount(): Int = owners.count { it != null }

        override suspend fun held(ownerKey: String): HeldRows? {
            val rows = owners.indices.filter { owners[it] == ownerKey }
            val address = rows.firstOrNull()?.let { addresses[it] } ?: return rows.firstOrNull()
                ?.let { HeldRows(null, rows.count { i -> addresses[i] == null }) }
            return HeldRows(address, rows.count { addresses[it] == address })
        }

        override suspend fun releaseHeld(ownerKey: String, serverUrl: String?) {
            for (i in owners.indices) {
                if (owners[i] == ownerKey && addresses[i] == serverUrl) owners[i] = null
            }
        }

        override suspend fun deleteHeld(ownerKey: String, serverUrl: String?) {
            val gone =
                owners.indices.filter { owners[it] == ownerKey && addresses[it] == serverUrl }
            gone.reversed().forEach { owners.removeAt(it) }
            addresses.clear()
        }
    }

    /** Cleaner that wipes the fake outbox unless asked to keep it, like the real one. */
    private class OutboxWipingCleaner(private val outbox: OwnerAwareOutbox) : SessionDataCleaner {
        var keepingCalls = 0
        override suspend fun clear() = outbox.owners.clear()
        override suspend fun clearKeepingOutbox() {
            keepingCalls++
        }
        override suspend fun clearKeepingQueue() {
            outbox.owners.clear()
        }
    }

    @Test
    fun `an expiry-driven clearSession keeps the outbox and the owner's login flushes it`() =
        runTest {
            val outbox = OwnerAwareOutbox(rows = 2)
            val cleaner = OutboxWipingCleaner(outbox)
            val manager = manager(cleaner = cleaner, pending = outbox, ownership = outbox)
            manager.init()
            manager.setServerUrl("https://crm.example.com")
            manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
            assertEquals(2, manager.pendingInteractionCount())

            manager.clearSession(retainOutbox = true)

            assertEquals(1, cleaner.keepingCalls)
            assertEquals(2, outbox.owners.size)
            assertEquals(
                "retained rows are hidden from the sync path",
                0,
                manager.pendingInteractionCount()
            )

            manager.setSession("https://crm.example.com", "jwt-2", SessionState(userId = 7))

            assertEquals("same user: rows are live again", 2, manager.pendingInteractionCount())
        }

    @Test
    fun `a different user's login deletes the retained outbox`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        val manager = manager(
            cleaner = OutboxWipingCleaner(outbox),
            pending = outbox,
            ownership = outbox
        )
        manager.init()
        manager.setServerUrl("https://crm.example.com")
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        manager.clearSession(retainOutbox = true)

        manager.setSession("https://crm.example.com", "jwt-2", SessionState(userId = 8))

        assertEquals(0, outbox.owners.size)
        assertEquals(0, manager.pendingInteractionCount())
    }

    @Test
    fun `an explicit clearSession still wipes the outbox`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        val cleaner = OutboxWipingCleaner(outbox)
        val manager = manager(cleaner = cleaner, pending = outbox, ownership = outbox)
        manager.init()
        manager.setServerUrl("https://crm.example.com")
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        manager.clearSession()

        assertEquals(0, cleaner.keepingCalls)
        assertEquals(0, outbox.owners.size)
    }

    @Test
    fun `an expiry before the user is known wipes rather than retain an unowned outbox`() =
        runTest {
            val outbox = OwnerAwareOutbox(rows = 2)
            val cleaner = OutboxWipingCleaner(outbox)
            val manager = manager(cleaner = cleaner, pending = outbox, ownership = outbox)
            manager.init()
            manager.setServerUrl("https://crm.example.com")
            manager.setSession("https://crm.example.com", "jwt-1", SessionState())

            manager.clearSession(retainOutbox = true)

            assertEquals(0, cleaner.keepingCalls)
            assertEquals(0, outbox.owners.size)
        }

    @Test
    fun `the owner survives a process restart between the expiry and the login`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 1)
        val tokens = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        val first = manager(
            tokenStorage = tokens,
            prefsStorage = prefs,
            cleaner = OutboxWipingCleaner(outbox),
            pending = outbox
        )
        first.init()
        first.setServerUrl("https://crm.example.com")
        first.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        // New process: the in-memory userId is gone before the 401 lands.
        val restarted = manager(
            tokenStorage = tokens,
            prefsStorage = prefs,
            cleaner = OutboxWipingCleaner(outbox),
            pending = outbox
        )
        restarted.init()

        restarted.clearSession(retainOutbox = true)
        restarted.setSession("https://crm.example.com", "jwt-2", SessionState(userId = 7))

        assertEquals(1, outbox.live)
    }

    @Test
    fun `an explicit sign-out forgets the last user so a later expiry cannot retain`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 1)
        val cleaner = OutboxWipingCleaner(outbox)
        val manager = manager(cleaner = cleaner, pending = outbox, ownership = outbox)
        manager.init()
        manager.setServerUrl("https://crm.example.com")
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        manager.clearSession()
        assertNull(manager.activeProfile()?.lastUserId)
    }

    /** Minimal pending-interactions fake: only the count is exercised here. */
    private class FakePendingInteractions(var unsyncedCount: Int) : PendingInteractionRepository {
        override suspend fun record(interaction: PendingInteraction) = Unit
        override suspend fun unsynced(): List<PendingInteraction> =
            List(unsyncedCount) { PendingInteraction(timestampMillis = it.toLong(), kind = "call") }

        override suspend fun markSynced(id: Long, syncedAt: String) = Unit
        override suspend fun deleteSynced() = Unit
        override suspend fun recordIfNew(interaction: PendingInteraction): Boolean = true
        override suspend fun setIdempotencyKey(id: Long, key: String) = Unit
        override suspend fun clearMatchedContact(id: Long, newKey: String) = Unit
        override suspend fun markFirstSent(id: Long, firstSentAt: Long, keyWindowHours: Int) = Unit
        override suspend fun clearFirstSent(id: Long) = Unit
        override suspend fun recordFailedAttempt(id: Long): Int = 0
        override suspend fun markFailedPermanently(id: Long) = Unit
        override suspend fun failedPermanentlyCount(): Int = 0
    }

    // --- Issue #1265: attach-to-remote support ---------------------------------

    @Test
    fun `saveProfileToken stores a non-active profile's token without activating it`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val manager = manager(tokenStorage = tokenStorage)
        manager.init()
        manager.activateLocalProfile("local-token")
        val remote = manager.addRemoteProfile("Home", "https://home.example")

        manager.saveProfileToken(remote.id, "remote-token")

        assertEquals("remote-token", tokenStorage.tokens[remote.id])
        // The active (Local) session is untouched — the wizard has not switched yet.
        assertEquals("local-token", manager.bearerToken())
        assertEquals(ServerProfileKind.Local, manager.activeProfile()?.kind)
    }

    @Test
    fun `saveProfileToken on the active profile also updates the in-memory bearer`() = runTest {
        val manager = manager()
        manager.init()
        val local = manager.activateLocalProfile("old")

        manager.saveProfileToken(local.id, "new")

        assertEquals("new", manager.bearerToken())
    }

    @Test
    fun `saveProfileToken ignores an unknown profile`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val manager = manager(tokenStorage = tokenStorage)
        manager.init()

        manager.saveProfileToken("nope", "t")

        assertTrue(tokenStorage.tokens.isEmpty())
    }

    @Test
    fun `setProfileArchived marks a local profile and reports it when active`() = runTest {
        val prefs = FakeSessionPrefsStorage()
        val manager = manager(prefsStorage = prefs)
        manager.init()
        val local = manager.activateLocalProfile("t")
        assertFalse(manager.isActiveProfileArchived())

        manager.setProfileArchived(local.id, true)

        assertTrue(manager.isActiveProfileArchived())
        assertTrue(manager.activeProfile()?.archived == true)
        assertTrue("the flag is persisted", prefs.snapshot.profiles.single().archived)
        manager.observeActiveProfile().test {
            assertTrue(awaitItem()?.archived == true)
        }
    }

    @Test
    fun `an archived profile is not reported archived once another profile is active`() = runTest {
        val tokenStorage = FakeTokenStorage()
        val manager = manager(tokenStorage = tokenStorage)
        manager.init()
        val local = manager.activateLocalProfile("t")
        val remote = manager.addRemoteProfile("Home", "https://home.example")
        manager.saveProfileToken(remote.id, "r")
        manager.setProfileArchived(local.id, true)

        manager.switchProfile(remote.id)

        assertFalse(manager.isActiveProfileArchived())
    }

    @Test
    fun `setProfileArchived can clear the mark`() = runTest {
        val manager = manager()
        manager.init()
        val local = manager.activateLocalProfile("t")
        manager.setProfileArchived(local.id, true)

        manager.setProfileArchived(local.id, false)

        assertFalse(manager.isActiveProfileArchived())
    }

    @Test
    fun `a remote profile can never be archived`() = runTest {
        val manager = manager()
        manager.init()
        val remote = manager.addRemoteProfile("Home", "https://home.example")
        manager.switchProfile(remote.id)

        manager.setProfileArchived(remote.id, true)

        assertFalse(manager.isActiveProfileArchived())
        assertFalse(manager.profiles().single().archived)
    }

    @Test
    fun `setProfileArchived ignores an unknown id`() = runTest {
        val manager = manager()
        manager.init()

        manager.setProfileArchived("nope", true)

        assertFalse(manager.isActiveProfileArchived())
    }

    /** A cleaner that fails while [failing], recording what was asked and when. */
    private class FlakyCleaner(var failing: Boolean = true) : SessionDataCleaner {
        val calls = mutableListOf<String>()
        var onCall: () -> Unit = {}
        override suspend fun clear() = run("full")
        override suspend fun clearKeepingOutbox() = run("keep")
        override suspend fun clearKeepingQueue() = run("keep queue")
        private fun run(kind: String) {
            calls += kind
            onCall()
            if (failing) throw IOException("disk")
        }
    }

    /** Signed in as user 7 and then signed out with a wipe that failed. */
    private suspend fun signedOutWithOwedWipe(
        cleaner: FlakyCleaner,
        tokens: FakeTokenStorage = FakeTokenStorage(),
        prefs: FakeSessionPrefsStorage = FakeSessionPrefsStorage()
    ): DefaultSessionManager {
        val manager = manager(tokenStorage = tokens, prefsStorage = prefs, cleaner = cleaner)
        manager.init()
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        manager.clearSession()
        cleaner.calls.clear()
        return manager
    }

    @Test
    fun `a failed wipe is retried before the next token is stored`() = runTest {
        val cleaner = FlakyCleaner()
        val tokens = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        val manager = signedOutWithOwedWipe(cleaner, tokens, prefs)
        assertEquals(PendingWipe.FULL, prefs.snapshot.pendingWipe)
        cleaner.failing = false
        var tokensDuringWipe: Int? = null
        cleaner.onCall = { tokensDuringWipe = tokens.tokens.size }

        manager.setSession("https://crm.example.com", "jwt-2", SessionState(userId = 8))

        assertEquals(listOf("full"), cleaner.calls)
        assertEquals(0, tokensDuringWipe)
        assertNull(prefs.snapshot.pendingWipe)
        assertEquals("jwt-2", manager.bearerToken())
    }

    @Test
    fun `a wipe that fails again refuses the sign-in`() = runTest {
        val cleaner = FlakyCleaner()
        val tokens = FakeTokenStorage()
        val manager = signedOutWithOwedWipe(cleaner, tokens)

        val failure = runCatching {
            manager.setSession("https://crm.example.com", "jwt-2", SessionState())
        }.exceptionOrNull()

        assertTrue(failure is PendingWipeException)
        assertNull(manager.bearerToken())
        assertTrue(tokens.tokens.isEmpty())
        assertFalse(manager.observeSession().first().isLoggedIn)
    }

    @Test
    fun `replacing a live session whose cache cannot be wiped signs nobody in`() = runTest {
        val cleaner = FlakyCleaner()
        val tokens = FakeTokenStorage()
        val manager = manager(tokenStorage = tokens, cleaner = cleaner)
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        val failure = runCatching {
            manager.setSession("https://crm.example.com", "jwt-2", SessionState())
        }.exceptionOrNull()

        assertTrue(failure is PendingWipeException)
        assertNull(manager.bearerToken())
        assertTrue(tokens.tokens.isEmpty())
    }

    @Test
    fun `an owed wipe survives a restart`() = runTest {
        val cleaner = FlakyCleaner()
        val tokens = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        signedOutWithOwedWipe(cleaner, tokens, prefs)
        cleaner.failing = false

        val restarted = manager(tokenStorage = tokens, prefsStorage = prefs, cleaner = cleaner)
        restarted.init()
        restarted.setSession("https://crm.example.com", "jwt-2", SessionState())

        assertEquals(listOf("full"), cleaner.calls)
        assertNull(prefs.snapshot.pendingWipe)
    }

    @Test
    fun `switching profile retries an owed wipe and refuses while it fails`() = runTest {
        val cleaner = FlakyCleaner()
        val tokens = FakeTokenStorage()
        val manager = signedOutWithOwedWipe(cleaner, tokens)
        val other = manager.addRemoteProfile("Two", "https://two.example.com")
        manager.saveProfileToken(other.id, "jwt-two")
        val before = manager.activeProfileId()

        val failure = runCatching { manager.switchProfile(other.id) }.exceptionOrNull()

        assertTrue(failure is PendingWipeException)
        assertEquals(before, manager.activeProfileId())
        assertNull(manager.bearerToken())

        cleaner.failing = false
        assertEquals(SwitchProfileResult.Switched, manager.switchProfile(other.id))
        assertEquals("jwt-two", manager.bearerToken())
    }

    @Test
    fun `a Local activation retries an owed wipe and refuses while it fails`() = runTest {
        val cleaner = FlakyCleaner()
        val manager = signedOutWithOwedWipe(cleaner)

        val failure = runCatching { manager.activateLocalProfile("local") }.exceptionOrNull()

        assertTrue(failure is PendingWipeException)
        assertNull(manager.bearerToken())

        cleaner.failing = false
        manager.activateLocalProfile("local")
        assertEquals("local", manager.bearerToken())
    }

    @Test
    fun `a cancelled retry is not treated as a failed wipe`() = runTest {
        val cleaner = FlakyCleaner()
        val manager = signedOutWithOwedWipe(cleaner)
        cleaner.failing = false
        cleaner.onCall = { throw CancellationException("left the screen") }
        val other = manager.addRemoteProfile("Two", "https://two.example.com")

        val failure = runCatching { manager.switchProfile(other.id) }.exceptionOrNull()

        assertTrue(failure is CancellationException)
    }

    /** Two profiles, the active one signed in, and the other holding a stored token. */
    private suspend fun twoProfiles(
        cleaner: FlakyCleaner,
        tokens: FakeTokenStorage,
        prefs: FakeSessionPrefsStorage
    ): DefaultSessionManager {
        val manager = manager(tokenStorage = tokens, prefsStorage = prefs, cleaner = cleaner)
        manager.init()
        manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))
        val two = manager.addRemoteProfile("Two", "https://two.example.com")
        manager.saveProfileToken(two.id, "jwt-two")
        return manager
    }

    // --- Issue #4413: a wipe that fails with none owed before it ----------------

    /** Still signed in on the first of [twoProfiles], exactly as before [generation]. */
    private suspend fun assertFirstProfileIntact(manager: DefaultSessionManager, generation: Long) {
        assertEquals("profile-1", manager.activeProfileId())
        assertEquals("https://one.example.com", manager.baseUrl())
        assertEquals("jwt-one", manager.bearerToken())
        assertEquals(generation, manager.sessionGeneration())
        val state = manager.observeSession().first()
        assertTrue(state.isLoggedIn)
        assertEquals(1, state.userId)
    }

    private fun assertWipeRefused(failure: Throwable?) {
        assertTrue("$failure", failure is PendingWipeException)
        assertTrue("${failure?.cause}", failure?.cause is IOException)
    }

    @Test
    fun `a switch whose wipe fails is refused, owes nothing and keeps the session`() = runTest {
        val cleaner = FlakyCleaner()
        val prefs = FakeSessionPrefsStorage()
        val manager = twoProfiles(cleaner, FakeTokenStorage(), prefs)
        val generation = manager.sessionGeneration()

        val failure = runCatching { manager.switchProfile("profile-2") }.exceptionOrNull()

        assertWipeRefused(failure)
        assertNull(prefs.snapshot.pendingWipe)
        assertEquals("profile-1", prefs.snapshot.activeProfileId)
        assertFirstProfileIntact(manager, generation)
    }

    @Test
    fun `a switch after a failed one wipes first and then switches`() = runTest {
        val cleaner = FlakyCleaner()
        val prefs = FakeSessionPrefsStorage()
        val manager = twoProfiles(cleaner, FakeTokenStorage(), prefs)
        assertWipeRefused(runCatching { manager.switchProfile("profile-2") }.exceptionOrNull())
        cleaner.calls.clear()
        cleaner.failing = false
        val originsDuringWipe = mutableSetOf<String>()
        cleaner.onCall = { originsDuringWipe += manager.baseUrl() }

        assertEquals(SwitchProfileResult.Switched, manager.switchProfile("profile-2"))

        assertEquals(setOf("full"), cleaner.calls.toSet())
        assertEquals(setOf("https://one.example.com"), originsDuringWipe)
        assertNull(prefs.snapshot.pendingWipe)
        assertEquals("profile-2", manager.activeProfileId())
        assertEquals("jwt-two", manager.bearerToken())
    }

    @Test
    fun `a switch whose wipe fails keeps the question about held rows`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        val cleaner = FlakyCleaner(failing = false)
        val manager = manager(cleaner = cleaner, pending = outbox, ownership = outbox)
        manager.init()
        manager.setSession("https://a.example", "jwt-1", SessionState(userId = 7))
        manager.clearSession(retainOutbox = true)
        manager.setServerUrl("https://b.example")
        manager.setSession("https://b.example", "jwt-2", SessionState(userId = 7))
        val held = HeldInteractions(2, "https://a.example", "https://b.example")
        assertEquals(held, manager.observeHeldInteractions().first())
        val other = manager.addRemoteProfile("C", "https://c.example")
        cleaner.failing = true

        val failure = runCatching {
            manager.switchProfile(other.id, discardPending = true)
        }.exceptionOrNull()

        assertWipeRefused(failure)
        assertEquals(held, manager.observeHeldInteractions().first())
    }

    @Test
    fun `a Local activation whose wipe fails is refused and adds no profile`() = runTest {
        val cleaner = FlakyCleaner()
        val tokens = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        val manager = twoProfiles(cleaner, tokens, prefs)
        val generation = manager.sessionGeneration()

        val failure = runCatching { manager.activateLocalProfile("local") }.exceptionOrNull()

        assertWipeRefused(failure)
        assertNull(prefs.snapshot.pendingWipe)
        assertFirstProfileIntact(manager, generation)
        val expected = listOf("profile-1", "profile-2")
        assertEquals(expected, manager.profiles().map { it.id })
        assertEquals(expected, manager.observeProfiles().first().map { it.id })
        assertEquals(expected, prefs.snapshot.profiles.map { it.id })
        assertFalse("local" in tokens.tokens.values)
    }

    @Test
    fun `a Local activation after a failed one wipes first and then activates`() = runTest {
        val cleaner = FlakyCleaner()
        val prefs = FakeSessionPrefsStorage()
        val manager = twoProfiles(cleaner, FakeTokenStorage(), prefs)
        assertWipeRefused(runCatching { manager.activateLocalProfile("local") }.exceptionOrNull())
        cleaner.calls.clear()
        cleaner.failing = false
        val originsDuringWipe = mutableSetOf<String>()
        cleaner.onCall = { originsDuringWipe += manager.baseUrl() }

        val local = manager.activateLocalProfile("local")

        assertEquals(setOf("full"), cleaner.calls.toSet())
        assertEquals(setOf("https://one.example.com"), originsDuringWipe)
        assertNull(prefs.snapshot.pendingWipe)
        assertEquals(local.id, manager.activeProfileId())
        assertEquals("local", manager.bearerToken())
        assertEquals(1, manager.profiles().count { it.kind is ServerProfileKind.Local })
    }

    @Test
    fun `a Local activation whose wipe fails keeps a Local profile that already existed`() =
        runTest {
            val cleaner = FlakyCleaner(failing = false)
            val prefs = FakeSessionPrefsStorage()
            val manager = twoProfiles(cleaner, FakeTokenStorage(), prefs)
            val local = manager.activateLocalProfile("local-1")
            manager.switchProfile("profile-1")
            cleaner.failing = true

            val failure = runCatching { manager.activateLocalProfile("local-2") }.exceptionOrNull()

            assertWipeRefused(failure)
            assertTrue(manager.profiles().any { it.id == local.id })
            assertTrue(prefs.snapshot.profiles.any { it.id == local.id })
            assertEquals("jwt-one", manager.bearerToken())
        }

    /** An item saved after [refused] failed is still there after a restart and asked about. */
    private suspend fun assertNothingOwedAfter(refused: suspend DefaultSessionManager.() -> Unit) {
        val outbox = OwnerAwareOutbox(rows = 0)
        val cleaner = FlakyCleaner()
        cleaner.onCall = { if (!cleaner.failing) outbox.owners.clear() }
        val tokens = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        suspend fun process() = manager(
            tokenStorage = tokens,
            prefsStorage = prefs,
            cleaner = cleaner,
            pending = outbox,
            ownership = outbox
        ).also { it.init() }

        val first = process()
        first.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))
        val two = first.addRemoteProfile("Two", "https://two.example.com")
        assertWipeRefused(runCatching { first.refused() }.exceptionOrNull())
        assertNull(prefs.snapshot.pendingWipe)
        outbox.owners.add(null)
        cleaner.failing = false
        cleaner.calls.clear()

        val restarted = process()
        assertEquals(emptyList<String>(), cleaner.calls)
        assertEquals(1, outbox.live)
        assertTrue(restarted.switchProfile(two.id) is SwitchProfileResult.NeedsConfirmation)
        assertEquals(1, outbox.live)

        assertEquals(
            SwitchProfileResult.Switched,
            restarted.switchProfile(two.id, discardPending = true)
        )
        assertEquals(0, outbox.live)
        assertEquals(two.id, restarted.activeProfileId())
    }

    @Test
    fun `an item saved after a failed switch survives a restart and is asked about`() = runTest {
        assertNothingOwedAfter { switchProfile(profiles().last().id) }
    }

    @Test
    fun `an item saved after a failed Local activation survives a restart`() = runTest {
        assertNothingOwedAfter { activateLocalProfile("local") }
    }

    @Test
    fun `what is cached while the old profile is released is wiped too`() = runTest {
        val events = mutableListOf<String>()
        val manager = manager(
            cleaner = object : SessionDataCleaner by NoopSessionDataCleaner {
                override suspend fun clear() {
                    events += "wipe"
                }

                override suspend fun clearLateWrites() {
                    events += "late writes"
                }
            },
            teardown = object : SessionTeardown {
                override suspend fun beforeClear() = Unit
                override suspend fun beforeProfileSwitch() {
                    events += "release"
                }
            }
        )
        manager.init()
        manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))
        val two = manager.addRemoteProfile("Two", "https://two.example.com")

        manager.switchProfile(two.id)

        assertEquals(listOf("wipe", "release", "late writes"), events)
    }

    @Test
    fun `a cancelled first wipe is not recorded as owed`() = runTest {
        val cleaner = FlakyCleaner(failing = false)
        val prefs = FakeSessionPrefsStorage()
        val manager = twoProfiles(cleaner, FakeTokenStorage(), prefs)
        cleaner.onCall = { throw CancellationException("left the screen") }

        val failure = runCatching { manager.switchProfile("profile-2") }.exceptionOrNull()

        assertTrue("$failure", failure is CancellationException)
        assertNull(prefs.snapshot.pendingWipe)
        assertEquals("jwt-one", manager.bearerToken())
    }

    @Test
    fun `a promoted profile stays signed out until the owed wipe succeeds`() = runTest {
        val cleaner = FlakyCleaner()
        val tokens = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        val manager = twoProfiles(cleaner, tokens, prefs)

        manager.removeProfile(manager.activeProfileId()!!)

        assertNull(manager.bearerToken())
        assertFalse(manager.observeSession().first().isLoggedIn)
        assertEquals("https://two.example.com", manager.observeSession().first().serverUrl)

        // Still failing after a restart: the stored token is not used.
        val stillBroken = manager(tokenStorage = tokens, prefsStorage = prefs, cleaner = cleaner)
        stillBroken.init()
        assertNull(stillBroken.bearerToken())

        cleaner.failing = false
        val repaired = manager(tokenStorage = tokens, prefsStorage = prefs, cleaner = cleaner)
        repaired.init()
        assertEquals("jwt-two", repaired.bearerToken())
        assertNull(prefs.snapshot.pendingWipe)
    }

    @Test
    fun `forgetting a server whose wipe fails leaves the promoted profile signed out`() = runTest {
        val cleaner = FlakyCleaner()
        val manager = twoProfiles(cleaner, FakeTokenStorage(), FakeSessionPrefsStorage())

        manager.clearSession(keepServerUrl = false)

        assertEquals(1, manager.profiles().size)
        assertNull(manager.bearerToken())
        assertFalse(manager.observeSession().first().isLoggedIn)
    }

    @Test
    fun `nothing is retained while a full wipe is owed`() = runTest {
        val cleaner = FlakyCleaner()
        val outbox = OwnerAwareOutbox(rows = 2)
        val tokens = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        val manager = manager(
            tokenStorage = tokens,
            prefsStorage = prefs,
            cleaner = cleaner,
            ownership = outbox
        )
        manager.init()
        manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))
        manager.setSession("https://one.example.com", "jwt-one", SessionState(userId = 1))
        val first = manager.activeProfileId()!!
        val two = manager.addRemoteProfile("Two", "https://two.example.com")
        cleaner.failing = false
        manager.switchProfile(two.id)
        manager.setSession("https://two.example.com", "jwt-two", SessionState(userId = 2))
        manager.switchProfile(first)
        cleaner.failing = true
        manager.removeProfile(first)
        cleaner.calls.clear()

        // The promoted profile has a known owner, but the rows on disk are not theirs.
        manager.clearSession(retainOutbox = true)

        assertEquals(listOf("full"), cleaner.calls)
        assertEquals(PendingWipe.FULL, prefs.snapshot.pendingWipe)
    }

    @Test
    fun `an owed expiry wipe is retried keeping the outbox`() = runTest {
        val cleaner = FlakyCleaner()
        val prefs = FakeSessionPrefsStorage()
        val manager = manager(prefsStorage = prefs, cleaner = cleaner)
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        manager.clearSession(retainOutbox = true)
        assertEquals(PendingWipe.KEEP_OUTBOX, prefs.snapshot.pendingWipe)
        cleaner.failing = false

        manager.setSession("https://crm.example.com", "jwt-2", SessionState(userId = 7))

        assertEquals(listOf("keep", "keep"), cleaner.calls)
        assertNull(prefs.snapshot.pendingWipe)
    }

    @Test
    fun `rows that cannot be tagged with their owner are wiped`() = runTest {
        val cleaner = FlakyCleaner(failing = false)
        val ownership = object : OutboxOwnership {
            override suspend fun assignOwner(ownerKey: String, serverUrl: String) =
                throw IOException("db")
            override suspend fun adoptOwner(ownerKey: String, serverUrl: String) = Unit
            override suspend fun retainedCount(): Int = 0
            override suspend fun held(ownerKey: String): HeldRows? = null
            override suspend fun releaseHeld(ownerKey: String, serverUrl: String?) = Unit
            override suspend fun deleteHeld(ownerKey: String, serverUrl: String?) = Unit
        }
        val manager = manager(cleaner = cleaner, ownership = ownership)
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

        manager.clearSession(retainOutbox = true)

        assertEquals(listOf("keep queue"), cleaner.calls)
        assertNull(manager.bearerToken())
    }

    @Test
    fun `archiving a moved profile records what it left behind, and clearing forgets it`() =
        runTest {
            val prefs = FakeSessionPrefsStorage()
            val manager = manager(prefsStorage = prefs)
            manager.init()
            val local = manager.activateLocalProfile("t")
            val left = LeftBehind(attachments = 12, photos = 0, images = 3)

            manager.setProfileArchived(local.id, true, left)

            assertEquals(left, manager.activeProfile()?.leftBehind)
            assertEquals("persisted", left, prefs.snapshot.profiles.single().leftBehind)

            manager.setProfileArchived(local.id, false)
            assertNull(manager.activeProfile()?.leftBehind)
        }

    // --- Issue #4340: the account move controls when the outbox is sent ---

    private fun outboxManager(sent: MutableList<Int>, waiting: MutableList<PendingInteraction>) =
        DefaultSessionManager(
            tokenStorage = FakeTokenStorage(),
            prefsStorage = FakeSessionPrefsStorage(),
            pendingInteractions = mockk { coEvery { unsynced() } answers { waiting.toList() } },
            // Sends one and leaves the rest, as a half-working connection would.
            outboxDrainer = OutboxDrainer {
                sent += waiting.size
                waiting.removeFirstOrNull()
                waiting.isEmpty()
            }
        )

    @Test
    fun `drainOutbox sends what is waiting and returns what is left`() = runTest {
        val sent = mutableListOf<Int>()
        val waiting = mutableListOf<PendingInteraction>(mockk(), mockk())
        val manager = outboxManager(sent, waiting)
        manager.init()
        manager.activateLocalProfile("t")

        assertEquals(1, manager.drainOutbox())
        assertEquals(listOf(2), sent)
        assertEquals(
            "the profile is unchanged",
            ServerProfileKind.Local,
            manager.activeProfile()?.kind
        )
    }

    @Test
    fun `drainOutbox survives a drain that throws`() = runTest {
        val manager = DefaultSessionManager(
            tokenStorage = FakeTokenStorage(),
            prefsStorage = FakeSessionPrefsStorage(),
            pendingInteractions = mockk { coEvery { unsynced() } returns listOf(mockk()) },
            outboxDrainer = OutboxDrainer { throw java.io.IOException("offline") }
        )
        manager.init()
        manager.activateLocalProfile("t")

        assertEquals(1, manager.drainOutbox())
    }

    @Test
    fun `a switch told not to drain asks about every waiting item and sends none`() = runTest {
        val sent = mutableListOf<Int>()
        val waiting = mutableListOf<PendingInteraction>(mockk(), mockk())
        val manager = outboxManager(sent, waiting)
        manager.init()
        manager.activateLocalProfile("t")
        val remote = manager.addRemoteProfile("Home", "https://home.example")

        assertEquals(
            SwitchProfileResult.NeedsConfirmation(DataAtRisk(0, 2, 0, sendable = 2)),
            manager.switchProfile(remote.id, drainFirst = false)
        )
        assertEquals(
            SwitchProfileResult.Switched,
            manager.switchProfile(remote.id, discardPending = true, drainFirst = false)
        )
        assertTrue("nothing may reach the profile being left", sent.isEmpty())
    }

    private suspend fun TestScope.heldOnLocal(hold: OutboxHold): DefaultSessionManager {
        val manager = DefaultSessionManager(
            tokenStorage = FakeTokenStorage(),
            prefsStorage = FakeSessionPrefsStorage(),
            pendingInteractions = mockk { coEvery { unsynced() } returns listOf(mockk()) },
            outboxHold = hold
        )
        manager.init()
        manager.activateLocalProfile("t")
        hold.hold()
        return manager
    }

    @Test
    fun `leaving the profile a move paused ends the pause, so the next one syncs`() = runTest {
        val hold = OutboxHold()
        val manager = heldOnLocal(hold)
        val remote = manager.addRemoteProfile("Home", "https://home.example")

        manager.switchProfile(remote.id)
        assertTrue("a switch still waiting for the user keeps the pause", hold.isHeld)

        manager.switchProfile(remote.id, discardPending = true)
        assertFalse(hold.isHeld)
    }

    @Test
    fun `removing the paused profile ends the pause`() = runTest {
        val hold = OutboxHold()
        val manager = heldOnLocal(hold)
        manager.addRemoteProfile("Home", "https://home.example")

        manager.removeProfile(manager.activeProfileId()!!)

        assertFalse(hold.isHeld)
    }

    @Test
    fun `staying on the same profile keeps the pause`() = runTest {
        val hold = OutboxHold()
        val manager = heldOnLocal(hold)

        manager.drainOutbox()
        manager.switchProfile(manager.activeProfileId()!!)
        manager.addRemoteProfile("Home", "https://home.example")

        assertTrue(hold.isHeld)
    }

    // --- ADR 0052 / issue #4318: remembered idempotency key retention ---

    private suspend fun withRetention(
        prefs: FakeSessionPrefsStorage = FakeSessionPrefsStorage()
    ): DefaultSessionManager {
        val manager = manager(prefsStorage = prefs)
        manager.setServerUrl("https://a.example")
        manager.recordIdempotencyRetention("profile-1", "https://a.example", 24)
        return manager
    }

    private suspend fun DefaultSessionManager.retention(): Int? =
        activeProfile()?.idempotencyRetentionHours

    @Test
    fun `a recorded retention is persisted and published`() = runTest {
        val prefs = FakeSessionPrefsStorage()
        val manager = withRetention(prefs)

        assertEquals(24, prefs.snapshot.profiles.single().idempotencyRetentionHours)
        assertEquals(24, manager.observeProfiles().first().single().idempotencyRetentionHours)
        assertEquals(24, manager.observeActiveProfile().first()?.idempotencyRetentionHours)
    }

    @Test
    fun `the retention survives an offline restart`() = runTest {
        val prefs = FakeSessionPrefsStorage()
        withRetention(prefs)

        val restarted = manager(prefsStorage = prefs)
        restarted.init()

        assertEquals(24, restarted.retention())
    }

    @Test
    fun `a server that stops advertising the retention clears it`() = runTest {
        val manager = withRetention()

        manager.recordIdempotencyRetention("profile-1", "https://a.example", null)

        assertNull(manager.retention())
    }

    @Test
    fun `zero means never purged and is kept, a negative value is unknown`() = runTest {
        val manager = withRetention()

        manager.recordIdempotencyRetention("profile-1", "https://a.example", 0)
        assertEquals(0, manager.retention())

        manager.recordIdempotencyRetention("profile-1", "https://a.example", -5)
        assertNull(manager.retention())
    }

    @Test
    fun `an unchanged retention is not persisted again`() = runTest {
        val prefs = FakeSessionPrefsStorage()
        val manager = withRetention(prefs)
        val saved = prefs.snapshot
        prefs.snapshot = ProfilesSnapshot()

        manager.recordIdempotencyRetention("profile-1", "https://a.example", 24)

        assertEquals(ProfilesSnapshot(), prefs.snapshot)
        assertEquals(24, saved.profiles.single().idempotencyRetentionHours)
    }

    @Test
    fun `a retention for an unknown profile is ignored`() = runTest {
        val manager = withRetention()
        val before = manager.profiles()

        manager.recordIdempotencyRetention("nope", "https://a.example", 48)

        assertEquals(before, manager.profiles())
    }

    @Test
    fun `changing the address forgets the retention`() = runTest {
        val prefs = FakeSessionPrefsStorage()
        val manager = withRetention(prefs)

        manager.setServerUrl("https://b.example")

        assertNull(manager.retention())
        assertNull(prefs.snapshot.profiles.single().idempotencyRetentionHours)
    }

    @Test
    fun `saving the same address keeps the retention`() = runTest {
        val manager = withRetention()

        manager.setServerUrl("https://a.example/")

        assertEquals(24, manager.retention())
    }

    @Test
    fun `a late answer is not saved for another address`() = runTest {
        val manager = manager()
        manager.setServerUrl("https://a.example")
        manager.setServerUrl("https://b.example")

        manager.recordIdempotencyRetention("profile-1", "https://a.example", 24)

        assertNull(manager.retention())
    }

    @Test
    fun `renaming, signing out and expiry keep the retention`() = runTest {
        val manager = withRetention()
        manager.renameProfile("profile-1", "Home")
        assertEquals(24, manager.retention())

        manager.setSession("https://a.example", "jwt-a", SessionState(userId = 7))
        manager.clearSession(keepServerUrl = true, retainOutbox = true)
        assertEquals(24, manager.retention())

        manager.setSession("https://a.example", "jwt-b", SessionState(userId = 7))
        manager.clearSession(keepServerUrl = true, retainOutbox = false)
        assertEquals(24, manager.retention())
    }

    @Test
    fun `the local profile's retention is recorded against its sentinel address`() = runTest {
        val manager = manager()
        manager.activateLocalProfile("local")

        manager.recordIdempotencyRetention("profile-1", LOCAL_SERVER_SENTINEL_URL, 24)

        assertEquals(24, manager.retention())
    }

    @Test
    fun `recording one profile's retention leaves the others alone`() = runTest {
        val manager = withRetention()
        val other = manager.addRemoteProfile("b", "https://b.example")

        manager.recordIdempotencyRetention(other.id, "https://b.example", 48)

        assertEquals(
            listOf<Int?>(24, 48),
            manager.profiles().map { it.idempotencyRetentionHours }
        )
    }

    // --- Issue #4316: kept calls and texts are neither wiped silently nor misdirected ---

    private suspend fun expiredWith(outbox: OwnerAwareOutbox): DefaultSessionManager {
        val manager = manager(
            cleaner = OutboxWipingCleaner(outbox),
            pending = outbox,
            ownership = outbox
        )
        manager.init()
        manager.setServerUrl("https://a.example")
        manager.setSession("https://a.example", "jwt-1", SessionState(userId = 7))
        manager.clearSession(retainOutbox = true)
        return manager
    }

    @Test
    fun `switching server after an expiry asks about the kept rows and changes nothing`() =
        runTest {
            val outbox = OwnerAwareOutbox(rows = 2)
            val manager = expiredWith(outbox)
            val before = manager.activeProfileId()
            val other = manager.addRemoteProfile("B", "https://b.example")
            assertEquals(2, manager.unsentInteractionCount())

            assertEquals(
                SwitchProfileResult.NeedsConfirmation(DataAtRisk(0, 2, 0, sendable = 2)),
                manager.switchProfile(other.id, drainFirst = false)
            )
            assertEquals(before, manager.activeProfileId())
            assertEquals(2, outbox.owners.size)

            assertEquals(
                SwitchProfileResult.Switched,
                manager.switchProfile(other.id, discardPending = true, drainFirst = false)
            )
            assertEquals(0, outbox.owners.size)
        }

    @Test
    fun `a move counts kept rows among the ones it cannot send`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        val manager = expiredWith(outbox)
        manager.setServerUrl("https://b.example")
        manager.setSession("https://b.example", "jwt-2", SessionState(userId = 7))

        assertEquals(2, manager.drainOutbox())
    }

    @Test
    fun `rows kept for another address wait for the user's answer`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        val manager = expiredWith(outbox)
        manager.setServerUrl("https://b.example")

        manager.setSession("https://b.example", "jwt-2", SessionState(userId = 7))

        assertEquals("nothing may sync yet", 0, manager.pendingInteractionCount())
        assertEquals(
            HeldInteractions(2, "https://a.example", "https://b.example"),
            manager.observeHeldInteractions().first()
        )

        manager.resolveHeldInteractions(sameServer = true)
        assertEquals(2, manager.pendingInteractionCount())
        assertNull(manager.observeHeldInteractions().first())
    }

    @Test
    fun `discarding held rows deletes them`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        val manager = expiredWith(outbox)
        manager.setServerUrl("https://b.example")
        manager.setSession("https://b.example", "jwt-2", SessionState(userId = 7))

        manager.resolveHeldInteractions(sameServer = false)

        assertEquals(0, outbox.owners.size)
        assertNull(manager.observeHeldInteractions().first())
    }

    @Test
    fun `rows from several addresses are asked about one after the other`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        val manager = expiredWith(outbox)
        outbox.addresses[1] = null
        manager.setServerUrl("https://b.example")
        manager.setSession("https://b.example", "jwt-2", SessionState(userId = 7))
        assertEquals(1, manager.observeHeldInteractions().first()?.count)

        manager.resolveHeldInteractions(sameServer = true)

        assertEquals(
            HeldInteractions(1, null, "https://b.example"),
            manager.observeHeldInteractions().first()
        )
        assertEquals(1, manager.pendingInteractionCount())
    }

    @Test
    fun `dismissing keeps the rows and asks again only at the next sign-in`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        val manager = expiredWith(outbox)
        manager.setServerUrl("https://b.example")
        manager.setSession("https://b.example", "jwt-2", SessionState(userId = 7))

        manager.dismissHeldQuestion()
        // Issue #4327: the question is off, the rows stay observable for the Unsent screen.
        assertTrue(manager.observeHeldQuestionDismissed().first())
        assertEquals(2, manager.observeHeldInteractions().first()?.count)
        // The profile is fetched again during the session: not a sign-in.
        manager.setProfileIfCurrent(ProfileUpdate(userId = 7), manager.sessionGeneration())
        assertTrue(manager.observeHeldQuestionDismissed().first())
        assertEquals(2, manager.unsentInteractionCount())
        assertEquals(0, manager.pendingInteractionCount())

        manager.clearSession(retainOutbox = true)
        manager.setSession("https://b.example", "jwt-3", SessionState(userId = 7))
        assertEquals(2, manager.observeHeldInteractions().first()?.count)
        assertFalse(manager.observeHeldQuestionDismissed().first())
    }

    @Test
    fun `an answer of not the same survives the app being reopened`() = runTest {
        val prefs = FakeSessionPrefsStorage()
        val tokens = FakeTokenStorage()
        val first = DefaultSessionManager(tokens, prefs)
        first.init()
        first.setSession("https://a.example", "jwt", SessionState(userId = 7))
        first.dismissHeldQuestion()

        val reopened = DefaultSessionManager(tokens, prefs)
        reopened.init()

        assertTrue(reopened.observeHeldQuestionDismissed().first())
        reopened.clearSession()
        reopened.setSession("https://a.example", "jwt-2", SessionState(userId = 7))
        assertFalse(reopened.observeHeldQuestionDismissed().first())
    }

    @Test
    fun `an unchanged address, however it is spelled, syncs without a question`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        val manager = expiredWith(outbox)
        manager.setServerUrl("https://A.example:443/")

        manager.setSession("https://A.example:443/", "jwt-2", SessionState(userId = 7))

        assertEquals(2, manager.pendingInteractionCount())
        assertNull(manager.observeHeldInteractions().first())
    }

    @Test
    fun `held rows that cannot be read or settled do not break the session`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        var failing = true
        val ownership = object : OutboxOwnership by outbox {
            override suspend fun held(ownerKey: String): HeldRows? =
                if (failing) throw IOException("db") else outbox.held(ownerKey)
            override suspend fun releaseHeld(ownerKey: String, serverUrl: String?) =
                throw IOException("db")
        }
        val manager = manager(
            cleaner = OutboxWipingCleaner(outbox),
            pending = outbox,
            ownership = ownership
        )
        manager.init()
        manager.setServerUrl("https://a.example")
        manager.setSession("https://a.example", "jwt-1", SessionState(userId = 7))
        manager.clearSession(retainOutbox = true)
        manager.setServerUrl("https://b.example")

        manager.setSession("https://b.example", "jwt-2", SessionState(userId = 7))
        assertEquals("jwt-2", manager.token())
        assertNull(manager.observeHeldInteractions().first())

        failing = false
        manager.setSession("https://b.example", "jwt-2", SessionState(userId = 7))
        manager.resolveHeldInteractions(sameServer = true)

        assertNull(manager.observeHeldInteractions().first())
        assertEquals(2, manager.unsentInteractionCount())
        assertEquals(0, manager.pendingInteractionCount())
    }

    @Test
    fun `ending the session takes the question away`() = runTest {
        val outbox = OwnerAwareOutbox(rows = 2)
        val manager = expiredWith(outbox)
        manager.setServerUrl("https://b.example")
        manager.setSession("https://b.example", "jwt-2", SessionState(userId = 7))
        assertEquals(2, manager.observeHeldInteractions().first()?.count)

        manager.clearSession(retainOutbox = true)

        assertNull(manager.observeHeldInteractions().first())
    }

    // --- ADR 0052, issue #4321: the queue of unsent notes and activities -------

    private class RecordingQueueCleanup(var failing: Boolean = false) : QueueOwnerCleanup {
        val owners = mutableListOf<String>()
        val forgotten = mutableListOf<String>()
        override suspend fun removeOtherOwners(ownerKey: String) {
            if (failing) throw IOException("db")
            owners += ownerKey
        }

        override suspend fun forgetProfile(profileId: String) {
            if (failing) throw IOException("db")
            forgotten += profileId
        }
    }

    private fun remoteSnapshot(
        lastUserId: Int? = 7,
        archived: Boolean = false,
        pendingWipe: PendingWipe? = null
    ) = ProfilesSnapshot(
        profiles = listOf(
            ServerProfile(
                id = "p1",
                kind = ServerProfileKind.Remote("HTTPS://A.Example/"),
                label = "a",
                lastUserId = lastUserId,
                archived = archived,
                idempotencyRetentionHours = 24
            )
        ),
        activeProfileId = "p1",
        pendingWipe = pendingWipe
    )

    private suspend fun hydrated(
        snapshot: ProfilesSnapshot,
        token: String? = "jwt",
        cleaner: SessionDataCleaner = NoopSessionDataCleaner,
        prefs: FakeSessionPrefsStorage = FakeSessionPrefsStorage()
    ): DefaultSessionManager {
        prefs.snapshot = snapshot
        val tokens = FakeTokenStorage()
        token?.let { tokens.tokens["p1"] = it }
        return manager(tokenStorage = tokens, prefsStorage = prefs, cleaner = cleaner)
            .also { it.init() }
    }

    private suspend fun signedIn(cleaner: SessionDataCleaner): DefaultSessionManager {
        val manager = manager(cleaner = cleaner)
        manager.init()
        manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))
        return manager
    }

    @Test
    fun `a sign-out wipes everything`() = runTest {
        val cleaner = FlakyCleaner(failing = false)

        signedIn(cleaner).clearSession()

        assertEquals(listOf("full"), cleaner.calls)
    }

    @Test
    fun `forgetting the server wipes everything even for an expiry`() = runTest {
        val cleaner = FlakyCleaner(failing = false)

        signedIn(cleaner).clearSession(keepServerUrl = false, retainOutbox = true)

        assertEquals(listOf("full"), cleaner.calls)
    }

    @Test
    fun `an expiry with a tagged outbox keeps the outbox`() = runTest {
        val cleaner = FlakyCleaner(failing = false)

        signedIn(cleaner).clearSession(retainOutbox = true)

        assertEquals(listOf("keep"), cleaner.calls)
    }

    @Test
    fun `an expiry with an unknown owner keeps only the queue`() = runTest {
        val cleaner = FlakyCleaner(failing = false)
        val manager = manager(cleaner = cleaner)
        manager.init()
        manager.setSession("https://crm.example.com", "jwt-1", SessionState())

        manager.clearSession(retainOutbox = true)

        assertEquals(listOf("keep queue"), cleaner.calls)
    }

    @Test
    fun `an owed full wipe then an expiry wipes everything`() = runTest {
        val cleaner = FlakyCleaner()
        val manager = signedIn(cleaner)
        manager.clearSession()
        cleaner.calls.clear()

        manager.clearSession(retainOutbox = true)

        assertEquals(listOf("full"), cleaner.calls)
    }

    @Test
    fun `an owed wipe keeping the queue wins over one keeping the outbox`() = runTest {
        val cleaner = FlakyCleaner()
        val prefs = FakeSessionPrefsStorage()
        val manager = hydrated(
            remoteSnapshot(pendingWipe = PendingWipe.KEEP_QUEUE),
            cleaner = cleaner,
            prefs = prefs
        )
        cleaner.calls.clear()

        manager.clearSession(retainOutbox = true)

        assertEquals(listOf("keep queue"), cleaner.calls)
        assertEquals(PendingWipe.KEEP_QUEUE, prefs.snapshot.pendingWipe)

        cleaner.failing = false
        manager.clearSession(retainOutbox = true)
        assertNull(prefs.snapshot.pendingWipe)
    }

    @Test
    fun `queueOwner names the user of a signed-in Remote profile`() = runTest {
        val manager = hydrated(remoteSnapshot())

        // After a restart only lastUserId is known.
        assertEquals(QueueOwner("p1:7", "https://a.example", 24), manager.queueOwner())
    }

    @Test
    fun `queueOwner is null without a session, a user, or a live Remote profile`() = runTest {
        assertNull(manager().also { it.init() }.queueOwner())
        assertNull(hydrated(remoteSnapshot(), token = null).queueOwner())
        assertNull(hydrated(remoteSnapshot(lastUserId = null)).queueOwner())
        assertNull(hydrated(remoteSnapshot(archived = true)).queueOwner())
        val local = manager()
        local.init()
        local.activateLocalProfile("jwt-local")
        local.setProfileIfCurrent(ProfileUpdate(userId = 1), local.sessionGeneration())
        assertNull(local.queueOwner())
    }

    @Test
    fun `a sign-in owns nothing until its user is known, even across a restart`() = runTest {
        val tokens = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        val first = manager(tokenStorage = tokens, prefsStorage = prefs)
        first.init()
        first.setSession("https://a.example", "jwt-7", SessionState(userId = 7))
        first.clearSession(retainOutbox = true)

        // The first step of another account's sign-in.
        first.setSession("https://a.example", "jwt-8", SessionState())
        assertNull(first.queueOwner())

        val restarted = manager(tokenStorage = tokens, prefsStorage = prefs)
        restarted.init()
        assertNull(restarted.queueOwner())

        restarted.setProfileIfCurrent(ProfileUpdate(userId = 8), restarted.sessionGeneration())
        assertEquals("profile-1:8", restarted.queueOwner()?.ownerKey)
    }

    @Test
    fun `a sign-in removes other owners' queue rows once its user is known`() = runTest {
        val cleanup = RecordingQueueCleanup()
        val manager = manager(queueCleanup = cleanup)
        manager.init()

        manager.setSession("https://a.example", "jwt-1", SessionState())
        assertEquals(emptyList<String>(), cleanup.owners)
        manager.setProfileIfCurrent(ProfileUpdate(userId = 7), manager.sessionGeneration())

        assertEquals(listOf("profile-1:7"), cleanup.owners)
    }

    @Test
    fun `a queue that cannot be cleaned does not break the sign-in or a removal`() = runTest {
        val manager = manager(queueCleanup = RecordingQueueCleanup(failing = true))
        manager.init()

        manager.setSession("https://a.example", "jwt-1", SessionState(userId = 7))
        assertEquals("jwt-1", manager.token())

        manager.removeProfile(manager.activeProfileId()!!)
        assertTrue(manager.profiles().isEmpty())
    }

    @Test
    fun `removing a profile or forgetting its server drops its notices`() = runTest {
        val cleanup = RecordingQueueCleanup()
        val manager = manager(queueCleanup = cleanup)
        manager.init()
        manager.setSession("https://a.example", "jwt-1", SessionState(userId = 7))
        val other = manager.addRemoteProfile("b", "https://b.example")

        manager.removeProfile(other.id)
        manager.clearSession(keepServerUrl = false)

        assertEquals(listOf(other.id, "profile-1"), cleanup.forgotten)
    }

    // --- Issue #4419: another user's queue rows that could not be removed -------

    @Test
    fun `a failed queue cleanup runs for its own user before the next sign-in's`() = runTest {
        val cleanup = RecordingQueueCleanup(failing = true)
        val manager = manager(queueCleanup = cleanup)
        manager.init()
        manager.setSession("https://a.example", "jwt-8", SessionState(userId = 8))
        manager.clearSession(retainOutbox = true)
        cleanup.failing = false

        manager.setSession("https://a.example", "jwt-7", SessionState(userId = 7))

        assertEquals(listOf("profile-1:8", "profile-1:7"), cleanup.owners)
        assertEquals("profile-1:7", manager.queueOwner()?.ownerKey)
    }

    @Test
    fun `nobody owns the queue while its cleanup is owed, even across a restart`() = runTest {
        val cleanup = RecordingQueueCleanup(failing = true)
        val tokens = FakeTokenStorage()
        val prefs = FakeSessionPrefsStorage()
        val first = manager(tokenStorage = tokens, prefsStorage = prefs, queueCleanup = cleanup)
        first.init()

        first.setSession("https://a.example", "jwt-8", SessionState(userId = 8))

        assertEquals("jwt-8", first.bearerToken())
        assertTrue(first.observeSession().first().isLoggedIn)
        assertNull(first.queueOwner())

        val restarted = manager(tokenStorage = tokens, prefsStorage = prefs, queueCleanup = cleanup)
        restarted.init()
        assertEquals("jwt-8", restarted.bearerToken())
        assertNull(restarted.queueOwner())

        cleanup.failing = false
        val repaired = manager(tokenStorage = tokens, prefsStorage = prefs, queueCleanup = cleanup)
        repaired.init()
        assertEquals("profile-1:8", cleanup.owners.firstOrNull())
        assertEquals("profile-1:8", repaired.queueOwner()?.ownerKey)
    }

    @Test
    fun `a cancelled queue cleanup stays owed`() = runTest {
        val prefs = FakeSessionPrefsStorage()
        val manager = manager(
            prefsStorage = prefs,
            queueCleanup = object : QueueOwnerCleanup by NoopQueueOwnerCleanup {
                override suspend fun removeOtherOwners(ownerKey: String): Unit =
                    throw CancellationException("left the screen")
            }
        )
        manager.init()
        manager.setSession("https://a.example", "jwt-8", SessionState())

        val failure = runCatching {
            manager.setProfileIfCurrent(ProfileUpdate(userId = 8), manager.sessionGeneration())
        }.exceptionOrNull()

        assertTrue("$failure", failure is CancellationException)
        assertNull(manager.queueOwner())
    }

    @Test
    fun `a sign-out leaves no queue cleanup owed`() = runTest {
        val prefs = FakeSessionPrefsStorage()
        val manager = manager(
            prefsStorage = prefs,
            queueCleanup = RecordingQueueCleanup(failing = true)
        )
        manager.init()
        manager.setSession("https://a.example", "jwt-8", SessionState(userId = 8))
        assertEquals("profile-1:8", prefs.snapshot.pendingQueueOwner)

        manager.clearSession()

        assertNull(prefs.snapshot.pendingQueueOwner)
    }

    @Test
    fun `a switch sends nothing from the queue while its cleanup is owed`() = runTest {
        val seen = mutableListOf<QueueOwner?>()
        val cleanup = RecordingQueueCleanup(failing = true)
        val manager = manager(queueCleanup = cleanup, queueDrainer = { seen += it.owner() })
        manager.init()
        manager.setSession("https://a.example", "jwt-8", SessionState(userId = 8))
        val other = manager.addRemoteProfile("b", "https://b.example")

        manager.switchProfile(other.id)

        assertEquals(listOf<QueueOwner?>(null), seen)
    }
}
