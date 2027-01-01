package com.mycorrhizal.crm

import android.util.Log
import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.OIDC_PENDING_REQUEST_TTL_MILLIS
import com.mycorrhizal.crm.data.session.OidcPendingRequest
import com.mycorrhizal.crm.data.session.OidcPendingRequestStore
import com.mycorrhizal.crm.data.session.ProfilesSnapshot
import com.mycorrhizal.crm.data.session.SessionDataCleaner
import com.mycorrhizal.crm.data.session.SessionPrefsStorage
import com.mycorrhizal.crm.data.session.TokenStorage
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.DeviceGrantRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.UserProfile
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #965: the security-critical OIDC native-return decisions are exercised
 * here without an Activity (the same "factor the logic out of MainActivity"
 * split the JaCoCo excludes assume). The start half asserts only the state +
 * one-way S256 challenge go into the URL; the return half asserts a callback is
 * redeemed only when it matches a live request this app started.
 */
class OidcLoginCoordinatorTest {

    private class FakeTokenStorage : TokenStorage {
        val tokens = mutableMapOf<String, String>()
        private var legacy: String? = null

        /** The only saved token (single-profile tests). */
        val stored: String? get() = tokens.values.lastOrNull()

        override suspend fun save(profileId: String, token: String) {
            tokens[profileId] = token
        }
        override suspend fun load(profileId: String): String? = tokens[profileId]
        override suspend fun clear(profileId: String) {
            tokens.remove(profileId)
        }
        override suspend fun loadLegacy(): String? = legacy
        override suspend fun clearLegacy() {
            legacy = null
        }
    }

    private class FakePrefsStorage : SessionPrefsStorage {
        var url: String? = null
        var snapshot = ProfilesSnapshot()
        override suspend fun save(serverUrl: String?) {
            url = serverUrl
        }
        override suspend fun loadServerUrl(): String? = url
        override suspend fun saveProfiles(snapshot: ProfilesSnapshot) {
            this.snapshot = snapshot
        }
        override suspend fun loadProfiles(): ProfilesSnapshot = snapshot
        override suspend fun clear() {
            url = null
            snapshot = ProfilesSnapshot()
        }
    }

    private class FakePendingStore(private val nowMillis: () -> Long = { 1_000L }) :
        OidcPendingRequestStore {
        var request: OidcPendingRequest? = null
        var clearCount = 0
        override suspend fun save(profileId: String, state: String, codeVerifier: String) {
            request = OidcPendingRequest(state, codeVerifier, nowMillis())
        }
        override suspend fun load(profileId: String): OidcPendingRequest? = request
        override suspend fun clear(profileId: String) {
            request = null
            clearCount++
        }
        override suspend fun saveReauthPending(
            profileId: String,
            state: String,
            codeVerifier: String,
            sessionBinding: String
        ) = Unit
        override suspend fun loadReauthPending(profileId: String) = null
        override suspend fun saveReauthProof(
            profileId: String,
            proof: String,
            codeVerifier: String,
            sessionBinding: String
        ) = Unit
        override suspend fun loadReauthProof(profileId: String) = null
        override suspend fun clearReauth(profileId: String) = Unit
        override suspend fun loadLegacy(): OidcPendingRequest? = null
        override suspend fun clearLegacy() = Unit
    }

    private class Harness {
        val tokenStorage = FakeTokenStorage()
        val prefs = FakePrefsStorage()
        val session = DefaultSessionManager(tokenStorage, prefs)
        var now = 1_000L
        val pending = FakePendingStore { now }
        val auth = mockk<AuthRepository>()
        val deviceGrants = mockk<DeviceGrantRepository>(relaxed = true)
        val launched = mutableListOf<String>()

        fun coordinator(): OidcLoginCoordinator = OidcLoginCoordinator(
            sessionManager = session,
            authRepository = auth,
            pendingStore = pending,
            launchBrowser = { launched += it },
            deviceGrantRepository = deviceGrants,
            nowMillis = { now }
        )

        suspend fun withServer() {
            session.init()
            session.setServerUrl("https://crm.example.com")
        }
    }

    private fun seedPending(
        h: Harness,
        state: String = "state-a",
        verifier: String = "verifier-a"
    ) {
        h.pending.request = OidcPendingRequest(state, verifier, h.now)
    }

    // --- start ---

    @Test
    fun `start persists the binding and opens the auth URL with only state and S256 challenge`() =
        runTest {
            val h = Harness()

            h.coordinator().start("https://crm.example.com/")

            val pending = h.pending.request
            requireNotNull(pending)
            assertEquals(1, h.launched.size)
            val url = h.launched.single()
            assertTrue(
                "must target the native OIDC login route",
                url.startsWith("https://crm.example.com/api/v1/auth/oidc/login?client=android")
            )
            assertTrue("must echo the generated state", url.contains("state=${pending.state}"))
            assertTrue(
                "must send the S256 challenge, never the verifier",
                url.contains("code_challenge=${OidcPkce.challenge(pending.codeVerifier)}")
            )
            assertTrue(url.contains("code_challenge_method=S256"))
            assertFalse(
                "the verifier must never reach the browser",
                url.contains(pending.codeVerifier)
            )
        }

    @Test
    fun `start without a server profile saves nothing and opens no browser`() = runTest {
        val h = Harness()

        h.coordinator().start("")

        assertNull(h.pending.request)
        assertEquals(emptyList<String>(), h.launched)
    }

    // --- onCallback: ignored/failed returns ---

    @Test
    fun `a non-callback URI is ignored and leaves the pending request alone`() = runTest {
        val h = Harness()
        seedPending(h)

        val outcome = h.coordinator().onCallback(null)

        assertEquals(OidcCallbackOutcome.Ignored, outcome)
        assertEquals(0, h.pending.clearCount)
        requireNotNull(h.pending.request)
    }

    @Test
    fun `an error return clears the pending request and reports failure`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)

        val outcome = h.coordinator().onCallback(OidcReturn.Failure("access_denied"))

        assertEquals(OidcCallbackOutcome.Failed, outcome)
        assertNull(h.pending.request)
    }

    // --- onCallback: binding checks ---

    @Test
    fun `a success with no pending request is refused without exchanging`() = runTest {
        val h = Harness()
        h.withServer()

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Failed, outcome)
        coVerify(exactly = 0) { h.auth.completeOidcNativeLogin(any(), any()) }
        assertFalse(h.session.observeSession().first().isLoggedIn)
    }

    @Test
    fun `a success with a mismatched state is refused without exchanging`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h, state = "state-from-this-app")

        val outcome = h.coordinator().onCallback(success(state = "attacker-state"))

        assertEquals(OidcCallbackOutcome.Failed, outcome)
        coVerify(exactly = 0) { h.auth.completeOidcNativeLogin(any(), any()) }
        assertFalse(h.session.observeSession().first().isLoggedIn)
    }

    @Test
    fun `a success past the pending-request TTL is refused`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        h.now += OIDC_PENDING_REQUEST_TTL_MILLIS + 1

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Failed, outcome)
        coVerify(exactly = 0) { h.auth.completeOidcNativeLogin(any(), any()) }
    }

    @Test
    fun `without an injected clock the TTL is measured against the wall clock`() = runTest {
        val h = Harness()
        h.withServer()
        // Stamped at the epoch, so it is expired whatever the wall clock says.
        h.pending.request = OidcPendingRequest("state-a", "verifier-a", 0L)
        val coordinator = OidcLoginCoordinator(h.session, h.auth, h.pending, {}, h.deviceGrants)

        val outcome = coordinator.onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Failed, outcome)
        coVerify(exactly = 0) { h.auth.completeOidcNativeLogin(any(), any()) }
    }

    @Test
    fun `a success without a server URL is refused`() = runTest {
        val h = Harness()
        h.session.init() // hydrated, but no server URL persisted
        seedPending(h)

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Failed, outcome)
        coVerify(exactly = 0) { h.auth.completeOidcNativeLogin(any(), any()) }
    }

    @Test
    fun `reauth returns are ignored and leave the sign-in pending request alone`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h, state = "state-a", verifier = "verifier-a")

        assertEquals(
            OidcCallbackOutcome.Ignored,
            h.coordinator().onCallback(OidcReturn.ReauthSuccess("state-a", "proof-1"))
        )
        assertEquals(
            OidcCallbackOutcome.Ignored,
            h.coordinator().onCallback(OidcReturn.ReauthFailure("state-a", "failed"))
        )

        requireNotNull(h.pending.request)
        assertEquals(0, h.pending.clearCount)
        coVerify(exactly = 0) { h.auth.completeOidcNativeLogin(any(), any()) }
    }

    // --- onCallback: redemption ---

    @Test
    fun `a matching success redeems the code with the on-device verifier and persists the session`() =
        runTest {
            val h = Harness()
            h.withServer()
            seedPending(h, state = "state-a", verifier = "verifier-a")
            coEvery {
                h.auth.completeOidcNativeLogin(
                    "code-1",
                    "verifier-a"
                )
            } returns Result.success("jwt-1")
            coEvery { h.auth.fetchCurrentUser() } returns
                Result.success(UserProfile(id = 7, username = "alice", isAdmin = true))

            val outcome = h.coordinator().onCallback(
                OidcReturn.Success(
                    state = "state-a",
                    code = "code-1",
                    language = "de",
                    dateFormat = "eu"
                )
            )

            assertEquals(OidcCallbackOutcome.Succeeded, outcome)
            assertEquals("jwt-1", h.tokenStorage.stored)
            val session = h.session.observeSession().first()
            assertTrue(session.isLoggedIn)
            assertEquals(7, session.userId)
            assertEquals("alice", session.username)
            assertEquals("de", session.language)
            assertEquals("eu", session.dateFormat)
            // Issue #4049: name the stored grant to the server, after the owner check.
            coVerifyOrder {
                h.deviceGrants.clearIfOwnedByOtherUser(7)
                h.deviceGrants.linkStoredGrantToCurrentSession()
            }
        }

    /** The return link carries `language` and `date_format` only, so this one is the profile's. */
    @Test
    fun `an OIDC sign-in takes the time format from the profile`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        coEvery { h.auth.completeOidcNativeLogin(any(), any()) } returns Result.success("jwt-1")
        coEvery { h.auth.fetchCurrentUser() } returns
            Result.success(UserProfile(id = 7, username = "alice", timeFormat = "24h"))

        assertEquals(
            OidcCallbackOutcome.Succeeded,
            h.coordinator().onCallback(success(state = "state-a"))
        )

        assertEquals("24h", h.session.observeSession().first().timeFormat)
    }

    @Test
    fun `an OIDC profile without an id skips the grant owner check`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        coEvery { h.auth.completeOidcNativeLogin(any(), any()) } returns Result.success("jwt-1")
        coEvery { h.auth.fetchCurrentUser() } returns
            Result.success(UserProfile(id = 0, username = "unknown"))

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Succeeded, outcome)
        coVerify(exactly = 0) { h.deviceGrants.clearIfOwnedByOtherUser(any()) }
        coVerify(exactly = 0) { h.deviceGrants.linkStoredGrantToCurrentSession() }
    }

    @Test
    fun `a rejected code leaves the session logged out`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        coEvery { h.auth.completeOidcNativeLogin(any(), any()) } returns
            Result.failure(ApiError.Client(401, "Invalid or expired authorization code"))

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Failed, outcome)
        assertNull(h.tokenStorage.stored)
        assertFalse(h.session.observeSession().first().isLoggedIn)
    }

    @Test
    fun `a failed profile fetch clears the just-minted session`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        coEvery { h.auth.completeOidcNativeLogin(any(), any()) } returns Result.success("jwt-1")
        coEvery { h.auth.fetchCurrentUser() } returns Result.failure(
            ApiError.Client(401, "expired")
        )

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Failed, outcome)
        assertNull(h.tokenStorage.stored)
        assertFalse(h.session.observeSession().first().isLoggedIn)
    }

    private fun success(state: String): OidcReturn.Success =
        OidcReturn.Success(state = state, code = "code-1", language = null, dateFormat = null)

    // Issue #4172: the profile is applied only to the session this return established.
    @Test
    fun `a profile answer for a session replaced meanwhile is not applied`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        coEvery { h.auth.completeOidcNativeLogin(any(), any()) } returns Result.success("jwt-one")
        coEvery { h.auth.fetchCurrentUser() } coAnswers {
            h.session.setSession(
                "https://crm.example.com",
                "jwt-two",
                SessionState(userId = 2, username = "bob")
            )
            Result.success(UserProfile(id = 1, username = "alice"))
        }

        h.coordinator().onCallback(success(state = "state-a"))

        val state = h.session.observeSession().first()
        assertEquals(2, state.userId)
        assertEquals("bob", state.username)
    }

    // Issue #4283: a late profile fetch belongs only to the session this return established.
    private suspend fun signInAsBob(h: Harness) {
        h.session.clearSession()
        h.session.setSession(
            "https://crm.example.com",
            "jwt-two",
            SessionState(userId = 2, username = "bob")
        )
    }

    private suspend fun assertBobSignedIn(h: Harness) {
        assertEquals("jwt-two", h.session.bearerToken())
        assertEquals("jwt-two", h.tokenStorage.stored)
        val state = h.session.observeSession().first()
        assertEquals(2, state.userId)
        assertEquals("bob", state.username)
    }

    @Test
    fun `a late failed profile fetch keeps the newer session`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        coEvery { h.auth.completeOidcNativeLogin(any(), any()) } returns Result.success("jwt-one")
        coEvery { h.auth.fetchCurrentUser() } coAnswers {
            signInAsBob(h)
            Result.failure(ApiError.Client(500, "boom"))
        }

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Failed, outcome)
        assertBobSignedIn(h)
    }

    @Test
    fun `a late successful profile fetch touches neither the session nor the grant`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        coEvery { h.auth.completeOidcNativeLogin(any(), any()) } returns Result.success("jwt-one")
        coEvery { h.auth.fetchCurrentUser() } coAnswers {
            signInAsBob(h)
            Result.success(UserProfile(id = 1, username = "alice"))
        }

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Succeeded, outcome)
        assertBobSignedIn(h)
        coVerify(exactly = 0) { h.deviceGrants.clearIfOwnedByOtherUser(any()) }
        coVerify(exactly = 0) { h.deviceGrants.linkStoredGrantToCurrentSession() }
    }

    @Test
    fun `a session replaced during the grant owner check is not linked`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        coEvery { h.auth.completeOidcNativeLogin(any(), any()) } returns Result.success("jwt-one")
        coEvery { h.auth.fetchCurrentUser() } returns
            Result.success(UserProfile(id = 1, username = "alice"))
        coEvery { h.deviceGrants.clearIfOwnedByOtherUser(1) } coAnswers { signInAsBob(h) }

        h.coordinator().onCallback(success(state = "state-a"))

        assertBobSignedIn(h)
        coVerify(exactly = 0) { h.deviceGrants.linkStoredGrantToCurrentSession() }
    }

    // Issue #4173: a callback must never replace a session that is already live.
    @Test
    fun `a callback while a session is live is ignored without exchanging the code`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        h.session.setSession(
            "https://crm.example.com",
            "jwt-password",
            SessionState(userId = 2, username = "bob")
        )

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Ignored, outcome)
        assertNull("the pending request is consumed", h.pending.request)
        coVerify(exactly = 0) { h.auth.completeOidcNativeLogin(any(), any()) }
        assertEquals("jwt-password", h.session.bearerToken())
    }

    @Test
    fun `a login that completes during the exchange is kept`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        coEvery { h.auth.completeOidcNativeLogin(any(), any()) } coAnswers {
            h.session.setSession(
                "https://crm.example.com",
                "jwt-password",
                SessionState(userId = 2, username = "bob")
            )
            Result.success("jwt-oidc")
        }
        coEvery { h.auth.fetchCurrentUser() } returns Result.success(UserProfile(id = 1))

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Ignored, outcome)
        assertEquals("jwt-password", h.session.bearerToken())
    }

    @Test
    fun `a sign-in and sign-out during the exchange also drops the callback`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        coEvery { h.auth.completeOidcNativeLogin(any(), any()) } coAnswers {
            h.session.setSession("https://crm.example.com", "jwt-password", SessionState())
            h.session.clearSession()
            Result.success("jwt-oidc")
        }
        coEvery { h.auth.fetchCurrentUser() } returns Result.success(UserProfile(id = 1))

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Ignored, outcome)
        assertNull(h.session.bearerToken())
    }

    @Test
    fun `a profile switch during the exchange drops the callback`() = runTest {
        val h = Harness()
        h.withServer()
        seedPending(h)
        coEvery { h.auth.completeOidcNativeLogin(any(), any()) } coAnswers {
            val other = h.session.addRemoteProfile("Other", "https://other.example.com")
            h.session.switchProfile(other.id)
            Result.success("jwt-oidc")
        }
        coEvery { h.auth.fetchCurrentUser() } returns Result.success(UserProfile(id = 1))

        val outcome = h.coordinator().onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Ignored, outcome)
        assertNull(h.session.bearerToken())
    }

    // Issue #4177: nobody is signed in on top of data that should be gone.
    @Test
    fun `a callback fails while the previous account's cache cannot be wiped`() = runTest {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
        val auth = mockk<AuthRepository>()
        val session = DefaultSessionManager(
            FakeTokenStorage(),
            FakePrefsStorage(),
            localDataCleaner = object : SessionDataCleaner {
                override suspend fun clear(): Unit = throw IllegalStateException("disk")
                override suspend fun clearKeepingOutbox(): Unit = throw IllegalStateException()
                override suspend fun clearKeepingQueue(): Unit = throw IllegalStateException()
            }
        )
        val pending = FakePendingStore()
        session.init()
        session.setSession("https://crm.example.com", "jwt-old", SessionState(userId = 1))
        session.clearSession()
        pending.request = OidcPendingRequest("state-a", "verifier-a", 1_000L)
        coEvery { auth.completeOidcNativeLogin(any(), any()) } returns Result.success("jwt-1")
        val coordinator = OidcLoginCoordinator(
            session,
            auth,
            pending,
            {},
            mockk(relaxed = true),
            nowMillis = { 1_000L }
        )

        val outcome = coordinator.onCallback(success(state = "state-a"))

        assertEquals(OidcCallbackOutcome.Failed, outcome)
        assertNull(session.bearerToken())
        unmockkStatic(Log::class)
    }
}
