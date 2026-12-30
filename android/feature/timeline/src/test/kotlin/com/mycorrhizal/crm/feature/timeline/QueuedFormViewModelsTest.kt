package com.mycorrhizal.crm.feature.timeline

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.mycorrhizal.crm.data.share.ShareDraftHolder
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import io.mockk.coEvery
import io.mockk.confirmVerified
import io.mockk.mockk
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** ADR 0052: the note and activity forms opened on an unsent item (`queuedId`). */
class QueuedFormViewModelsTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val notes: NoteRepository = mockk()
    private val activities: ActivityRepository = mockk()
    private val contacts: ContactRepository = mockk()

    private val note = unsentNote("q", ann, text = "Old text")
    private val activity = unsentActivity("q", ann, ben, title = "Lunch").let {
        it.copy(
            activity = ActivityInput(
                title = "Lunch",
                type = "meal",
                date = "2026-11-05T00:00:00Z",
                endDate = "2026-11-06T00:00:00Z",
                description = "about the trip",
                location = "Utrecht",
                contactIds = listOf(5, 6),
                externalRef = "geopulse:stay:1"
            )
        )
    }

    private fun handle(contactId: Int = 0) =
        SavedStateHandle(mapOf("contactId" to contactId, "queuedId" to "q"))

    private fun noteForm(repository: FakeUnsentRepository, contactId: Int = 0) = NoteFormViewModel(
        notes,
        contacts,
        ShareDraftHolder(),
        repository,
        FakeRecoveryRepository(),
        handle(contactId)
    )

    private fun activityForm(repository: FakeUnsentRepository, contactId: Int = 0) =
        ActivityFormViewModel(
            activities,
            contacts,
            repository,
            FakeRecoveryRepository(),
            handle(contactId)
        )

    private fun test(body: suspend kotlinx.coroutines.test.TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    private fun clear(model: ViewModel) {
        val store = ViewModelStore()
        ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = model as T
            }
        )[model.javaClass]
        store.clear()
    }

    @Test
    fun `the note form opens filled in and holds the item until it closes`() = test {
        val repository = FakeUnsentRepository(note)
        val vm = noteForm(repository)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("Old text", state.content)
        assertEquals("2026-11-05T00:00:00Z", state.date)
        assertEquals(5, state.targetContactId)
        assertEquals("Ann", state.targetContactName)
        assertTrue(state.isExisting)
        assertFalse(state.isDirty)
        assertFalse(state.isLoading)

        clear(vm)
        assertEquals(listOf("beginEdit:q", "endEdit:q"), repository.calls)
        confirmVerified(notes, contacts)
    }

    @Test
    fun `saving a note replaces the queued item`() = test {
        val repository = FakeUnsentRepository(note)
        val vm = noteForm(repository)
        advanceUntilIdle()

        vm.onContentChange("New text")
        vm.save()
        advanceUntilIdle()

        assertEquals(
            SavedEdit(
                listOf(ann),
                NoteInput("New text", "2026-11-05T00:00:00Z", contactId = 5),
                null
            ),
            repository.lastSaved
        )
        assertEquals(NoteFormEvent.Saved, vm.events.value)
        confirmVerified(notes)
    }

    @Test
    fun `an unnamed contact is resolved for display and not stored as a number`() = test {
        coEvery { contacts.getContact(5) } returns Result.failure(RuntimeException("offline"))
        val repository = FakeUnsentRepository(note.copy(contacts = listOf(UnsentContact(5, null))))
        val vm = noteForm(repository)
        advanceUntilIdle()
        assertEquals("#5", vm.uiState.value.targetContactName)

        vm.save()
        advanceUntilIdle()

        assertEquals(listOf(UnsentContact(5, null)), repository.lastSaved?.contacts)
    }

    @Test
    fun `a refusal keeps the note form open with the reason`() = test {
        val refusal = ApiError.Client(400, "")
        val repository = FakeUnsentRepository(note)
        repository.afterSave = { it.copy(state = UnsentState.FAILED, failure = refusal) }
        val vm = noteForm(repository)
        advanceUntilIdle()

        vm.save()
        advanceUntilIdle()

        assertEquals(refusal, vm.uiState.value.error)
        assertNull(vm.events.value)
        assertFalse(vm.uiState.value.isSaving)
        assertEquals("Old text", vm.uiState.value.content)
    }

    @Test
    fun `a note sent while being edited keeps the text`() = test {
        val repository = FakeUnsentRepository(note)
        val vm = noteForm(repository)
        advanceUntilIdle()
        vm.onContentChange("New text")

        repository.accepts = false
        vm.save()
        advanceUntilIdle()

        assertEquals(R.string.unsent_sent_while_editing, vm.uiState.value.errorRes)
        assertEquals("New text", vm.uiState.value.content)
        assertNull(vm.events.value)
    }

    // Issue #4417: the phone's database failed, so the item was not sent and nothing was saved.
    @Test
    fun `a note edit that cannot be stored keeps the text, says so and can be saved again`() =
        test {
            val repository = FakeUnsentRepository(note)
            val vm = noteForm(repository)
            advanceUntilIdle()
            vm.onContentChange("New text")

            repository.editFails = true
            vm.save()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(R.string.error_reason_common_database_error, state.errorRes)
            assertEquals("New text", state.content)
            assertFalse(state.isSaving)
            assertNull(vm.events.value)

            repository.editFails = false
            vm.save()
            advanceUntilIdle()

            assertEquals("New text", repository.lastSaved?.note?.content)
            assertNull(vm.uiState.value.errorRes)
            assertEquals(NoteFormEvent.Saved, vm.events.value)
        }

    @Test
    fun `a note that already left closes the form`() = test {
        val repository = FakeUnsentRepository()
        val vm = noteForm(repository)
        advanceUntilIdle()

        assertEquals(NoteFormEvent.Gone, vm.events.value)
    }

    @Test
    fun `the activity form opens filled in and holds the item until it closes`() = test {
        val repository = FakeUnsentRepository(activity)
        val vm = activityForm(repository)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("Lunch", state.title)
        assertEquals("meal", state.type)
        assertEquals("Utrecht", state.location)
        assertEquals("about the trip", state.description)
        assertEquals("2026-11-06T00:00:00Z", state.endDate)
        assertEquals(listOf("Ann", "Ben"), state.participants.map { it.displayName })
        assertTrue(state.isExisting)
        assertFalse(state.isDirty)

        clear(vm)
        assertEquals(listOf("beginEdit:q", "endEdit:q"), repository.calls)
        confirmVerified(activities, contacts)
    }

    @Test
    fun `saving an activity unchanged writes the same request`() = test {
        val repository = FakeUnsentRepository(activity)
        val vm = activityForm(repository, contactId = 5)
        advanceUntilIdle()

        vm.save()
        advanceUntilIdle()

        assertEquals(SavedEdit(listOf(ann, ben), null, activity.activity), repository.lastSaved)
        assertEquals(ActivityFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `removing every participant of a queued activity leaves none`() = test {
        val repository = FakeUnsentRepository(activity)
        val vm = activityForm(repository, contactId = 5)
        advanceUntilIdle()

        vm.onRemoveParticipant(5)
        vm.onRemoveParticipant(6)
        vm.save()
        advanceUntilIdle()

        assertEquals(emptyList<Int>(), repository.lastSaved?.activity?.contactIds)
        assertEquals(emptyList<UnsentContact>(), repository.lastSaved?.contacts)
    }

    @Test
    fun `a refusal keeps the activity form open`() = test {
        val refusal = ApiError.Client(400, "")
        val repository = FakeUnsentRepository(activity)
        repository.afterSave = { it.copy(state = UnsentState.FAILED, failure = refusal) }
        val vm = activityForm(repository)
        advanceUntilIdle()

        vm.save()
        advanceUntilIdle()

        assertEquals(refusal, vm.uiState.value.error)
        assertNull(vm.events.value)
    }

    @Test
    fun `a refused end date shows on its field`() = test {
        val refusal = ApiError.Client(
            400,
            "",
            reason = ErrorReason(ErrorReasonCode.ACTIVITY_END_BEFORE_START, emptyMap())
        )
        val repository = FakeUnsentRepository(activity)
        repository.afterSave = { it.copy(state = UnsentState.FAILED, failure = refusal) }
        val vm = activityForm(repository)
        advanceUntilIdle()

        vm.save()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.endDateRejected)
    }

    @Test
    fun `an activity sent while being edited keeps the text`() = test {
        val repository = FakeUnsentRepository(activity)
        val vm = activityForm(repository)
        advanceUntilIdle()
        vm.onTitleChange("Dinner")

        repository.accepts = false
        vm.save()
        advanceUntilIdle()

        assertEquals(R.string.unsent_sent_while_editing, vm.uiState.value.errorRes)
        assertEquals("Dinner", vm.uiState.value.title)
    }

    // Issue #4417
    @Test
    fun `an activity edit that cannot be stored keeps the text, says so and can be saved again`() =
        test {
            val repository = FakeUnsentRepository(activity)
            val vm = activityForm(repository)
            advanceUntilIdle()
            vm.onTitleChange("Dinner")

            repository.editFails = true
            vm.save()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(R.string.error_reason_common_database_error, state.errorRes)
            assertEquals("Dinner", state.title)
            assertFalse(state.isSaving)
            assertNull(vm.events.value)

            repository.editFails = false
            vm.save()
            advanceUntilIdle()

            assertEquals("Dinner", repository.lastSaved?.activity?.title)
            assertNull(vm.uiState.value.errorRes)
            assertEquals(ActivityFormEvent.Saved, vm.events.value)
        }

    @Test
    fun `an activity that already left closes the form`() = test {
        val vm = activityForm(FakeUnsentRepository())
        advanceUntilIdle()

        assertEquals(ActivityFormEvent.Gone, vm.events.value)
    }
}
