package com.mycorrhizal.crm.feature.timeline

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.ReminderRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.Reminder
import com.mycorrhizal.crm.model.network.ReminderRecurrence
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RemindersViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val reminderRepository = mockk<ReminderRepository>()
    private val authRepository = mockk<AuthRepository>()

    private val clock = Clock.fixed(
        Instant.parse("2026-03-08T07:30:00Z"),
        ZoneId.of("America/Los_Angeles")
    )
    private val today: LocalDate = LocalDate.of(2026, 3, 7)

    private fun viewModel(contactId: Int = 5): RemindersViewModel {
        every { authRepository.observeSession() } returns flowOf(SessionState())
        return RemindersViewModel(
            reminderRepository,
            authRepository,
            SavedStateHandle(mapOf("contactId" to contactId)),
            clock
        )
    }

    @Test
    fun `loads the contact's reminders on init`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { reminderRepository.listForContact(5) } returns Result.success(
            listOf(
                Reminder(id = 1, message = "Call Dana", recurrence = ReminderRecurrence.WEEKLY),
                Reminder(id = 2, message = "Gift", recurrence = ReminderRecurrence.ONCE)
            )
        )

        val vm = viewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertEquals(2, state.reminders.size)
        assertEquals("Call Dana", state.reminders[0].message)
        assertNull(state.error)
        assertEquals(today, vm.today)
    }

    @Test
    fun `missing contact id sets an error`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = viewModel(contactId = 0)
        advanceUntilIdle()

        assertEquals(R.string.reminder_error_missing_id, vm.uiState.value.errorRes)
    }

    @Test
    fun `completing a once reminder removes it from the list`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { reminderRepository.listForContact(5) } returns Result.success(
            listOf(Reminder(id = 2, message = "Gift", recurrence = ReminderRecurrence.ONCE))
        )
        coEvery { reminderRepository.complete(2) } returns Result.success(null)

        val vm = viewModel()
        advanceUntilIdle()
        vm.complete(2)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.reminders.isEmpty())
        assertNull(vm.uiState.value.completingId)
    }

    @Test
    fun `completing a recurring reminder keeps the rescheduled occurrence`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { reminderRepository.listForContact(5) } returns Result.success(
            listOf(Reminder(id = 1, message = "Call Dana", recurrence = ReminderRecurrence.WEEKLY))
        )
        coEvery { reminderRepository.complete(1) } returns Result.success(
            Reminder(
                id = 1,
                message = "Call Dana",
                recurrence = ReminderRecurrence.WEEKLY,
                completed = false
            )
        )

        val vm = viewModel()
        advanceUntilIdle()
        vm.complete(1)
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.reminders.size)
        assertEquals("Call Dana", vm.uiState.value.reminders[0].message)
    }

    @Test
    fun `completing a recurring reminder shows the server-returned next occurrence, not a locally computed date`() =
        runTest(
            mainDispatcherRule.testDispatcher
        ) {
            // M20 test case 3: the next occurrence's date must come from the server's
            // rescheduled reminder, never from a client-side computation.
            coEvery { reminderRepository.listForContact(5) } returns Result.success(
                listOf(
                    Reminder(id = 1, message = "Call Dana", recurrence = ReminderRecurrence.WEEKLY)
                )
            )
            coEvery { reminderRepository.complete(1) } returns Result.success(
                Reminder(
                    id = 1,
                    message = "Call Dana",
                    recurrence = ReminderRecurrence.WEEKLY,
                    completed = false,
                    remindAt = "2026-09-01T00:00:00Z"
                )
            )

            val vm = viewModel()
            advanceUntilIdle()
            vm.complete(1)
            advanceUntilIdle()

            assertEquals("2026-09-01T00:00:00Z", vm.uiState.value.reminders[0].remindAt)
        }

    @Test
    fun `delete removes the reminder from the list on success`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { reminderRepository.listForContact(5) } returns Result.success(
            listOf(Reminder(id = 1, message = "Call Dana"), Reminder(id = 2, message = "Gift"))
        )
        coEvery { reminderRepository.delete(1, any()) } returns Result.success(Unit)

        val vm = viewModel()
        advanceUntilIdle()
        vm.delete(1)
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.reminders.size)
        assertEquals("Gift", vm.uiState.value.reminders[0].message)
        assertNull(vm.uiState.value.deletingId)
    }

    @Test
    fun `delete failure keeps the reminder in the list`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { reminderRepository.listForContact(5) } returns Result.success(
            listOf(Reminder(id = 1, message = "Call Dana"))
        )
        coEvery { reminderRepository.delete(1, any()) } returns Result.failure(
            ApiError.Client(404, "Reminder not found")
        )

        val vm = viewModel()
        advanceUntilIdle()
        vm.delete(1)
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.reminders.size)
        assertEquals(404, (vm.uiState.value.error as? ApiError.Client)?.code)
        assertNull(vm.uiState.value.deletingId)
    }

    @Test
    fun `resuming reloads so a reminder saved on the form shows up`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { reminderRepository.listForContact(5) } returns Result.success(emptyList())
            val vm = viewModel()
            advanceUntilIdle()
            assertEquals(0, vm.uiState.value.reminders.size)

            // The form ran while this list sat beneath it on the back stack, then popped back.
            coEvery { reminderRepository.listForContact(5) } returns Result.success(
                listOf(
                    Reminder(id = 9, message = "New one", recurrence = ReminderRecurrence.WEEKLY)
                )
            )
            vm.onResumed()
            advanceUntilIdle()

            assertEquals(listOf("New one"), vm.uiState.value.reminders.map { it.message })
        }

    @Test
    fun `resuming during the first load does not fetch a second time`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { reminderRepository.listForContact(5) } returns Result.success(emptyList())
            val vm = viewModel()

            // ON_RESUME fires right after composition, before the init load has settled.
            vm.onResumed()
            advanceUntilIdle()

            coVerify(exactly = 1) { reminderRepository.listForContact(5) }
        }

    @Test
    fun `resuming after a failed first load retries and clears the error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { reminderRepository.listForContact(5) } returns Result.failure(
                ApiError.Client(500, "boom")
            )
            val vm = viewModel()
            advanceUntilIdle()
            assertEquals(500, (vm.uiState.value.error as? ApiError.Client)?.code)

            coEvery { reminderRepository.listForContact(5) } returns Result.success(
                listOf(Reminder(id = 3, message = "Back", recurrence = ReminderRecurrence.WEEKLY))
            )
            vm.onResumed()
            advanceUntilIdle()

            assertNull(vm.uiState.value.error)
            assertEquals(listOf("Back"), vm.uiState.value.reminders.map { it.message })
        }

    @Test
    fun `resuming while a reload is in flight does not start another fetch`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val gate = CompletableDeferred<Result<List<Reminder>>>()
            coEvery { reminderRepository.listForContact(5) } returns Result.success(emptyList())
            val vm = viewModel()
            advanceUntilIdle()

            coEvery { reminderRepository.listForContact(5) } coAnswers { gate.await() }
            vm.load()
            runCurrent()
            assertTrue(vm.uiState.value.isLoading)

            vm.onResumed()
            runCurrent()
            gate.complete(Result.success(emptyList()))
            advanceUntilIdle()

            // One initial fetch plus the explicit load(); the resume added none.
            coVerify(exactly = 2) { reminderRepository.listForContact(5) }
        }

    @Test
    fun `complete failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { reminderRepository.listForContact(5) } returns Result.success(
            listOf(Reminder(id = 1, message = "Call Dana"))
        )
        coEvery { reminderRepository.complete(1) } returns Result.failure(
            ApiError.Client(404, "Reminder not found")
        )

        val vm = viewModel()
        advanceUntilIdle()
        vm.complete(1)
        advanceUntilIdle()

        assertEquals(404, (vm.uiState.value.error as? ApiError.Client)?.code)
        assertNull(vm.uiState.value.completingId)
        assertEquals(1, vm.uiState.value.reminders.size)
    }
}

class ReminderFormViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val reminderRepository = mockk<ReminderRepository>()

    private val clock = Clock.fixed(
        Instant.parse("2026-03-08T07:30:00Z"),
        ZoneId.of("America/Los_Angeles")
    )
    private val today: LocalDate = LocalDate.of(2026, 3, 7)

    private fun createViewModel(
        contactId: Int = 5,
        reminderId: Int? = null,
        clock: Clock = this.clock
    ): ReminderFormViewModel {
        val handle = SavedStateHandle(
            mapOf("contactId" to contactId).toMutableMap().apply {
                if (reminderId != null) put("reminderId", reminderId)
            }
        )
        return ReminderFormViewModel(reminderRepository, handle, clock)
    }

    @Test
    fun `create mode starts with once recurrence and today's pre-filled date`() {
        val vm = createViewModel()
        val state = vm.uiState.value
        assertFalse(state.isEdit)
        assertEquals(ReminderRecurrence.ONCE, state.recurrence)
        assertEquals(5, state.contactId)
        // Web prefills getDateForRecurrence on create; M20 mirrors it.
        // The injected clock makes this the fixed local day, not the real one.
        assertEquals("${today}T00:00:00Z", state.remindAt)
    }

    @Test
    fun `the 23-59-59 local instant still uses that calendar day`() {
        // 2026-03-08T07:59:59Z is 23:59:59 on 2026-03-07 in Los Angeles (PST).
        val late = Clock.fixed(
            Instant.parse("2026-03-08T07:59:59Z"),
            ZoneId.of("America/Los_Angeles")
        )

        val vm = createViewModel(clock = late)

        assertEquals("2026-03-07T00:00:00Z", vm.uiState.value.remindAt)
    }

    @Test
    fun `the DST spring-forward boundary advances the calendar day`() {
        // 2026-03-08 02:00 local springs forward; 10:30Z is 03:30 PDT on the 8th.
        val afterDst = Clock.fixed(
            Instant.parse("2026-03-08T10:30:00Z"),
            ZoneId.of("America/Los_Angeles")
        )

        val vm = createViewModel(clock = afterDst)
        vm.onRecurrenceChange(ReminderRecurrence.WEEKLY)

        // The create form seeds the due date from the clock's local day, then
        // onRecurrenceChange applies the recurrence offset from that same day.
        assertEquals("2026-03-15T00:00:00Z", vm.uiState.value.remindAt)
    }

    @Test
    fun `create mode starts with reoccur from completion enabled`() {
        val vm = createViewModel()
        assertTrue(vm.uiState.value.reoccurFromCompletion)
    }

    @Test
    fun `changing recurrence in create mode auto-fills the due date from the recurrence`() =
        runTest(
            mainDispatcherRule.testDispatcher
        ) {
            // M20 test case (auto-date-from-recurrence): mirrors web's getDateForRecurrence.
            val vm = createViewModel()
            vm.onRecurrenceChange(ReminderRecurrence.WEEKLY)
            val state = vm.uiState.value
            assertEquals(ReminderRecurrence.WEEKLY, state.recurrence)
            // Independent oracle: a WEEKLY reminder is one week from the fixed today.
            // Calling ReminderFormState.dateForRecurrence here would assert the
            // implementation against itself and pass if WEEKLY regressed.
            val expected = today.plusWeeks(1).toString()
            assertEquals("${expected}T00:00:00Z", state.remindAt)
        }

    @Test
    fun `changing recurrence to once in create mode auto-fills today`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // Web's handleRecurrenceChange sets the date for *every* recurrence, including
        // once (which resets to today). M20 matches that rather than leaving the date stale.
        val vm = createViewModel()
        vm.onRecurrenceChange(ReminderRecurrence.WEEKLY)
        vm.onRecurrenceChange(ReminderRecurrence.ONCE)
        assertEquals("${today}T00:00:00Z", vm.uiState.value.remindAt)
    }

    @Test
    fun `every recurrence offsets the create-mode date from the injected today`() {
        // Independent oracle (web's getDateForRecurrence), one case per branch:
        // fixed today = 2026-03-07.
        val expected = mapOf(
            ReminderRecurrence.MONTHLY to "2026-04-07",
            ReminderRecurrence.QUARTERLY to "2026-06-07",
            ReminderRecurrence.SIX_MONTHS to "2026-09-07",
            ReminderRecurrence.YEARLY to "2027-03-07"
        )
        val vm = createViewModel()

        expected.forEach { (recurrence, date) ->
            vm.onRecurrenceChange(recurrence)
            assertEquals(recurrence, "${date}T00:00:00Z", vm.uiState.value.remindAt)
        }
    }

    private fun clockOn(day: String): Clock =
        Clock.fixed(Instant.parse("${day}T12:00:00Z"), ZoneId.of("UTC"))

    // Issue #4445: ADR 0015 Rule 6 puts a yearly 29 Feb on 1 March in a non-leap year.
    @Test
    fun `choosing yearly on 29 February fills 1 March of the next year`() {
        val vm = createViewModel(clock = clockOn("2028-02-29"))

        vm.onRecurrenceChange(ReminderRecurrence.YEARLY)

        assertEquals("2029-03-01T00:00:00Z", vm.uiState.value.remindAt)
    }

    @Test
    fun `a form opened as yearly on 29 February starts on 1 March of the next year`() {
        val handle = SavedStateHandle(
            mapOf("contactId" to 5, "recurrence" to ReminderRecurrence.YEARLY)
        )

        val vm = ReminderFormViewModel(reminderRepository, handle, clockOn("2028-02-29"))

        assertEquals("2029-03-01T00:00:00Z", vm.uiState.value.remindAt)
    }

    @Test
    fun `yearly on any other day around the leap day keeps the month and day`() {
        mapOf(
            "2027-02-28" to "2028-02-28",
            "2028-02-28" to "2029-02-28",
            "2027-03-01" to "2028-03-01",
            "2028-03-01" to "2029-03-01"
        ).forEach { (today, expected) ->
            val vm = createViewModel(clock = clockOn(today))
            vm.onRecurrenceChange(ReminderRecurrence.YEARLY)
            assertEquals("yearly from $today", "${expected}T00:00:00Z", vm.uiState.value.remindAt)
        }
    }

    @Test
    fun `month-based recurrences still end on the last day of a shorter month`() {
        listOf(
            Triple(ReminderRecurrence.MONTHLY, "2027-01-31", "2027-02-28"),
            Triple(ReminderRecurrence.MONTHLY, "2028-01-31", "2028-02-29"),
            Triple(ReminderRecurrence.MONTHLY, "2028-02-29", "2028-03-29"),
            Triple(ReminderRecurrence.QUARTERLY, "2026-11-30", "2027-02-28"),
            Triple(ReminderRecurrence.SIX_MONTHS, "2026-08-31", "2027-02-28")
        ).forEach { (recurrence, today, expected) ->
            val vm = createViewModel(clock = clockOn(today))
            vm.onRecurrenceChange(recurrence)
            assertEquals(
                "$recurrence from $today",
                "${expected}T00:00:00Z",
                vm.uiState.value.remindAt
            )
        }
    }

    @Test
    fun `a stay-in-touch prefill seeds the recurrence and its offset date`() {
        // M24: the detail screen opens the form with message + recurrence prefilled.
        val handle = SavedStateHandle(
            mapOf(
                "contactId" to 5,
                "message" to "Catch up with Ada",
                "recurrence" to ReminderRecurrence.QUARTERLY
            )
        )

        val state = ReminderFormViewModel(reminderRepository, handle, clock).uiState.value

        assertEquals("Catch up with Ada", state.message)
        assertEquals(ReminderRecurrence.QUARTERLY, state.recurrence)
        assertEquals("2026-06-07T00:00:00Z", state.remindAt)
    }

    @Test
    fun `changing recurrence in edit mode never overwrites the existing date`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { reminderRepository.get(1) } returns Result.success(
            Reminder(
                id = 1,
                message = "Call Dana",
                recurrence = ReminderRecurrence.ONCE,
                remindAt = "2026-08-10T14:00:00Z"
            )
        )

        val vm = createViewModel(reminderId = 1)
        advanceUntilIdle()
        vm.onRecurrenceChange(ReminderRecurrence.MONTHLY)
        advanceUntilIdle()

        assertEquals("2026-08-10T14:00:00Z", vm.uiState.value.remindAt)
    }

    @Test
    fun `save sends reoccur from completion on the create payload`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { reminderRepository.create(5, any()) } returns Result.success(
            Reminder(id = 1, message = "Call Dana")
        )

        val vm = createViewModel()
        vm.onMessageChange("Call Dana")
        vm.onRemindAtChange("2026-08-10T14:00:00Z")
        vm.onRecurrenceChange(ReminderRecurrence.WEEKLY)
        vm.onReoccurFromCompletionChange(false)
        vm.save()
        advanceUntilIdle()

        coVerify {
            reminderRepository.create(
                5,
                match<Reminder> { reminder -> reminder.reoccurFromCompletion == false }
            )
        }
        assertEquals(ReminderFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `save without message or date is blocked`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = createViewModel()
        vm.save()
        advanceUntilIdle()

        assertEquals(R.string.reminder_error_message, vm.uiState.value.errorRes)
        coVerify(exactly = 0) { reminderRepository.create(any(), any()) }
    }

    @Test
    fun `save in create mode calls create with the reminder fields`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { reminderRepository.create(5, any()) } returns Result.success(
            Reminder(id = 1, message = "Call Dana")
        )

        val vm = createViewModel()
        vm.onMessageChange("Call Dana")
        vm.onRecurrenceChange(ReminderRecurrence.WEEKLY)
        vm.onRemindAtChange("2026-08-10T14:00:00Z")
        vm.save()
        advanceUntilIdle()

        coVerify {
            reminderRepository.create(
                5,
                match<Reminder> { reminder ->
                    reminder.message == "Call Dana" &&
                        reminder.remindAt == "2026-08-10T14:00:00Z" &&
                        reminder.recurrence == ReminderRecurrence.WEEKLY &&
                        reminder.contactId == 5
                }
            )
        }
        assertEquals(ReminderFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `save in edit mode hydrates and calls update`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { reminderRepository.get(1) } returns Result.success(
            Reminder(
                id = 1,
                message = "Call Dana",
                recurrence = ReminderRecurrence.WEEKLY,
                remindAt = "2026-08-10T14:00:00Z"
            )
        )
        coEvery {
            reminderRepository.update(
                1,
                any(),
                any()
            )
        } returns Result.success(Reminder(id = 1, message = "Call Dana"))

        val vm = createViewModel(reminderId = 1)
        advanceUntilIdle()

        assertEquals("Call Dana", vm.uiState.value.message)
        assertEquals(ReminderRecurrence.WEEKLY, vm.uiState.value.recurrence)

        vm.onMessageChange("Call Dana today")
        vm.save()
        advanceUntilIdle()

        coVerify {
            reminderRepository.update(
                1,
                match<Reminder> { reminder -> reminder.message == "Call Dana today" },
                any()
            )
        }
        assertEquals(ReminderFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `a create failure clears isSaving and surfaces the error instead of blocking the button forever`() =
        runTest(mainDispatcherRule.testDispatcher) {
            // Coverage-analysis follow-up: only loadExisting()'s failure path was
            // tested before. If save()'s create/update failure branch regressed,
            // isSaving could stay true forever and permanently disable Save.
            coEvery { reminderRepository.create(5, any()) } returns Result.failure(
                ApiError.Client(400, "remind_at is required")
            )

            val vm = createViewModel()
            vm.onMessageChange("Call Dana")
            vm.onRemindAtChange("2026-08-10T14:00:00Z")
            vm.save()
            advanceUntilIdle()

            assertFalse(
                "a failed save must not leave isSaving stuck true",
                vm.uiState.value.isSaving
            )
            assertEquals("remind_at is required", vm.uiState.value.error?.message)
            assertNull(vm.events.value)
        }

    @Test
    fun `an update failure clears isSaving and surfaces the error instead of blocking the button forever`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { reminderRepository.get(1) } returns Result.success(
                Reminder(
                    id = 1,
                    message = "Call Dana",
                    recurrence = ReminderRecurrence.WEEKLY,
                    remindAt = "2026-08-10T14:00:00Z"
                )
            )
            coEvery { reminderRepository.update(1, any(), any()) } returns Result.failure(
                ApiError.Client(409, "Reminder was modified by another session")
            )

            val vm = createViewModel(reminderId = 1)
            advanceUntilIdle()
            vm.onMessageChange("Call Dana today")
            vm.save()
            advanceUntilIdle()

            assertFalse(
                "a failed save must not leave isSaving stuck true",
                vm.uiState.value.isSaving
            )
            assertEquals(
                "Reminder was modified by another session",
                vm.uiState.value.error?.message
            )
            assertNull(vm.events.value)
        }

    @Test
    fun `a date-only reminder is normalised to the UTC-midnight calendar day`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { reminderRepository.create(5, any()) } returns Result.success(
            Reminder(
                id = 1,
                message = "Call Dana",
                recurrence = ReminderRecurrence.ONCE,
                remindAt = "2026-08-10T00:00:00Z"
            )
        )

        val vm = createViewModel()
        vm.onMessageChange("Call Dana")
        vm.onRemindAtChange("2026-08-10")
        vm.save()
        advanceUntilIdle()

        coVerify {
            reminderRepository.create(5, match { it.remindAt == "2026-08-10T00:00:00Z" })
        }
    }

    @Test
    fun `edit hydration failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { reminderRepository.get(1) } returns Result.failure(
            ApiError.Client(404, "Reminder not found")
        )

        val vm = createViewModel(reminderId = 1)
        advanceUntilIdle()

        assertEquals(404, (vm.uiState.value.error as? ApiError.Client)?.code)
        assertFalse(vm.uiState.value.isLoading)
    }
}
