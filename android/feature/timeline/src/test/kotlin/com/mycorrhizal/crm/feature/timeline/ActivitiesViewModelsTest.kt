package com.mycorrhizal.crm.feature.timeline

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactActivitiesPage
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityImage
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.ContactFlat
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ActivitiesViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val activityRepository = mockk<ActivityRepository>()

    @Before
    fun stubImages() {
        coEvery { activityRepository.listImages(any()) } returns Result.success(emptyList())
    }

    private fun viewModel(contactId: Int = 5): ActivitiesViewModel = ActivitiesViewModel(
        activityRepository,
        FakeUnsentRepository(),
        SavedStateHandle(mapOf("contactId" to contactId))
    )

    @Test
    fun `loads the contact's activities on init`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery {
            activityRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactActivitiesPage(
                activities = listOf(
                    Activity(id = 1, title = "Coffee"),
                    Activity(id = 2, title = "Call")
                ),
                nextCursor = null
            )
        )

        val vm = viewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertEquals(2, state.activities.size)
        assertEquals("Coffee", state.activities[0].title)
        assertNull(state.error)
    }

    @Test
    fun `missing contact id sets an error`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = viewModel(contactId = 0)
        advanceUntilIdle()

        assertEquals(R.string.activity_error_missing_id, vm.uiState.value.errorRes)
    }

    @Test
    fun `failure surfaces the display message`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery {
            activityRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.failure(
            ApiError.Client(404, "Contact not found")
        )

        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(404, (vm.uiState.value.error as? ApiError.Client)?.code)
        assertTrue(vm.uiState.value.activities.isEmpty())
    }

    @Test
    fun `search change debounces and reloads with the query`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            activityRepository.listForContact(
                any(),
                any(),
                any(),
                any(),
                any(),
                any()
            )
        } returns Result.success(
            ContactActivitiesPage(activities = emptyList(), nextCursor = null)
        )

        val vm = viewModel()
        advanceUntilIdle()
        vm.onSearchChange("coffee")
        advanceUntilIdle()

        coVerify { activityRepository.listForContact(5, null, null, "coffee", null, null) }
    }

    @Test
    fun `date filters reload with the bounds`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery {
            activityRepository.listForContact(
                any(),
                any(),
                any(),
                any(),
                any(),
                any()
            )
        } returns Result.success(
            ContactActivitiesPage(activities = emptyList(), nextCursor = null)
        )

        val vm = viewModel()
        advanceUntilIdle()
        vm.onFromDateChange("2026-08-01")
        vm.onToDateChange("2026-08-10")
        advanceUntilIdle()

        coVerify {
            activityRepository.listForContact(
                5,
                null,
                null,
                null,
                "2026-08-01",
                "2026-08-10"
            )
        }
    }

    @Test
    fun `a superseding load cancels the in-flight request so stale results never win`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val staleGate = CompletableDeferred<Unit>()
        coEvery {
            activityRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactActivitiesPage(
                activities = listOf(Activity(id = 1, title = "all")),
                nextCursor = null
            )
        )
        coEvery { activityRepository.listForContact(5, null, null, "a", null, null) } coAnswers {
            staleGate.await()
            Result.success(
                ContactActivitiesPage(
                    activities = listOf(Activity(id = 1, title = "stale")),
                    nextCursor = null
                )
            )
        }
        coEvery {
            activityRepository.listForContact(
                5,
                null,
                null,
                "ab",
                null,
                null
            )
        } returns Result.success(
            ContactActivitiesPage(
                activities = listOf(Activity(id = 2, title = "fresh")),
                nextCursor = null
            )
        )

        val vm = viewModel()
        advanceUntilIdle()
        vm.onSearchChange("a")
        advanceUntilIdle() // load("a") starts and suspends on the gate
        vm.onSearchChange("ab")
        advanceUntilIdle() // load("ab") supersedes
        staleGate.complete(Unit) // the stale request would land here if it weren't cancelled
        advanceUntilIdle()

        assertEquals(listOf(2), vm.uiState.value.activities.map { it.id })
        assertEquals("fresh", vm.uiState.value.activities.single().title)
    }

    @Test
    fun `load more appends the next page without duplicating`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            activityRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactActivitiesPage(
                activities = listOf(
                    Activity(id = 1, title = "One"),
                    Activity(id = 2, title = "Two")
                ),
                nextCursor = "cursor-1"
            )
        )
        coEvery {
            activityRepository.listForContact(
                5,
                "cursor-1",
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactActivitiesPage(
                activities = listOf(Activity(id = 3, title = "Three")),
                nextCursor = null
            )
        )

        val vm = viewModel()
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(listOf(1, 2, 3), state.activities.map { it.id })
        assertNull(state.nextCursor)
    }

    @Test
    fun `delete removes the item on success and keeps it on failure`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            activityRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactActivitiesPage(
                activities = listOf(
                    Activity(id = 1, title = "One"),
                    Activity(id = 2, title = "Two")
                ),
                nextCursor = null
            )
        )
        coEvery { activityRepository.delete(1, any()) } returns Result.success(Unit)
        coEvery {
            activityRepository.delete(
                2,
                any()
            )
        } returns Result.failure(ApiError.Client(500, "boom"))

        val vm = viewModel()
        advanceUntilIdle()

        vm.delete(1)
        advanceUntilIdle()
        assertEquals(listOf(2), vm.uiState.value.activities.map { it.id })

        vm.delete(2)
        advanceUntilIdle()
        assertEquals(listOf(2), vm.uiState.value.activities.map { it.id })
        assertEquals("boom", vm.uiState.value.error?.message)
    }

    @Test
    fun `loads image thumbnails for the page`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery {
            activityRepository.listForContact(5, null, null, null, null, null)
        } returns Result.success(
            ContactActivitiesPage(
                activities = listOf(Activity(id = 1, title = "Coffee")),
                nextCursor = null
            )
        )
        coEvery { activityRepository.listImages(1) } returns Result.success(
            listOf(ActivityImage(id = 9, activityId = 1, thumbnailUrl = "/t"))
        )

        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.imagesByActivity[1]?.size)
    }

    @Test
    fun `a filter change during load more clears the loading-more flag`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val gate = CompletableDeferred<Unit>()
        coEvery { activityRepository.listForContact(5, null, null, null, null, null) } returns
            Result.success(
                ContactActivitiesPage(
                    activities = listOf(Activity(id = 1)),
                    nextCursor = "cursor-1"
                )
            )
        coEvery { activityRepository.listForContact(5, "cursor-1", null, null, null, null) } coAnswers
            {
                gate.await()
                Result.success(ContactActivitiesPage(activities = emptyList(), nextCursor = null))
            }
        coEvery { activityRepository.listForContact(5, null, null, "a", null, null) } returns
            Result.success(
                ContactActivitiesPage(
                    activities = listOf(Activity(id = 2)),
                    nextCursor = "cursor-2"
                )
            )
        coEvery { activityRepository.listForContact(5, "cursor-2", null, "a", null, null) } returns
            Result.success(
                ContactActivitiesPage(activities = listOf(Activity(id = 3)), nextCursor = null)
            )

        val vm = viewModel()
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle() // the page request suspends on the gate
        assertTrue(vm.uiState.value.isLoadingMore)

        vm.onSearchChange("a")
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoadingMore)
        vm.loadMore()
        advanceUntilIdle()
        coVerify { activityRepository.listForContact(5, "cursor-2", null, "a", null, null) }
        assertFalse(vm.uiState.value.isLoadingMore)
        assertTrue(vm.uiState.value.activities.any { it.id == 3 })
    }

    @Test
    fun `a failed filter reload after a cancelled page still allows load more`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val gate = CompletableDeferred<Unit>()
        coEvery { activityRepository.listForContact(5, null, null, null, null, null) } returns
            Result.success(
                ContactActivitiesPage(
                    activities = listOf(Activity(id = 1)),
                    nextCursor = "cursor-1"
                )
            )
        coEvery { activityRepository.listForContact(5, "cursor-1", null, null, null, null) } coAnswers
            {
                gate.await()
                Result.success(ContactActivitiesPage(activities = emptyList(), nextCursor = null))
            }
        coEvery { activityRepository.listForContact(5, null, null, "a", null, null) } returns
            Result.failure(
                ApiError.Client(500, "boom")
            )
        coEvery { activityRepository.listForContact(5, "cursor-1", null, "a", null, null) } returns
            Result.success(
                ContactActivitiesPage(activities = listOf(Activity(id = 3)), nextCursor = null)
            )

        val vm = viewModel()
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle() // the page request suspends on the gate
        assertTrue(vm.uiState.value.isLoadingMore)

        vm.onSearchChange("a")
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoadingMore)
        vm.loadMore()
        advanceUntilIdle()
        coVerify { activityRepository.listForContact(5, "cursor-1", null, "a", null, null) }
        assertFalse(vm.uiState.value.isLoadingMore)
        assertTrue(vm.uiState.value.activities.any { it.id == 3 })
    }
}

class ActivityFormViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val activityRepository = mockk<ActivityRepository>()
    private val contactRepository = mockk<ContactRepository>()

    @Before
    fun setUp() {
        coEvery { activityRepository.listImages(any()) } returns Result.success(emptyList())
        coEvery { activityRepository.uploadImage(any(), any(), any(), any()) } returns
            Result.failure(RuntimeException("not used"))
        coEvery { activityRepository.deleteImage(any(), any()) } returns
            Result.failure(RuntimeException("not used"))
        // Create mode seeds the participant list with the route contact
        // (best-effort name resolution); the failure fallback is a bare
        // "#id" chip, which is all these tests need.
        coEvery {
            contactRepository.getContact(
                any()
            )
        } returns Result.failure(RuntimeException("offline"))
    }

    private fun createViewModel(
        contactId: Int = 5,
        activityId: Int? = null
    ): ActivityFormViewModel {
        val handle = SavedStateHandle(
            mapOf("contactId" to contactId).toMutableMap().apply {
                if (activityId != null) put("activityId", activityId)
            }
        )
        return ActivityFormViewModel(
            activityRepository,
            contactRepository,
            FakeUnsentRepository(activities = activityRepository),
            FakeRecoveryRepository(),
            handle
        )
    }

    @Test
    fun `create mode starts empty`() {
        val vm = createViewModel()
        val state = vm.uiState.value
        assertFalse(state.isEdit)
        assertEquals(5, state.contactId)
        assertNull(state.activityId)
    }

    @Test
    fun `save without a title is blocked`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = createViewModel()
        vm.onTypeChange("call")
        vm.save()
        advanceUntilIdle()

        assertEquals(R.string.activity_error_title, vm.uiState.value.errorRes)
        coVerify(exactly = 0) { activityRepository.create(any(), any()) }
    }

    @Test
    fun `save without a date is blocked`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = createViewModel()
        vm.onTitleChange("Lunch")
        vm.save()
        advanceUntilIdle()

        assertEquals(R.string.activity_error_date_required, vm.uiState.value.errorRes)
        coVerify(exactly = 0) { activityRepository.create(any(), any()) }
    }

    @Test
    fun `save in create mode calls create with the contact id`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val created = Activity(id = 7, title = "Lunch", type = "meal")
        coEvery { activityRepository.create(any(), any()) } returns Result.success(created)

        val vm = createViewModel()
        vm.onTitleChange("Lunch")
        vm.onTypeChange("meal")
        vm.onDateChange("2026-08-10T14:00:00Z")
        vm.save()
        advanceUntilIdle()

        coVerify {
            activityRepository.create(
                match<ActivityInput> { input ->
                    input.title == "Lunch" &&
                        input.type == "meal" &&
                        input.date == "2026-08-10T14:00:00Z" &&
                        input.contactIds == listOf(5)
                },
                any()
            )
        }
        assertEquals(ActivityFormEvent.Saved, vm.events.value)
        assertFalse(vm.uiState.value.isSaving)
    }

    @Test
    fun `save in edit mode hydrates and calls update`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { activityRepository.get(7) } returns Result.success(
            Activity(id = 7, title = "Lunch", type = "meal", date = "2026-08-10T14:00:00Z")
        )
        coEvery {
            activityRepository.update(
                7,
                any(),
                any()
            )
        } returns Result.success(Activity(id = 7, title = "Lunch"))

        val vm = createViewModel(activityId = 7)
        advanceUntilIdle()

        assertEquals("Lunch", vm.uiState.value.title)
        assertEquals("meal", vm.uiState.value.type)

        vm.onTitleChange("Dinner")
        vm.save()
        advanceUntilIdle()

        coVerify {
            activityRepository.update(
                7,
                match<ActivityInput> { input -> input.title == "Dinner" },
                any()
            )
        }
        assertEquals(ActivityFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `edit preserves participants and external ref`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // An activity spanning two contacts, with an external ref (calendar link).
        coEvery { activityRepository.get(7) } returns Result.success(
            Activity(
                id = 7,
                title = "Lunch",
                type = "meal",
                date = "2026-08-10T14:00:00Z",
                contacts = listOf(
                    com.mycorrhizal.crm.model.network.ContactFlat(id = 5),
                    com.mycorrhizal.crm.model.network.ContactFlat(id = 9)
                ),
                externalRef = "cal-event-42"
            )
        )
        coEvery {
            activityRepository.update(
                7,
                any(),
                any()
            )
        } returns Result.success(Activity(id = 7, title = "Lunch"))

        val vm = createViewModel(activityId = 7)
        advanceUntilIdle()

        vm.onTitleChange("Dinner")
        vm.save()
        advanceUntilIdle()

        coVerify {
            activityRepository.update(
                7,
                match<ActivityInput> { input ->
                    // Both participants preserved — the other contact isn't dropped.
                    input.contactIds == listOf(5, 9) &&
                        input.externalRef == "cal-event-42"
                },
                any()
            )
        }
    }

    // M19: removing every participant in edit mode must CLEAR the set
    // (`contact_ids: []`), not silently re-add the route contact — the web
    // dialog allows an activity with no participants, and the backend honors
    // `[]` as `Association.Replace(nil)`.
    @Test
    fun `edit removing all participants clears the set`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { activityRepository.get(7) } returns Result.success(
            Activity(
                id = 7,
                title = "Lunch",
                date = "2026-08-10T14:00:00Z",
                contacts = listOf(
                    ContactFlat(id = 5, firstname = "Dana"),
                    ContactFlat(id = 9, firstname = "Bob")
                )
            )
        )
        coEvery {
            activityRepository.update(
                7,
                any(),
                any()
            )
        } returns Result.success(Activity(id = 7, title = "Lunch"))

        val vm = createViewModel(activityId = 7)
        advanceUntilIdle()
        assertEquals(listOf(5, 9), vm.uiState.value.participants.map { it.id })

        vm.onRemoveParticipant(5)
        vm.onRemoveParticipant(9)
        assertTrue(vm.uiState.value.participants.isEmpty())

        vm.save()
        advanceUntilIdle()

        coVerify {
            activityRepository.update(
                7,
                match<ActivityInput> { input -> input.contactIds == emptyList<Int>() },
                any()
            )
        }
    }

    // M19: the multi-participant fix — an activity can span more than one contact.
    @Test
    fun `adding participants sends both on save and reloads with both`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { activityRepository.create(any(), any()) } returns Result.success(
            Activity(
                id = 7,
                title = "Lunch",
                contacts = listOf(ContactFlat(id = 5), ContactFlat(id = 9))
            )
        )

        val vm = createViewModel()
        advanceUntilIdle() // let the route-contact participant seed finish
        vm.onAddParticipant(ContactSummary(id = 9, firstname = "Dana", lastname = "Lee"))
        assertEquals(listOf(5, 9), vm.uiState.value.participants.map { it.id })

        vm.onTitleChange("Lunch")
        vm.onDateChange("2026-08-10T14:00:00Z")
        vm.save()
        advanceUntilIdle()

        coVerify {
            activityRepository.create(
                match<ActivityInput> { input -> input.contactIds == listOf(5, 9) },
                any()
            )
        }
        // The count is the point: one participant cannot detect the discard.
        assertEquals(2, vm.uiState.value.participants.size)
        assertEquals(ActivityFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `removing a participant drops it from the payload`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { activityRepository.create(any(), any()) } returns Result.success(
            Activity(id = 7, title = "Lunch", contacts = listOf(ContactFlat(id = 5)))
        )

        val vm = createViewModel()
        advanceUntilIdle() // let the route-contact participant seed finish
        vm.onAddParticipant(ContactSummary(id = 9, firstname = "Dana", lastname = "Lee"))
        vm.onRemoveParticipant(9)
        assertEquals(listOf(5), vm.uiState.value.participants.map { it.id })

        vm.onTitleChange("Lunch")
        vm.onDateChange("2026-08-10T14:00:00Z")
        vm.save()
        advanceUntilIdle()

        coVerify {
            activityRepository.create(
                match<ActivityInput> { input -> input.contactIds == listOf(5) },
                any()
            )
        }
    }

    @Test
    fun `adding the same participant twice is a no-op`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        advanceUntilIdle() // let the route-contact participant seed finish
        vm.onAddParticipant(ContactSummary(id = 9, firstname = "Dana", lastname = "Lee"))
        vm.onAddParticipant(ContactSummary(id = 9, firstname = "Dana", lastname = "Lee"))
        assertEquals(listOf(5, 9), vm.uiState.value.participants.map { it.id })
    }

    @Test
    fun `edit mode keeps the loaded activity's uuid so it can be shared`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { activityRepository.get(7) } returns Result.success(
            Activity(id = 7, title = "Lunch", date = "2026-08-10T14:00:00Z", uuid = "a-uuid")
        )

        val vm = createViewModel(activityId = 7)
        advanceUntilIdle()

        assertEquals("a-uuid", vm.uiState.value.uuid)
        assertFalse("loading the uuid must not dirty the form", vm.uiState.value.isDirty)
    }

    @Test
    fun `edit hydration failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { activityRepository.get(7) } returns Result.failure(
            ApiError.Client(404, "Activity not found")
        )

        val vm = createViewModel(activityId = 7)
        advanceUntilIdle()

        assertEquals(404, (vm.uiState.value.error as? ApiError.Client)?.code)
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test
    fun `a date-only value is sent as the UTC-midnight calendar day`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // #1726: the picker writes a bare day; Activity.Date is a Go time.Time,
        // so the form normalises it to the exact UTC-midnight instant.
        coEvery {
            activityRepository.create(
                any(),
                any()
            )
        } returns Result.success(Activity(id = 7, title = "Lunch"))

        val vm = createViewModel()
        vm.onTitleChange("Lunch")
        vm.onDateChange("2026-08-10")
        vm.save()
        advanceUntilIdle()

        coVerify { activityRepository.create(match { it.date == "2026-08-10T00:00:00Z" }, any()) }
    }

    @Test
    fun `a date-time value round-trips with its time`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val created = Activity(id = 7, title = "Lunch")
        coEvery { activityRepository.create(any(), any()) } returns Result.success(created)

        val vm = createViewModel()
        vm.onTitleChange("Lunch")
        vm.onDateChange("2026-08-10T14:00:00Z")
        vm.save()
        advanceUntilIdle()

        coVerify { activityRepository.create(match { it.date == "2026-08-10T14:00:00Z" }, any()) }
        assertEquals(ActivityFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `failed save surfaces the error and stays`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { activityRepository.create(any(), any()) } returns Result.failure(
            ApiError.Client(409, "duplicate")
        )

        val vm = createViewModel()
        vm.onTitleChange("Lunch")
        vm.onDateChange("2026-08-10T14:00:00Z")
        vm.save()
        advanceUntilIdle()

        assertEquals("duplicate", vm.uiState.value.error?.message)
        assertFalse(vm.uiState.value.isSaving)
        assertNull(vm.events.value)
    }

    @Test
    fun `edit mode loads images and uploads a picked image immediately`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            activityRepository.get(1)
        } returns Result.success(Activity(id = 1, title = "Trip"))
        coEvery { activityRepository.listImages(1) } returns Result.success(
            listOf(ActivityImage(id = 9, activityId = 1))
        )
        coEvery {
            activityRepository.uploadImage(1, any(), any(), any())
        } returns Result.success(ActivityImage(id = 10, activityId = 1))

        val vm = createViewModel(activityId = 1)
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.images.size)

        vm.addImages(listOf(PendingActivityImage("a.jpg", "image/jpeg", byteArrayOf(1))))
        advanceUntilIdle()
        coVerify { activityRepository.uploadImage(1, "a.jpg", "image/jpeg", byteArrayOf(1)) }
    }

    @Test
    fun `an image load failure surfaces the error and keeps the form usable`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            activityRepository.get(1)
        } returns Result.success(Activity(id = 1, title = "Trip"))
        coEvery { activityRepository.listImages(1) } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        val vm = createViewModel(activityId = 1)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.imagesLoading)
        assertTrue(vm.uiState.value.images.isEmpty())
        assertEquals("boom", vm.uiState.value.error?.message)
        assertEquals("Trip", vm.uiState.value.title)
    }

    @Test
    fun `create mode uploads pending images after the activity exists`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            activityRepository.create(any(), any())
        } returns Result.success(Activity(id = 42, title = "Trip"))
        coEvery {
            activityRepository.uploadImage(42, any(), any(), any())
        } returns Result.success(ActivityImage(id = 7, activityId = 42))

        val vm = createViewModel()
        advanceUntilIdle()
        vm.onTitleChange("Trip")
        vm.onDateChange("2026-01-01T00:00:00Z")
        vm.addImages(listOf(PendingActivityImage("a.jpg", "image/jpeg", byteArrayOf(1))))
        vm.save()
        advanceUntilIdle()

        coVerify { activityRepository.uploadImage(42, "a.jpg", "image/jpeg", byteArrayOf(1)) }
    }

    @Test
    fun `delete image removes it on success and reports failure`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            activityRepository.get(1)
        } returns Result.success(Activity(id = 1, title = "Trip"))
        coEvery { activityRepository.listImages(1) } returns Result.success(
            listOf(ActivityImage(id = 9, activityId = 1))
        )
        coEvery { activityRepository.deleteImage(1, 9) } returns Result.success(Unit)

        val vm = createViewModel(activityId = 1)
        advanceUntilIdle()
        vm.deleteImage(9)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.images.isEmpty())

        coEvery { activityRepository.deleteImage(1, 10) } returns Result.failure(
            com.mycorrhizal.crm.network.ApiError.Client(500, "boom")
        )
        vm.deleteImage(10)
        advanceUntilIdle()
        assertEquals("boom", vm.uiState.value.error?.message)
    }

    // #2369 Android parity: the editable lightbox PATCHes an image's sensitivity.
    @Test
    fun `setting an image's sensitivity stores the server's row`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            activityRepository.get(1)
        } returns Result.success(Activity(id = 1, title = "Trip"))
        coEvery { activityRepository.listImages(1) } returns Result.success(
            listOf(
                ActivityImage(id = 9, activityId = 1, sensitivity = "normal"),
                ActivityImage(id = 10, activityId = 1, sensitivity = "normal")
            )
        )
        coEvery { activityRepository.setImageSensitivity(1, 9, "secret") } returns
            Result.success(ActivityImage(id = 9, activityId = 1, sensitivity = "secret"))

        val vm = createViewModel(activityId = 1)
        advanceUntilIdle()
        vm.setImageSensitivity(9, "secret")
        advanceUntilIdle()

        assertEquals(
            listOf("secret", "normal"),
            vm.uiState.value.images.map { it.sensitivity }
        )
        assertNull(vm.uiState.value.sensitivityFailedImageId)
        assertFalse(vm.uiState.value.imagesBusy)
    }

    @Test
    fun `a failed sensitivity change keeps the row and flags the image`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            activityRepository.get(1)
        } returns Result.success(Activity(id = 1, title = "Trip"))
        coEvery { activityRepository.listImages(1) } returns Result.success(
            listOf(ActivityImage(id = 9, activityId = 1, sensitivity = "normal"))
        )
        coEvery { activityRepository.setImageSensitivity(1, 9, "private") } returns
            Result.failure(com.mycorrhizal.crm.network.ApiError.Client(500, "boom"))

        val vm = createViewModel(activityId = 1)
        advanceUntilIdle()
        vm.setImageSensitivity(9, "private")
        advanceUntilIdle()

        assertEquals("normal", vm.uiState.value.images.single().sensitivity)
        assertEquals(9, vm.uiState.value.sensitivityFailedImageId)
        assertFalse(vm.uiState.value.imagesBusy)
    }

    @Test
    fun `choosing the current sensitivity sends nothing`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            activityRepository.get(1)
        } returns Result.success(Activity(id = 1, title = "Trip"))
        coEvery { activityRepository.listImages(1) } returns Result.success(
            listOf(ActivityImage(id = 9, activityId = 1, sensitivity = null))
        )

        val vm = createViewModel(activityId = 1)
        advanceUntilIdle()
        // A missing sensitivity reads as normal, as the server stores it.
        vm.setImageSensitivity(9, "normal")
        advanceUntilIdle()

        coVerify(exactly = 0) { activityRepository.setImageSensitivity(any(), any(), any()) }
    }

    @Test
    fun `edit upload failure surfaces the error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            activityRepository.get(1)
        } returns Result.success(Activity(id = 1, title = "Trip"))
        coEvery {
            activityRepository.uploadImage(1, any(), any(), any())
        } returns Result.failure(com.mycorrhizal.crm.network.ApiError.Client(400, "bad image"))

        val vm = createViewModel(activityId = 1)
        advanceUntilIdle()
        vm.addImages(listOf(PendingActivityImage("a.jpg", "image/jpeg", byteArrayOf(1))))
        advanceUntilIdle()
        assertEquals("bad image", vm.uiState.value.error?.message)
    }

    private fun TestScope.filledCreateForm(vararg names: String): ActivityFormViewModel {
        val vm = createViewModel()
        advanceUntilIdle()
        vm.onTitleChange("Trip")
        vm.onDateChange("2026-01-01T00:00:00Z")
        vm.addImages(names.map { PendingActivityImage(it, "image/jpeg", byteArrayOf(1)) })
        return vm
    }

    @Test
    fun `create with pending images does not report saved before uploads finish`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val gate = CompletableDeferred<Unit>()
        coEvery { activityRepository.create(any(), any()) } returns Result.success(
            Activity(id = 12, title = "Trip")
        )
        coEvery { activityRepository.uploadImage(12, any(), any(), any()) } coAnswers {
            gate.await()
            Result.success(ActivityImage(id = 1, activityId = 12))
        }

        val vm = filledCreateForm("a.jpg")
        vm.save()
        advanceUntilIdle()

        assertNull(vm.events.value)
        assertTrue(vm.uiState.value.isSaving)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(ActivityFormEvent.Saved, vm.events.value)
        assertTrue(vm.uiState.value.pendingImages.isEmpty())
    }

    @Test
    fun `a failed pending image upload is surfaced and does not report saved`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { activityRepository.create(any(), any()) } returns Result.success(
            Activity(id = 12, title = "Trip")
        )
        coEvery { activityRepository.uploadImage(12, any(), any(), any()) } returns
            Result.failure(ApiError.Client(400, "bad image"))

        val vm = filledCreateForm("a.jpg")
        vm.save()
        advanceUntilIdle()

        assertEquals("bad image", vm.uiState.value.error?.message)
        assertNull(vm.events.value)
        assertFalse(vm.uiState.value.isSaving)
    }

    @Test
    fun `an upload failing with a non-ApiError exception also blocks saved`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { activityRepository.create(any(), any()) } returns Result.success(
            Activity(id = 12, title = "Trip")
        )
        coEvery { activityRepository.uploadImage(12, any(), any(), any()) } returns
            Result.failure(IllegalStateException("boom"))

        val vm = filledCreateForm("a.jpg")
        vm.save()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error != null)
        assertNull(vm.events.value)
    }

    @Test
    fun `retrying after a failed upload does not create again`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { activityRepository.create(any(), any()) } returns Result.success(
            Activity(id = 12, title = "Trip")
        )
        coEvery { activityRepository.uploadImage(12, "a.jpg", any(), any()) } returns
            Result.success(ActivityImage(id = 1, activityId = 12))
        coEvery { activityRepository.uploadImage(12, "b.jpg", any(), any()) } returnsMany listOf(
            Result.failure(ApiError.Client(400, "bad image")),
            Result.success(ActivityImage(id = 1, activityId = 12))
        )

        val vm = filledCreateForm("a.jpg", "b.jpg")
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("b.jpg"), vm.uiState.value.pendingImages.map { it.fileName })
        assertNull(vm.events.value)

        vm.save()
        advanceUntilIdle()

        coVerify(exactly = 1) { activityRepository.create(any(), any()) }
        coVerify(exactly = 3) { activityRepository.uploadImage(12, any(), any(), any()) }
        assertEquals(ActivityFormEvent.Saved, vm.events.value)
        assertTrue(vm.uiState.value.pendingImages.isEmpty())
    }

    @Test
    fun `one failing photo does not block the others and photos added mid-upload upload too`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val gate = CompletableDeferred<Unit>()
            coEvery { activityRepository.create(any(), any()) } returns Result.success(
                Activity(id = 12, title = "Trip")
            )
            coEvery { activityRepository.uploadImage(12, "a.jpg", any(), any()) } coAnswers {
                gate.await()
                Result.failure(ApiError.Client(400, "bad image"))
            }
            coEvery { activityRepository.uploadImage(12, "b.jpg", any(), any()) } returns
                Result.success(ActivityImage(id = 1, activityId = 12))
            coEvery { activityRepository.uploadImage(12, "c.jpg", any(), any()) } returns
                Result.success(ActivityImage(id = 1, activityId = 12))

            val vm = filledCreateForm("a.jpg", "b.jpg")
            vm.save()
            advanceUntilIdle()
            vm.addImages(listOf(PendingActivityImage("c.jpg", "image/jpeg", byteArrayOf(1))))
            gate.complete(Unit)
            advanceUntilIdle()

            coVerify(exactly = 1) { activityRepository.uploadImage(12, "a.jpg", any(), any()) }
            coVerify(exactly = 1) { activityRepository.uploadImage(12, "c.jpg", any(), any()) }
            assertEquals(listOf("a.jpg"), vm.uiState.value.pendingImages.map { it.fileName })
            assertNull(vm.events.value)
        }

    @Test
    fun `an edit upload failing with a non-ApiError exception surfaces an error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { activityRepository.get(1) } returns Result.success(
            Activity(id = 1, title = "Trip")
        )
        coEvery { activityRepository.uploadImage(1, any(), any(), any()) } returns
            Result.failure(IllegalStateException("boom"))

        val vm = createViewModel(activityId = 1)
        advanceUntilIdle()
        vm.addImages(listOf(PendingActivityImage("a.jpg", "image/jpeg", byteArrayOf(1))))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error != null)
    }
}
