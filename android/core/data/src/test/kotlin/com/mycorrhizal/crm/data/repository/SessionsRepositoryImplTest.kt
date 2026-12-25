package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.domain.repository.SessionsRepository
import com.mycorrhizal.crm.model.network.SessionInfo
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #3896: the active-session list, one revoke and "revoke the others". */
class SessionsRepositoryImplTest {

    private val apiClient = mockk<ApiClient>()
    private val repository: SessionsRepository = SessionsRepositoryImpl(apiClient)

    @Test
    fun `list returns the server's sessions in its order`() = runTest {
        val sessions = listOf(
            SessionInfo(id = "sid-phone"),
            SessionInfo(id = "sid-this", current = true)
        )
        coEvery { apiClient.listSessions() } returns Result.success(sessions)

        assertEquals(sessions, repository.list().getOrThrow())
    }

    @Test
    fun `revoke forwards the id and touches nothing else`() = runTest {
        coEvery { apiClient.revokeSession("sid-phone") } returns Result.success(Unit)

        assertTrue(repository.revoke("sid-phone").isSuccess)

        coVerify(exactly = 1) { apiClient.revokeSession("sid-phone") }
        confirmVerified(apiClient)
    }

    @Test
    fun `revokeOthers returns the server's count`() = runTest {
        coEvery { apiClient.revokeOtherSessions() } returns Result.success(2)

        assertEquals(2, repository.revokeOthers().getOrThrow())

        coVerify(exactly = 1) { apiClient.revokeOtherSessions() }
        confirmVerified(apiClient)
    }

    @Test
    fun `an API error is passed on as it is`() = runTest {
        val error = ApiError.Server(500, "boom")
        coEvery { apiClient.listSessions() } returns Result.failure(error)
        coEvery { apiClient.revokeSession(any()) } returns Result.failure(error)
        coEvery { apiClient.revokeOtherSessions() } returns Result.failure(error)

        assertSame(error, repository.list().exceptionOrNull())
        assertSame(error, repository.revoke("sid-phone").exceptionOrNull())
        assertSame(error, repository.revokeOthers().exceptionOrNull())
    }

    @Test
    fun `any other failure becomes an ApiError`() = runTest {
        val offline = IOException("offline")
        coEvery { apiClient.listSessions() } returns Result.failure(offline)
        coEvery { apiClient.revokeSession(any()) } returns Result.failure(offline)
        coEvery { apiClient.revokeOtherSessions() } returns Result.failure(offline)

        listOf(
            repository.list(),
            repository.revoke("sid-phone"),
            repository.revokeOthers()
        ).forEach { result ->
            val error = result.exceptionOrNull()
            assertTrue("was $error", error is ApiError.Network)
        }
    }
}
