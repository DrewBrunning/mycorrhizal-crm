package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.McpCallRepository
import com.mycorrhizal.crm.model.network.McpCallDetail
import com.mycorrhizal.crm.model.network.McpCallFilters
import com.mycorrhizal.crm.model.network.McpCallItem
import com.mycorrhizal.crm.model.network.McpCallList
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AssistantActivityViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = mockk<McpCallRepository>()

    private fun call(id: Int, tool: String = "search_contacts") =
        McpCallItem(id = id, tool = tool, result = "succeeded", createdAt = "2026-12-08T10:00:00Z")

    private fun page(vararg ids: Int, next: String = "") =
        McpCallList(items = ids.map { call(it) }, nextCursor = next, limit = 25)

    @Test
    fun `load shows the first page and the cursor`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list(any()) } returns Result.success(page(3, 2, next = "c1"))
        val vm = AssistantActivityViewModel(repository)
        advanceUntilIdle()

        val s = vm.uiState.value
        assertFalse(s.isLoading)
        assertEquals(listOf(3, 2), s.items.map { it.id })
        assertTrue(s.canLoadMore)
        assertNull(s.loadError)
    }

    @Test
    fun `a failed first load shows the error and Retry recovers`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list(any()) } returnsMany listOf(
                Result.failure(ApiError.Network(java.io.IOException("offline"))),
                Result.success(page(1))
            )
            val vm = AssistantActivityViewModel(repository)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.loadError is ApiError.Network)
            assertTrue(vm.uiState.value.items.isEmpty())

            vm.load()
            advanceUntilIdle()
            assertNull(vm.uiState.value.loadError)
            assertEquals(1, vm.uiState.value.items.size)
        }

    @Test
    fun `load more appends the next page with the cursor and keeps filters`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val filters = mutableListOf<McpCallFilters>()
            coEvery { repository.list(capture(filters)) } returnsMany listOf(
                Result.success(page(3, next = "c1")),
                Result.success(page(2, 1))
            )
            val vm = AssistantActivityViewModel(repository)
            advanceUntilIdle()
            vm.loadMore()
            advanceUntilIdle()

            assertEquals(listOf(3, 2, 1), vm.uiState.value.items.map { it.id })
            assertFalse(vm.uiState.value.canLoadMore)
            assertEquals("", filters[0].cursor)
            assertEquals("c1", filters[1].cursor)
        }

    @Test
    fun `a failed load more keeps the rows and reports the error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list(any()) } returnsMany listOf(
                Result.success(page(3, next = "c1")),
                Result.failure(ApiError.Server(500, "boom"))
            )
            val vm = AssistantActivityViewModel(repository)
            advanceUntilIdle()
            vm.loadMore()
            advanceUntilIdle()

            assertEquals(1, vm.uiState.value.items.size)
            assertTrue(vm.uiState.value.loadMoreError is ApiError.Server)
            assertTrue(vm.uiState.value.canLoadMore)
        }

    @Test
    fun `load more is a no-op without a cursor`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list(any()) } returns Result.success(page(1))
        val vm = AssistantActivityViewModel(repository)
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()
        coVerify(exactly = 1) { repository.list(any()) }
    }

    @Test
    fun `apply sends the trimmed filters and reloads from the first page`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val captured = slot<McpCallFilters>()
            coEvery { repository.list(capture(captured)) } returns Result.success(page())
            val vm = AssistantActivityViewModel(repository)
            advanceUntilIdle()

            vm.onToolChange(" search_contacts ")
            vm.onResultChange("refused")
            vm.onSinceChange("2026-12-01")
            vm.onUntilChange("2026-12-08")
            vm.applyFilters()
            advanceUntilIdle()

            assertEquals(
                McpCallFilters(
                    tool = "search_contacts",
                    result = "refused",
                    since = "2026-12-01",
                    until = "2026-12-08"
                ),
                captured.captured
            )
            assertTrue(vm.uiState.value.hasAppliedFilters)
        }

    @Test
    fun `an invalid date blocks apply and flags the field`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.list(any()) } returns Result.success(page())
        val vm = AssistantActivityViewModel(repository)
        advanceUntilIdle()

        vm.onSinceChange("12/01/2026")
        vm.applyFilters()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.dateInvalid)
        assertFalse(vm.uiState.value.hasAppliedFilters)
        coVerify(exactly = 1) { repository.list(any()) }

        vm.onSinceChange("2026-12-01")
        assertFalse(vm.uiState.value.dateInvalid)
    }

    @Test
    fun `clear resets drafts and applied filters and reloads`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list(any()) } returns Result.success(page())
            val vm = AssistantActivityViewModel(repository)
            advanceUntilIdle()
            vm.onToolChange("x")
            vm.onResultChange("error")
            vm.applyFilters()
            advanceUntilIdle()

            vm.clearFilters()
            advanceUntilIdle()

            val s = vm.uiState.value
            assertEquals(McpCallFilters(), s.applied)
            assertEquals("", s.toolDraft)
            assertEquals("", s.resultDraft)
            assertFalse(s.hasAppliedFilters)
        }

    @Test
    fun `a slow superseded response cannot overwrite a newer one`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val slow = CompletableDeferred<Result<McpCallList>>()
            coEvery { repository.list(any()) } coAnswers { slow.await() } andThen
                Result.success(page(9))
            val vm = AssistantActivityViewModel(repository)
            advanceUntilIdle()

            vm.load()
            advanceUntilIdle()
            assertEquals(listOf(9), vm.uiState.value.items.map { it.id })

            slow.complete(Result.success(page(1)))
            advanceUntilIdle()
            assertEquals(listOf(9), vm.uiState.value.items.map { it.id })
        }

    @Test
    fun `detail loads the masked summaries and closes`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.list(any()) } returns Result.success(page(7))
        coEvery { repository.get(7) } returns Result.success(
            McpCallDetail(id = 7, tool = "search_contacts", params = mapOf("query" to "Alice"))
        )
        val vm = AssistantActivityViewModel(repository)
        advanceUntilIdle()

        vm.openDetail(7)
        advanceUntilIdle()
        val loaded = vm.uiState.value.detail as AssistantCallDetailState.Loaded
        assertEquals("Alice", loaded.detail.params?.get("query"))

        vm.closeDetail()
        assertEquals(AssistantCallDetailState.Closed, vm.uiState.value.detail)
    }

    @Test
    fun `a failed detail load reports the error and a closed dialog ignores a late result`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val late = CompletableDeferred<Result<McpCallDetail>>()
            coEvery { repository.list(any()) } returns Result.success(page(7, 8))
            coEvery { repository.get(7) } returns Result.failure(ApiError.Server(404, "gone"))
            coEvery { repository.get(8) } coAnswers { late.await() }
            val vm = AssistantActivityViewModel(repository)
            advanceUntilIdle()

            vm.openDetail(7)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.detail is AssistantCallDetailState.Failed)

            vm.openDetail(8)
            vm.closeDetail()
            late.complete(Result.success(McpCallDetail(id = 8)))
            advanceUntilIdle()
            assertEquals(AssistantCallDetailState.Closed, vm.uiState.value.detail)
        }
}
