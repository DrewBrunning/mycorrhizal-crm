package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.domain.repository.BirthdayFilterRepository
import com.mycorrhizal.crm.model.network.BirthdayFilter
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

/** Issue #3899: reading and replacing the birthday filter. */
class BirthdayFilterRepositoryImplTest {

    private val apiClient = mockk<ApiClient>()
    private val repository: BirthdayFilterRepository = BirthdayFilterRepositoryImpl(apiClient)

    private val family = BirthdayFilter("include", listOf("c1"))

    @Test
    fun `get returns the server's filter`() = runTest {
        coEvery { apiClient.getBirthdayFilter() } returns Result.success(family)

        assertEquals(family, repository.get().getOrThrow())
    }

    @Test
    fun `save sends the filter once and returns what the server stored`() = runTest {
        val stored = BirthdayFilter("exclude", listOf("c2"))
        coEvery { apiClient.saveBirthdayFilter(family) } returns Result.success(stored)

        assertEquals(stored, repository.save(family).getOrThrow())

        coVerify(exactly = 1) { apiClient.saveBirthdayFilter(family) }
        confirmVerified(apiClient)
    }

    @Test
    fun `an API error is passed on as it is`() = runTest {
        val error = ApiError.Server(500, "boom")
        coEvery { apiClient.getBirthdayFilter() } returns Result.failure(error)
        coEvery { apiClient.saveBirthdayFilter(any()) } returns Result.failure(error)

        assertSame(error, repository.get().exceptionOrNull())
        assertSame(error, repository.save(family).exceptionOrNull())
    }

    @Test
    fun `any other failure becomes an ApiError`() = runTest {
        val offline = IOException("offline")
        coEvery { apiClient.getBirthdayFilter() } returns Result.failure(offline)
        coEvery { apiClient.saveBirthdayFilter(any()) } returns Result.failure(offline)

        listOf(repository.get(), repository.save(family)).forEach { result ->
            val error = result.exceptionOrNull()
            assertTrue("was $error", error is ApiError.Network)
        }
    }
}
