package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.domain.repository.ContactSubscriptionRepository
import com.mycorrhizal.crm.model.network.ContactSubscription
import com.mycorrhizal.crm.model.network.ContactSubscriptionInput
import com.mycorrhizal.crm.model.network.ContactSyncResult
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

/**
 * Issue #3901: adding, editing, deleting and syncing a CardDAV address book. Reading the list is in
 * [ContactSubscriptionRepositoryImplTest].
 */
class ContactSubscriptionRepositoryWriteTest {

    private val apiClient = mockk<ApiClient>()
    private val repository: ContactSubscriptionRepository =
        ContactSubscriptionRepositoryImpl(apiClient)

    private val input =
        ContactSubscriptionInput(name = "Family", url = "https://dav.example.com/family/")

    private val stored = ContactSubscription(id = 7, name = "As stored")

    @Test
    fun `create sends the input once and returns what the server stored`() = runTest {
        coEvery { apiClient.createContactSubscription(input) } returns Result.success(stored)

        assertEquals(stored, repository.create(input).getOrThrow())

        coVerify(exactly = 1) { apiClient.createContactSubscription(input) }
        confirmVerified(apiClient)
    }

    @Test
    fun `update sends the input once and returns what the server stored`() = runTest {
        coEvery { apiClient.updateContactSubscription(7, input) } returns Result.success(stored)

        assertEquals(stored, repository.update(7, input).getOrThrow())

        coVerify(exactly = 1) { apiClient.updateContactSubscription(7, input) }
        confirmVerified(apiClient)
    }

    @Test
    fun `delete deletes that subscription once`() = runTest {
        coEvery { apiClient.deleteContactSubscription(7) } returns Result.success(Unit)

        assertTrue(repository.delete(7).isSuccess)

        coVerify(exactly = 1) { apiClient.deleteContactSubscription(7) }
        confirmVerified(apiClient)
    }

    @Test
    fun `sync syncs that subscription once and returns the counts`() = runTest {
        val counts = ContactSyncResult(created = 3, updated = 2, archived = 1, skipped = 4)
        coEvery { apiClient.syncContactSubscription(7) } returns Result.success(counts)

        assertEquals(counts, repository.sync(7).getOrThrow())

        coVerify(exactly = 1) { apiClient.syncContactSubscription(7) }
        confirmVerified(apiClient)
    }

    private suspend fun failures(error: Throwable): List<Throwable?> {
        coEvery { apiClient.createContactSubscription(any()) } returns Result.failure(error)
        coEvery { apiClient.updateContactSubscription(any(), any()) } returns Result.failure(error)
        coEvery { apiClient.deleteContactSubscription(any()) } returns Result.failure(error)
        coEvery { apiClient.syncContactSubscription(any()) } returns Result.failure(error)
        return listOf(
            repository.create(input),
            repository.update(7, input),
            repository.delete(7),
            repository.sync(7)
        ).map { it.exceptionOrNull() }
    }

    @Test
    fun `an API error is passed on as it is`() = runTest {
        val error = ApiError.Client(404, "gone")

        failures(error).forEach { assertSame(error, it) }
    }

    @Test
    fun `any other failure becomes an ApiError`() = runTest {
        failures(IOException("offline")).forEach {
            assertTrue("was $it", it is ApiError.Network)
        }
    }
}
