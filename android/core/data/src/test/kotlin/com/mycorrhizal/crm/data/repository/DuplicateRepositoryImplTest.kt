package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.model.network.DuplicatePairsResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateRepositoryImplTest {

    private val apiClient = mockk<ApiClient>()
    private val repository = DuplicateRepositoryImpl(apiClient)

    @Test
    fun `listPairs maps the api response through`() = runTest {
        coEvery { apiClient.listDuplicatePairs(page = 2, limit = 10) } returns Result.success(
            DuplicatePairsResponse(total = 3, page = 2, limit = 10)
        )

        val result = repository.listPairs(page = 2, limit = 10)

        assertTrue(result.isSuccess)
        assertEquals(3, result.getOrThrow().total)
        assertEquals(2, result.getOrThrow().page)
    }

    @Test
    fun `dismiss maps success and forwards both uids`() = runTest {
        coEvery { apiClient.dismissDuplicatePair("a", "b") } returns Result.success(Unit)

        val result = repository.dismiss("a", "b")

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { apiClient.dismissDuplicatePair("a", "b") }
    }

    @Test
    fun `listPairs passes an api failure through`() = runTest {
        val failure = ApiError.Server(500, "boom")
        coEvery { apiClient.listDuplicatePairs(page = 1, limit = null) } returns
            Result.failure(failure)

        val result = repository.listPairs(page = 1, limit = null)

        assertTrue(result.isFailure)
        assertEquals(failure, result.exceptionOrNull())
    }
}
