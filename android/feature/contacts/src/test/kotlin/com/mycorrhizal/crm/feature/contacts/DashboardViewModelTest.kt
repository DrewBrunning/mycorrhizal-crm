package com.mycorrhizal.crm.feature.contacts

import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.backup.BundleBackupStatus
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.BundleBackupRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.model.network.Birthday
import com.mycorrhizal.crm.model.network.CadenceHealth
import com.mycorrhizal.crm.model.network.CadencePolicy
import com.mycorrhizal.crm.model.network.DashboardRandomContact
import com.mycorrhizal.crm.model.network.DashboardReminder
import com.mycorrhizal.crm.model.network.DashboardResponse
import com.mycorrhizal.crm.model.network.DataDecayHealth
import com.mycorrhizal.crm.model.network.DataDecayPolicy
import com.mycorrhizal.crm.model.network.MessageResponse
import com.mycorrhizal.crm.model.network.OverdueCadence
import com.mycorrhizal.crm.model.network.OverdueDataDecayPolicy
import com.mycorrhizal.crm.model.network.ReachOutSuggestion
import com.mycorrhizal.crm.model.network.ReminderCompleteResponse
import com.mycorrhizal.crm.model.network.UpcomingOccasion
import com.mycorrhizal.crm.model.network.UpcomingOccasionsResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DashboardViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val unsentRepository = mockk<UnsentRepository>(relaxed = true)
    private val backupStatus = MutableStateFlow(BundleBackupStatus())
    private val bundleBackupRepository = mockk<BundleBackupRepository> {
        every { observeStatus() } returns backupStatus
        coEvery { dismissReminder(any()) } just Runs
    }

    private fun newViewModel(): Triple<DashboardViewModel, ApiClient, AuthRepository> {
        val apiClient = mockk<ApiClient>()
        val authRepository = mockk<AuthRepository>()
        val sessionManager = mockk<SessionManager>()
        every { authRepository.observeSession() } returns flowOf(SessionState())
        every { sessionManager.observeActiveProfile() } returns flowOf(null)
        coEvery { apiClient.getUpcomingOccasions(any()) } returns
            Result.success(UpcomingOccasionsResponse())
        val vm = DashboardViewModel(
            apiClient,
            authRepository,
            bundleBackupRepository,
            unsentRepository,
            sessionManager
        )
        vm.nowMillis = { NOW }
        return Triple(vm, apiClient, authRepository)
    }

    private fun fullDashboard() = DashboardResponse(
        birthdays = listOf(Birthday(name = "Alice", contactId = 1L)),
        randomContacts = listOf(
            DashboardRandomContact(
                id = 3,
                firstname = "Bob",
                lastname = "Smith",
                nickname = "Bobby"
            )
        ),
        upcomingReminders = listOf(
            DashboardReminder(
                id = 7,
                message = "Call Dana",
                remindAt = "2026-08-15T09:00:00Z",
                contactId = 3,
                contactName = "Bobby Smith"
            )
        ),
        overdue = listOf(
            OverdueCadence(
                policy = CadencePolicy(id = "c1", entityId = "u3"),
                health = CadenceHealth(overdueBy = 3),
                contactId = 3L,
                contactName = "Bobby Smith"
            )
        ),
        // Issue #212: the favorites quick-access block (web #173).
        favorites = listOf(
            DashboardRandomContact(id = 9, firstname = "Zebra", lastname = "Smith", nickname = "Z")
        ),
        // Issue #177: pending event-driven reach-out suggestions.
        reachOutSuggestions = listOf(
            ReachOutSuggestion(
                id = "s1",
                kind = "organization",
                oldValue = "OldCo",
                newValue = "NewCo",
                contactId = 3L,
                contactName = "Bobby Smith"
            )
        ),
        // Issue #352: contacts whose info is due for re-verification.
        dataDecayOverdue = listOf(
            OverdueDataDecayPolicy(
                policy = DataDecayPolicy(id = "d1", entityId = "u3"),
                health = DataDecayHealth(overdueBy = 40),
                contactId = 3L,
                contactName = "Bobby Smith"
            )
        )
    )

    @Test
    fun `one getDashboard call populates every widget and the legacy endpoints are never called`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(fullDashboard())

            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertFalse(state.isLoading)
            assertEquals(1, state.birthdays.size)
            assertEquals(1, state.upcomingReminders.size)
            assertEquals(1, state.randomContacts.size)
            assertEquals(1, state.overdueCadences.size)
            assertEquals(1, state.favorites.size)
            assertEquals(1, state.reachOutSuggestions.size)
            assertEquals(1, state.dataDecayOverdue.size)
            assertEquals("Zebra", state.favorites[0].firstname)
            // The M3 embedded contact name survives into the widget.
            assertEquals("Bobby Smith", state.upcomingReminders[0].contactName)

            coVerify(exactly = 1) { apiClient.getDashboard() }
            // The legacy fan-out M3 replaced must be absent — a half-migrated
            // dashboard that still calls any of these would pass otherwise.
            coVerify(exactly = 0) { apiClient.listUpcomingBirthdays() }
            coVerify(exactly = 0) { apiClient.listOverdueCadences() }
            coVerify(exactly = 0) { apiClient.listUpcomingReminders() }
        }

    @Test
    fun `an empty composite renders empty widgets without an error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(DashboardResponse())

            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertFalse(state.isLoading)
            assertNull(state.error)
            assertTrue(state.birthdays.isEmpty())
            assertTrue(state.upcomingReminders.isEmpty())
            assertTrue(state.randomContacts.isEmpty())
            assertTrue(state.overdueCadences.isEmpty())
            assertTrue(state.favorites.isEmpty())
            assertTrue(state.reachOutSuggestions.isEmpty())
            assertTrue(state.dataDecayOverdue.isEmpty())
        }

    @Test
    fun `hasContent is false for the default state and true when any widget has data`() {
        assertFalse(DashboardUiState().hasContent)
        assertTrue(DashboardUiState(birthdays = listOf(Birthday(name = "Alice"))).hasContent)
        assertTrue(
            DashboardUiState(upcomingReminders = listOf(DashboardReminder(id = 1))).hasContent
        )
        assertTrue(
            DashboardUiState(randomContacts = listOf(DashboardRandomContact(id = 1))).hasContent
        )
        assertTrue(DashboardUiState(overdueCadences = listOf(OverdueCadence())).hasContent)
        assertTrue(DashboardUiState(favorites = listOf(DashboardRandomContact(id = 1))).hasContent)
        assertTrue(
            DashboardUiState(reachOutSuggestions = listOf(ReachOutSuggestion(id = "s1"))).hasContent
        )
        assertTrue(DashboardUiState(dataDecayOverdue = listOf(OverdueDataDecayPolicy())).hasContent)
    }

    @Test
    fun `a dashboard fetch failure surfaces the error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.failure(
                ApiError.Server(500, "boom")
            )

            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertFalse(state.isLoading)
            assertTrue(state.error is ApiError.Server)
        }

    @Test
    fun `completing a reminder removes it from the widget before the call resolves`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(
                DashboardResponse(
                    upcomingReminders = listOf(
                        DashboardReminder(
                            id = 1,
                            message = "Call Dana",
                            contactName = "Bobby Smith"
                        ),
                        DashboardReminder(id = 2, message = "Water plants", contactName = "Alice")
                    )
                )
            ) andThen Result.success(
                DashboardResponse(
                    upcomingReminders = listOf(
                        DashboardReminder(id = 2, message = "Water plants", contactName = "Alice")
                    )
                )
            )
            coEvery { apiClient.completeReminder(1, false) } coAnswers {
                // The optimistic removal must have already happened by the
                // time the API call executes — a fetch-then-update
                // implementation would observe the reminder still present.
                assertTrue(viewModel.uiState.value.upcomingReminders.none { it.id == 1 })
                Result.success(ReminderCompleteResponse(message = "Reminder completed"))
            }
            advanceUntilIdle()

            viewModel.completeReminder(1)
            advanceUntilIdle()

            coVerify(exactly = 1) { apiClient.completeReminder(1, false) }
            assertEquals(listOf(2), viewModel.uiState.value.upcomingReminders.map { it.id })
            assertNull(viewModel.uiState.value.completingId)
        }

    @Test
    fun `a failed complete restores the reminder at its original position`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(
                DashboardResponse(
                    upcomingReminders = listOf(
                        DashboardReminder(
                            id = 1,
                            message = "Call Dana",
                            contactName = "Bobby Smith"
                        ),
                        DashboardReminder(id = 2, message = "Water plants", contactName = "Alice"),
                        DashboardReminder(id = 3, message = "Pay rent", contactName = "Alice")
                    )
                )
            )
            coEvery { apiClient.completeReminder(2, false) } returns
                Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            viewModel.completeReminder(2)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            // Restored to its original middle position, not merely re-appended.
            assertEquals(listOf(1, 2, 3), state.upcomingReminders.map { it.id })
            // A failed action is a transient actionError, never the dashboard-wide
            // load error — the widgets must keep rendering.
            assertTrue(state.actionError is ApiError.Server)
            assertNull(state.error)
            assertNull(state.completingId)
        }

    @Test
    fun `onActionErrorShown clears the transient action error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(fullDashboard())
            coEvery { apiClient.completeReminder(7, false) } returns
                Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            viewModel.completeReminder(7)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.actionError is ApiError.Server)

            viewModel.onActionErrorShown()
            assertNull(viewModel.uiState.value.actionError)
        }

    @Test
    fun `skipping a reminder calls complete with skip true and removes it optimistically`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(fullDashboard()) andThen
                Result.success(fullDashboard().copy(upcomingReminders = emptyList()))
            coEvery { apiClient.completeReminder(7, true) } returns
                Result.success(ReminderCompleteResponse(message = "Reminder skipped"))
            advanceUntilIdle()

            viewModel.completeReminder(7, skip = true)
            advanceUntilIdle()

            coVerify(exactly = 1) { apiClient.completeReminder(7, true) }
            assertTrue(viewModel.uiState.value.upcomingReminders.isEmpty())
            assertNull(viewModel.uiState.value.completingId)
        }

    @Test
    fun `dismissing a suggestion removes it from the widget before the call resolves`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(
                DashboardResponse(
                    reachOutSuggestions = listOf(
                        ReachOutSuggestion(
                            id = "s1",
                            kind = "organization",
                            newValue = "NewCo",
                            contactName = "Bobby Smith"
                        ),
                        ReachOutSuggestion(
                            id = "s2",
                            kind = "title",
                            newValue = "CTO",
                            contactName = "Alice"
                        )
                    )
                )
            )
            coEvery { apiClient.dismissReachOutSuggestion("s1") } coAnswers {
                // The optimistic removal must have already happened by the
                // time the API call executes.
                assertTrue(viewModel.uiState.value.reachOutSuggestions.none { it.id == "s1" })
                Result.success(MessageResponse(message = "Suggestion dismissed"))
            }
            advanceUntilIdle()

            viewModel.dismissReachOutSuggestion("s1")
            advanceUntilIdle()

            coVerify(exactly = 1) { apiClient.dismissReachOutSuggestion("s1") }
            assertEquals(listOf("s2"), viewModel.uiState.value.reachOutSuggestions.map { it.id })
            assertNull(viewModel.uiState.value.dismissingSuggestionId)
        }

    @Test
    fun `a failed dismiss restores the suggestion at its original position`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(
                DashboardResponse(
                    reachOutSuggestions = listOf(
                        ReachOutSuggestion(
                            id = "s1",
                            kind = "organization",
                            newValue = "NewCo",
                            contactName = "Bobby Smith"
                        ),
                        ReachOutSuggestion(
                            id = "s2",
                            kind = "title",
                            newValue = "CTO",
                            contactName = "Alice"
                        ),
                        ReachOutSuggestion(
                            id = "s3",
                            kind = "address",
                            newValue = "Elsewhere",
                            contactName = "Carol"
                        )
                    )
                )
            )
            coEvery { apiClient.dismissReachOutSuggestion("s2") } returns
                Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            viewModel.dismissReachOutSuggestion("s2")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            // Restored to its original middle position, not merely re-appended.
            assertEquals(listOf("s1", "s2", "s3"), state.reachOutSuggestions.map { it.id })
            assertTrue(state.actionError is ApiError.Server)
            assertNull(state.error)
            assertNull(state.dismissingSuggestionId)
        }

    @Test
    fun `verifying a data decay policy removes it from the widget before the call resolves`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(
                DashboardResponse(
                    dataDecayOverdue = listOf(
                        OverdueDataDecayPolicy(
                            policy = DataDecayPolicy(id = "d1"),
                            contactName = "Bobby Smith"
                        ),
                        OverdueDataDecayPolicy(
                            policy = DataDecayPolicy(id = "d2"),
                            contactName = "Alice"
                        )
                    )
                )
            )
            coEvery { apiClient.verifyDataDecayPolicy("d1") } coAnswers {
                // The optimistic removal must have already happened by the
                // time the API call executes.
                assertTrue(viewModel.uiState.value.dataDecayOverdue.none { it.policy?.id == "d1" })
                Result.success(DataDecayPolicy(id = "d1"))
            }
            advanceUntilIdle()

            viewModel.verifyDataDecay("d1")
            advanceUntilIdle()

            coVerify(exactly = 1) { apiClient.verifyDataDecayPolicy("d1") }
            assertEquals(
                listOf("d2"),
                viewModel.uiState.value.dataDecayOverdue.map { it.policy?.id }
            )
            assertNull(viewModel.uiState.value.verifyingDataDecayId)
        }

    @Test
    fun `a failed verify restores the data decay policy at its original position`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(
                DashboardResponse(
                    dataDecayOverdue = listOf(
                        OverdueDataDecayPolicy(
                            policy = DataDecayPolicy(id = "d1"),
                            contactName = "Bobby Smith"
                        ),
                        OverdueDataDecayPolicy(
                            policy = DataDecayPolicy(id = "d2"),
                            contactName = "Alice"
                        ),
                        OverdueDataDecayPolicy(
                            policy = DataDecayPolicy(id = "d3"),
                            contactName = "Carol"
                        )
                    )
                )
            )
            coEvery { apiClient.verifyDataDecayPolicy("d2") } returns
                Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            viewModel.verifyDataDecay("d2")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            // Restored to its original middle position, not merely re-appended.
            assertEquals(listOf("d1", "d2", "d3"), state.dataDecayOverdue.map { it.policy?.id })
            assertTrue(state.actionError is ApiError.Server)
            assertNull(state.error)
            assertNull(state.verifyingDataDecayId)
        }

    // Issue #1824: pre-cap totals feed the "Showing N of M" captions.

    private fun cappedDashboard() = DashboardResponse(
        upcomingReminders = listOf(
            DashboardReminder(id = 1, message = "A", contactName = "X"),
            DashboardReminder(id = 2, message = "B", contactName = "X")
        ),
        reachOutSuggestions = listOf(
            ReachOutSuggestion(id = "s1", kind = "organization", contactId = 1L, contactName = "X"),
            ReachOutSuggestion(id = "s2", kind = "organization", contactId = 2L, contactName = "Y")
        ),
        dataDecayOverdue = listOf(
            OverdueDataDecayPolicy(policy = DataDecayPolicy(id = "d1"), contactName = "X"),
            OverdueDataDecayPolicy(policy = DataDecayPolicy(id = "d2"), contactName = "Y")
        ),
        birthdaysTotal = 40,
        upcomingRemindersTotal = 60,
        overdueTotal = 26,
        reachOutSuggestionsTotal = 30,
        dataDecayOverdueTotal = 27
    )

    @Test
    fun `the server's pre-cap totals are carried into the ui state`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(cappedDashboard())

            advanceUntilIdle()

            assertEquals(
                DashboardTotals(
                    birthdays = 40,
                    upcomingReminders = 60,
                    overdue = 26,
                    reachOutSuggestions = 30,
                    dataDecayOverdue = 27
                ),
                viewModel.uiState.value.totals
            )
        }

    // Issue #3257: the summary-strip counts ride the one composite call.
    @Test
    fun `summary counts are carried into the ui state from the single dashboard call`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(
                DashboardResponse(contactsTotal = 25, favoritesTotal = 3, remindersDueWeekTotal = 1)
            )

            advanceUntilIdle()

            val summary = viewModel.uiState.value.summary
            assertEquals(DashboardSummary(25, 3, 1), summary)
            assertTrue(summary.showContacts)
            assertTrue(summary.showFavorites)
            assertTrue(summary.showRemindersDueWeek)
            assertFalse(summary.isEmpty)
            coVerify(exactly = 1) { apiClient.getDashboard() }
        }

    @Test
    fun `summary omits zero and null parts and is empty when nothing is left`() {
        val partial = DashboardSummary(contacts = 25, favorites = 0, remindersDueWeek = null)
        assertTrue(partial.showContacts)
        assertFalse(partial.showFavorites)
        assertFalse(partial.showRemindersDueWeek)
        assertFalse(partial.isEmpty)
        assertTrue(DashboardSummary().isEmpty)
        assertTrue(DashboardSummary(0, 0, 0).isEmpty)
    }

    @Test
    fun `an older server without summary counts leaves the summary empty`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(fullDashboard())

            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.summary.isEmpty)
        }

    @Test
    fun `an older server without totals leaves every total null`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(fullDashboard())

            advanceUntilIdle()

            assertEquals(DashboardTotals(), viewModel.uiState.value.totals)
        }

    @Test
    fun `completing a reminder shrinks its total and a failure restores it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(cappedDashboard()) andThen
                Result.success(
                    cappedDashboard().copy(
                        upcomingReminders = listOf(
                            DashboardReminder(id = 2, message = "B", contactName = "X"),
                            DashboardReminder(id = 3, message = "C", contactName = "X")
                        ),
                        upcomingRemindersTotal = 59
                    )
                )
            coEvery {
                apiClient.completeReminder(
                    1,
                    false
                )
            } returns Result.success(ReminderCompleteResponse(message = "ok"))
            coEvery {
                apiClient.completeReminder(
                    2,
                    false
                )
            } returns Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            viewModel.completeReminder(1)
            advanceUntilIdle()
            // The row left the list and the pre-cap total shrinks with it, so
            // the caption never reads "Showing 1 of 60" for a 59-row block.
            assertEquals(59, viewModel.uiState.value.totals.upcomingReminders)

            viewModel.completeReminder(2)
            advanceUntilIdle()
            assertEquals(59, viewModel.uiState.value.totals.upcomingReminders)
        }

    @Test
    fun `dismissing a suggestion shrinks its total and a failure restores it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(cappedDashboard())
            coEvery {
                apiClient.dismissReachOutSuggestion(
                    "s1"
                )
            } returns Result.success(MessageResponse(message = "ok"))
            coEvery {
                apiClient.dismissReachOutSuggestion(
                    "s2"
                )
            } returns Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            viewModel.dismissReachOutSuggestion("s1")
            advanceUntilIdle()
            assertEquals(29, viewModel.uiState.value.totals.reachOutSuggestions)

            viewModel.dismissReachOutSuggestion("s2")
            advanceUntilIdle()
            assertEquals(29, viewModel.uiState.value.totals.reachOutSuggestions)
        }

    @Test
    fun `verifying a policy shrinks its total and a failure restores it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(cappedDashboard())
            coEvery {
                apiClient.verifyDataDecayPolicy(
                    "d1"
                )
            } returns Result.success(DataDecayPolicy(id = "d1"))
            coEvery {
                apiClient.verifyDataDecayPolicy(
                    "d2"
                )
            } returns Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            viewModel.verifyDataDecay("d1")
            advanceUntilIdle()
            assertEquals(26, viewModel.uiState.value.totals.dataDecayOverdue)

            viewModel.verifyDataDecay("d2")
            advanceUntilIdle()
            assertEquals(26, viewModel.uiState.value.totals.dataDecayOverdue)
        }

    @Test
    fun `a failed action keeps an absent total null`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns Result.success(fullDashboard())
            coEvery {
                apiClient.completeReminder(
                    7,
                    false
                )
            } returns Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            viewModel.completeReminder(7)
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.totals.upcomingReminders)
        }

    @Test
    fun `dateFormat reflects the signed-in user's date_format preference`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val apiClient = mockk<ApiClient>()
            coEvery { apiClient.getUpcomingOccasions(any()) } returns
                Result.success(com.mycorrhizal.crm.model.network.UpcomingOccasionsResponse())
            val authRepository = mockk<AuthRepository>()
            val sessionManager = mockk<SessionManager>()
            every { authRepository.observeSession() } returns flowOf(
                SessionState(dateFormat = "us")
            )
            every { sessionManager.observeActiveProfile() } returns flowOf(null)
            coEvery { apiClient.getDashboard() } returns Result.success(DashboardResponse())

            val viewModel = DashboardViewModel(
                apiClient,
                authRepository,
                bundleBackupRepository,
                unsentRepository,
                sessionManager
            )
            advanceUntilIdle()

            assertEquals("us", viewModel.uiState.value.dateFormat)
        }

    @Test
    fun `switching the active profile clears dashboard data and refetches from the new server`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val apiClient = mockk<ApiClient>()
            val authRepository = mockk<AuthRepository>()
            val sessionManager = mockk<SessionManager>()
            val profileA = ServerProfile(
                id = "a",
                kind = ServerProfileKind.Remote("https://a.example.com"),
                label = "A"
            )
            val profileB = ServerProfile(
                id = "b",
                kind = ServerProfileKind.Remote("https://b.example.com"),
                label = "B"
            )
            val activeProfile = MutableStateFlow<ServerProfile?>(profileA)
            every { sessionManager.observeActiveProfile() } returns activeProfile
            every { authRepository.observeSession() } returns flowOf(SessionState())
            coEvery { apiClient.getUpcomingOccasions(any()) } returns
                Result.success(UpcomingOccasionsResponse())
            val secondLoad = CompletableDeferred<Result<DashboardResponse>>()
            var dashboardCalls = 0
            coEvery { apiClient.getDashboard() } coAnswers {
                if (dashboardCalls++ == 0) {
                    Result.success(fullDashboard())
                } else {
                    secondLoad.await()
                }
            }

            val vm = DashboardViewModel(
                apiClient,
                authRepository,
                bundleBackupRepository,
                unsentRepository,
                sessionManager
            )
            advanceUntilIdle()
            assertEquals("Zebra", vm.uiState.value.favorites.single().firstname)

            activeProfile.value = profileB
            runCurrent()

            // Previous-account data is gone immediately, before the new server answers.
            val cleared = vm.uiState.value
            assertTrue(cleared.birthdays.isEmpty())
            assertTrue(cleared.upcomingReminders.isEmpty())
            assertTrue(cleared.randomContacts.isEmpty())
            assertTrue(cleared.overdueCadences.isEmpty())
            assertTrue(cleared.favorites.isEmpty())
            assertTrue(cleared.reachOutSuggestions.isEmpty())
            assertTrue(cleared.dataDecayOverdue.isEmpty())
            assertTrue(cleared.occasions.isEmpty())
            assertEquals(DashboardSummary(), cleared.summary)
            assertEquals(DashboardTotals(), cleared.totals)

            secondLoad.complete(
                Result.success(
                    DashboardResponse(
                        favorites = listOf(
                            DashboardRandomContact(
                                id = 9,
                                firstname = "Olga",
                                lastname = "Old"
                            )
                        ),
                        contactsTotal = 2,
                        favoritesTotal = 0,
                        remindersDueWeekTotal = 0
                    )
                )
            )
            advanceUntilIdle()

            val loaded = vm.uiState.value
            assertEquals("Olga", loaded.favorites.single().firstname)
            assertEquals(2, loaded.summary.contacts)
            coVerify(exactly = 2) { apiClient.getDashboard() }
        }

    @Test
    fun `a retry tapped while a load is in flight is a no-op`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val apiClient = mockk<ApiClient>()
            coEvery { apiClient.getUpcomingOccasions(any()) } returns
                Result.success(com.mycorrhizal.crm.model.network.UpcomingOccasionsResponse())
            val authRepository = mockk<AuthRepository>()
            val sessionManager = mockk<SessionManager>()
            every { authRepository.observeSession() } returns flowOf(SessionState())
            every { sessionManager.observeActiveProfile() } returns flowOf(null)
            // Init load fails (drives the error state), the retry succeeds.
            coEvery { apiClient.getDashboard() } returns
                Result.failure(ApiError.Server(500, "boom")) andThen
                Result.success(DashboardResponse())

            val viewModel = DashboardViewModel(
                apiClient,
                authRepository,
                bundleBackupRepository,
                unsentRepository,
                sessionManager
            )
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.error is ApiError.Server)

            viewModel.load()
            viewModel.load()
            advanceUntilIdle()

            // Exactly one retry despite two taps (the second saw the in-flight Job and bailed).
            assertNull(viewModel.uiState.value.error)
            coVerify(exactly = 2) { apiClient.getDashboard() }
        }

    // --- #4426: the composite is refetched after a complete/skip ---

    /** A server-capped page: two rows shown of [total], with [dueWeek] due this week. */
    private fun reminderPage(vararg ids: Int, total: Int, dueWeek: Int) = DashboardResponse(
        upcomingReminders = ids.map {
            DashboardReminder(id = it, message = "Reminder $it", contactName = "X")
        },
        upcomingRemindersTotal = total,
        remindersDueWeekTotal = dueWeek
    )

    private fun DashboardViewModel.reminderIds() = uiState.value.upcomingReminders.map { it.id }

    private fun assertCappedListRefills(skip: Boolean) =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns
                Result.success(reminderPage(1, 2, total = 3, dueWeek = 3)) andThen
                Result.success(reminderPage(2, 3, total = 2, dueWeek = 2))
            coEvery { apiClient.completeReminder(1, skip) } returns
                Result.success(ReminderCompleteResponse(message = "ok"))
            advanceUntilIdle()
            assertEquals(listOf(1, 2), viewModel.reminderIds())

            viewModel.completeReminder(1, skip)
            advanceUntilIdle()

            assertEquals(listOf(2, 3), viewModel.reminderIds())
            assertEquals(2, viewModel.uiState.value.totals.upcomingReminders)
            assertEquals(2, viewModel.uiState.value.summary.remindersDueWeek)
            assertNull(viewModel.uiState.value.completingId)
            coVerify(exactly = 2) { apiClient.getDashboard() }
        }

    @Test
    fun `completing a reminder refills the capped list and the due-week count`() =
        assertCappedListRefills(skip = false)

    @Test
    fun `skipping a reminder refills the capped list and the due-week count`() =
        assertCappedListRefills(skip = true)

    @Test
    fun `the refetch after a completion is silent and does not hold the next action`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            val refetch = CompletableDeferred<Result<DashboardResponse>>()
            var calls = 0
            coEvery { apiClient.getDashboard() } coAnswers {
                if (calls++ == 0) {
                    Result.success(reminderPage(1, 2, total = 3, dueWeek = 3))
                } else {
                    refetch.await()
                }
            }
            coEvery { apiClient.completeReminder(1, false) } returns
                Result.success(ReminderCompleteResponse(message = "ok"))
            advanceUntilIdle()

            viewModel.completeReminder(1)
            advanceUntilIdle()

            assertEquals("the refetch must be in flight", 2, calls)
            assertFalse(viewModel.uiState.value.isLoading)
            assertNull(viewModel.uiState.value.completingId)
            assertEquals(listOf(2), viewModel.reminderIds())

            refetch.complete(Result.success(reminderPage(2, 3, total = 2, dueWeek = 2)))
            advanceUntilIdle()
            assertEquals(listOf(2, 3), viewModel.reminderIds())
        }

    @Test
    fun `a failed refetch keeps the reminder removed and shows no error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns
                Result.success(reminderPage(1, 2, total = 3, dueWeek = 3)) andThen
                Result.failure(ApiError.Server(500, "boom"))
            coEvery { apiClient.completeReminder(1, false) } returns
                Result.success(ReminderCompleteResponse(message = "ok"))
            advanceUntilIdle()

            viewModel.completeReminder(1)
            advanceUntilIdle()

            coVerify(exactly = 2) { apiClient.getDashboard() }
            val state = viewModel.uiState.value
            assertEquals(listOf(2), viewModel.reminderIds())
            assertEquals(2, state.totals.upcomingReminders)
            assertNull(state.error)
            assertNull(state.actionError)
            assertFalse(state.isLoading)
            assertNull(state.completingId)
        }

    @Test
    fun `a failed completion restores the row and does not refetch`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            coEvery { apiClient.getDashboard() } returns
                Result.success(reminderPage(1, 2, total = 3, dueWeek = 3))
            coEvery { apiClient.completeReminder(1, false) } returns
                Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            viewModel.completeReminder(1)
            advanceUntilIdle()

            assertEquals(listOf(1, 2), viewModel.reminderIds())
            assertEquals(3, viewModel.uiState.value.totals.upcomingReminders)
            assertTrue(viewModel.uiState.value.actionError is ApiError.Server)
            coVerify(exactly = 1) { apiClient.getDashboard() }
        }

    @Test
    fun `a refetch that finishes after another completion does not bring its row back`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            val firstRefetch = CompletableDeferred<Result<DashboardResponse>>()
            val secondCompletion = CompletableDeferred<Result<ReminderCompleteResponse>>()
            var calls = 0
            coEvery { apiClient.getDashboard() } coAnswers {
                when (calls++) {
                    0 -> Result.success(reminderPage(1, 2, total = 4, dueWeek = 4))

                    // A response already on its way back still arrives after a cancel.
                    1 -> withContext(NonCancellable) { firstRefetch.await() }

                    else -> Result.success(reminderPage(3, 4, total = 2, dueWeek = 2))
                }
            }
            coEvery { apiClient.completeReminder(1, false) } returns
                Result.success(ReminderCompleteResponse(message = "ok"))
            coEvery { apiClient.completeReminder(2, false) } coAnswers { secondCompletion.await() }
            advanceUntilIdle()

            viewModel.completeReminder(1)
            advanceUntilIdle()
            viewModel.completeReminder(2)
            advanceUntilIdle()
            assertEquals("the first refetch must be in flight", 2, calls)

            // The first refetch was answered before reminder 2 was completed.
            firstRefetch.complete(Result.success(reminderPage(2, 3, total = 3, dueWeek = 3)))
            advanceUntilIdle()
            assertFalse(2 in viewModel.reminderIds())

            secondCompletion.complete(Result.success(ReminderCompleteResponse(message = "ok")))
            advanceUntilIdle()
            assertEquals(listOf(3, 4), viewModel.reminderIds())
            assertEquals(2, viewModel.uiState.value.summary.remindersDueWeek)
        }

    @Test
    fun `a refetch that finishes after a newer load is ignored`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            val refetch = CompletableDeferred<Result<DashboardResponse>>()
            var calls = 0
            coEvery { apiClient.getDashboard() } coAnswers {
                when (calls++) {
                    0 -> Result.success(reminderPage(1, 2, total = 3, dueWeek = 3))
                    1 -> withContext(NonCancellable) { refetch.await() }
                    else -> Result.success(reminderPage(8, 9, total = 2, dueWeek = 1))
                }
            }
            coEvery { apiClient.completeReminder(1, false) } returns
                Result.success(ReminderCompleteResponse(message = "ok"))
            advanceUntilIdle()

            viewModel.completeReminder(1)
            advanceUntilIdle()
            assertEquals("the refetch must be in flight", 2, calls)
            viewModel.load()
            advanceUntilIdle()
            assertEquals(listOf(8, 9), viewModel.reminderIds())

            refetch.complete(Result.success(reminderPage(2, 3, total = 2, dueWeek = 2)))
            advanceUntilIdle()

            assertEquals(listOf(8, 9), viewModel.reminderIds())
            assertEquals(1, viewModel.uiState.value.summary.remindersDueWeek)
            assertFalse(viewModel.uiState.value.isLoading)
        }

    @Test
    fun `a refetch for the previous profile never lands in the new one`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val apiClient = mockk<ApiClient>()
            val authRepository = mockk<AuthRepository>()
            val sessionManager = mockk<SessionManager>()
            fun profile(id: String) = ServerProfile(
                id = id,
                kind = ServerProfileKind.Remote("https://$id.example.com"),
                label = id
            )
            val activeProfile = MutableStateFlow<ServerProfile?>(profile("a"))
            every { sessionManager.observeActiveProfile() } returns activeProfile
            every { authRepository.observeSession() } returns flowOf(SessionState())
            coEvery { apiClient.getUpcomingOccasions(any()) } returns
                Result.success(UpcomingOccasionsResponse())
            val refetch = CompletableDeferred<Result<DashboardResponse>>()
            var calls = 0
            coEvery { apiClient.getDashboard() } coAnswers {
                when (calls++) {
                    0 -> Result.success(reminderPage(1, 2, total = 3, dueWeek = 3))
                    1 -> withContext(NonCancellable) { refetch.await() }
                    else -> Result.success(reminderPage(8, total = 1, dueWeek = 1))
                }
            }
            coEvery { apiClient.completeReminder(1, false) } returns
                Result.success(ReminderCompleteResponse(message = "ok"))
            val viewModel = DashboardViewModel(
                apiClient,
                authRepository,
                bundleBackupRepository,
                unsentRepository,
                sessionManager
            )
            advanceUntilIdle()

            viewModel.completeReminder(1)
            advanceUntilIdle()
            assertEquals("the refetch must be in flight", 2, calls)
            activeProfile.value = profile("b")
            advanceUntilIdle()
            refetch.complete(Result.success(reminderPage(2, 3, total = 2, dueWeek = 2)))
            advanceUntilIdle()

            assertEquals(listOf(8), viewModel.reminderIds())
        }

    @Test
    fun `a failed second completion still refills the list after the first`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, apiClient, _) = newViewModel()
            val refetch = CompletableDeferred<Result<DashboardResponse>>()
            var calls = 0
            coEvery { apiClient.getDashboard() } coAnswers {
                when (calls++) {
                    0 -> Result.success(reminderPage(1, 2, total = 4, dueWeek = 4))
                    1 -> refetch.await()
                    else -> Result.success(reminderPage(2, 3, total = 3, dueWeek = 3))
                }
            }
            coEvery { apiClient.completeReminder(1, false) } returns
                Result.success(ReminderCompleteResponse(message = "ok"))
            coEvery { apiClient.completeReminder(2, false) } returns
                Result.failure(ApiError.Server(500, "boom"))
            advanceUntilIdle()

            viewModel.completeReminder(1)
            advanceUntilIdle()
            viewModel.completeReminder(2)
            advanceUntilIdle()

            assertEquals(listOf(2, 3), viewModel.reminderIds())
            assertTrue(viewModel.uiState.value.actionError is ApiError.Server)
        }

    /** A refetch requested before [action] still lists what it removes, so it must be dropped. */
    private fun assertRefetchDroppedBy(
        stubAction: (ApiClient) -> Unit,
        action: DashboardViewModel.() -> Unit,
        removedRows: DashboardUiState.() -> List<Any>
    ) = runTest(mainDispatcherRule.testDispatcher) {
        val (viewModel, apiClient, _) = newViewModel()
        val refetch = CompletableDeferred<Result<DashboardResponse>>()
        val before = fullDashboard()
        var calls = 0
        coEvery { apiClient.getDashboard() } coAnswers {
            if (calls++ == 0) {
                Result.success(before)
            } else {
                withContext(NonCancellable) { refetch.await() }
            }
        }
        coEvery { apiClient.completeReminder(7, false) } returns
            Result.success(ReminderCompleteResponse(message = "ok"))
        stubAction(apiClient)
        advanceUntilIdle()

        viewModel.completeReminder(7)
        advanceUntilIdle()
        assertEquals("the refetch must be in flight", 2, calls)
        viewModel.action()
        advanceUntilIdle()
        refetch.complete(Result.success(before.copy(upcomingReminders = emptyList())))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.removedRows().isEmpty())
    }

    @Test
    fun `a refetch in flight does not bring back a dismissed suggestion`() = assertRefetchDroppedBy(
        stubAction = {
            coEvery { it.dismissReachOutSuggestion("s1") } returns
                Result.success(MessageResponse(message = "ok"))
        },
        action = { dismissReachOutSuggestion("s1") },
        removedRows = { reachOutSuggestions }
    )

    @Test
    fun `a refetch in flight does not bring back a verified policy`() = assertRefetchDroppedBy(
        stubAction = {
            coEvery { it.verifyDataDecayPolicy("d1") } returns
                Result.success(DataDecayPolicy(id = "d1", entityId = "u3"))
        },
        action = { verifyDataDecay("d1") },
        removedRows = { dataDecayOverdue }
    )

    // --- Issue #1264: local-profile backup reminder banner -----------------------

    private fun stubDashboard(apiClient: ApiClient) {
        coEvery { apiClient.getDashboard() } returns Result.success(DashboardResponse())
    }

    @Test
    fun `banner shows for a never-exported local profile`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        backupStatus.value = BundleBackupStatus(isLocalProfile = true)
        val (vm, api, _) = newViewModel()
        stubDashboard(api)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.showBackupReminder)
    }

    @Test
    fun `banner is hidden for a remote profile even if never exported`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        backupStatus.value = BundleBackupStatus(isLocalProfile = false)
        val (vm, api, _) = newViewModel()
        stubDashboard(api)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.showBackupReminder)
    }

    @Test
    fun `banner is hidden right after an export and returns once it goes stale`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        backupStatus.value = BundleBackupStatus(isLocalProfile = true, lastExportAt = NOW - DAY)
        val (vm, api, _) = newViewModel()
        stubDashboard(api)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.showBackupReminder)

        backupStatus.value = BundleBackupStatus(
            isLocalProfile = true,
            lastExportAt = NOW - 31 * DAY
        )
        advanceUntilIdle()
        assertTrue(vm.uiState.value.showBackupReminder)
    }

    @Test
    fun `dismissing the banner records the dismissal at now`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        backupStatus.value = BundleBackupStatus(isLocalProfile = true)
        val (vm, api, _) = newViewModel()
        stubDashboard(api)
        advanceUntilIdle()

        vm.dismissBackupReminder()
        advanceUntilIdle()

        coVerify { bundleBackupRepository.dismissReminder(NOW) }
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
        const val NOW = 1_800_000_000_000L
    }

    // ADR 0024 part 3 (issue #2521): the upcoming-occasions card loads on its own so its
    // failure can never blank the rest of the dashboard.
    private fun occasion(name: String = "Ann") = UpcomingOccasion(
        contactId = 1,
        contactName = name,
        source = "birthday",
        label = "Birthday",
        date = "2026-12-01",
        daysUntil = 3
    )

    @Test
    fun `upcoming occasions load for the 30 day window beside the composite`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (vm, api, _) = newViewModel()
            coEvery { api.getDashboard() } returns Result.success(DashboardResponse())
            coEvery { api.getUpcomingOccasions(30) } returns
                Result.success(UpcomingOccasionsResponse(listOf(occasion()), days = 30))

            vm.load()
            advanceUntilIdle()

            assertEquals(30, vm.uiState.value.occasionsDays)
            assertEquals(listOf("Ann"), vm.uiState.value.occasions.map { it.contactName })
            assertNull(vm.uiState.value.error)
        }

    @Test
    fun `an occasions failure keeps the dashboard and records its own error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (vm, api, _) = newViewModel()
            coEvery { api.getDashboard() } returns Result.success(fullDashboard())
            coEvery { api.getUpcomingOccasions(30) } returns
                Result.failure(ApiError.Client(500, "boom"))

            vm.load()
            advanceUntilIdle()

            assertNull(vm.uiState.value.error)
            assertTrue(vm.uiState.value.birthdays.isNotEmpty())
            assertTrue(vm.uiState.value.occasionsError is ApiError.Client)
            assertTrue(vm.uiState.value.occasions.isEmpty())
        }

    @Test
    fun `switching to 90 days refetches and replaces the rows, ignoring bad windows`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (vm, api, _) = newViewModel()
            coEvery { api.getDashboard() } returns Result.success(DashboardResponse())
            coEvery { api.getUpcomingOccasions(30) } returns
                Result.success(UpcomingOccasionsResponse(listOf(occasion("Near"))))
            coEvery { api.getUpcomingOccasions(90) } returns
                Result.success(UpcomingOccasionsResponse(listOf(occasion("Far"))))
            vm.load()
            advanceUntilIdle()

            vm.setOccasionsDays(90)
            advanceUntilIdle()
            assertEquals(90, vm.uiState.value.occasionsDays)
            assertEquals(listOf("Far"), vm.uiState.value.occasions.map { it.contactName })

            vm.setOccasionsDays(7)
            vm.setOccasionsDays(90)
            advanceUntilIdle()
            coVerify(exactly = 0) { api.getUpcomingOccasions(7) }
            coVerify(exactly = 1) { api.getUpcomingOccasions(90) }
        }

    @Test
    fun `a late 30 day response never replaces the 90 day rows the user switched to`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (vm, api, _) = newViewModel()
            val slow30 = CompletableDeferred<Result<UpcomingOccasionsResponse>>()
            coEvery { api.getDashboard() } returns Result.success(DashboardResponse())
            coEvery { api.getUpcomingOccasions(30) } coAnswers { slow30.await() }
            coEvery { api.getUpcomingOccasions(90) } returns
                Result.success(UpcomingOccasionsResponse(listOf(occasion("Far"))))
            vm.load()
            runCurrent()

            vm.setOccasionsDays(90)
            advanceUntilIdle()
            slow30.complete(Result.success(UpcomingOccasionsResponse(listOf(occasion("Near")))))
            advanceUntilIdle()

            assertEquals(90, vm.uiState.value.occasionsDays)
            assertEquals(listOf("Far"), vm.uiState.value.occasions.map { it.contactName })
        }

    @Test
    fun `a late 30 day failure never blanks the 90 day rows or sets an error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (vm, api, _) = newViewModel()
            val slow30 = CompletableDeferred<Result<UpcomingOccasionsResponse>>()
            coEvery { api.getDashboard() } returns Result.success(DashboardResponse())
            coEvery { api.getUpcomingOccasions(30) } coAnswers { slow30.await() }
            coEvery { api.getUpcomingOccasions(90) } returns
                Result.success(UpcomingOccasionsResponse(listOf(occasion("Far"))))
            vm.load()
            runCurrent()

            vm.setOccasionsDays(90)
            advanceUntilIdle()
            slow30.complete(Result.failure(ApiError.Client(500, "boom")))
            advanceUntilIdle()

            assertEquals(listOf("Far"), vm.uiState.value.occasions.map { it.contactName })
            assertNull(vm.uiState.value.occasionsError)
        }
}
