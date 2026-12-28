package com.mycorrhizal.crm.feature.tracking

import com.mycorrhizal.crm.domain.repository.SaveOutcome
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickCaptureFormStateTest {

    private val jane = ContactSummary(id = 7, firstname = "Jane", lastname = "Doe")

    @Test
    fun `save creates the activity with the prefilled participant and date`() = runTest {
        val repo = mockk<UnsentRepository>()
        val captured = slot<ActivityInput>()
        coEvery {
            repo.createActivity(any(), capture(captured), any())
        } returns SaveOutcome.Saved(Activity(id = 1, title = "Call"))
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val state = QuickCaptureFormState(
            unsentRepository = repo,
            scope = scope,
            prefill = QuickCapturePrefillFactory.forCall(jane, "2026-08-18T12:00:00Z")
        )

        state.save()
        advanceUntilIdle()

        assertTrue(state.saved)
        val input = captured.captured
        assertEquals("Call", input.title)
        assertEquals("call", input.type)
        assertEquals("2026-08-18T12:00:00Z", input.date)
        assertEquals(listOf(7), input.contactIds)
    }

    @Test
    fun `an unknown caller saves a contact-less activity`() = runTest {
        val repo = mockk<UnsentRepository>()
        val captured = slot<ActivityInput>()
        coEvery { repo.createActivity(any(), capture(captured), any()) } returns SaveOutcome.Saved(
            Activity(id = 2)
        )
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val state = QuickCaptureFormState(
            unsentRepository = repo,
            scope = scope,
            prefill = QuickCapturePrefillFactory.forCall(null, "2026-08-18T12:00:00Z")
        )

        state.save()
        advanceUntilIdle()

        assertTrue(state.saved)
        assertNull(captured.captured.contactIds)
    }

    @Test
    fun `editing the fields changes what is saved`() = runTest {
        val repo = mockk<UnsentRepository>()
        val captured = slot<ActivityInput>()
        coEvery { repo.createActivity(any(), capture(captured), any()) } returns SaveOutcome.Saved(
            Activity(id = 3)
        )
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val state = QuickCaptureFormState(
            unsentRepository = repo,
            scope = scope,
            prefill = QuickCapturePrefillFactory.forCall(jane, "2026-08-18T12:00:00Z")
        )

        state.onTitleChange("Caught up over lunch")
        state.onDescriptionChange("Talked about the move")
        state.save()
        advanceUntilIdle()

        assertEquals("Caught up over lunch", captured.captured.title)
        assertEquals("Talked about the move", captured.captured.description)
    }

    @Test
    fun `a blank title reports the required error and never saves`() = runTest {
        val repo = mockk<UnsentRepository>(relaxed = true)
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val state = QuickCaptureFormState(
            unsentRepository = repo,
            scope = scope,
            prefill = QuickCapturePrefillFactory.forCall(jane, "2026-08-18T12:00:00Z"),
            blankTitleMessage = "Title is required"
        )

        state.onTitleChange("   ")
        state.save()
        advanceUntilIdle()

        assertFalse(state.saved)
        assertEquals("Title is required", state.titleError)
        coVerify(exactly = 0) { repo.createActivity(any(), any(), any()) }
    }

    @Test
    fun `a failed save surfaces the error and allows a retry`() = runTest {
        val repo = mockk<UnsentRepository>()
        coEvery { repo.createActivity(any(), any(), any()) } returns SaveOutcome.Refused(
            ApiError.Unknown(IllegalStateException("offline"))
        )
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val state = QuickCaptureFormState(
            unsentRepository = repo,
            scope = scope,
            prefill = QuickCapturePrefillFactory.forCall(jane, "2026-08-18T12:00:00Z")
        )

        state.save()
        advanceUntilIdle()

        assertFalse(state.saved)
        assertTrue(state.error is ApiError.Unknown)
        assertFalse(state.isSaving)
    }

    @Test
    fun `the first edit invokes onFirstInteraction exactly once`() {
        // #201 (WCAG 2.2.1): the overlay's auto-dismiss timer must be cancelled
        // on the first engagement with the form — but only once, and not for a
        // sheet nobody ever touched (which is exactly when the timer should
        // still fire).
        var calls = 0
        val state = QuickCaptureFormState(
            unsentRepository = mockk<UnsentRepository>(relaxed = true),
            scope = CoroutineScope(StandardTestDispatcher()),
            prefill = QuickCapturePrefillFactory.forCall(jane, "2026-08-18T12:00:00Z"),
            onFirstInteraction = { calls++ }
        )

        state.onTitleChange("Caught up")
        state.onTypeChange("lunch")
        state.onDescriptionChange("Talked about the move")
        state.onTitleChange("Caught up again")

        assertEquals(1, calls)
    }

    // Issue #4328: the save goes through the offline queue.

    private fun TestScope.formFor(repo: UnsentRepository, contact: ContactSummary? = jane) =
        QuickCaptureFormState(
            unsentRepository = repo,
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
            prefill = QuickCapturePrefillFactory.forCall(contact, "2026-08-18T12:00:00Z")
        )

    private fun answering(outcome: SaveOutcome<Activity>) = mockk<UnsentRepository> {
        coEvery { createActivity(any(), any(), any()) } returns outcome
    }

    @Test
    fun `the queued item is labelled with the caller's name`() = runTest {
        val repo = answering(SaveOutcome.Queued("q1"))

        formFor(repo).save()
        advanceUntilIdle()

        coVerify {
            repo.createActivity(listOf(UnsentContact(7, "Jane Doe")), any(), any())
        }
    }

    @Test
    fun `a queued save counts as saved and says it is queued`() = runTest {
        val state = formFor(answering(SaveOutcome.Queued("q1")))

        state.save()
        advanceUntilIdle()

        assertTrue(state.saved)
        assertTrue(state.queued)
    }

    @Test
    fun `an answered save is not reported as queued`() = runTest {
        val state = formFor(answering(SaveOutcome.Saved(Activity(id = 1))))

        state.save()
        advanceUntilIdle()

        assertTrue(state.saved)
        assertFalse(state.queued)
    }

    @Test
    fun `a full queue keeps the sheet open until the text is edited`() = runTest {
        val state = formFor(answering(SaveOutcome.QueueFull))

        state.save()
        advanceUntilIdle()

        assertFalse(state.saved)
        assertFalse(state.isSaving)
        assertTrue(state.queueFull)
        assertTrue(state.hasError)

        state.onDescriptionChange("x")

        assertFalse(state.queueFull)
    }

    @Test
    fun `the same input keeps its key and changed input gets a new one`() = runTest {
        val keys = mutableListOf<String>()
        val repo = mockk<UnsentRepository> {
            coEvery { createActivity(any(), any(), capture(keys)) } returns
                SaveOutcome.Refused(ApiError.Unknown(IllegalStateException("x")))
        }
        val state = formFor(repo)

        state.save()
        advanceUntilIdle()
        state.save()
        advanceUntilIdle()
        state.onTitleChange("Lunch")
        state.save()
        advanceUntilIdle()

        assertEquals(keys[0], keys[1])
        assertNotEquals(keys[1], keys[2])
    }

    @Test
    fun `tapping save twice creates once`() = runTest {
        val repo = mockk<UnsentRepository> {
            coEvery { createActivity(any(), any(), any()) } coAnswers {
                CompletableDeferred<SaveOutcome<Activity>>().await()
            }
        }
        val state = formFor(repo)

        state.save()
        state.save()
        advanceUntilIdle()

        coVerify(exactly = 1) { repo.createActivity(any(), any(), any()) }
    }

    @Test
    fun `a sheet dismissed right after save has already handed the write over`() = runTest {
        val repo = answering(SaveOutcome.Queued("q1"))
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val state = QuickCaptureFormState(
            unsentRepository = repo,
            scope = scope,
            prefill = QuickCapturePrefillFactory.forCall(jane, "2026-08-18T12:00:00Z")
        )

        state.save()
        scope.cancel()

        coVerify { repo.createActivity(any(), any(), any()) }
    }
}
