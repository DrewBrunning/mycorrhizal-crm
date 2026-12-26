package com.mycorrhizal.crm

import com.mycorrhizal.crm.data.session.OIDC_REAUTH_PENDING_TTL_MILLIS
import com.mycorrhizal.crm.data.session.OidcPendingRequest
import com.mycorrhizal.crm.data.session.OidcPendingRequestStore
import com.mycorrhizal.crm.data.session.OidcReauthPendingRequest
import com.mycorrhizal.crm.data.session.OidcReauthProofRecord
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.OidcReauthCallback
import com.mycorrhizal.crm.domain.repository.OidcReauthCallbackOutcome
import com.mycorrhizal.crm.domain.repository.OidcReauthStatus
import com.mycorrhizal.crm.model.network.OidcReauthStartResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.just
import io.mockk.mockk
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issues #4028/#4051: the fresh OIDC re-authentication used before deleting a
 * password-less account. These tests pin the security-critical decisions: the
 * state + PKCE binding never overlaps sign-in, the deep link is accepted only
 * for the live pending request of the same session and TTL, it never signs in,
 * and the proof/verifier clear on invalidation or session change.
 */
class OidcReauthCoordinatorTest {

    private class FakeStore : OidcPendingRequestStore {
        var nowProvider: () -> Long = { 0L }
        var signIn: OidcPendingRequest? = null
        val reauthPending = mutableMapOf<String, OidcReauthPendingRequest>()
        val reauthProof = mutableMapOf<String, OidcReauthProofRecord>()

        override suspend fun save(profileId: String, state: String, codeVerifier: String) {
            signIn = OidcPendingRequest(state, codeVerifier, nowProvider())
        }
        override suspend fun load(profileId: String): OidcPendingRequest? = signIn
        override suspend fun clear(profileId: String) {
            signIn = null
        }
        override suspend fun saveReauthPending(
            profileId: String,
            state: String,
            codeVerifier: String,
            sessionBinding: String
        ) {
            reauthPending[profileId] = OidcReauthPendingRequest(
                state,
                codeVerifier,
                sessionBinding,
                nowProvider()
            )
        }
        override suspend fun loadReauthPending(profileId: String) = reauthPending[profileId]
        override suspend fun saveReauthProof(
            profileId: String,
            proof: String,
            codeVerifier: String,
            sessionBinding: String
        ) {
            reauthProof[profileId] = OidcReauthProofRecord(
                proof,
                codeVerifier,
                sessionBinding,
                nowProvider()
            )
        }
        override suspend fun loadReauthProof(profileId: String) = reauthProof[profileId]
        override suspend fun clearReauth(profileId: String) {
            reauthPending.remove(profileId)
            reauthProof.remove(profileId)
        }
        override suspend fun loadLegacy(): OidcPendingRequest? = null
        override suspend fun clearLegacy() = Unit
    }

    private class Harness {
        var activeProfile: String? = "profile-a"
        var token: String? = "session-token"
        var now = 1_000L

        val store = FakeStore().apply { nowProvider = { now } }
        val clock = object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = Instant.ofEpochMilli(now)
        }
        val api = mockk<ApiClient>()
        var startedState: String? = null
        var startedChallenge: String? = null
        var apiResult: Result<OidcReauthStartResponse> = Result.success(
            OidcReauthStartResponse("https://idp.example.com/auth?state=s")
        )

        init {
            coEvery { api.startOidcReauth(any(), any()) } coAnswers {
                startedState = firstArg()
                startedChallenge = secondArg()
                apiResult
            }
        }

        val session = mockk<SessionManager> {
            coEvery { awaitHydrated() } just Runs
            coEvery { activeProfileId() } answers { activeProfile }
            coEvery { token() } answers { token }
        }

        val coordinator = OidcReauthCoordinator(api, session, store, clock)

        suspend fun seedPending(
            state: String = "state-a",
            verifier: String = "verifier-a",
            profile: String = "profile-a",
            binding: String = binding(token.orEmpty())
        ) {
            store.saveReauthPending(profile, state, verifier, binding)
        }

        suspend fun seedProof(
            proof: String = "proof-1",
            verifier: String = "verifier-a",
            profile: String = "profile-a",
            binding: String = binding(token.orEmpty())
        ) {
            store.saveReauthProof(profile, proof, verifier, binding)
        }
    }

    // --- start ---

    @Test
    fun `start persists a separate state and PKCE binding and returns the provider URL`() =
        runTest {
            val h = Harness()
            h.store.save("profile-a", "signin-state", "signin-verifier")
            val signInBefore = h.store.load("profile-a")

            val result = h.coordinator.start()

            assertEquals("https://idp.example.com/auth?state=s", result.getOrThrow())
            val pending = h.store.loadReauthPending("profile-a")
            requireNotNull(pending)
            assertEquals(h.startedState, pending.state)
            assertEquals(OidcPkce.challenge(pending.codeVerifier), h.startedChallenge)
            assertFalse(
                "the verifier itself must never be sent to the server",
                h.startedChallenge == pending.codeVerifier
            )
            assertEquals(binding("session-token"), pending.sessionBinding)
            assertEquals(OidcReauthStatus.Awaiting, h.coordinator.status.value)
            assertEquals(
                "sign-in pending request untouched",
                signInBefore,
                h.store.load("profile-a")
            )
            assertNotNull(h.store.signIn)
        }

    @Test
    fun `start clears an earlier proof and replaces the pending request`() = runTest {
        val h = Harness()
        h.seedPending(state = "old-state")
        h.seedProof(proof = "old-proof")

        h.coordinator.start()

        val pending = h.store.loadReauthPending("profile-a")
        requireNotNull(pending)
        assertTrue("a fresh start generates a new state", pending.state != "old-state")
        assertNull("the earlier proof is dropped", h.store.loadReauthProof("profile-a"))
    }

    @Test
    fun `a failed start clears the pending request and returns to Idle`() = runTest {
        val h = Harness()
        val error = ApiError.Client(403, "demo")
        h.apiResult = Result.failure(error)
        h.store.save("profile-a", "signin-state", "signin-verifier")

        val result = h.coordinator.start()

        assertEquals(error, result.exceptionOrNull())
        assertNull(h.store.loadReauthPending("profile-a"))
        assertEquals(OidcReauthStatus.Idle, h.coordinator.status.value)
        assertNotNull("sign-in state is never touched", h.store.signIn)
    }

    @Test
    fun `start without an active profile or session fails without calling the server`() = runTest {
        val noProfile = Harness().apply { activeProfile = null }
        assertTrue(noProfile.coordinator.start().isFailure)
        assertEquals(0, noProfile.store.reauthPending.size)

        val noToken = Harness().apply { token = null }
        assertTrue(noToken.coordinator.start().isFailure)
        assertTrue(noToken.store.reauthPending.isEmpty())
        assertEquals(OidcReauthStatus.Idle, noToken.coordinator.status.value)
    }

    // --- onCallback ---

    @Test
    fun `a matching success stores the proof and verifier and never signs in`() = runTest {
        val h = Harness()
        h.seedPending(state = "state-a", verifier = "verifier-a")

        val outcome = h.coordinator.onCallback(
            OidcReauthCallback.Success(state = "state-a", code = "proof-1")
        )

        assertEquals(OidcReauthCallbackOutcome.Confirmed, outcome)
        assertNull("the pending request is consumed", h.store.loadReauthPending("profile-a"))
        val proof = h.store.loadReauthProof("profile-a")
        requireNotNull(proof)
        assertEquals("proof-1", proof.proof)
        assertEquals("verifier-a", proof.codeVerifier)
        assertEquals(binding("session-token"), proof.sessionBinding)
        assertEquals(OidcReauthStatus.Confirmed, h.coordinator.status.value)
        coVerify(exactly = 0) { h.session.setSession(any(), any(), any()) }
        coVerify(exactly = 0) { h.session.setTokenIfCurrent(any(), any()) }
    }

    @Test
    fun `a mismatched state is refused and consumes the pending request`() = runTest {
        val h = Harness()
        h.seedPending(state = "state-a")

        val outcome = h.coordinator.onCallback(
            OidcReauthCallback.Success(state = "attacker-state", code = "proof-1")
        )

        assertEquals(OidcReauthCallbackOutcome.Failed, outcome)
        assertNull(h.store.loadReauthPending("profile-a"))
        assertNull(h.store.loadReauthProof("profile-a"))
        assertEquals(OidcReauthStatus.Failed, h.coordinator.status.value)
    }

    @Test
    fun `a return past the pending TTL is refused`() = runTest {
        val h = Harness()
        h.seedPending(state = "state-a")
        h.now += OIDC_REAUTH_PENDING_TTL_MILLIS + 1

        val outcome = h.coordinator.onCallback(
            OidcReauthCallback.Success(state = "state-a", code = "proof-1")
        )

        assertEquals(OidcReauthCallbackOutcome.Failed, outcome)
        assertNull(h.store.loadReauthPending("profile-a"))
        assertNull(h.store.loadReauthProof("profile-a"))
    }

    @Test
    fun `a return after the session token changed is refused`() = runTest {
        // A biometric device-grant exchange swaps the token (and server session)
        // without ending the profile; the old pending request must not be accepted.
        val h = Harness()
        h.seedPending(state = "state-a")
        h.token = "new-session-token"

        val outcome = h.coordinator.onCallback(
            OidcReauthCallback.Success(state = "state-a", code = "proof-1")
        )

        assertEquals(OidcReauthCallbackOutcome.Failed, outcome)
        assertNull(h.store.loadReauthProof("profile-a"))
    }

    @Test
    fun `a reauth error consumes the pending request and stores no proof`() = runTest {
        val h = Harness()
        h.seedPending(state = "state-a")

        val outcome = h.coordinator.onCallback(
            OidcReauthCallback.Failure(state = "state-a", error = "oidc_reauth_failed")
        )

        assertEquals(OidcReauthCallbackOutcome.Failed, outcome)
        assertNull(h.store.loadReauthPending("profile-a"))
        assertNull(h.store.loadReauthProof("profile-a"))
        assertEquals(OidcReauthStatus.Failed, h.coordinator.status.value)
    }

    @Test
    fun `a reauth error with a mismatched state still consumes the pending request`() = runTest {
        val h = Harness()
        h.seedPending(state = "state-a")

        val outcome = h.coordinator.onCallback(
            OidcReauthCallback.Failure(state = "other-state", error = "oidc_reauth_failed")
        )

        assertEquals(OidcReauthCallbackOutcome.Failed, outcome)
        assertNull(h.store.loadReauthPending("profile-a"))
    }

    @Test
    fun `a return with no pending request is ignored and leaves an existing proof alone`() =
        runTest {
            val h = Harness()
            h.seedProof(proof = "already-confirmed")

            val outcome = h.coordinator.onCallback(
                OidcReauthCallback.Success(state = "state-a", code = "attacker-proof")
            )

            assertEquals(OidcReauthCallbackOutcome.Ignored, outcome)
            assertEquals("already-confirmed", h.store.loadReauthProof("profile-a")?.proof)
        }

    @Test
    fun `a return without an active profile is ignored`() = runTest {
        val h = Harness()
        h.seedPending(state = "state-a")
        h.activeProfile = null

        val outcome = h.coordinator.onCallback(
            OidcReauthCallback.Success(state = "state-a", code = "proof-1")
        )

        assertEquals(OidcReauthCallbackOutcome.Ignored, outcome)
        assertNotNull(
            "nothing is consumed without a profile",
            h.store.loadReauthPending("profile-a")
        )
    }

    // --- proof / invalidation / clear / refresh ---

    @Test
    fun `proof returns the stored proof only while the session binding matches`() = runTest {
        val h = Harness()
        h.seedProof(proof = "proof-1", verifier = "verifier-1")

        val proof = h.coordinator.proof()

        assertEquals("proof-1", proof?.proof)
        assertEquals("verifier-1", proof?.codeVerifier)
        assertEquals(OidcReauthStatus.Confirmed, h.coordinator.status.value)

        h.token = "new-session-token"
        assertNull("a new session must start again", h.coordinator.proof())
        assertNull(h.store.loadReauthProof("profile-a"))
        assertEquals(OidcReauthStatus.Idle, h.coordinator.status.value)
    }

    @Test
    fun `invalidateProof drops the stored proof and returns to Idle`() = runTest {
        val h = Harness()
        h.seedProof()
        h.coordinator.proof()

        h.coordinator.invalidateProof()

        assertNull(h.store.loadReauthProof("profile-a"))
        assertNull(h.coordinator.proof())
        assertEquals(OidcReauthStatus.Idle, h.coordinator.status.value)
    }

    @Test
    fun `clear drops only the named profile and resets status only for the active one`() = runTest {
        val h = Harness()
        h.seedProof(proof = "proof-a", profile = "profile-a")
        h.store.saveReauthProof(
            "profile-b",
            "proof-b",
            "verifier-b",
            binding("other-token")
        )
        h.coordinator.proof()

        h.coordinator.clear("profile-b")

        assertNull(h.store.loadReauthProof("profile-b"))
        assertEquals("proof-a", h.store.loadReauthProof("profile-a")?.proof)
        assertEquals(OidcReauthStatus.Confirmed, h.coordinator.status.value)

        h.coordinator.clear("profile-a")
        assertNull(h.store.loadReauthProof("profile-a"))
        assertEquals(OidcReauthStatus.Idle, h.coordinator.status.value)
    }

    @Test
    fun `refresh restores Confirmed from a persisted proof and drops a stale one`() = runTest {
        val h = Harness()
        h.seedProof()

        h.coordinator.refresh()
        assertEquals(OidcReauthStatus.Confirmed, h.coordinator.status.value)

        h.token = "new-session-token"
        h.coordinator.refresh()
        assertEquals(OidcReauthStatus.Idle, h.coordinator.status.value)
        assertNull(h.store.loadReauthProof("profile-a"))
    }

    @Test
    fun `refresh leaves a pending request in place when no proof exists yet`() = runTest {
        val h = Harness()
        h.seedPending(state = "state-a")

        h.coordinator.refresh()

        assertEquals(OidcReauthStatus.Idle, h.coordinator.status.value)
        assertNotNull(h.store.loadReauthPending("profile-a"))
    }

    private companion object {
        fun binding(token: String): String = MessageDigest.getInstance("SHA-256")
            .digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
