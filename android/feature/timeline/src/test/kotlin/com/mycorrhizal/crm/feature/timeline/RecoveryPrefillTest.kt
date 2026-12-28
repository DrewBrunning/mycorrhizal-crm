package com.mycorrhizal.crm.feature.timeline

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.data.share.ShareDraftHolder
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** ADR 0052 "Save again": the create forms opened on a lost entry (`recoveryId`). */
class RecoveryPrefillTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val notes: NoteRepository = mockk()
    private val activities: ActivityRepository = mockk()
    private val contacts: ContactRepository = mockk()
    private val recovery = FakeRecoveryRepository(
        lostNote("n", ann, text = "Her new address", mayHaveBeenSent = true),
        lostActivity("a", ann, ben),
        lostCall("c", ann),
        unreadable("u")
    )

    private fun test(body: suspend kotlinx.coroutines.test.TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    private fun handle(recoveryId: String, contactId: Int = 5) =
        SavedStateHandle(mapOf("contactId" to contactId, "recoveryId" to recoveryId))

    private fun noteForm(id: String, contactId: Int = 5) = NoteFormViewModel(
        notes,
        contacts,
        ShareDraftHolder(),
        FakeUnsentRepository(notes = notes),
        recovery,
        handle(id, contactId)
    )

    private fun activityForm(id: String, contactId: Int = 5) = ActivityFormViewModel(
        activities,
        contacts,
        FakeUnsentRepository(activities = activities),
        recovery,
        handle(id, contactId)
    )

    @Test
    fun `a lost note fills the create form with its warning`() = test {
        val model = noteForm("n")
        advanceUntilIdle()

        val state = model.uiState.value
        assertEquals("Her new address", state.content)
        assertEquals("2026-03-04T00:00:00Z", state.date)
        assertEquals(5, state.targetContactId)
        assertEquals("Ann", state.targetContactName)
        assertTrue(state.mayDuplicate)
        assertFalse(state.isExisting)
        assertFalse(state.isDirty)
        assertFalse(state.isLoading)
    }

    @Test
    fun `saving it creates a note and keeps the entry`() = test {
        coEvery { notes.create(5, any(), any()) } returns Result.success(Note(id = 1))
        val model = noteForm("n")
        advanceUntilIdle()

        model.save()
        advanceUntilIdle()

        assertEquals(NoteFormEvent.Saved, model.events.value)
        assertEquals(emptyList<String>(), recovery.calls)
    }

    @Test
    fun `a lost activity fills its fields and participants, without the external ref`() = test {
        val sent = slot<ActivityInput>()
        coEvery { activities.create(capture(sent), any()) } returns Result.success(Activity(id = 1))
        val model = activityForm("a")
        advanceUntilIdle()

        val state = model.uiState.value
        assertEquals("Lunch", state.title)
        assertEquals("meal", state.type)
        assertEquals("2026-03-05T00:00:00Z", state.endDate)
        assertEquals("about the trip", state.description)
        assertEquals("Utrecht", state.location)
        assertEquals(listOf("Ann", "Ben"), state.participants.map { it.firstname })
        assertFalse(state.mayDuplicate)

        model.save()
        advanceUntilIdle()

        assertNull(sent.captured.externalRef)
        assertEquals(listOf(5, 6), sent.captured.contactIds)
        assertEquals(emptyList<String>(), recovery.calls)
    }

    @Test
    fun `a lost call becomes an activity with its title, type and date`() = test {
        val model = activityForm("c")
        advanceUntilIdle()

        val state = model.uiState.value
        assertEquals("Missed call", state.title)
        assertEquals("call", state.type)
        assertEquals("2026-03-04T10:15:00Z", state.date)
        assertEquals(listOf(5), state.participants.map { it.id })
        assertTrue(state.mayDuplicate)
    }

    @Test
    fun `an unknown or unreadable entry opens an empty form`() = test {
        val note = noteForm("gone", contactId = 0)
        val activity = activityForm("u", contactId = 0)
        advanceUntilIdle()

        assertEquals("", note.uiState.value.content)
        assertNull(note.uiState.value.targetContactId)
        assertFalse(note.uiState.value.mayDuplicate)
        assertFalse(note.uiState.value.isLoading)
        assertEquals("", activity.uiState.value.title)
        assertFalse(activity.uiState.value.isLoading)
    }
}
