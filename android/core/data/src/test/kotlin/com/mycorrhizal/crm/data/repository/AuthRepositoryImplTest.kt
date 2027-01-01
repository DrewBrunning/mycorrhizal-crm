package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.FakeSessionPrefsStorage
import com.mycorrhizal.crm.data.session.FakeTokenStorage
import com.mycorrhizal.crm.data.session.SessionDataCleaner
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.DeviceGrantRepository
import com.mycorrhizal.crm.domain.repository.LoginOutcome
import com.mycorrhizal.crm.domain.repository.PasswordlessPasskeyChallenge
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.EnabledContactFieldsResponse
import com.mycorrhizal.crm.model.network.FavoriteCountriesResponse
import com.mycorrhizal.crm.model.network.HideEmptyFieldsResponse
import com.mycorrhizal.crm.model.network.MessageResponse
import com.mycorrhizal.crm.model.network.TwoFactorConfirmResponse
import com.mycorrhizal.crm.model.network.TwoFactorSetupResponse
import com.mycorrhizal.crm.model.network.UserProfile
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.LoginResult
import com.mycorrhizal.crm.network.PasswordlessLoginBegin
import com.mycorrhizal.crm.network.ReissuedTokenResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthRepositoryImplTest {

    private class Harness {
        val apiClient = mockk<ApiClient>()
        val tokenStorage = FakeTokenStorage()
        val sessionManager = DefaultSessionManager(tokenStorage, FakeSessionPrefsStorage())
        val deviceGrants = mockk<DeviceGrantRepository>(relaxed = true)
        val repository = AuthRepositoryImpl(apiClient, sessionManager, deviceGrants)
    }

    @Test
    fun `login persists the token and profile`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(token = "jwt-123", language = "en", dateFormat = "eu")
        )
        coEvery { h.apiClient.currentUser() } returns Result.success(
            UserProfile(id = 7, username = "alice", isAdmin = true, language = "en")
        )

        val result = h.repository.login("alice", "secret")

        assertTrue(result.isSuccess)
        assertEquals("jwt-123", h.tokenStorage.stored)
        assertEquals("jwt-123", h.sessionManager.bearerToken())
        val state = h.sessionManager.observeSession().first()
        assertTrue(state.isLoggedIn)
        assertEquals(7, state.userId)
        assertEquals("alice", state.username)
        assertTrue(state.isAdmin)
        assertFalse(state.isApiToken)
    }

    @Test
    fun `an interactive login drops a grant enrolled by another account`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(token = "jwt-123", language = "en", dateFormat = "eu")
        )
        coEvery { h.apiClient.currentUser() } returns Result.success(
            UserProfile(id = 7, username = "alice")
        )

        h.repository.login("alice", "secret")

        coVerify(exactly = 1) { h.deviceGrants.clearIfOwnedByOtherUser(7) }
    }

    @Test
    fun `a profile without an id skips the grant owner check`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(token = "jwt-123", language = "en", dateFormat = "eu")
        )
        coEvery { h.apiClient.currentUser() } returns Result.success(
            UserProfile(id = 0, username = "unknown")
        )

        h.repository.login("alice", "secret")

        coVerify(exactly = 0) { h.deviceGrants.clearIfOwnedByOtherUser(any()) }
    }

    @Test
    fun `login persists the token before fetching the profile`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(token = "jwt-123", language = "en", dateFormat = "eu")
        )
        // The profile fetch must observe the token already in the session — the
        // AuthInterceptor reads bearerToken() synchronously, so if the token is
        // persisted only after currentUser() the request goes out unauthenticated
        // and the backend answers 401 "Authorization token required".
        var tokenSeenDuringProfileFetch: String? = null
        coEvery { h.apiClient.currentUser() } answers {
            tokenSeenDuringProfileFetch = h.sessionManager.bearerToken()
            Result.success(UserProfile(id = 7, username = "alice"))
        }

        val result = h.repository.login("alice", "secret")

        assertTrue(result.isSuccess)
        assertEquals("jwt-123", tokenSeenDuringProfileFetch)
    }

    @Test
    fun `login propagates failure when server rejects credentials`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.login(any(), any()) } returns Result.failure(
            ApiError.Client(401, "Invalid credentials")
        )

        val result = h.repository.login("alice", "wrong")

        assertTrue(result.isFailure)
        assertFalse(h.sessionManager.observeSession().first().isLoggedIn)
    }

    @Test
    fun `login fails when no token cookie is returned`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(token = null, language = "en", dateFormat = "eu")
        )

        val result = h.repository.login("alice", "secret")

        assertTrue(result.isFailure)
        assertFalse(h.sessionManager.observeSession().first().isLoggedIn)
    }

    // --- Coverage-analysis bug fix: profile-fetch failure must roll back
    // the session, not leave isLoggedIn=true with an empty profile (that
    // flag alone drives MainViewModel/MycorrhizalApp's navigation, so a
    // stale-set session would silently navigate into the main app despite
    // this call reporting failure). ---

    @Test
    fun `login clears the session when the post-login profile fetch fails`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(token = "jwt-123", language = "en", dateFormat = "eu")
        )
        coEvery { h.apiClient.currentUser() } returns Result.failure(
            ApiError.Client(500, "Internal server error")
        )

        val result = h.repository.login("alice", "secret")

        assertTrue(result.isFailure)
        val state = h.sessionManager.observeSession().first()
        assertFalse("a failed profile fetch must not leave the session logged in", state.isLoggedIn)
        assertNull(state.username)
        assertNull(h.tokenStorage.stored)
        assertNull(h.sessionManager.bearerToken())
    }

    @Test
    fun `complete2faLogin clears the session when the post-login profile fetch fails`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(
                token = null,
                language = null,
                dateFormat = null,
                twoFactorRequired = true,
                pending2faCookie = "challenge-jwt"
            )
        )
        coEvery { h.apiClient.complete2faLogin("123456", "challenge-jwt") } returns Result.success(
            LoginResult(token = "jwt-2fa", language = "en", dateFormat = "eu")
        )
        coEvery { h.apiClient.currentUser() } returns Result.failure(
            ApiError.Client(500, "Internal server error")
        )
        h.repository.login("alice", "secret")

        val result = h.repository.complete2faLogin("123456")

        assertTrue(result.isFailure)
        val state = h.sessionManager.observeSession().first()
        assertFalse("a failed profile fetch must not leave the session logged in", state.isLoggedIn)
        assertNull(h.tokenStorage.stored)
        assertNull(h.sessionManager.bearerToken())
    }

    @Test
    fun `loginWithApiToken clears the session when the profile fetch fails`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.currentUser() } returns Result.failure(
            ApiError.Client(401, "Authorization token required")
        )

        val result = h.repository.loginWithApiToken("mycorrhizal_bad")

        assertTrue(result.isFailure)
        val state = h.sessionManager.observeSession().first()
        assertFalse("a failed profile fetch must not leave the session logged in", state.isLoggedIn)
        assertNull(h.tokenStorage.stored)
        assertNull(h.sessionManager.bearerToken())
    }

    @Test
    fun `loginWithApiToken stores the token and fetches profile`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.currentUser() } returns Result.success(
            UserProfile(id = 3, username = "bot", isAdmin = false)
        )

        val result = h.repository.loginWithApiToken("mycorrhizal_abc123")

        assertTrue(result.isSuccess)
        assertEquals("mycorrhizal_abc123", h.tokenStorage.stored)
        val state = h.sessionManager.observeSession().first()
        assertTrue(state.isLoggedIn)
        assertTrue(state.isApiToken)
    }

    // --- Issue #965: Android OIDC native-return exchange ---

    @Test
    fun `completeOidcNativeLogin returns the exchanged session token without persisting it`() =
        runTest {
            val h = Harness()
            coEvery { h.apiClient.exchangeOidcNativeCode("code-1", "verifier-1") } returns
                Result.success("jwt-from-exchange")

            val result = h.repository.completeOidcNativeLogin("code-1", "verifier-1")

            assertTrue(result.isSuccess)
            assertEquals("jwt-from-exchange", result.getOrThrow())
            // The Activity owns persistence for this flow; the repository must not
            // flip the session before the caller stores the token.
            assertNull(h.tokenStorage.stored)
            assertFalse(h.sessionManager.observeSession().first().isLoggedIn)
            coVerify(exactly = 1) { h.apiClient.exchangeOidcNativeCode("code-1", "verifier-1") }
        }

    @Test
    fun `completeOidcNativeLogin propagates a rejected code as a failure`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.exchangeOidcNativeCode(any(), any()) } returns
            Result.failure(ApiError.Client(401, "Invalid or expired authorization code"))

        val result = h.repository.completeOidcNativeLogin("bad-code", "verifier")

        assertTrue(result.isFailure)
        assertNull(h.tokenStorage.stored)
    }

    @Test
    fun `logout clears the session`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(token = "jwt-123", language = null, dateFormat = null)
        )
        coEvery { h.apiClient.currentUser() } returns Result.success(UserProfile(id = 1))
        h.repository.login("alice", "secret")

        h.repository.logout()

        assertEquals(null, h.tokenStorage.stored)
        assertFalse(h.sessionManager.observeSession().first().isLoggedIn)
    }

    // --- M25 ---

    @Test
    fun `updateLanguage patches the server and merges the language into the session`() = runTest {
        val h = Harness()
        h.sessionManager.setSession("https://crm.example.com", "jwt", SessionState(language = "en"))
        coEvery { h.apiClient.updateLanguage("de") } returns Result.success(
            com.mycorrhizal.crm.model.network.MessageResponse(
                message = "Language updated successfully"
            )
        )

        val result = h.repository.updateLanguage("de")

        assertTrue(result.isSuccess)
        coVerify { h.apiClient.updateLanguage("de") }
        assertEquals("de", h.sessionManager.observeSession().first().language)
    }

    @Test
    fun `updateLanguage propagates a server rejection`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.updateLanguage("xx") } returns Result.failure(
            ApiError.Client(400, "Invalid value for field 'language'")
        )

        val result = h.repository.updateLanguage("xx")

        assertTrue(result.isFailure)
        assertEquals(
            "Invalid value for field 'language'",
            (result.exceptionOrNull() as ApiError).displayMessage
        )
    }

    @Test
    fun `updateDateFormat patches the server and merges the format into the session`() = runTest {
        val h = Harness()
        h.sessionManager.setSession(
            "https://crm.example.com",
            "jwt",
            SessionState(dateFormat = "eu")
        )
        coEvery { h.apiClient.updateDateFormat("us") } returns Result.success(
            com.mycorrhizal.crm.model.network.MessageResponse(
                message = "Date format updated successfully"
            )
        )

        val result = h.repository.updateDateFormat("us")

        assertTrue(result.isSuccess)
        coVerify { h.apiClient.updateDateFormat("us") }
        assertEquals("us", h.sessionManager.observeSession().first().dateFormat)
    }

    // Issue #4442.
    @Test
    fun `updateTimeFormat patches the server and merges the format into the session`() = runTest {
        val h = Harness()
        h.sessionManager.setSession(
            "https://crm.example.com",
            "jwt",
            SessionState(dateFormat = "eu", timeFormat = "auto")
        )
        coEvery { h.apiClient.updateTimeFormat("24h") } returns
            Result.success(MessageResponse(message = "Time format updated successfully"))

        val result = h.repository.updateTimeFormat("24h")

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { h.apiClient.updateTimeFormat("24h") }
        val state = h.sessionManager.observeSession().first()
        assertEquals("24h", state.timeFormat)
        assertEquals("eu", state.dateFormat)
    }

    @Test
    fun `a refused updateTimeFormat keeps the session's format`() = runTest {
        val h = Harness()
        h.sessionManager.setSession(
            "https://crm.example.com",
            "jwt",
            SessionState(timeFormat = "12h")
        )
        val refusal = ApiError.Client(400, "Unsupported time format")
        coEvery { h.apiClient.updateTimeFormat("24h") } returns Result.failure(refusal)

        val result = h.repository.updateTimeFormat("24h")

        assertEquals(refusal, result.exceptionOrNull())
        assertEquals("12h", h.sessionManager.observeSession().first().timeFormat)
    }

    @Test
    fun `signing in puts the account's time format in the session`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(token = "jwt-123", language = null, dateFormat = null)
        )
        coEvery { h.apiClient.currentUser() } returns
            Result.success(UserProfile(id = 1, username = "alice", timeFormat = "24h"))

        h.repository.login("alice", "secret")

        assertEquals("24h", h.sessionManager.observeSession().first().timeFormat)
    }

    // --- T90 / issue #831: Mark as Me / Unmark as Me (Android parity) ---

    @Test
    fun `updateSelfContact patches the server and overwrites the pointer in the session`() =
        runTest {
            val h = Harness()
            h.sessionManager.setSession(
                "https://crm.example.com",
                "jwt",
                SessionState(selfContactVCardUid = null)
            )
            coEvery { h.apiClient.updateSelfContact("uid-1") } returns Result.success(
                MessageResponse(message = "Self contact updated")
            )

            val result = h.repository.updateSelfContact("uid-1")

            assertTrue(result.isSuccess)
            coVerify { h.apiClient.updateSelfContact("uid-1") }
            assertEquals("uid-1", h.sessionManager.observeSession().first().selfContactVCardUid)
        }

    @Test
    fun `updateSelfContact with null clears the pointer though a profile merge would keep it`() =
        runTest {
            val h = Harness()
            h.sessionManager.setSession(
                "https://crm.example.com",
                "jwt",
                SessionState(selfContactVCardUid = "uid-1")
            )
            coEvery { h.apiClient.updateSelfContact(null) } returns Result.success(
                MessageResponse(message = "Self contact cleared")
            )

            val result = h.repository.updateSelfContact(null)

            assertTrue(result.isSuccess)
            assertNull(h.sessionManager.observeSession().first().selfContactVCardUid)
        }

    @Test
    fun `updateSelfContact propagates a server rejection and leaves the session untouched`() =
        runTest {
            val h = Harness()
            h.sessionManager.setSession(
                "https://crm.example.com",
                "jwt",
                SessionState(selfContactVCardUid = "uid-1")
            )
            coEvery { h.apiClient.updateSelfContact("ghost") } returns Result.failure(
                ApiError.Client(404, "Contact not found")
            )

            val result = h.repository.updateSelfContact("ghost")

            assertTrue(result.isFailure)
            assertEquals("Not found", (result.exceptionOrNull() as ApiError).displayMessage)
            assertEquals("uid-1", h.sessionManager.observeSession().first().selfContactVCardUid)
        }

    // --- Issue #3897: re-reading the profile ---

    private suspend fun signedIn(uid: String?) = Harness().also {
        it.sessionManager.setSession(
            "https://crm.example.com",
            "jwt",
            SessionState(selfContactVCardUid = uid)
        )
    }

    private suspend fun Harness.selfUid() =
        sessionManager.observeSession().first().selfContactVCardUid

    private fun profile(uid: String?) = Result.success(
        UserProfile(id = 7, username = "alice", isAdmin = true, selfContactVCardUid = uid)
    )

    /** A GET /users/me that answers [answer] once [gate] completes. */
    private fun Harness.gatedRead(gate: CompletableDeferred<Unit>, answer: Result<UserProfile>) {
        coEvery { apiClient.currentUser() } coAnswers {
            gate.await()
            answer
        }
    }

    @Test
    fun `refreshProfile brings the server's profile into the session`() = runTest {
        val h = signedIn("uid-1")
        coEvery { h.apiClient.currentUser() } returns profile("uid-2")

        assertEquals(true, h.repository.refreshProfile().getOrNull())

        val state = h.sessionManager.observeSession().first()
        assertEquals("uid-2", state.selfContactVCardUid)
        assertEquals("alice", state.username)
        assertEquals(7, state.userId)
        assertTrue(state.isAdmin)
    }

    @Test
    fun `refreshProfile clears a pointer the server no longer has`() = runTest {
        val h = signedIn("uid-1")
        coEvery { h.apiClient.currentUser() } returns profile(null)

        h.repository.refreshProfile()

        assertNull(h.selfUid())
    }

    @Test
    fun `a failed refreshProfile leaves the session alone`() = runTest {
        val h = signedIn("uid-1")
        coEvery { h.apiClient.currentUser() } returns
            Result.failure(ApiError.Server(500, "boom"))

        assertTrue(h.repository.refreshProfile().isFailure)

        assertEquals("uid-1", h.selfUid())
    }

    @Test
    fun `a read that overlaps a clear cannot bring the old contact back`() = runTest {
        val h = signedIn("uid-1")
        val gate = CompletableDeferred<Unit>()
        h.gatedRead(gate, profile("uid-1"))
        coEvery { h.apiClient.updateSelfContact(null) } returns
            Result.success(MessageResponse(message = "cleared"))
        val read = async { h.repository.refreshProfile() }
        runCurrent()

        h.repository.updateSelfContact(null)
        gate.complete(Unit)
        assertEquals(false, read.await().getOrNull())

        assertNull(h.selfUid())
    }

    @Test
    fun `a read started while a new mark is in flight is discarded`() = runTest {
        val h = signedIn("uid-1")
        val gate = CompletableDeferred<Unit>()
        coEvery { h.apiClient.updateSelfContact("uid-2") } coAnswers {
            gate.await()
            Result.success(MessageResponse(message = "updated"))
        }
        coEvery { h.apiClient.currentUser() } returns profile(null)
        val mark = launch { h.repository.updateSelfContact("uid-2") }
        runCurrent()

        assertEquals(false, h.repository.refreshProfile().getOrNull())

        assertEquals("uid-1", h.selfUid())
        gate.complete(Unit)
        mark.join()
        assertEquals("uid-2", h.selfUid())
    }

    @Test
    fun `a read that lands after sign-out writes nothing`() = runTest {
        val h = signedIn("uid-1")
        val gate = CompletableDeferred<Unit>()
        h.gatedRead(gate, profile("uid-2"))
        val read = async { h.repository.refreshProfile() }
        runCurrent()

        h.repository.logout()
        gate.complete(Unit)
        assertEquals(false, read.await().getOrNull())

        assertNull(h.selfUid())
    }

    // --- Issue #832: Contact field settings (Android parity) ---

    @Test
    fun `getEnabledContactFields returns the raw stored list without touching the session`() =
        runTest {
            val h = Harness()
            h.sessionManager.setSession(
                "https://crm.example.com",
                "jwt",
                SessionState(enabledContactFields = null)
            )
            coEvery { h.apiClient.getEnabledContactFields() } returns Result.success(
                EnabledContactFieldsResponse(enabledContactFields = listOf("emails", "phones"))
            )

            val result = h.repository.getEnabledContactFields()

            assertTrue(result.isSuccess)
            assertEquals(listOf("emails", "phones"), result.getOrThrow())
            // A pure read — unlike updateEnabledContactFields, it must not merge into the session.
            assertNull(h.sessionManager.observeSession().first().enabledContactFields)
        }

    @Test
    fun `getFavoriteCountries returns the ordered list and leaves the session alone`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.getFavoriteCountries() } returns Result.success(
            FavoriteCountriesResponse(favoriteCountries = listOf("NZ", "JP"))
        )

        val result = h.repository.getFavoriteCountries()

        assertEquals(listOf("NZ", "JP"), result.getOrThrow())
    }

    @Test
    fun `getEnabledContactFields returns null when the user has never configured it`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.getEnabledContactFields() } returns Result.success(
            EnabledContactFieldsResponse(enabledContactFields = null)
        )

        val result = h.repository.getEnabledContactFields()

        assertTrue(result.isSuccess)
        assertNull(result.getOrThrow())
    }

    @Test
    fun `updateEnabledContactFields patches the server and stores the echoed list in the session`() =
        runTest {
            val h = Harness()
            h.sessionManager.setSession(
                "https://crm.example.com",
                "jwt",
                SessionState(enabledContactFields = null)
            )
            coEvery {
                h.apiClient.updateEnabledContactFields(
                    listOf("emails", "gender")
                )
            } returns Result.success(
                EnabledContactFieldsResponse(enabledContactFields = listOf("emails", "gender"))
            )

            val result = h.repository.updateEnabledContactFields(listOf("emails", "gender"))

            assertTrue(result.isSuccess)
            assertEquals(listOf("emails", "gender"), result.getOrThrow())
            coVerify { h.apiClient.updateEnabledContactFields(listOf("emails", "gender")) }
            assertEquals(
                listOf("emails", "gender"),
                h.sessionManager.observeSession().first().enabledContactFields
            )
        }

    @Test
    fun `updateEnabledContactFields with an empty list overwrites a previously populated session value`() =
        runTest {
            val h = Harness()
            h.sessionManager.setSession(
                "https://crm.example.com",
                "jwt",
                SessionState(enabledContactFields = listOf("emails", "phones"))
            )
            coEvery { h.apiClient.updateEnabledContactFields(emptyList()) } returns Result.success(
                EnabledContactFieldsResponse(enabledContactFields = emptyList())
            )

            val result = h.repository.updateEnabledContactFields(emptyList())

            assertTrue(result.isSuccess)
            assertEquals(emptyList<String>(), result.getOrThrow())
            assertEquals(
                emptyList<String>(),
                h.sessionManager.observeSession().first().enabledContactFields
            )
        }

    @Test
    fun `updateEnabledContactFields propagates a server failure and leaves the session untouched`() =
        runTest {
            val h = Harness()
            h.sessionManager.setSession(
                "https://crm.example.com",
                "jwt",
                SessionState(enabledContactFields = listOf("emails"))
            )
            coEvery {
                h.apiClient.updateEnabledContactFields(
                    listOf("phones")
                )
            } returns Result.failure(
                ApiError.Client(500, "Server error")
            )

            val result = h.repository.updateEnabledContactFields(listOf("phones"))

            assertTrue(result.isFailure)
            assertEquals(
                listOf("emails"),
                h.sessionManager.observeSession().first().enabledContactFields
            )
        }

    @Test
    fun `getHideEmptyFields returns the account default from the same GET`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.getEnabledContactFields() } returns Result.success(
            EnabledContactFieldsResponse(enabledContactFields = null, hideEmptyFields = true)
        )

        val result = h.repository.getHideEmptyFields()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow())
    }

    @Test
    fun `getHideEmptyFields propagates a server failure`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.getEnabledContactFields() } returns Result.failure(
            ApiError.Server(500, "boom")
        )

        assertTrue(h.repository.getHideEmptyFields().isFailure)
    }

    @Test
    fun `updateHideEmptyFields patches and returns the stored value`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.updateHideEmptyFields(true) } returns Result.success(
            HideEmptyFieldsResponse(hideEmptyFields = true)
        )

        val result = h.repository.updateHideEmptyFields(true)

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow())
        coVerify { h.apiClient.updateHideEmptyFields(true) }
    }

    @Test
    fun `updateHideEmptyFields propagates a server failure`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.updateHideEmptyFields(false) } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        assertTrue(h.repository.updateHideEmptyFields(false).isFailure)
    }

    // Issue #3895: the CardDAV/CalDAV account-password policy.
    @Test
    fun `updateDavPasswordPolicy sends the choice and returns the server's value`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.updateDavPasswordPolicy(true) } returns Result.success(true)
        coEvery { h.apiClient.updateDavPasswordPolicy(false) } returns Result.success(false)

        assertEquals(true, h.repository.updateDavPasswordPolicy(true).getOrThrow())
        assertEquals(false, h.repository.updateDavPasswordPolicy(false).getOrThrow())

        // The server has the last word, whatever was asked for.
        coEvery { h.apiClient.updateDavPasswordPolicy(true) } returns Result.success(false)
        assertEquals(false, h.repository.updateDavPasswordPolicy(true).getOrThrow())
    }

    @Test
    fun `updateDavPasswordPolicy failure arrives as an ApiError`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.updateDavPasswordPolicy(true) } returns Result.failure(
            UnknownHostException("crm.example.com")
        )

        val error = h.repository.updateDavPasswordPolicy(true).exceptionOrNull()

        assertTrue("$error", error is ApiError.Network)
    }

    @Test
    fun `changePassword delegates to the api client`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.changePassword("old", "new") } returns Result.success(
            com.mycorrhizal.crm.model.network.MessageResponse(
                message = "Password updated successfully"
            )
        )

        val result = h.repository.changePassword("old", "new")

        assertTrue(result.isSuccess)
        coVerify { h.apiClient.changePassword("old", "new") }
    }

    @Test
    fun `changePassword surfaces a wrong current password as the server message`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.changePassword("wrong", "new") } returns Result.failure(
            ApiError.Client(400, "Invalid value for field 'current_password'")
        )

        val result = h.repository.changePassword("wrong", "new")

        assertTrue(result.isFailure)
        assertEquals(
            "Invalid value for field 'current_password'",
            (result.exceptionOrNull() as ApiError).displayMessage
        )
    }

    // --- M26: registration + password reset ---

    @Test
    fun `register delegates to the api client and maps success to Unit`() = runTest {
        val h = Harness()
        coEvery {
            h.apiClient.register(
                "alice",
                "a@x.com",
                "hunter2hunter2"
            )
        } returns Result.success(
            com.mycorrhizal.crm.model.network.MessageResponse(
                message = "User registered successfully"
            )
        )

        val result = h.repository.register("alice", "a@x.com", "hunter2hunter2")

        assertTrue(result.isSuccess)
        coVerify { h.apiClient.register("alice", "a@x.com", "hunter2hunter2") }
    }

    @Test
    fun `register propagates a duplicate-account rejection`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.register(any(), any(), any()) } returns Result.failure(
            ApiError.Client(409, "User already exists")
        )

        val result = h.repository.register("alice", "a@x.com", "hunter2hunter2")

        assertTrue(result.isFailure)
        assertEquals("User already exists", (result.exceptionOrNull() as ApiError).displayMessage)
    }

    @Test
    fun `checkPasswordStrength returns the parsed verdict`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.checkPasswordStrength("short") } returns Result.success(
            com.mycorrhizal.crm.model.network.PasswordStrength(
                isValid = false,
                score = 1,
                feedback = "too weak"
            )
        )

        val result = h.repository.checkPasswordStrength("short")

        assertTrue(result.isSuccess)
        assertEquals(false, result.getOrThrow().isValid)
    }

    @Test
    fun `requestPasswordReset returns the server message`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.requestPasswordReset("a@x.com") } returns Result.success(
            com.mycorrhizal.crm.model.network.MessageResponse(
                message = "If an account exists, password reset instructions were sent"
            )
        )

        val result = h.repository.requestPasswordReset("a@x.com")

        assertTrue(result.isSuccess)
        assertEquals(
            "If an account exists, password reset instructions were sent",
            result.getOrThrow()
        )
    }

    @Test
    fun `confirmPasswordReset delegates to the api client`() = runTest {
        val h = Harness()
        coEvery {
            h.apiClient.confirmPasswordReset(
                "token-1",
                "newpass123"
            )
        } returns Result.success(
            com.mycorrhizal.crm.model.network.MessageResponse(
                message = "Password reset successful"
            )
        )

        val result = h.repository.confirmPasswordReset("token-1", "newpass123")

        assertTrue(result.isSuccess)
        coVerify { h.apiClient.confirmPasswordReset("token-1", "newpass123") }
    }

    // --- N8 two-factor login (issue #814) ---

    @Test
    fun `login on a 2fa account returns TwoFactorRequired and never establishes a session`() =
        runTest {
            val h = Harness()
            h.sessionManager.setServerUrl("https://crm.example.com")
            coEvery { h.apiClient.login("alice", "secret") } returns Result.success(
                LoginResult(
                    token = null,
                    language = null,
                    dateFormat = null,
                    twoFactorRequired = true,
                    pending2faCookie = "challenge-jwt"
                )
            )
            coEvery { h.apiClient.currentUser() } returns Result.success(UserProfile(id = 7))

            val result = h.repository.login("alice", "secret")

            assertTrue(result.isSuccess)
            assertEquals(LoginOutcome.TwoFactorRequired(), result.getOrThrow())
            // No session, and the profile was never fetched (there is no token yet).
            assertFalse(h.sessionManager.observeSession().first().isLoggedIn)
            coVerify(exactly = 0) { h.apiClient.currentUser() }
            assertNull(h.tokenStorage.stored)
        }

    // Issue #1293: `methods` flows through to the outcome; absent stays null (older server).
    @Test
    fun `login carries the enrolled methods into the TwoFactorRequired outcome`() = runTest {
        for (methods in listOf(
            null,
            listOf("totp"),
            listOf("webauthn"),
            listOf("totp", "webauthn"),
            listOf("hwkey")
        )) {
            val h = Harness()
            h.sessionManager.setServerUrl("https://crm.example.com")
            coEvery { h.apiClient.login("alice", "secret") } returns Result.success(
                LoginResult(
                    token = null,
                    language = null,
                    dateFormat = null,
                    twoFactorRequired = true,
                    pending2faCookie = "challenge-jwt",
                    methods = methods
                )
            )

            val outcome = h.repository.login("alice", "secret").getOrThrow()

            assertEquals(LoginOutcome.TwoFactorRequired(methods), outcome)
        }
    }

    @Test
    fun `complete2faLogin exchanges the pending challenge for a session`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(
                token = null,
                language = null,
                dateFormat = null,
                twoFactorRequired = true,
                pending2faCookie = "challenge-jwt"
            )
        )
        coEvery { h.apiClient.complete2faLogin("123456", "challenge-jwt") } returns Result.success(
            LoginResult(token = "jwt-2fa", language = "en", dateFormat = "eu")
        )
        coEvery { h.apiClient.currentUser() } returns Result.success(
            UserProfile(id = 7, username = "alice", isAdmin = true, language = "en")
        )

        val first = h.repository.login("alice", "secret")
        assertEquals(LoginOutcome.TwoFactorRequired(), first.getOrThrow())

        val result = h.repository.complete2faLogin("123456")

        assertTrue(result.isSuccess)
        assertEquals("jwt-2fa", h.tokenStorage.stored)
        assertEquals("jwt-2fa", h.sessionManager.bearerToken())
        val state = h.sessionManager.observeSession().first()
        assertTrue(state.isLoggedIn)
        assertEquals("alice", state.username)
    }

    @Test
    fun `complete2faLogin without an in-flight challenge fails fast with 401`() = runTest {
        val h = Harness()

        val result = h.repository.complete2faLogin("123456")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(401, (error as ApiError.Client).code)
        coVerify(exactly = 0) { h.apiClient.complete2faLogin(any(), any()) }
    }

    @Test
    fun `complete2faLogin keeps the challenge on a wrong code so the user can retry`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(
                token = null,
                language = null,
                dateFormat = null,
                twoFactorRequired = true,
                pending2faCookie = "challenge-jwt"
            )
        )
        coEvery { h.apiClient.complete2faLogin("000000", "challenge-jwt") } returns Result.failure(
            ApiError.Client(400, "Invalid value for field 'code'")
        )
        coEvery { h.apiClient.complete2faLogin("123456", "challenge-jwt") } returns Result.success(
            LoginResult(token = "jwt-2fa", language = null, dateFormat = null)
        )
        coEvery { h.apiClient.currentUser() } returns Result.success(UserProfile(id = 1))

        h.repository.login("alice", "secret")

        val wrong = h.repository.complete2faLogin("000000")
        assertTrue(wrong.isFailure)
        assertEquals(400, ((wrong.exceptionOrNull() as ApiError) as ApiError.Client).code)

        // The same pending challenge is still valid for a retry.
        val retry = h.repository.complete2faLogin("123456")
        assertTrue(retry.isSuccess)
    }

    @Test
    fun `an expired challenge clears the pending state so a retry restarts at step 1`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(
                token = null,
                language = null,
                dateFormat = null,
                twoFactorRequired = true,
                pending2faCookie = "challenge-jwt"
            )
        )
        coEvery { h.apiClient.complete2faLogin("123456", "challenge-jwt") } returns Result.failure(
            ApiError.Client(401, "Invalid or expired two-factor session. Please sign in again.")
        )

        h.repository.login("alice", "secret")

        val expired = h.repository.complete2faLogin("123456")
        assertTrue(expired.isFailure)
        assertEquals(401, ((expired.exceptionOrNull() as ApiError) as ApiError.Client).code)

        // The consumed challenge is gone: a second attempt must NOT hit the
        // server with the old cookie — it restarts at step 1.
        val retry = h.repository.complete2faLogin("654321")
        assertTrue(retry.isFailure)
        assertEquals(401, ((retry.exceptionOrNull() as ApiError) as ApiError.Client).code)
        coVerify(exactly = 1) { h.apiClient.complete2faLogin(any(), any()) }
    }

    // --- N8 two-factor management (issue #814) ---

    @Test
    fun `confirmTwoFactor enables 2fa, returns the recovery codes and keeps the reissued token`() =
        runTest {
            val h = Harness()
            h.sessionManager.setSession(
                "https://crm.example.com",
                "old-jwt",
                SessionState(isLoggedIn = true)
            )
            coEvery { h.apiClient.confirmTwoFactor("123456") } returns Result.success(
                ReissuedTokenResult(
                    value = TwoFactorConfirmResponse(
                        message = "Two-factor authentication enabled",
                        recoveryCodes = listOf("ABCDE-FGHIJ-KLMNO")
                    ),
                    reissuedToken = "reissued-jwt"
                )
            )

            val result = h.repository.confirmTwoFactor("123456")

            assertTrue(result.isSuccess)
            assertEquals(listOf("ABCDE-FGHIJ-KLMNO"), result.getOrThrow().recoveryCodes)
            // token_version was bumped — the re-issued token replaced the old JWT so
            // this session survives the mutation.
            assertEquals("reissued-jwt", h.sessionManager.bearerToken())
            assertEquals("reissued-jwt", h.tokenStorage.stored)
            assertTrue(h.sessionManager.observeSession().first().isLoggedIn)
        }

    @Test
    fun `confirmTwoFactor propagates an invalid code as Client 400`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.confirmTwoFactor("000000") } returns Result.failure(
            ApiError.Client(400, "Invalid value for field 'code'")
        )

        val result = h.repository.confirmTwoFactor("000000")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(400, (error as ApiError.Client).code)
    }

    @Test
    fun `disableTwoFactor keeps the reissued token and reports the server message`() = runTest {
        val h = Harness()
        h.sessionManager.setSession(
            "https://crm.example.com",
            "old-jwt",
            SessionState(isLoggedIn = true)
        )
        coEvery { h.apiClient.disableTwoFactor("654321") } returns Result.success(
            ReissuedTokenResult(
                value = MessageResponse(message = "Two-factor authentication disabled"),
                reissuedToken = "reissued-jwt-2"
            )
        )

        val result = h.repository.disableTwoFactor("654321")

        assertTrue(result.isSuccess)
        assertEquals("Two-factor authentication disabled", result.getOrThrow().message)
        assertEquals("reissued-jwt-2", h.sessionManager.bearerToken())
    }

    @Test
    fun `setupTwoFactor surfaces the oidc 403 message for display`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.setupTwoFactor() } returns Result.failure(
            ApiError.Client(
                403,
                "Two-factor authentication is unavailable for accounts that sign in with SSO"
            )
        )

        val result = h.repository.setupTwoFactor()

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertEquals(403, (error as ApiError.Client).code)
    }

    @Test
    fun `regenerateRecoveryCodes replaces the codes`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.regenerateRecoveryCodes("123456") } returns Result.success(
            ReissuedTokenResult(
                value = TwoFactorConfirmResponse(recoveryCodes = listOf("NEW-A")),
                reissuedToken = null
            )
        )

        val result = h.repository.regenerateRecoveryCodes(SecondFactorProof.Code("123456"))

        assertTrue(result.isSuccess)
        assertEquals(listOf("NEW-A"), result.getOrThrow().recoveryCodes)
    }

    @Test
    fun `getTwoFactorStatus reports the enabled flag`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.getTwoFactorStatus() } returns Result.success(
            com.mycorrhizal.crm.model.network.TwoFactorStatusResponse(enabled = true)
        )

        val result = h.repository.getTwoFactorStatus()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().enabled)
    }

    // --- Issue #1293 passkey alternative to the code step ---

    private fun Harness.stubPasskeyPending() {
        coEvery { apiClient.login(any(), any()) } returns Result.success(
            LoginResult(
                token = null,
                language = null,
                dateFormat = null,
                twoFactorRequired = true,
                pending2faCookie = "challenge-jwt",
                methods = listOf("webauthn")
            )
        )
    }

    @Test
    fun `beginPasskeyLogin sends the private pending challenge and returns the options`() =
        runTest {
            val h = Harness()
            h.stubPasskeyPending()
            coEvery {
                h.apiClient.webauthnLoginBegin(
                    "challenge-jwt"
                )
            } returns Result.success("""{"publicKey":{}}""")

            h.repository.login("alice", "secret")
            val options = h.repository.beginPasskeyLogin()

            assertEquals("""{"publicKey":{}}""", options.getOrThrow())
        }

    @Test
    fun `beginPasskeyLogin without an in-flight challenge fails fast with 401`() = runTest {
        val h = Harness()

        val result = h.repository.beginPasskeyLogin()

        assertEquals(401, ((result.exceptionOrNull() as ApiError) as ApiError.Client).code)
        coVerify(exactly = 0) { h.apiClient.webauthnLoginBegin(any()) }
    }

    @Test
    fun `an expired challenge at begin clears the pending state`() = runTest {
        val h = Harness()
        h.stubPasskeyPending()
        coEvery {
            h.apiClient.webauthnLoginBegin(
                "challenge-jwt"
            )
        } returns Result.failure(ApiError.Client(401, "expired"))

        h.repository.login("alice", "secret")
        assertEquals(
            401,
            ((h.repository.beginPasskeyLogin().exceptionOrNull() as ApiError) as ApiError.Client).code
        )

        // Gone for good: the next attempt never reaches the server, and a code can't use it either.
        assertTrue(h.repository.beginPasskeyLogin().isFailure)
        assertTrue(h.repository.complete2faLogin("123456").isFailure)
        coVerify(exactly = 1) { h.apiClient.webauthnLoginBegin(any()) }
        coVerify(exactly = 0) { h.apiClient.complete2faLogin(any(), any()) }
    }

    @Test
    fun `a non-401 begin failure keeps the pending challenge`() = runTest {
        val h = Harness()
        h.stubPasskeyPending()
        coEvery {
            h.apiClient.webauthnLoginBegin(
                "challenge-jwt"
            )
        } returns Result.failure(ApiError.Client(409, "No passkey"))
        coEvery { h.apiClient.complete2faLogin("123456", "challenge-jwt") } returns Result.success(
            LoginResult(token = "jwt-code", language = null, dateFormat = null)
        )
        coEvery { h.apiClient.currentUser() } returns Result.success(UserProfile(id = 1))

        h.repository.login("alice", "secret")
        assertEquals(
            409,
            ((h.repository.beginPasskeyLogin().exceptionOrNull() as ApiError) as ApiError.Client).code
        )

        // The recovery-code path is still reachable after a passkey failure.
        assertTrue(h.repository.complete2faLogin("123456").isSuccess)
    }

    @Test
    fun `completePasskeyLogin persists the session exactly like complete2faLogin`() = runTest {
        val viaPasskey = Harness()
        viaPasskey.sessionManager.setServerUrl("https://crm.example.com")
        viaPasskey.stubPasskeyPending()
        coEvery {
            viaPasskey.apiClient.webauthnLoginFinish(
                "{assertion}",
                "challenge-jwt"
            )
        } returns Result.success(
            LoginResult(token = "jwt-2fa", language = "en", dateFormat = "eu")
        )
        val viaCode = Harness()
        viaCode.sessionManager.setServerUrl("https://crm.example.com")
        viaCode.stubPasskeyPending()
        coEvery {
            viaCode.apiClient.complete2faLogin(
                "123456",
                "challenge-jwt"
            )
        } returns Result.success(
            LoginResult(token = "jwt-2fa", language = "en", dateFormat = "eu")
        )
        val profile = UserProfile(
            id = 7,
            username = "alice",
            isAdmin = true,
            language = "en",
            dateFormat = "eu"
        )
        coEvery { viaPasskey.apiClient.currentUser() } returns Result.success(profile)
        coEvery { viaCode.apiClient.currentUser() } returns Result.success(profile)

        viaPasskey.repository.login("alice", "secret")
        viaCode.repository.login("alice", "secret")
        assertTrue(viaPasskey.repository.completePasskeyLogin("{assertion}").isSuccess)
        assertTrue(viaCode.repository.complete2faLogin("123456").isSuccess)

        assertEquals(viaCode.tokenStorage.stored, viaPasskey.tokenStorage.stored)
        assertEquals("jwt-2fa", viaPasskey.sessionManager.bearerToken())
        assertEquals(
            viaCode.sessionManager.observeSession().first(),
            viaPasskey.sessionManager.observeSession().first()
        )
        assertTrue(viaPasskey.sessionManager.observeSession().first().isLoggedIn)
    }

    @Test
    fun `completePasskeyLogin without an in-flight challenge fails fast with 401`() = runTest {
        val h = Harness()

        val result = h.repository.completePasskeyLogin("{assertion}")

        assertEquals(401, ((result.exceptionOrNull() as ApiError) as ApiError.Client).code)
        coVerify(exactly = 0) { h.apiClient.webauthnLoginFinish(any(), any()) }
    }

    @Test
    fun `a rejected assertion keeps the challenge so the user can retry or use a code`() = runTest {
        val h = Harness()
        h.stubPasskeyPending()
        coEvery {
            h.apiClient.webauthnLoginFinish(
                "{bad}",
                "challenge-jwt"
            )
        } returns Result.failure(
            ApiError.Client(401, "Passkey could not be verified")
        )
        coEvery {
            h.apiClient.webauthnLoginFinish(
                "{good}",
                "challenge-jwt"
            )
        } returns Result.success(
            LoginResult(token = "jwt-2fa", language = null, dateFormat = null)
        )
        coEvery { h.apiClient.currentUser() } returns Result.success(UserProfile(id = 1))

        h.repository.login("alice", "secret")
        val rejected = h.repository.completePasskeyLogin("{bad}")
        assertEquals(401, ((rejected.exceptionOrNull() as ApiError) as ApiError.Client).code)
        assertFalse(h.sessionManager.observeSession().first().isLoggedIn)

        assertTrue(h.repository.completePasskeyLogin("{good}").isSuccess)
    }

    @Test
    fun `completePasskeyLogin rolls the session back when the profile fetch fails`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        h.stubPasskeyPending()
        coEvery {
            h.apiClient.webauthnLoginFinish(
                "{assertion}",
                "challenge-jwt"
            )
        } returns Result.success(
            LoginResult(token = "jwt-2fa", language = null, dateFormat = null)
        )
        coEvery { h.apiClient.currentUser() } returns Result.failure(ApiError.Server(500, "boom"))

        h.repository.login("alice", "secret")
        val result = h.repository.completePasskeyLogin("{assertion}")

        assertTrue(result.isFailure)
        assertFalse(h.sessionManager.observeSession().first().isLoggedIn)
    }

    @Test
    fun `completePasskeyLogin fails when the server returns no token`() = runTest {
        val h = Harness()
        h.stubPasskeyPending()
        coEvery { h.apiClient.webauthnLoginFinish(any(), any()) } returns Result.success(
            LoginResult(token = null, language = null, dateFormat = null)
        )

        h.repository.login("alice", "secret")
        val result = h.repository.completePasskeyLogin("{assertion}")

        assertTrue((result.exceptionOrNull() as ApiError) is ApiError.Parse)
        assertFalse(h.sessionManager.observeSession().first().isLoggedIn)
    }

    // --- Discussion #2355 passwordless discoverable passkey ---

    @Test
    fun `beginPasswordlessPasskeyLogin maps the challenge`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.webauthnPasswordlessLoginBegin() } returns Result.success(
            PasswordlessLoginBegin("tok-1", """{"challenge":"abc"}""")
        )

        assertEquals(
            PasswordlessPasskeyChallenge("tok-1", """{"challenge":"abc"}"""),
            h.repository.beginPasswordlessPasskeyLogin().getOrThrow()
        )
    }

    @Test
    fun `beginPasswordlessPasskeyLogin surfaces a begin failure`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.webauthnPasswordlessLoginBegin() } returns Result.failure(
            ApiError.Client(409, "Passkeys not configured")
        )

        val error = h.repository.beginPasswordlessPasskeyLogin().exceptionOrNull() as ApiError
        assertEquals(409, (error as ApiError.Client).code)
        assertEquals("Passkeys not configured", error.message)
    }

    @Test
    fun `completePasswordlessPasskeyLogin persists the session and profile`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery {
            h.apiClient.webauthnPasswordlessLoginFinish("tok-1", "{assertion}")
        } returns Result.success(LoginResult(token = "jwt-pl", language = "en", dateFormat = "eu"))
        coEvery { h.apiClient.currentUser() } returns Result.success(
            UserProfile(id = 9, username = "alice", language = "en")
        )

        val result = h.repository.completePasswordlessPasskeyLogin(
            PasswordlessPasskeyChallenge("tok-1", """{"challenge":"abc"}"""),
            "{assertion}"
        )

        assertTrue(result.isSuccess)
        assertEquals("jwt-pl", h.sessionManager.bearerToken())
        assertTrue(h.sessionManager.observeSession().first().isLoggedIn)
    }

    @Test
    fun `completePasswordlessPasskeyLogin rolls back on a failed profile fetch`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery {
            h.apiClient.webauthnPasswordlessLoginFinish("tok-1", "{assertion}")
        } returns Result.success(LoginResult(token = "jwt-pl", language = null, dateFormat = null))
        coEvery { h.apiClient.currentUser() } returns Result.failure(ApiError.Server(500, "boom"))

        val result = h.repository.completePasswordlessPasskeyLogin(
            PasswordlessPasskeyChallenge("tok-1", "{}"),
            "{assertion}"
        )

        assertTrue(result.isFailure)
        assertFalse(h.sessionManager.observeSession().first().isLoggedIn)
    }

    @Test
    fun `completePasswordlessPasskeyLogin fails when no token is returned`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery {
            h.apiClient.webauthnPasswordlessLoginFinish(any(), any())
        } returns Result.success(LoginResult(token = null, language = null, dateFormat = null))

        val result = h.repository.completePasswordlessPasskeyLogin(
            PasswordlessPasskeyChallenge("tok-1", "{}"),
            "{assertion}"
        )

        assertTrue((result.exceptionOrNull() as ApiError) is ApiError.Parse)
        assertFalse(h.sessionManager.observeSession().first().isLoggedIn)
    }

    @Test
    fun `setupTwoFactor maps a code proof to a trimmed code`() = runTest {
        val h = Harness()
        val response = TwoFactorSetupResponse(secret = "S", otpauthUrl = "otpauth://x")
        coEvery { h.apiClient.setupTwoFactor(any(), any()) } returns Result.success(response)

        assertEquals(
            response,
            h.repository.setupTwoFactor(SecondFactorProof.Code(" AAAAA-BBBBB-CCCCC ")).getOrThrow()
        )

        coVerify { h.apiClient.setupTwoFactor("AAAAA-BBBBB-CCCCC", null) }
    }

    @Test
    fun `setupTwoFactor maps an assertion proof to its json`() = runTest {
        val h = Harness()
        coEvery { h.apiClient.setupTwoFactor(any(), any()) } returns
            Result.success(TwoFactorSetupResponse(secret = "S", otpauthUrl = "otpauth://x"))

        h.repository.setupTwoFactor(SecondFactorProof.Assertion("""{"id":"a"}"""))

        coVerify { h.apiClient.setupTwoFactor(null, """{"id":"a"}""") }
    }

    @Test
    fun `setupTwoFactor surfaces a rejected proof`() = runTest {
        val h = Harness()
        coEvery {
            h.apiClient.setupTwoFactor(
                any(),
                any()
            )
        } returns Result.failure(ApiError.Client(400, "Invalid code"))

        val error = h.repository.setupTwoFactor(SecondFactorProof.Code("0")).exceptionOrNull()

        assertEquals(400, (error as ApiError.Client).code)
    }

    @Test
    fun `loginWithDeviceGrant exchanges the grant and persists the session`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery { h.apiClient.exchangeDeviceSession("grant-token") } returns
            Result.success("jwt-grant")
        coEvery { h.apiClient.currentUser() } returns Result.success(
            UserProfile(id = 3, username = "alice", language = "en")
        )

        val result = h.repository.loginWithDeviceGrant("grant-token")

        assertTrue(result.isSuccess)
        assertEquals("jwt-grant", h.sessionManager.bearerToken())
        assertTrue(h.sessionManager.observeSession().first().isLoggedIn)
    }

    @Test
    fun `loginWithDeviceGrant rolls back on a failed profile fetch`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://crm.example.com")
        coEvery { h.apiClient.exchangeDeviceSession("grant-token") } returns
            Result.success("jwt-grant")
        coEvery { h.apiClient.currentUser() } returns Result.failure(ApiError.Server(500, "boom"))

        val result = h.repository.loginWithDeviceGrant("grant-token")

        assertTrue(result.isFailure)
        assertFalse(h.sessionManager.observeSession().first().isLoggedIn)
    }

    // --- Issue #4049: naming the stored device grant to the server after a sign-in ---------------

    private suspend fun signInHarness(userId: Int = 7) = Harness().also { h ->
        h.sessionManager.setServerUrl("https://crm.example.com")
        val login = LoginResult(token = "jwt-123", language = "en", dateFormat = "eu")
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(login)
        coEvery { h.apiClient.webauthnPasswordlessLoginFinish(any(), any()) } returns
            Result.success(login)
        coEvery { h.apiClient.exchangeDeviceSession(any()) } returns Result.success("jwt-123")
        coEvery { h.apiClient.currentUser() } returns
            Result.success(UserProfile(id = userId, username = "alice"))
    }

    private fun Harness.verifyLinkedAfterOwnerCheck() = coVerifyOrder {
        deviceGrants.clearIfOwnedByOtherUser(7)
        deviceGrants.linkStoredGrantToCurrentSession()
    }

    @Test
    fun `a password sign-in links the grant after the owner check`() = runTest {
        val h = signInHarness()

        h.repository.login("alice", "secret")

        h.verifyLinkedAfterOwnerCheck()
    }

    @Test
    fun `a second-factor sign-in links the grant`() = runTest {
        val h = signInHarness()
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(
                token = null,
                language = "en",
                dateFormat = "eu",
                twoFactorRequired = true,
                pending2faCookie = "pending"
            )
        )
        val done = LoginResult(token = "jwt-123", language = "en", dateFormat = "eu")
        coEvery { h.apiClient.complete2faLogin(any(), any()) } returns Result.success(done)
        h.repository.login("alice", "secret")

        h.repository.complete2faLogin("123456")

        h.verifyLinkedAfterOwnerCheck()
    }

    @Test
    fun `a second-factor passkey sign-in links the grant`() = runTest {
        val h = signInHarness()
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(
                token = null,
                language = "en",
                dateFormat = "eu",
                twoFactorRequired = true,
                pending2faCookie = "pending"
            )
        )
        val done = LoginResult(token = "jwt-123", language = "en", dateFormat = "eu")
        coEvery { h.apiClient.webauthnLoginFinish(any(), any()) } returns Result.success(done)
        h.repository.login("alice", "secret")

        h.repository.completePasskeyLogin("{}")

        h.verifyLinkedAfterOwnerCheck()
    }

    @Test
    fun `a passwordless passkey sign-in links the grant`() = runTest {
        val h = signInHarness()

        h.repository.completePasswordlessPasskeyLogin(
            PasswordlessPasskeyChallenge("ceremony", "{}"),
            "{}"
        )

        h.verifyLinkedAfterOwnerCheck()
    }

    @Test
    fun `API-token and device-grant sign-ins link nothing`() = runTest {
        val h = signInHarness()

        h.repository.loginWithApiToken("token")
        h.repository.loginWithDeviceGrant("grant")

        coVerify(exactly = 0) { h.deviceGrants.linkStoredGrantToCurrentSession() }
    }

    @Test
    fun `a sign-in without a user id links nothing`() = runTest {
        val h = signInHarness(userId = 0)

        h.repository.login("alice", "secret")

        coVerify(exactly = 0) { h.deviceGrants.linkStoredGrantToCurrentSession() }
    }

    // --- Issues #4170/#4172: a late response must not write into a newer session ---

    /**
     * Profile one holds "jwt-one"; runs [call], holds its response, runs
     * [disrupt] while it is in flight, then releases it.
     */
    private suspend fun <T> TestScope.lateResponse(
        stub: (Harness, CompletableDeferred<Unit>) -> Unit,
        disrupt: suspend (Harness) -> Unit,
        call: suspend (Harness) -> Result<T>
    ): Pair<Harness, Result<T>> {
        val h = Harness()
        h.sessionManager.setServerUrl("https://one.example.com")
        h.sessionManager.setSession(
            "https://one.example.com",
            "jwt-one",
            SessionState(userId = 1, username = "alice", isAdmin = true)
        )
        val gate = CompletableDeferred<Unit>()
        stub(h, gate)
        val pending = async { call(h) }
        runCurrent()
        disrupt(h)
        gate.complete(Unit)
        return h to pending.await()
    }

    private val secondProfileState = SessionState(
        userId = 2,
        username = "bob",
        language = "fr",
        dateFormat = "eu",
        selfContactVCardUid = "uid-b",
        enabledContactFields = listOf("email")
    )

    private suspend fun switchToSecondProfile(h: Harness) {
        val two = h.sessionManager.addRemoteProfile("Two", "https://two.example.com").id
        h.tokenStorage.tokens[two] = "jwt-two"
        h.sessionManager.switchProfile(two)
        h.sessionManager.setSession("https://two.example.com", "jwt-two", secondProfileState)
    }

    private suspend fun signInAsAnotherUser(h: Harness) {
        h.repository.logout()
        h.sessionManager.setSession("https://one.example.com", "jwt-two", secondProfileState)
    }

    private suspend fun assertSecondSessionUntouched(h: Harness) {
        assertEquals("jwt-two", h.sessionManager.bearerToken())
        assertEquals("jwt-two", h.tokenStorage.tokens[h.sessionManager.activeProfileId()])
        val state = h.sessionManager.observeSession().first()
        assertEquals(2, state.userId)
        assertEquals("bob", state.username)
        assertFalse(state.isAdmin)
        assertEquals("fr", state.language)
        assertEquals("eu", state.dateFormat)
        assertEquals("uid-b", state.selfContactVCardUid)
        assertEquals(listOf("email"), state.enabledContactFields)
    }

    // --- Issue #4283: a sign-in's late profile fetch belongs only to that sign-in ---

    private fun stubLateProfile(
        h: Harness,
        gate: CompletableDeferred<Unit>,
        answer: Result<UserProfile>
    ) {
        coEvery { h.apiClient.login(any(), any()) } returns Result.success(
            LoginResult(token = "jwt-late", language = "en", dateFormat = "eu")
        )
        coEvery { h.apiClient.currentUser() } coAnswers {
            gate.await()
            answer
        }
    }

    @Test
    fun `a late failed profile fetch keeps the session that replaced the sign-in`() = runTest {
        val (h, result) = lateResponse(
            stub = { h, gate ->
                stubLateProfile(h, gate, Result.failure(ApiError.Client(500, "boom")))
            },
            disrupt = ::signInAsAnotherUser,
            call = { it.repository.login("alice", "secret") }
        )

        assertTrue(result.isFailure)
        assertSecondSessionUntouched(h)
    }

    @Test
    fun `a late successful profile fetch writes nothing`() = runTest {
        val (h, result) = lateResponse(
            stub = { h, gate ->
                stubLateProfile(h, gate, Result.success(UserProfile(id = 1, username = "alice")))
            },
            disrupt = ::switchToSecondProfile,
            call = { it.repository.login("alice", "secret") }
        )

        assertTrue(result.isSuccess)
        assertSecondSessionUntouched(h)
        coVerify(exactly = 0) { h.deviceGrants.clearIfOwnedByOtherUser(any()) }
        coVerify(exactly = 0) { h.deviceGrants.linkStoredGrantToCurrentSession() }
    }

    @Test
    fun `a session replaced during the grant owner check is not overwritten`() = runTest {
        val h = Harness()
        h.sessionManager.setServerUrl("https://one.example.com")
        stubLateProfile(
            h,
            CompletableDeferred(Unit),
            Result.success(UserProfile(id = 1, username = "alice"))
        )
        coEvery { h.deviceGrants.clearIfOwnedByOtherUser(1) } coAnswers { signInAsAnotherUser(h) }

        val result = h.repository.login("alice", "secret")

        assertTrue(result.isSuccess)
        assertSecondSessionUntouched(h)
        coVerify(exactly = 0) { h.deviceGrants.linkStoredGrantToCurrentSession() }
    }

    private fun reissued() = Result.success(
        ReissuedTokenResult(TwoFactorConfirmResponse(recoveryCodes = emptyList()), "stale-jwt")
    )

    private fun stubConfirm(h: Harness, gate: CompletableDeferred<Unit>) {
        coEvery { h.apiClient.confirmTwoFactor("1") } coAnswers {
            gate.await()
            reissued()
        }
    }

    private fun stubDisable(h: Harness, gate: CompletableDeferred<Unit>) {
        coEvery { h.apiClient.disableTwoFactor("1") } coAnswers {
            gate.await()
            Result.success(ReissuedTokenResult(MessageResponse("ok"), "stale-jwt"))
        }
    }

    private fun stubRegenerate(h: Harness, gate: CompletableDeferred<Unit>) {
        coEvery { h.apiClient.regenerateRecoveryCodes("1") } coAnswers {
            gate.await()
            reissued()
        }
    }

    @Test
    fun `a confirmTwoFactor reissue cannot overwrite a newer login`() = runTest {
        val (h, result) = lateResponse(::stubConfirm, ::signInAsAnotherUser) {
            it.repository.confirmTwoFactor("1")
        }

        assertTrue(result.isSuccess)
        assertSecondSessionUntouched(h)
    }

    @Test
    fun `a confirmTwoFactor reissue cannot overwrite another profile`() = runTest {
        val (h, result) = lateResponse(::stubConfirm, ::switchToSecondProfile) {
            it.repository.confirmTwoFactor("1")
        }

        assertTrue(result.isSuccess)
        assertSecondSessionUntouched(h)
    }

    @Test
    fun `a disableTwoFactor reissue cannot overwrite a newer login`() = runTest {
        val (h, result) = lateResponse(::stubDisable, ::signInAsAnotherUser) {
            it.repository.disableTwoFactor("1")
        }

        assertTrue(result.isSuccess)
        assertSecondSessionUntouched(h)
    }

    @Test
    fun `a disableTwoFactor reissue cannot overwrite another profile`() = runTest {
        val (h, result) = lateResponse(::stubDisable, ::switchToSecondProfile) {
            it.repository.disableTwoFactor("1")
        }

        assertTrue(result.isSuccess)
        assertSecondSessionUntouched(h)
    }

    @Test
    fun `a regenerateRecoveryCodes reissue cannot overwrite a newer login`() = runTest {
        val (h, result) = lateResponse(::stubRegenerate, ::signInAsAnotherUser) {
            it.repository.regenerateRecoveryCodes(SecondFactorProof.Code("1"))
        }

        assertTrue(result.isSuccess)
        assertSecondSessionUntouched(h)
    }

    @Test
    fun `a regenerateRecoveryCodes reissue cannot overwrite another profile`() = runTest {
        val (h, result) = lateResponse(::stubRegenerate, ::switchToSecondProfile) {
            it.repository.regenerateRecoveryCodes(SecondFactorProof.Code("1"))
        }

        assertTrue(result.isSuccess)
        assertSecondSessionUntouched(h)
    }

    @Test
    fun `a reissue that arrives after sign-out stores nothing`() = runTest {
        val (h, result) = lateResponse(::stubConfirm, { it.repository.logout() }) {
            it.repository.confirmTwoFactor("1")
        }

        assertTrue(result.isSuccess)
        assertNull(h.sessionManager.bearerToken())
        assertTrue(h.tokenStorage.tokens.isEmpty())
        assertFalse(h.sessionManager.observeSession().first().isLoggedIn)
    }

    private fun stubLanguage(h: Harness, gate: CompletableDeferred<Unit>) {
        coEvery { h.apiClient.updateLanguage("de") } coAnswers {
            gate.await()
            Result.success(MessageResponse("ok"))
        }
    }

    @Test
    fun `an update language response after a profile switch leaves the new profile alone`() =
        runTest {
            val (h, result) = lateResponse(::stubLanguage, ::switchToSecondProfile) {
                it.repository.updateLanguage("de")
            }

            assertTrue(result.isSuccess)
            assertSecondSessionUntouched(h)
        }

    @Test
    fun `an update date format response after a profile switch leaves the new profile alone`() =
        runTest {
            val (h, result) = lateResponse(
                { h, gate ->
                    coEvery { h.apiClient.updateDateFormat("us") } coAnswers {
                        gate.await()
                        Result.success(MessageResponse("ok"))
                    }
                },
                ::switchToSecondProfile
            ) { it.repository.updateDateFormat("us") }

            assertTrue(result.isSuccess)
            assertSecondSessionUntouched(h)
        }

    @Test
    fun `an update time format response after a profile switch leaves the new profile alone`() =
        runTest {
            val (h, result) = lateResponse(
                { h, gate ->
                    coEvery { h.apiClient.updateTimeFormat("24h") } coAnswers {
                        gate.await()
                        Result.success(MessageResponse("ok"))
                    }
                },
                ::switchToSecondProfile
            ) { it.repository.updateTimeFormat("24h") }

            assertTrue(result.isSuccess)
            assertSecondSessionUntouched(h)
            assertNull(h.sessionManager.observeSession().first().timeFormat)
        }

    @Test
    fun `an update self-contact response after a profile switch leaves the new profile alone`() =
        runTest {
            val (h, result) = lateResponse(
                { h, gate ->
                    coEvery { h.apiClient.updateSelfContact("uid-a") } coAnswers {
                        gate.await()
                        Result.success(MessageResponse("ok"))
                    }
                },
                ::switchToSecondProfile
            ) { it.repository.updateSelfContact("uid-a") }

            assertTrue(result.isSuccess)
            assertSecondSessionUntouched(h)
        }

    @Test
    fun `an update enabled fields response after a profile switch leaves the new profile alone`() =
        runTest {
            val (h, result) = lateResponse(
                { h, gate ->
                    coEvery { h.apiClient.updateEnabledContactFields(listOf("phone")) } coAnswers {
                        gate.await()
                        Result.success(
                            EnabledContactFieldsResponse(enabledContactFields = listOf("phone"))
                        )
                    }
                },
                ::switchToSecondProfile
            ) { it.repository.updateEnabledContactFields(listOf("phone")) }

            assertEquals(listOf("phone"), result.getOrThrow())
            assertSecondSessionUntouched(h)
        }

    @Test
    fun `a profile read that completes after logout writes nothing`() = runTest {
        val (h, result) = lateResponse(
            { h, gate -> h.gatedRead(gate, profile("uid-a")) },
            { it.repository.logout() }
        ) { it.repository.refreshProfile() }

        assertEquals(false, result.getOrNull())
        val state = h.sessionManager.observeSession().first()
        assertNull(state.userId)
        assertNull(state.username)
        assertNull(state.selfContactVCardUid)
        assertNull(h.sessionManager.activeProfile()?.lastUserId)
    }

    @Test
    fun `a profile read that completes while logout is tearing down writes nothing`() = runTest {
        val teardownGate = CompletableDeferred<Unit>()
        val manager = DefaultSessionManager(
            FakeTokenStorage(),
            FakeSessionPrefsStorage(),
            sessionTeardown = { teardownGate.await() }
        )
        val apiClient = mockk<ApiClient>()
        val repository = AuthRepositoryImpl(apiClient, manager, mockk(relaxed = true))
        manager.setSession("https://one.example.com", "jwt-one", SessionState())
        val readGate = CompletableDeferred<Unit>()
        coEvery { apiClient.currentUser() } coAnswers {
            readGate.await()
            profile("uid-a")
        }
        val read = async { repository.refreshProfile() }
        runCurrent()
        val signOut = launch { repository.logout() }
        runCurrent()

        readGate.complete(Unit)
        runCurrent()
        teardownGate.complete(Unit)
        signOut.join()

        assertEquals(false, read.await().getOrNull())
        assertNull(manager.observeSession().first().userId)
        assertNull(manager.observeSession().first().username)
        assertNull(manager.activeProfile()?.lastUserId)
    }

    // Issue #4173: the two session writes of one login must not end it.
    @Test
    fun `a normal login runs no teardown and no cache wipe`() = runTest {
        var teardowns = 0
        var wipes = 0
        val apiClient = mockk<ApiClient>()
        val session = DefaultSessionManager(
            FakeTokenStorage(),
            FakeSessionPrefsStorage(),
            localDataCleaner = object : SessionDataCleaner {
                override suspend fun clear() {
                    wipes++
                }

                override suspend fun clearKeepingOutbox() {
                    wipes++
                }
                override suspend fun clearKeepingQueue() {
                    wipes++
                }
            },
            sessionTeardown = { teardowns++ }
        )
        val repository = AuthRepositoryImpl(apiClient, session, mockk(relaxed = true))
        session.setServerUrl("https://crm.example.com")
        coEvery { apiClient.login(any(), any()) } returns Result.success(
            LoginResult(token = "jwt-123", language = "en", dateFormat = "eu")
        )
        coEvery { apiClient.currentUser() } returns Result.success(UserProfile(id = 7))

        assertTrue(repository.login("alice", "secret").isSuccess)

        assertEquals(0, teardowns)
        assertEquals(0, wipes)
    }

    // Issue #4177.
    @Test
    fun `a login fails while the previous account's cache cannot be wiped`() = runTest {
        val apiClient = mockk<ApiClient>()
        val session = DefaultSessionManager(
            FakeTokenStorage(),
            FakeSessionPrefsStorage(),
            localDataCleaner = object : SessionDataCleaner {
                override suspend fun clear(): Unit = throw IllegalStateException("disk")
                override suspend fun clearKeepingOutbox(): Unit = throw IllegalStateException()
                override suspend fun clearKeepingQueue(): Unit = throw IllegalStateException()
            }
        )
        val repository = AuthRepositoryImpl(apiClient, session, mockk(relaxed = true))
        session.setSession("https://crm.example.com", "jwt-old", SessionState(userId = 1))
        session.clearSession()
        coEvery { apiClient.login(any(), any()) } returns Result.success(
            LoginResult(token = "jwt-123", language = null, dateFormat = null)
        )

        val result = repository.login("alice", "secret")

        assertTrue(result.exceptionOrNull() is ApiError.Unknown)
        assertNull(session.bearerToken())
        coVerify(exactly = 0) { apiClient.currentUser() }
    }

    // Issue #4326: a password change ends the session as an expiry does, not as a sign-out.
    @Test
    fun `ending a session keeping unsent data does not run the full wipe`() = runTest {
        val sessionManager = mockk<SessionManager>(relaxed = true)
        val repository = AuthRepositoryImpl(mockk(), sessionManager, mockk())

        repository.endSessionKeepingUnsent()

        coVerify { sessionManager.clearSession(true, true) }
    }
}
