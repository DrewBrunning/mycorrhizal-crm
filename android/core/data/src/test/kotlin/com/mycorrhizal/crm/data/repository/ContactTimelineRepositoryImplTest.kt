package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.model.network.ContactTimelinePage
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactTimelineRepositoryImplTest {

    private val apiClient = mockk<ApiClient>()
    private val repository = ContactTimelineRepositoryImpl(apiClient)

    @Test
    fun `page maps the api response through`() = runTest {
        val page = ContactTimelinePage(items = emptyList(), nextCursor = "next", limit = 10)
        coEvery {
            apiClient.getContactTimeline(
                contactId = 7,
                types = setOf("note"),
                bucket = "past",
                cursor = "c1",
                limit = 10
            )
        } returns Result.success(page)

        val result = repository.page(7, setOf("note"), "past", "c1", 10)

        assertTrue(result.isSuccess)
        assertEquals("next", result.getOrThrow().nextCursor)
        assertEquals(10, result.getOrThrow().limit)
    }

    @Test
    fun `page passes an api failure through`() = runTest {
        val failure = ApiError.Client(404, "Contact not found")
        coEvery {
            apiClient.getContactTimeline(7, emptySet(), null, null, 25)
        } returns Result.failure(failure)

        val result = repository.page(7, emptySet(), null, null, 25)

        assertTrue(result.isFailure)
        assertEquals(failure, result.exceptionOrNull())
    }
}
