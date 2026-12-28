package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.FakeSessionPrefsStorage
import com.mycorrhizal.crm.data.session.FakeTokenStorage
import com.mycorrhizal.crm.data.session.SessionDataCleaner
import com.mycorrhizal.crm.data.session.SessionTeardown
import com.mycorrhizal.crm.domain.repository.DeviceGrantRepository
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.UserDirectoryEntry
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #3898: `AuthRepository.deleteAccount` over the real session manager, so that "nothing is
 * cleared" is checked on what logging out really clears. TC numbers are the ticket's.
 */
class DeleteAccountRepositoryTest {

    private class Harness {
        /** What happened to the phone's data: "teardown", "wipe" or "wipe, keeping the outbox". */
        val events = mutableListOf<String>()

        /** Every (password, code, promoted user) the API was asked to delete with. */
        val requests = mutableListOf<List<Any?>>()

        val tokens = FakeTokenStorage()
        private val prefs = FakeSessionPrefsStorage()
        private val apiClient = mockk<ApiClient>()

        val session = DefaultSessionManager(
            tokenStorage = tokens,
            prefsStorage = prefs,
            localDataCleaner = object : SessionDataCleaner {
                override suspend fun clear() {
                    events += "wipe"
                }

                override suspend fun clearKeepingOutbox() {
                    events += "wipe, keeping the outbox"
                }
                override suspend fun clearKeepingQueue() {
                    events += "wipe, keeping the queue"
                }
            },
            sessionTeardown = SessionTeardown { events += "teardown" }
        )

        val deviceGrants = mockk<DeviceGrantRepository>(relaxed = true)

        val repository = AuthRepositoryImpl(apiClient, session, deviceGrants)

        suspend fun signIn() = session.setSession(SERVER, "fake-jwt", signedIn)

        /** Runs while the request is waiting for its answer. */
        var whileWaiting: suspend () -> Unit = {}

        fun answer(result: Result<Unit>) {
            coEvery {
                apiClient.deleteAccount(any(), any(), any(), any(), any(), any())
            } coAnswers {
                requests += args.take(ARGUMENTS)
                whileWaiting()
                result
            }
        }

        val savedProfiles get() = prefs.snapshot
    }

    @Test
    fun `TC1 the password goes through unchanged, with a missing code and choice as null`() =
        runTest {
            val h = Harness().apply { answer(Result.success(Unit)) }

            assertTrue(h.repository.deleteAccount(" fake pass ", null, null, null, null).isSuccess)

            assertEquals(listOf(listOf(" fake pass ", null, null, null, null, null)), h.requests)
        }

    @Test
    fun `the code is trimmed, as for every other code, and the choice is passed on`() = runTest {
        val h = Harness().apply { answer(Result.success(Unit)) }

        assertTrue(
            h.repository.deleteAccount(
                "fake-password",
                SecondFactorProof.Code(" 123456 "),
                7L,
                null,
                null
            ).isSuccess
        )

        assertEquals(listOf(listOf("fake-password", "123456", 7L, null, null, null)), h.requests)
    }

    @Test
    fun `a passkey assertion is passed on as given, with no code`() = runTest {
        val h = Harness().apply { answer(Result.success(Unit)) }
        val assertion = SecondFactorProof.Assertion("""{"id":"abc"}""")

        h.repository.deleteAccount("fake-password", assertion, null, null, null).getOrThrow()

        assertEquals(
            listOf(listOf("fake-password", null, null, null, null, """{"id":"abc"}""")),
            h.requests
        )
    }

    @Test
    fun `a password-less deletion forwards the proof and verifier with no password`() = runTest {
        val h = Harness().apply { answer(Result.success(Unit)) }

        assertTrue(
            h.repository.deleteAccount(
                currentPassword = null,
                proof = null,
                promoteUserId = null,
                oidcReauthProof = " reauth-proof ",
                oidcReauthCodeVerifier = "verifier-1"
            ).isSuccess
        )

        assertEquals(
            listOf(listOf(null, null, null, " reauth-proof ", "verifier-1", null)),
            h.requests
        )
    }

    @Test
    fun `TC4 after a deletion, logging out clears everything a log out clears`() = runTest {
        val h = Harness().apply { answer(Result.success(Unit)) }
        h.signIn()

        h.repository.deleteAccount("fake-password", null, null, null, null).getOrThrow()
        h.repository.logout()

        assertNull(h.session.bearerToken())
        assertEquals(emptyMap<String, String>(), h.tokens.tokens)
        assertEquals(
            "signed out, with only the server remembered",
            SessionState(serverUrl = SERVER),
            h.repository.observeSession().first()
        )
        assertNull(h.savedProfiles.profiles.single().lastUserId)
        // Not the expired-session wipe, which keeps unsynced calls and messages on the phone.
        assertEquals(listOf("teardown", "wipe"), h.events)
    }

    @Test
    fun `TC6 TC8 TC9 no failure touches the session or the local data`() = runTest {
        listOf(
            ApiError.Client(400, "wrong password"),
            ApiError.Client(401, "expired"),
            ApiError.Client(403, "demo mode"),
            ApiError.Client(409, "conflict"),
            ApiError.Client(429, "locked"),
            ApiError.AccountDeletionRequiresPromotion(listOf(UserDirectoryEntry(2, "robin"))),
            ApiError.Server(500, "boom"),
            ApiError.Network(IOException("offline")),
            ApiError.Timeout(SocketTimeoutException("timeout")),
            ApiError.Parse("odd")
        ).forEach { failure ->
            val h = Harness().apply { answer(Result.failure(failure)) }
            h.signIn()
            val savedBefore = h.savedProfiles

            val result = h.repository.deleteAccount("fake-password", null, null, null, null)

            assertEquals("not sent for $failure", 1, h.requests.size)
            assertSame("the error, unchanged", failure, result.exceptionOrNull())
            assertEquals("$failure", "fake-jwt", h.session.bearerToken())
            assertEquals("$failure", listOf("fake-jwt"), h.tokens.tokens.values.toList())
            assertEquals("$failure", signedIn, h.repository.observeSession().first())
            assertEquals("$failure", savedBefore, h.savedProfiles)
            assertEquals("cleared on $failure", emptyList<String>(), h.events)
        }
    }

    @Test
    fun `any other exception arrives as an ApiError`() = runTest {
        val h = Harness().apply { answer(Result.failure(UnknownHostException("crm.example.com"))) }

        val error =
            h.repository.deleteAccount("fake-password", null, null, null, null).exceptionOrNull()

        assertTrue("was $error", error is ApiError.Network)
        assertFalse("fake-password" in error!!.stackTraceToString())
    }

    @Test
    fun `a deletion removes the stored biometric grant, while a failure leaves it alone`() =
        runTest {
            val success = Harness().apply { answer(Result.success(Unit)) }
            success.signIn()
            success.repository.deleteAccount("fake-password", null, null, null, null).getOrThrow()
            coVerify(exactly = 1) {
                success.deviceGrants.clearStoredGrantAfterAccountDeletion(any())
            }

            val failed = Harness().apply {
                answer(Result.failure(ApiError.Client(400, "wrong password")))
            }
            failed.signIn()
            assertTrue(
                failed.repository.deleteAccount("fake-password", null, null, null, null).isFailure
            )
            coVerify(exactly = 0) {
                failed.deviceGrants.clearStoredGrantAfterAccountDeletion(any())
            }
        }

    @Test
    fun `the grant removed is the deleted account's, even after a switch during the request`() =
        runTest {
            val h = Harness().apply { answer(Result.success(Unit)) }
            h.signIn()
            val deleted = h.session.activeProfileId()!!
            val other = h.session.addRemoteProfile("other", "https://other.example.com")
            h.whileWaiting = { h.session.switchProfile(other.id) }

            h.repository.deleteAccount("fake-password", null, null, null, null).getOrThrow()

            assertEquals(other.id, h.session.activeProfileId())
            coVerify(exactly = 1) {
                h.deviceGrants.clearStoredGrantAfterAccountDeletion(deleted)
            }
        }

    private companion object {
        const val SERVER = "https://crm.example.com"

        /** password, code, promoted user, proof, verifier; a suspend call also carries its continuation. */
        const val ARGUMENTS = 6

        val signedIn = SessionState(
            serverUrl = SERVER,
            isLoggedIn = true,
            userId = 7,
            username = "sam",
            isAdmin = true,
            language = "de",
            dateFormat = "eu",
            selfContactVCardUid = "uid-sam"
        )
    }
}
