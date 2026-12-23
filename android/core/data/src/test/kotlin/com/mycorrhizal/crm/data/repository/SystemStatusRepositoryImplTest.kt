package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.domain.repository.SystemStatusRepository
import com.mycorrhizal.crm.model.network.SystemStatusResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #3903: reading the operational snapshot. */
class SystemStatusRepositoryImplTest {

    private val apiClient = mockk<ApiClient>()
    private val repository: SystemStatusRepository = SystemStatusRepositoryImpl(apiClient)

    @Test
    fun `each get asks the server, nothing is cached`() = runTest {
        val first = mockk<SystemStatusResponse>()
        val second = mockk<SystemStatusResponse>()
        coEvery { apiClient.getSystemStatus() } returnsMany
            listOf(Result.success(first), Result.success(second))

        assertSame(first, repository.get().getOrThrow())
        assertSame(second, repository.get().getOrThrow())

        coVerify(exactly = 2) { apiClient.getSystemStatus() }
        confirmVerified(apiClient)
    }

    @Test
    fun `an API error is passed on as it is`() = runTest {
        val error = ApiError.Client(403, "Admin access required")
        coEvery { apiClient.getSystemStatus() } returns Result.failure(error)

        assertSame(error, repository.get().exceptionOrNull())
    }

    @Test
    fun `any other failure becomes an ApiError`() = runTest {
        coEvery { apiClient.getSystemStatus() } returns Result.failure(IOException("offline"))

        val error = repository.get().exceptionOrNull()
        assertTrue("was $error", error is ApiError.Network)
    }
}
