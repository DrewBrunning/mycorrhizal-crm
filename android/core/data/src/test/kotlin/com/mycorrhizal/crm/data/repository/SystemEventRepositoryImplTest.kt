package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.model.network.ErrorAggregationResponse
import com.mycorrhizal.crm.model.network.JobRunHealthResponse
import com.mycorrhizal.crm.model.network.JobRunsResponse
import com.mycorrhizal.crm.model.network.SubsystemHealthResponse
import com.mycorrhizal.crm.model.network.SystemEventsResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemEventRepositoryImplTest {

    private val apiClient = mockk<ApiClient>()
    private val repository = SystemEventRepositoryImpl(apiClient)

    @Test
    fun `list maps the system-event page through`() = runTest {
        coEvery {
            apiClient.getSystemEvents(
                component = "sync",
                severity = "error",
                eventType = null,
                correlationId = null,
                ids = listOf(1L, 2L),
                limit = 50
            )
        } returns Result.success(SystemEventsResponse(total = 2))

        val result = repository.list("sync", "error", null, null, listOf(1L, 2L), 50)

        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrThrow().total)
    }

    @Test
    fun `subsystemHealth maps the response through`() = runTest {
        coEvery { apiClient.getSubsystemHealth() } returns
            Result.success(SubsystemHealthResponse())

        val result = repository.subsystemHealth()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().subsystems.isEmpty())
    }

    @Test
    fun `errorAggregation forwards the window and maps the response`() = runTest {
        coEvery { apiClient.getErrorAggregation(48) } returns
            Result.success(ErrorAggregationResponse(windowHours = 48))

        val result = repository.errorAggregation(48)

        assertTrue(result.isSuccess)
        assertEquals(48, result.getOrThrow().windowHours)
    }

    @Test
    fun `jobRunHealth maps the response through`() = runTest {
        coEvery { apiClient.getJobRunHealth() } returns Result.success(JobRunHealthResponse())

        val result = repository.jobRunHealth()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().jobs.isEmpty())
    }

    @Test
    fun `jobRuns maps the response through`() = runTest {
        coEvery { apiClient.getJobRuns("prune", "failed", limit = 25) } returns
            Result.success(JobRunsResponse(total = 1))

        val result = repository.jobRuns("prune", "failed", 25)

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().total)
    }

    @Test
    fun `list passes an api failure through`() = runTest {
        val failure = ApiError.Client(403, "Admin only")
        coEvery {
            apiClient.getSystemEvents(null, null, null, null, null, 100)
        } returns Result.failure(failure)

        val result = repository.list(null, null, null, null, null, 100)

        assertTrue(result.isFailure)
        assertEquals(failure, result.exceptionOrNull())
    }
}
