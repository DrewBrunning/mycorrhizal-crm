package com.mycorrhizal.crm.feature.contacts

import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.model.network.ActivitiesPage
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.AddContactToActivitiesResponse
import com.mycorrhizal.crm.model.network.AddToActivityResult
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AddToActivitiesViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val activities = listOf(
        Activity(id = 1, title = "Coffee"),
        Activity(id = 2, title = "Lunch"),
        Activity(id = 3, title = "Call")
    )

    private fun newViewModel(): Pair<AddToActivitiesViewModel, ActivityRepository> {
        val repository = mockk<ActivityRepository>()
        coEvery { repository.listAll(any(), any(), any()) } returns
            Result.success(ActivitiesPage(activitiesRaw = activities))
        return AddToActivitiesViewModel(repository) to repository
    }

    @Test
    fun `loads recent activities and starts with nothing selected`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, _) = newViewModel()
            advanceUntilIdle()

            assertEquals(activities, viewModel.uiState.value.activities)
            assertTrue(viewModel.uiState.value.selected.isEmpty())
            assertFalse(viewModel.uiState.value.canSubmit)
        }

    @Test
    fun `typing a query searches server side`() = runTest(mainDispatcherRule.testDispatcher) {
        val (viewModel, repository) = newViewModel()
        advanceUntilIdle()

        viewModel.onQueryChange("lun")
        advanceUntilIdle()

        coVerify { repository.listAll(null, any(), "lun") }
    }

    @Test
    fun `selection toggles and gates submit`() = runTest(mainDispatcherRule.testDispatcher) {
        val (viewModel, _) = newViewModel()
        advanceUntilIdle()

        viewModel.toggle(1)
        viewModel.toggle(2)
        assertEquals(setOf(1, 2), viewModel.uiState.value.selected)
        assertTrue(viewModel.uiState.value.canSubmit)
        viewModel.toggle(1)
        viewModel.toggle(2)
        assertFalse(viewModel.uiState.value.canSubmit)
    }

    @Test
    fun `submit issues one request and finishes when every result is added or already_member`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, repository) = newViewModel()
            coEvery { repository.addContactToActivities(5, listOf(1, 2)) } returns Result.success(
                AddContactToActivitiesResponse(
                    5,
                    listOf(
                        AddToActivityResult(1, "added"),
                        AddToActivityResult(2, "already_member")
                    )
                )
            )
            advanceUntilIdle()
            viewModel.toggle(1)
            viewModel.toggle(2)

            viewModel.submit(5)
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.addContactToActivities(5, listOf(1, 2)) }
            assertTrue(viewModel.uiState.value.done)
            assertTrue(viewModel.uiState.value.failedTitles.isEmpty())
        }

    @Test
    fun `not_found and unknown results keep the sheet open and list their titles`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, repository) = newViewModel()
            coEvery { repository.addContactToActivities(5, listOf(1, 2, 3)) } returns
                Result.success(
                    AddContactToActivitiesResponse(
                        5,
                        listOf(
                            AddToActivityResult(1, "added"),
                            AddToActivityResult(2, "not_found"),
                            AddToActivityResult(3, "mystery")
                        )
                    )
                )
            advanceUntilIdle()
            listOf(1, 2, 3).forEach(viewModel::toggle)

            viewModel.submit(5)
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.done)
            assertEquals(listOf("Lunch", "Call"), viewModel.uiState.value.failedTitles)
            // Only the failures stay selected so a retry targets exactly them.
            assertEquals(setOf(2, 3), viewModel.uiState.value.selected)
        }

    @Test
    fun `a request failure surfaces the error and keeps the selection`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, repository) = newViewModel()
            coEvery { repository.addContactToActivities(5, listOf(1)) } returns
                Result.failure(ApiError.Client(404, "Contact not found"))
            advanceUntilIdle()
            viewModel.toggle(1)

            viewModel.submit(5)
            advanceUntilIdle()

            assertEquals(404, (viewModel.uiState.value.error as? ApiError.Client)?.code)
            assertFalse(viewModel.uiState.value.done)
            assertEquals(setOf(1), viewModel.uiState.value.selected)
            assertNull(viewModel.uiState.value.failedTitles.firstOrNull())
        }

    // --- #4191: an older search answering after a newer one ---

    private fun ActivityRepository.gate(
        search: String?
    ): CompletableDeferred<Result<ActivitiesPage>> {
        val gate = CompletableDeferred<Result<ActivitiesPage>>()
        coEvery { listAll(any(), any(), search) } coAnswers { gate.await() }
        return gate
    }

    private fun page(title: String) =
        Result.success(ActivitiesPage(activitiesRaw = listOf(Activity(id = 9, title = title))))

    private fun AddToActivitiesViewModel.titles() = uiState.value.activities.map { it.title }

    @Test
    fun `a slow search cannot replace a newer query's results`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, repository) = newViewModel()
            val older = repository.gate("lun")
            val newer = repository.gate("dinner")
            advanceUntilIdle()
            viewModel.onQueryChange("lun")
            advanceUntilIdle()
            viewModel.onQueryChange("dinner")
            advanceUntilIdle()

            newer.complete(page("Dinner"))
            advanceUntilIdle()
            older.complete(page("Lunch"))
            advanceUntilIdle()

            assertEquals(listOf("Dinner"), viewModel.titles())
            assertFalse(viewModel.uiState.value.isLoading)
        }

    @Test
    fun `an older search failure does not disturb the newer results`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, repository) = newViewModel()
            val older = repository.gate("lun")
            val newer = repository.gate("dinner")
            advanceUntilIdle()
            viewModel.onQueryChange("lun")
            advanceUntilIdle()
            viewModel.onQueryChange("dinner")
            advanceUntilIdle()

            newer.complete(page("Dinner"))
            advanceUntilIdle()
            older.complete(Result.failure(ApiError.Client(500, "boom")))
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.error)
            assertEquals(listOf("Dinner"), viewModel.titles())
        }

    @Test
    fun `an old answer is ignored while the next query is still debouncing`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, repository) = newViewModel()
            val older = repository.gate("lun")
            advanceUntilIdle()
            viewModel.onQueryChange("lun")
            advanceUntilIdle()

            viewModel.onQueryChange("dinner")
            older.complete(page("Stale"))
            runCurrent()

            assertEquals(activities, viewModel.uiState.value.activities)
            assertTrue(viewModel.uiState.value.isLoading)
        }

    @Test
    fun `a late initial response cannot replace a typed query's results`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val repository = mockk<ActivityRepository>()
            val initial = repository.gate(null)
            val typed = repository.gate("lunch")
            val viewModel = AddToActivitiesViewModel(repository)
            advanceUntilIdle()
            viewModel.onQueryChange("lunch")
            advanceUntilIdle()

            typed.complete(page("Lunch"))
            advanceUntilIdle()
            initial.complete(page("Recent"))
            advanceUntilIdle()

            assertEquals(listOf("Lunch"), viewModel.titles())
        }

    @Test
    fun `only the final query of rapid typing is sent`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, repository) = newViewModel()
            advanceUntilIdle()

            listOf("d", "di", "din").forEach(viewModel::onQueryChange)
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.listAll(null, any(), "din") }
            coVerify(exactly = 0) { repository.listAll(null, any(), "d") }
            coVerify(exactly = 0) { repository.listAll(null, any(), "di") }
        }
}
