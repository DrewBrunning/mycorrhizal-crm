package com.mycorrhizal.crm.data.auth

import com.mycorrhizal.crm.data.session.DeviceGrantTokenStorage
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.LocalAuthSettingsRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Issue #4049: after an interactive login the stored device grant is named to the server, so
 * revoking that session also revokes biometric sign-in. Best-effort: it never fails or delays the
 * login, and the grant only goes to the server it was enrolled on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeviceGrantLinkTest {

    private class Harness(
        scope: TestScope,
        grant: String? = "grant-token",
        boundUrl: String? = URL,
        kind: ServerProfileKind = ServerProfileKind.Remote(URL),
        bearer: String? = "jwt-1"
    ) {
        val api = mockk<ApiClient>()
        val storage = mockk<DeviceGrantTokenStorage>(relaxed = true)
        val sessionManager = mockk<SessionManager>()
        val manager = DeviceGrantManager(
            api,
            storage,
            mockk<LocalAuthSettingsRepository>(relaxed = true),
            sessionManager,
            scope
        )

        init {
            coEvery { sessionManager.activeProfile() } returns
                ServerProfile(id = "p1", kind = kind, label = "server")
            coEvery { sessionManager.activeProfileId() } returns "p1"
            every { sessionManager.bearerToken() } returns bearer
            every { sessionManager.observeSession() } returns
                kotlinx.coroutines.flow.flowOf(SessionState())
            coEvery { storage.loadToken("p1") } returns grant
            coEvery { storage.loadServerUrl("p1") } returns boundUrl
            coEvery { api.linkDeviceGrant(any(), any(), any()) } returns Result.success(Unit)
        }
    }

    @Test
    fun `a stored grant is linked to the current session`() = runTest {
        val h = Harness(this)

        h.manager.linkStoredGrantToCurrentSession()
        advanceUntilIdle()

        coVerify(exactly = 1) { h.api.linkDeviceGrant("grant-token", URL, "jwt-1") }
    }

    @Test
    fun `nothing is linked without a stored grant`() = runTest {
        val h = Harness(this, grant = null)

        h.manager.linkStoredGrantToCurrentSession()
        advanceUntilIdle()

        coVerify(exactly = 0) { h.api.linkDeviceGrant(any(), any(), any()) }
    }

    @Test
    fun `a refused link keeps the grant and does not bind it`() = runTest {
        val h = Harness(this, boundUrl = null)
        coEvery { h.api.linkDeviceGrant(any(), any(), any()) } returns
            Result.failure(ApiError.Client(404, "not found"))

        h.manager.linkStoredGrantToCurrentSession()
        advanceUntilIdle()

        coVerify(exactly = 0) { h.storage.clear(any()) }
        coVerify(exactly = 0) { h.storage.saveServerUrl(any(), any()) }
    }

    @Test
    fun `an unreadable grant store does not fail the caller`() = runTest {
        val h = Harness(this)
        coEvery { h.storage.loadToken("p1") } throws SecurityException("keystore")

        h.manager.linkStoredGrantToCurrentSession()
        advanceUntilIdle()

        coVerify(exactly = 0) { h.api.linkDeviceGrant(any(), any(), any()) }
    }

    @Test
    fun `the caller does not wait for the server`() = runTest {
        val h = Harness(this)
        val reached = CompletableDeferred<Unit>()
        coEvery { h.api.linkDeviceGrant(any(), any(), any()) } coAnswers {
            reached.complete(Unit)
            awaitCancellation()
        }

        h.manager.linkStoredGrantToCurrentSession()
        reached.await()

        coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.cancel() }
    }

    @Test
    fun `a grant enrolled on another server is not sent`() = runTest {
        val h = Harness(this, boundUrl = "https://old.example.com")

        h.manager.linkStoredGrantToCurrentSession()
        advanceUntilIdle()

        coVerify(exactly = 0) { h.api.linkDeviceGrant(any(), any(), any()) }
    }

    @Test
    fun `a grant from before the server was recorded is linked and then bound`() = runTest {
        val h = Harness(this, boundUrl = null)

        h.manager.linkStoredGrantToCurrentSession()
        advanceUntilIdle()

        coVerify { h.api.linkDeviceGrant("grant-token", URL, "jwt-1") }
        coVerify { h.storage.saveServerUrl("p1", URL) }
    }

    @Test
    fun `an API-token sign-in links nothing`() = runTest {
        val h = Harness(this, bearer = SessionState.API_TOKEN_PREFIX + "abc")

        h.manager.linkStoredGrantToCurrentSession()
        advanceUntilIdle()

        coVerify(exactly = 0) { h.api.linkDeviceGrant(any(), any(), any()) }
    }

    @Test
    fun `the on-device server links nothing`() = runTest {
        val h = Harness(this, kind = ServerProfileKind.Local)

        h.manager.linkStoredGrantToCurrentSession()
        advanceUntilIdle()

        coVerify(exactly = 0) { h.api.linkDeviceGrant(any(), any(), any()) }
    }

    @Test
    fun `a signed-out session links nothing`() = runTest {
        val h = Harness(this, bearer = null)

        h.manager.linkStoredGrantToCurrentSession()
        advanceUntilIdle()

        coVerify(exactly = 0) { h.api.linkDeviceGrant(any(), any(), any()) }
    }

    private companion object {
        const val URL = "https://crm.example.com"
    }
}
