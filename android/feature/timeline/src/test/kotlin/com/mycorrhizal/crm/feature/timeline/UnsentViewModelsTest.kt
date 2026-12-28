package com.mycorrhizal.crm.feature.timeline

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactActivitiesPage
import com.mycorrhizal.crm.domain.repository.ContactNotesPage
import com.mycorrhizal.crm.domain.repository.ContactTimelineRepository
import com.mycorrhizal.crm.domain.repository.GeoPulseRepository
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.NotesScope
import com.mycorrhizal.crm.domain.repository.ReminderRepository
import com.mycorrhizal.crm.domain.repository.UnfiledNotesPage
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.model.network.ActivitiesPage
import com.mycorrhizal.crm.model.network.ContactTimelinePage
import com.mycorrhizal.crm.model.network.TimelineBuckets
import com.mycorrhizal.crm.model.network.TimelineTypes
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class UnsentViewModelsTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val annNote = unsentNote("annNote", ann)
    private val benNote = unsentNote("benNote", ben)
    private val looseNote = unsentNote("looseNote")
    private val both = unsentActivity("both", ann, ben)
    private val benActivity = unsentActivity("benActivity", ben)
    private val unsent =
        FakeUnsentRepository(annNote, benNote, looseNote, both, benActivity)

    private val noteRepository = mockk<NoteRepository> {
        coEvery { listForContact(any(), any(), any(), any(), any(), any()) } returns
            Result.success(ContactNotesPage(notes = emptyList(), nextCursor = null))
        coEvery { listNotes(any()) } returns
            Result.success(UnfiledNotesPage(notes = emptyList(), nextCursor = null, total = 0))
    }
    private val activityRepository = mockk<ActivityRepository> {
        coEvery { listForContact(any(), any(), any(), any(), any(), any()) } returns
            Result.success(ContactActivitiesPage(activities = emptyList(), nextCursor = null))
        coEvery { listAll() } returns
            Result.success(ActivitiesPage(activitiesRaw = emptyList(), nextCursor = null))
    }
    private val geoPulseRepository = mockk<GeoPulseRepository> {
        coEvery { getConfig() } returns Result.failure(ApiError.Client(404, "no"))
    }
    private val timelineRepository = mockk<ContactTimelineRepository> {
        coEvery { page(any(), any(), any(), any(), any()) } returns
            Result.success(ContactTimelinePage(emptyList(), null, 25))
    }

    private fun List<UnsentItem>.ids() = map { it.localId }.toSet()

    private fun send(id: String) {
        unsent.items.value = unsent.items.value.filterNot { it.localId == id }
    }

    private fun notesVm() = NotesViewModel(
        noteRepository,
        unsent,
        SavedStateHandle(mapOf("contactId" to ann.id))
    )

    private fun activitiesVm() = ActivitiesViewModel(
        activityRepository,
        unsent,
        SavedStateHandle(mapOf("contactId" to ann.id))
    )

    private fun explorerVm() = TimelineExplorerViewModel(
        timelineRepository,
        mockk<ReminderRepository>(),
        unsent,
        SavedStateHandle(mapOf("contactId" to ann.id))
    )

    @Test
    fun `a contact's notes show only their queued notes and hide them while filtering`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = notesVm()
            advanceUntilIdle()
            assertEquals(setOf("annNote"), vm.uiState.value.visibleUnsent.ids())

            listOf(vm::onSearchChange, vm::onFromDateChange, vm::onToDateChange).forEach { set ->
                set("2026-11-01")
                assertEquals(emptySet<String>(), vm.uiState.value.visibleUnsent.ids())
                set("")
                assertEquals(setOf("annNote"), vm.uiState.value.visibleUnsent.ids())
            }
        }

    @Test
    fun `a contact's notes reload once when their queued note leaves`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = notesVm()
            advanceUntilIdle()

            send("benNote")
            advanceUntilIdle()
            coVerify(exactly = 1) {
                noteRepository.listForContact(5, null, null, null, null, null)
            }

            send("annNote")
            advanceUntilIdle()
            coVerify(exactly = 2) {
                noteRepository.listForContact(5, null, null, null, null, null)
            }
            assertEquals(emptySet<String>(), vm.uiState.value.visibleUnsent.ids())
        }

    @Test
    fun `a new queued note appears without a reload`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = notesVm()
            advanceUntilIdle()

            unsent.items.value += unsentNote("new", ann)
            advanceUntilIdle()

            assertEquals(setOf("annNote", "new"), vm.uiState.value.visibleUnsent.ids())
            coVerify(exactly = 1) {
                noteRepository.listForContact(5, null, null, null, null, null)
            }
        }

    @Test
    fun `a contact's activities show shared ones, hide while filtering and reload once`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = activitiesVm()
            advanceUntilIdle()
            assertEquals(setOf("both"), vm.uiState.value.visibleUnsent.ids())

            listOf(vm::onSearchChange, vm::onFromDateChange, vm::onToDateChange).forEach { set ->
                set("2026-11-01")
                assertEquals(emptySet<String>(), vm.uiState.value.visibleUnsent.ids())
                set("")
            }
            advanceUntilIdle()
            io.mockk.clearMocks(activityRepository, answers = false)

            send("both")
            advanceUntilIdle()
            coVerify(exactly = 1) {
                activityRepository.listForContact(5, null, null, null, null, null)
            }
        }

    @Test
    fun `the notes inbox shows every note, or only unassigned ones, and reloads once`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = NotesInboxViewModel(noteRepository, unsent)
            advanceUntilIdle()
            assertEquals(
                setOf("annNote", "benNote", "looseNote"),
                vm.uiState.value.visibleUnsent.ids()
            )

            vm.setScope(NotesScope.UNFILED)
            advanceUntilIdle()
            assertEquals(setOf("looseNote"), vm.uiState.value.visibleUnsent.ids())

            send("both")
            advanceUntilIdle()
            coVerify(exactly = 1) { noteRepository.listNotes(NotesScope.UNFILED) }
            send("looseNote")
            advanceUntilIdle()
            coVerify(exactly = 2) { noteRepository.listNotes(NotesScope.UNFILED) }
        }

    @Test
    fun `an older inbox page cannot overwrite the reload after a send`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val stale = CompletableDeferred<Unit>()
            var calls = 0
            coEvery { noteRepository.listNotes(NotesScope.ALL) } coAnswers {
                val call = ++calls
                if (call == 1) stale.await()
                Result.success(
                    UnfiledNotesPage(notes = emptyList(), nextCursor = null, total = call)
                )
            }
            val vm = NotesInboxViewModel(noteRepository, unsent)
            advanceUntilIdle()

            send("annNote")
            advanceUntilIdle()
            stale.complete(Unit)
            advanceUntilIdle()

            assertEquals(2, vm.uiState.value.total)
            assertFalse(vm.uiState.value.isLoading)
        }

    @Test
    fun `the activities inbox shows every activity and reloads once`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = ActivitiesInboxViewModel(activityRepository, geoPulseRepository, unsent)
            advanceUntilIdle()
            assertEquals(setOf("both", "benActivity"), vm.uiState.value.unsent.ids())

            send("annNote")
            advanceUntilIdle()
            coVerify(exactly = 1) { activityRepository.listAll() }
            send("benActivity")
            advanceUntilIdle()
            coVerify(exactly = 2) { activityRepository.listAll() }
        }

    @Test
    fun `the explorer shows both kinds unless a filter excludes them`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = explorerVm()
            advanceUntilIdle()
            fun visible() = vm.uiState.value.visibleUnsent.ids()
            assertEquals(setOf("annNote", "both"), visible())

            vm.setTypes(setOf(TimelineTypes.NOTE))
            assertEquals(setOf("annNote"), visible())
            vm.setTypes(setOf(TimelineTypes.ACTIVITY))
            assertEquals(setOf("both"), visible())
            vm.setTypes(setOf(TimelineTypes.GIFT))
            assertEquals(emptySet<String>(), visible())
            vm.setTypes(emptySet())
            vm.setBucket(TimelineBuckets.LAST_7_DAYS)
            assertEquals(emptySet<String>(), visible())
            vm.setBucket(TimelineBuckets.ALL)
            assertEquals(setOf("annNote", "both"), visible())
        }

    @Test
    fun `the explorer reloads once when an item leaves`() =
        runTest(mainDispatcherRule.testDispatcher) {
            explorerVm()
            advanceUntilIdle()
            coVerify(exactly = 0) { timelineRepository.page(any(), any(), any(), any(), any()) }

            send("both")
            advanceUntilIdle()

            coVerify(exactly = 1) { timelineRepository.page(any(), any(), any(), any(), any()) }
        }
}
