package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.domain.repository.CardDavSyncScopeRepository
import com.mycorrhizal.crm.model.network.CardDavSyncScope
import com.mycorrhizal.crm.model.network.CardDavSyncScopeInput
import com.mycorrhizal.crm.model.network.CardDavSyncScopePreview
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

/** Issue #3900: reading, previewing and replacing the CardDAV sync scope. */
class CardDavSyncScopeRepositoryImplTest {

    private val apiClient = mockk<ApiClient>()
    private val repository: CardDavSyncScopeRepository = CardDavSyncScopeRepositoryImpl(apiClient)

    private val input = CardDavSyncScopeInput("include", listOf("c1"), "c1")

    private val stored = CardDavSyncScope(
        mode = "exclude",
        circleIds = listOf("c2"),
        defaultCircleId = null,
        updatedAt = null,
        inScopeCount = 12,
        totalCount = 80,
        warnings = emptyList()
    )

    @Test
    fun `get returns the server's scope`() = runTest {
        coEvery { apiClient.getCardDavSyncScope() } returns Result.success(stored)

        assertEquals(stored, repository.get().getOrThrow())
    }

    @Test
    fun `preview only previews`() = runTest {
        val preview = CardDavSyncScopePreview("include", listOf("c1"), 12, 80, emptyList())
        coEvery { apiClient.previewCardDavSyncScope(input) } returns Result.success(preview)

        assertEquals(preview, repository.preview(input).getOrThrow())

        coVerify(exactly = 1) { apiClient.previewCardDavSyncScope(input) }
        confirmVerified(apiClient)
    }

    @Test
    fun `save sends the scope once and returns what the server stored`() = runTest {
        coEvery { apiClient.saveCardDavSyncScope(input) } returns Result.success(stored)

        assertEquals(stored, repository.save(input).getOrThrow())

        coVerify(exactly = 1) { apiClient.saveCardDavSyncScope(input) }
        confirmVerified(apiClient)
    }

    private suspend fun failures(error: Throwable): List<Throwable?> {
        coEvery { apiClient.getCardDavSyncScope() } returns Result.failure(error)
        coEvery { apiClient.previewCardDavSyncScope(any()) } returns Result.failure(error)
        coEvery { apiClient.saveCardDavSyncScope(any()) } returns Result.failure(error)
        return listOf(repository.get(), repository.preview(input), repository.save(input))
            .map { it.exceptionOrNull() }
    }

    @Test
    fun `an API error is passed on as it is`() = runTest {
        val error = ApiError.Server(500, "boom")

        failures(error).forEach { assertSame(error, it) }
    }

    @Test
    fun `any other failure becomes an ApiError`() = runTest {
        failures(IOException("offline")).forEach {
            assertTrue("was $it", it is ApiError.Network)
        }
    }
}
