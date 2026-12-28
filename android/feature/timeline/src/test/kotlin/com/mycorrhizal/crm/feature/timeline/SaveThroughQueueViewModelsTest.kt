package com.mycorrhizal.crm.feature.timeline

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import com.mycorrhizal.crm.data.share.ShareDraftHolder
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.SaveOutcome
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.Card
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.Name
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Issue #4328: the create forms save through the offline queue (ADR 0052). */
class SaveThroughQueueViewModelsTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val notes = mockk<NoteRepository>()
    private val activities = mockk<ActivityRepository>()
    private val contacts = mockk<ContactRepository>()
    private val unsent = FakeUnsentRepository()
    private val photo = PendingNoteImage("p.jpg", "image/jpeg", byteArrayOf(1))
    private val activityPhoto = PendingActivityImage("p.jpg", "image/jpeg", byteArrayOf(1))
    private val offline = ApiError.Network(IOException("offline"))

    @Before
    fun namedContact() {
        coEvery { contacts.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(name = Name(full = "Ann")))
        )
    }

    private fun noteForm(contactId: Int = 5) = NoteFormViewModel(
        notes,
        contacts,
        ShareDraftHolder(),
        unsent,
        mockk(),
        SavedStateHandle(mapOf("contactId" to contactId))
    )

    private fun activityForm(contactId: Int = 5) = ActivityFormViewModel(
        activities,
        contacts,
        unsent,
        mockk(),
        SavedStateHandle(mapOf("contactId" to contactId))
    )

    private fun NoteFormViewModel.fill(text: String = "hello") {
        onContentChange(text)
        onDateChange("2026-08-10T14:00:00Z")
    }

    private fun ActivityFormViewModel.fill(title: String = "Coffee") {
        onTitleChange(title)
        onDateChange("2026-08-10T14:00:00Z")
    }

    private fun clear(viewModel: ViewModel) {
        ViewModelStore().apply { put("form", viewModel) }.clear()
    }

    @Test
    fun `a saved note closes the form`() = runTest(mainDispatcherRule.testDispatcher) {
        unsent.noteOutcome = { SaveOutcome.Saved(Note(id = 1)) }
        val vm = noteForm()
        advanceUntilIdle()
        vm.fill()

        vm.save()
        advanceUntilIdle()

        assertEquals(NoteFormEvent.Saved, vm.events.value)
        val create = unsent.noteCreates.single()
        assertEquals(5, create.contact?.id)
        assertEquals("Ann", create.contact?.name)
        assertEquals("2026-08-10T14:00:00Z", create.input.date)
        coVerify(exactly = 0) { notes.create(any(), any(), any()) }
    }

    @Test
    fun `an unassigned note has no contact`() = runTest(mainDispatcherRule.testDispatcher) {
        unsent.noteOutcome = { SaveOutcome.Queued("q1") }
        val vm = noteForm(contactId = 0)
        vm.fill()

        vm.save()
        advanceUntilIdle()

        assertNull(unsent.noteCreates.single().contact)
        assertEquals(NoteFormEvent.Queued, vm.events.value)
    }

    @Test
    fun `an unknown contact name is passed as none`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contacts.getContact(5) } returns Result.failure(offline)
            unsent.noteOutcome = { SaveOutcome.Queued("q1") }
            unsent.activityOutcome = { SaveOutcome.Queued("q2") }
            val note = noteForm()
            val activity = activityForm()
            advanceUntilIdle()
            note.fill()
            activity.fill()

            note.save()
            activity.save()
            advanceUntilIdle()

            assertNull(unsent.noteCreates.single().contact?.name)
            assertEquals(listOf(5), unsent.activityCreates.single().contacts.map { it.id })
            assertNull(unsent.activityCreates.single().contacts.single().name)
        }

    @Test
    fun `a refused note stays open with the error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val refusal = ApiError.Client(400, "no")
            unsent.noteOutcome = { SaveOutcome.Refused(refusal) }
            val vm = noteForm()
            vm.fill()

            vm.save()
            advanceUntilIdle()

            assertNull(vm.events.value)
            assertEquals("hello", vm.uiState.value.content)
            assertEquals(refusal, vm.uiState.value.error)
            assertFalse(vm.uiState.value.isSaving)
            assertFalse(vm.uiState.value.photosNeedConnection)
        }

    @Test
    fun `a full queue keeps the note and says why`() =
        runTest(mainDispatcherRule.testDispatcher) {
            unsent.noteOutcome = { SaveOutcome.QueueFull }
            val vm = noteForm()
            vm.fill()

            vm.save()
            advanceUntilIdle()

            assertNull(vm.events.value)
            assertEquals(R.string.unsent_queue_full, vm.uiState.value.errorRes)
            assertFalse(vm.uiState.value.isSaving)
        }

    @Test
    fun `the same input keeps its key and changed input gets a new one`() =
        runTest(mainDispatcherRule.testDispatcher) {
            unsent.noteOutcome = { SaveOutcome.Refused(offline) }
            val vm = noteForm()
            vm.fill()

            vm.save()
            advanceUntilIdle()
            vm.save()
            advanceUntilIdle()
            vm.onContentChange("hello again")
            vm.save()
            advanceUntilIdle()

            val keys = unsent.noteCreates.map { it.formKey }
            assertEquals(keys[0], keys[1])
            assertNotEquals(keys[1], keys[2])
        }

    @Test
    fun `tapping save twice creates once`() = runTest(mainDispatcherRule.testDispatcher) {
        val answer = CompletableDeferred<SaveOutcome<Note>>()
        unsent.noteOutcome = { answer.await() }
        val vm = noteForm()
        vm.fill()

        vm.save()
        vm.save()
        advanceUntilIdle()

        assertEquals(1, unsent.noteCreates.size)
        assertTrue(vm.uiState.value.isSaving)
    }

    // The repository keeps the write once it has it; the form must hand it over at once.
    @Test
    fun `a view model cleared right after save has already handed the write over`() =
        runTest(mainDispatcherRule.testDispatcher) {
            unsent.noteOutcome = { CompletableDeferred<SaveOutcome<Note>>().await() }
            unsent.activityOutcome = { CompletableDeferred<SaveOutcome<Activity>>().await() }
            val note = noteForm()
            val activity = activityForm()
            note.fill()
            activity.fill()

            note.save()
            activity.save()
            clear(note)
            clear(activity)
            advanceUntilIdle()

            assertEquals(1, unsent.noteCreates.size)
            assertEquals(1, unsent.activityCreates.size)
        }

    @Test
    fun `a note with a photo is created directly and retried with the same key`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val keys = mutableListOf<String>()
            coEvery { notes.create(5, any(), capture(keys)) } returnsMany listOf(
                Result.failure(offline),
                Result.success(Note(id = 9))
            )
            coEvery { notes.uploadImage(9, any(), any(), any()) } returns
                Result.success(mockk())
            val vm = noteForm()
            vm.fill()
            vm.addImages(listOf(photo))

            vm.save()
            advanceUntilIdle()

            assertNull(vm.events.value)
            assertTrue(vm.uiState.value.photosNeedConnection)
            assertEquals(offline, vm.uiState.value.error)

            vm.onErrorShown()
            assertFalse(vm.uiState.value.photosNeedConnection)

            vm.save()
            advanceUntilIdle()

            assertEquals(keys[0], keys[1])
            assertEquals(NoteFormEvent.Saved, vm.events.value)
            assertEquals(0, unsent.noteCreates.size)
            coVerify(exactly = 1) { notes.uploadImage(9, any(), any(), any()) }
        }

    @Test
    fun `an unassigned note with a photo is created directly with a key`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { notes.createUnassigned(any(), any()) } returns
                Result.failure(ApiError.Client(400, "no"))
            val vm = noteForm(contactId = 0)
            vm.fill()
            vm.addImages(listOf(photo))

            vm.save()
            advanceUntilIdle()

            coVerify { notes.createUnassigned(any(), match { it.isNotBlank() }) }
            assertFalse(vm.uiState.value.photosNeedConnection)
        }

    @Test
    fun `a photo picked while a queued save waits is not taken`() =
        runTest(mainDispatcherRule.testDispatcher) {
            unsent.noteOutcome = { CompletableDeferred<SaveOutcome<Note>>().await() }
            unsent.activityOutcome = { CompletableDeferred<SaveOutcome<Activity>>().await() }
            val note = noteForm()
            val activity = activityForm()
            note.fill()
            activity.fill()

            note.save()
            activity.save()
            note.addImages(listOf(photo))
            activity.addImages(listOf(activityPhoto))

            assertTrue(note.uiState.value.pendingImages.isEmpty())
            assertTrue(activity.uiState.value.pendingImages.isEmpty())
        }

    @Test
    fun `a saved activity closes the form`() = runTest(mainDispatcherRule.testDispatcher) {
        unsent.activityOutcome = { SaveOutcome.Saved(Activity(id = 1)) }
        val vm = activityForm()
        advanceUntilIdle()
        vm.fill()

        vm.save()
        advanceUntilIdle()

        assertEquals(ActivityFormEvent.Saved, vm.events.value)
        val create = unsent.activityCreates.single()
        assertEquals("Ann", create.contacts.single().name)
        assertEquals(listOf(5), create.input.contactIds)
    }

    @Test
    fun `a queued activity closes the form as queued`() =
        runTest(mainDispatcherRule.testDispatcher) {
            unsent.activityOutcome = { SaveOutcome.Queued("q1") }
            val vm = activityForm()
            vm.fill()

            vm.save()
            advanceUntilIdle()

            assertEquals(ActivityFormEvent.Queued, vm.events.value)
        }

    @Test
    fun `a refused end date is shown on its field`() =
        runTest(mainDispatcherRule.testDispatcher) {
            unsent.activityOutcome = {
                SaveOutcome.Refused(
                    ApiError.Client(
                        400,
                        "no",
                        reason = ErrorReason(
                            ErrorReasonCode.ACTIVITY_END_BEFORE_START,
                            emptyMap()
                        )
                    )
                )
            }
            val vm = activityForm()
            vm.fill()

            vm.save()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.endDateRejected)
            assertNull(vm.uiState.value.error)
            assertNull(vm.events.value)
        }

    @Test
    fun `a full queue keeps the activity and says why`() =
        runTest(mainDispatcherRule.testDispatcher) {
            unsent.activityOutcome = { SaveOutcome.QueueFull }
            val vm = activityForm()
            vm.fill()

            vm.save()
            advanceUntilIdle()

            assertEquals(R.string.unsent_queue_full, vm.uiState.value.errorRes)
            assertNull(vm.events.value)
        }

    @Test
    fun `an activity key follows its input`() = runTest(mainDispatcherRule.testDispatcher) {
        unsent.activityOutcome = { SaveOutcome.Refused(offline) }
        val vm = activityForm()
        vm.fill()

        vm.save()
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        vm.onTitleChange("Lunch")
        vm.save()
        advanceUntilIdle()

        val keys = unsent.activityCreates.map { it.formKey }
        assertEquals(keys[0], keys[1])
        assertNotEquals(keys[1], keys[2])
    }

    @Test
    fun `an activity with a photo is created directly and retried with the same key`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val keys = mutableListOf<String>()
            coEvery { activities.create(any(), capture(keys)) } returnsMany listOf(
                Result.failure(offline),
                Result.success(Activity(id = 9))
            )
            coEvery { activities.uploadImage(9, any(), any(), any()) } returns
                Result.success(mockk())
            val vm = activityForm()
            vm.fill()
            vm.addImages(listOf(activityPhoto))

            vm.save()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.photosNeedConnection)
            assertNull(vm.events.value)

            vm.save()
            advanceUntilIdle()

            assertEquals(keys[0], keys[1])
            assertEquals(ActivityFormEvent.Saved, vm.events.value)
            assertEquals(0, unsent.activityCreates.size)
        }
}
