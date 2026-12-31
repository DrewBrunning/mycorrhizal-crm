package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.FakeSessionPrefsStorage
import com.mycorrhizal.crm.data.session.FakeTokenStorage
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.MessageResponse
import com.mycorrhizal.crm.model.network.WebAuthnCredential
import com.mycorrhizal.crm.model.network.WebAuthnCredentialListResponse
import com.mycorrhizal.crm.model.network.WebAuthnRegisterResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.ReissuedTokenResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #1293: enrollment/management calls, error normalization and the re-issued session token. */
class PasskeyRepositoryImplTest {

    private class Harness {
        val apiClient = mockk<ApiClient>()
        val tokenStorage = FakeTokenStorage()
        val sessionManager = DefaultSessionManager(tokenStorage, FakeSessionPrefsStorage())
        val repository = PasskeyRepositoryImpl(apiClient, sessionManager)
    }

    @Test
    fun `list unwraps the credentials`() = runTest {
        val h = Harness()
        val list = listOf(WebAuthnCredential("a", "Phone", "2026-09-01T10:00:00Z", null))
        coEvery { h.apiClient.listWebAuthnCredentials() } returns Result.success(
            WebAuthnCredentialListResponse(list)
        )

        assertEquals(list, h.repository.listPasskeys().getOrThrow())
    }

    @Test
    fun `failures are normalized to ApiError`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.listWebAuthnCredentials() } returns Result.failure(
            ApiError.Server(500, "boom")
        )
        coEvery {
            h.apiClient.webauthnRegisterBegin(
                any()
            )
        } returns Result.failure(ApiError.Client(403, "OIDC"))
        coEvery {
            h.apiClient.webauthnProofBegin(
                any()
            )
        } returns Result.failure(ApiError.Client(409, "No other passkey"))

        assertTrue(h.repository.listPasskeys().exceptionOrNull() is ApiError.Server)
        assertEquals(
            403,
            (h.repository.beginRegistration("x").exceptionOrNull() as ApiError.Client).code
        )
        assertEquals(409, (h.repository.beginProof("a").exceptionOrNull() as ApiError.Client).code)
    }

    @Test
    fun `begin registration trims the label and passes null through`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.webauthnRegisterBegin(any()) } returns Result.success("{}")

        h.repository.beginRegistration("  Laptop ")
        h.repository.beginRegistration(null)

        coVerify { h.apiClient.webauthnRegisterBegin("Laptop") }
        coVerify { h.apiClient.webauthnRegisterBegin(null) }
    }

    @Test
    fun `finishing the first passkey stores the re-issued session token`() = runTest {
        val h = Harness()
        h.sessionManager.setSession(
            "https://crm.example.com",
            "jwt-old",
            SessionState()
        )
        val body = WebAuthnRegisterResponse(
            "id",
            "Phone",
            "2026-09-01T10:00:00Z",
            listOf("AAAAA-BBBBB-CCCCC")
        )
        coEvery {
            h.apiClient.webauthnRegisterFinish(
                "{att}"
            )
        } returns Result.success(ReissuedTokenResult(body, "jwt-new"))

        val result = h.repository.finishRegistration("{att}")

        assertEquals(body, result.getOrThrow())
        assertEquals("jwt-new", h.sessionManager.bearerToken())
    }

    @Test
    fun `finishing a later passkey leaves the session token alone`() = runTest {
        val h = Harness()
        h.sessionManager.setSession(
            "https://crm.example.com",
            "jwt-old",
            SessionState()
        )
        val body = WebAuthnRegisterResponse("id", "Phone", "2026-09-01T10:00:00Z", emptyList())
        coEvery {
            h.apiClient.webauthnRegisterFinish(
                any()
            )
        } returns Result.success(ReissuedTokenResult(body, null))

        assertTrue(h.repository.finishRegistration("{att}").getOrThrow().recoveryCodes.isEmpty())
        assertEquals("jwt-old", h.sessionManager.bearerToken())
    }

    @Test
    fun `a rejected attestation does not touch the session`() = runTest {
        val h = Harness()
        coEvery {
            h.apiClient.webauthnRegisterFinish(
                any()
            )
        } returns Result.failure(ApiError.Client(400, "bad"))

        assertEquals(
            400,
            (h.repository.finishRegistration("{att}").exceptionOrNull() as ApiError.Client).code
        )
        assertNull(h.sessionManager.bearerToken())
    }

    @Test
    fun `removal by code trims it and by assertion passes the id and blob`() = runTest {
        val h = Harness()
        coEvery {
            h.apiClient.deleteWebAuthnCredential(
                any(),
                any()
            )
        } returns Result.success(ReissuedTokenResult(MessageResponse("ok"), null))
        coEvery {
            h.apiClient.deleteWebAuthnCredentialWithAssertion(
                any(),
                any()
            )
        } returns Result.success(ReissuedTokenResult(MessageResponse("ok"), null))

        assertTrue(h.repository.removeWithCode("a", " 123456 ").isSuccess)
        assertTrue(h.repository.removeWithAssertion("b", """{"id":"other"}""").isSuccess)

        coVerify { h.apiClient.deleteWebAuthnCredential("a", "123456") }
        coVerify { h.apiClient.deleteWebAuthnCredentialWithAssertion("b", """{"id":"other"}""") }
    }

    @Test
    fun `removing the last factor by code adopts the re-issued session token`() = runTest {
        val h = Harness()
        h.sessionManager.setSession(
            "https://crm.example.com",
            "jwt-old",
            SessionState()
        )
        coEvery { h.apiClient.deleteWebAuthnCredential("a", "1") } returns
            Result.success(ReissuedTokenResult(MessageResponse("ok"), "jwt-new"))

        assertTrue(h.repository.removeWithCode("a", "1").isSuccess)
        assertEquals("jwt-new", h.sessionManager.bearerToken())
    }

    @Test
    fun `removing the last factor by assertion adopts the re-issued session token`() = runTest {
        val h = Harness()
        h.sessionManager.setSession(
            "https://crm.example.com",
            "jwt-old",
            SessionState()
        )
        coEvery { h.apiClient.deleteWebAuthnCredentialWithAssertion("a", "{}") } returns
            Result.success(ReissuedTokenResult(MessageResponse("ok"), "jwt-new"))

        assertTrue(h.repository.removeWithAssertion("a", "{}").isSuccess)
        assertEquals("jwt-new", h.sessionManager.bearerToken())
    }

    @Test
    fun `removing a non-last passkey or failing leaves the session token alone`() = runTest {
        val h = Harness()
        h.sessionManager.setSession(
            "https://crm.example.com",
            "jwt-old",
            SessionState()
        )
        coEvery { h.apiClient.deleteWebAuthnCredential("a", "1") } returns
            Result.success(ReissuedTokenResult(MessageResponse("ok"), null))
        coEvery { h.apiClient.deleteWebAuthnCredentialWithAssertion("a", "{}") } returns
            Result.failure(ApiError.Client(400, "bad"))

        assertTrue(h.repository.removeWithCode("a", "1").isSuccess)
        assertTrue(h.repository.removeWithAssertion("a", "{}").isFailure)
        assertEquals("jwt-old", h.sessionManager.bearerToken())
    }

    @Test
    fun `removal failures keep their status`() = runTest {
        val h = Harness()
        coEvery {
            h.apiClient.deleteWebAuthnCredential(
                any(),
                any()
            )
        } returns Result.failure(ApiError.Client(404, "Not found"))
        coEvery {
            h.apiClient.deleteWebAuthnCredentialWithAssertion(
                any(),
                any()
            )
        } returns Result.failure(ApiError.Client(400, "bad proof"))

        assertEquals(
            404,
            (h.repository.removeWithCode("a", "1").exceptionOrNull() as ApiError.Client).code
        )
        assertEquals(
            400,
            (h.repository.removeWithAssertion("a", "{}").exceptionOrNull() as ApiError.Client).code
        )
    }

    @Test
    fun `proof begin forwards the id to exclude`() = runTest {
        val h = Harness()
        coEvery {
            h.apiClient.webauthnProofBegin(
                "target"
            )
        } returns Result.success("""{"publicKey":{}}""")

        assertEquals("""{"publicKey":{}}""", h.repository.beginProof("target").getOrThrow())
        coVerify { h.apiClient.webauthnProofBegin("target") }
    }

    // --- issue #1337 ---

    @Test
    fun `begin registration maps a code proof to a trimmed code`() = runTest {
        val h = Harness()
        coEvery {
            h.apiClient.webauthnRegisterBegin(
                any(),
                any(),
                any()
            )
        } returns Result.success("{}")

        h.repository.beginRegistration("Laptop", SecondFactorProof.Code("  123456 "))

        coVerify { h.apiClient.webauthnRegisterBegin("Laptop", "123456", null) }
    }

    @Test
    fun `begin registration maps an assertion proof to its json`() = runTest {
        val h = Harness()
        coEvery {
            h.apiClient.webauthnRegisterBegin(
                any(),
                any(),
                any()
            )
        } returns Result.success("{}")

        h.repository.beginRegistration(null, SecondFactorProof.Assertion("""{"id":"a"}"""))

        coVerify { h.apiClient.webauthnRegisterBegin(null, null, """{"id":"a"}""") }
    }

    // --- issue #4530 ---

    @Test
    fun `begin registration passes the password on untouched, alone and with a proof`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.webauthnRegisterBegin(any(), any(), any(), any()) } returns
            Result.success("{}")

        h.repository.beginRegistration("Laptop", currentPassword = " pw ")
        h.repository.beginRegistration("Laptop", SecondFactorProof.Code("123456"), " pw ")
        h.repository.beginRegistration("Laptop", SecondFactorProof.Assertion("{}"), " pw ")

        coVerify(exactly = 1) {
            h.apiClient.webauthnRegisterBegin("Laptop", null, null, " pw ")
        }
        coVerify(exactly = 1) {
            h.apiClient.webauthnRegisterBegin("Laptop", "123456", null, " pw ")
        }
        coVerify(exactly = 1) {
            h.apiClient.webauthnRegisterBegin("Laptop", null, "{}", " pw ")
        }
    }

    @Test
    fun `begin registration without a password sends none`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.webauthnRegisterBegin(any(), any(), any(), any()) } returns
            Result.success("{}")

        h.repository.beginRegistration("Laptop")

        coVerify(exactly = 1) { h.apiClient.webauthnRegisterBegin("Laptop", null, null, null) }
    }

    @Test
    fun `begin proof with no exclude id covers every passkey`() = runTest {
        val h = Harness()
        coEvery {
            h.apiClient.webauthnProofBegin(
                null
            )
        } returns Result.success("""{"publicKey":{}}""")

        assertEquals("""{"publicKey":{}}""", h.repository.beginProof().getOrThrow())

        coVerify { h.apiClient.webauthnProofBegin(null) }
    }

    // --- issue #4170: a late reissue must not write into a newer session ---

    private enum class Disruption { NEW_LOGIN, PROFILE_SWITCH }

    private suspend fun Harness.disrupt(disruption: Disruption) {
        when (disruption) {
            Disruption.NEW_LOGIN -> {
                sessionManager.clearSession()
                sessionManager.setSession("https://crm.example.com", "jwt-two", SessionState())
            }

            Disruption.PROFILE_SWITCH -> {
                val two = sessionManager.addRemoteProfile("Two", "https://two.example.com").id
                tokenStorage.tokens[two] = "jwt-two"
                sessionManager.switchProfile(two)
            }
        }
    }

    private fun TestScope.assertStaleReissueIsDropped(
        stub: (Harness, CompletableDeferred<Unit>) -> Unit,
        call: suspend (Harness) -> Result<Any>
    ) = Disruption.entries.forEach { disruption ->
        val h = Harness()
        val gate = CompletableDeferred<Unit>()
        launch {
            h.sessionManager.setSession("https://crm.example.com", "jwt-one", SessionState())
            stub(h, gate)
            val pending = async { call(h) }
            runCurrent()
            h.disrupt(disruption)
            gate.complete(Unit)

            assertTrue(pending.await().isSuccess)
            assertEquals("$disruption", "jwt-two", h.sessionManager.bearerToken())
            assertEquals(
                "$disruption",
                "jwt-two",
                h.tokenStorage.tokens[h.sessionManager.activeProfileId()]
            )
        }
        advanceUntilIdle()
    }

    private fun stale() = Result.success(ReissuedTokenResult(MessageResponse("ok"), "stale-jwt"))

    @Test
    fun `a registration reissue cannot overwrite a newer session`() = runTest {
        val body = WebAuthnRegisterResponse("id", "Phone", "2026-09-01T10:00:00Z", emptyList())
        assertStaleReissueIsDropped(
            { h, gate ->
                coEvery { h.apiClient.webauthnRegisterFinish("{att}") } coAnswers {
                    gate.await()
                    Result.success(ReissuedTokenResult(body, "stale-jwt"))
                }
            }
        ) { it.repository.finishRegistration("{att}") }
    }

    @Test
    fun `a removal by code reissue cannot overwrite a newer session`() = runTest {
        assertStaleReissueIsDropped(
            { h, gate ->
                coEvery { h.apiClient.deleteWebAuthnCredential("a", "1") } coAnswers {
                    gate.await()
                    stale()
                }
            }
        ) { it.repository.removeWithCode("a", "1") }
    }

    @Test
    fun `a removal by assertion reissue cannot overwrite a newer session`() = runTest {
        assertStaleReissueIsDropped(
            { h, gate ->
                coEvery { h.apiClient.deleteWebAuthnCredentialWithAssertion("a", "{}") } coAnswers {
                    gate.await()
                    stale()
                }
            }
        ) { it.repository.removeWithAssertion("a", "{}") }
    }
}
