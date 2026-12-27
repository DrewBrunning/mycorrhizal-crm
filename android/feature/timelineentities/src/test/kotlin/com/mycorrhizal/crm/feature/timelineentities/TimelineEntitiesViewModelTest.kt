package com.mycorrhizal.crm.feature.timelineentities

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactActivitiesPage
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ConversationAgendaRepository
import com.mycorrhizal.crm.domain.repository.GiftRepository
import com.mycorrhizal.crm.domain.repository.LifeEventRepository
import com.mycorrhizal.crm.domain.repository.PreferenceRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.Card
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.ConversationAgenda
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.Gift
import com.mycorrhizal.crm.model.network.GiftStatuses
import com.mycorrhizal.crm.model.network.LifeEvent
import com.mycorrhizal.crm.model.network.Name
import com.mycorrhizal.crm.model.network.PartialDate
import com.mycorrhizal.crm.model.network.Preference
import com.mycorrhizal.crm.model.network.PreferenceLevels
import com.mycorrhizal.crm.model.network.PreferenceSensitivities
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * The gift-date helpers convert between local dates and UTC instants using the
 * device zone (matching web). Tests assert exact ISO strings, so they pin the
 * zone to UTC to be runnable anywhere.
 */
class UtcTimezoneRule : TestWatcher() {
    private val original = TimeZone.getDefault()
    override fun starting(description: Description) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    override fun finished(description: Description) {
        TimeZone.setDefault(original)
    }
}

private const val UID = "11111111-1111-1111-1111-111111111111"

private fun stubContact(contactRepository: ContactRepository) {
    coEvery { contactRepository.getContact(5) } returns Result.success(
        ContactRecordResponse(id = 5, card = Card(uid = UID, name = Name(full = "Dana White")))
    )
}

private fun giftForm(
    status: String = GiftStatuses.IDEA,
    description: String = "Socks",
    url: String? = null,
    notes: String? = null,
    occasion: String? = null,
    date: String? = null,
    valueCents: Long? = null,
    currency: String? = null,
    lifeEventId: String? = null,
    activityId: Int? = null
) = GiftFormData(
    status = status, description = description, url = url, notes = notes, occasion = occasion,
    date = date, valueCents = valueCents, currency = currency, lifeEventId = lifeEventId, activityId = activityId
)

class LifeEventsViewModelTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()
    private val repo = mockk<LifeEventRepository>()
    private val contacts = mockk<ContactRepository>()
    private fun vm() = LifeEventsViewModel(
        repo,
        contacts,
        SavedStateHandle(mapOf("contactId" to 5))
    )

    @Test fun `loads life events after resolving the uid`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(
            listOf(
                LifeEvent(
                    id = "e1",
                    entityId = UID,
                    type = "moved",
                    description = "Moved to Madison"
                )
            )
        )
        val vm = vm()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isLoading)
        assertEquals(UID, vm.uiState.value.entityId)
        assertEquals(1, vm.uiState.value.items.size)
        assertNull(vm.uiState.value.error)
        // LifeEvent has no url-like field — EntityItem.url must default to
        // null, not carry over stale data from another entity type.
        assertNull(vm.uiState.value.items[0].url)
    }

    @Test fun `create posts every modeled field`() = runTest(mainDispatcherRule.testDispatcher) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        coEvery {
            repo.create(
                any()
            )
        } returns Result.success(LifeEvent(id = "e1", entityId = UID, type = "moved"))
        val vm = vm()
        advanceUntilIdle()

        vm.create(
            LifeEventFormData(
                type = "job_change",
                category = "work_education",
                description = "Started at Acme",
                date = PartialDate(year = 2026, month = 8),
                relatedEntityIds = listOf("u1", "u2"),
                remind = false
            )
        )
        advanceUntilIdle()

        coVerify {
            repo.create(
                match {
                    it.entityId == UID && it.type == "job_change" && it.category == "work_education" &&
                        it.description == "Started at Acme" &&
                        it.date?.year == 2026 && it.date?.month == 8 &&
                        it.relatedEntityIds == listOf("u1", "u2") && it.remind == false
                }
            )
        }
    }

    @Test fun `create with a partial date and remind flags remind true only when month+day are set`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            coEvery { repo.create(any()) } returns Result.success(LifeEvent(id = "e1"))
            val vm = vm()
            advanceUntilIdle()

            vm.create(
                LifeEventFormData(
                    type = "married",
                    category = "family_relationships",
                    date = PartialDate(year = 2020, month = 6, day = 15),
                    remind = true
                )
            )
            advanceUntilIdle()

            coVerify { repo.create(match { it.remind == true && it.date?.hasMonthDay == true }) }
        }

    // Issue #1665 / ADR 0008: life-event PUT/DELETE carry the loaded revision; a 412 is a typed
    // conflict (not an error toast) and the list stays put until the user loads the latest.
    @Test fun `update sends the loaded revision and a 412 raises an edit conflict`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            val original = LifeEvent(id = "e1", entityId = UID, type = "moved", revision = 4)
            coEvery { repo.listForContact(UID) } returns Result.success(listOf(original))
            coEvery { repo.update("e1", any(), 4) } returns
                Result.failure(ApiError.PreconditionFailed("stale"))
            val vm = vm()
            advanceUntilIdle()

            vm.update(original, LifeEventFormData(type = "relocated"))
            advanceUntilIdle()

            coVerify(exactly = 1) { repo.update("e1", any(), 4) }
            assertEquals(EntityConflict.EDIT, vm.uiState.value.conflict)
            assertNull(vm.uiState.value.error)

            val refreshed = original.copy(revision = 6)
            coEvery { repo.listForContact(UID) } returns Result.success(listOf(refreshed))
            vm.onConflictLoadLatest()
            advanceUntilIdle()
            assertNull(vm.uiState.value.conflict)
            assertEquals(6, vm.findById("e1")?.revision)
        }

    @Test fun `delete sends the loaded revision and a 412 raises a delete conflict`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns
                Result.success(
                    listOf(LifeEvent(id = "e1", entityId = UID, type = "moved", revision = 4))
                )
            coEvery { repo.delete("e1", 4) } returns
                Result.failure(ApiError.PreconditionFailed("stale"))
            val vm = vm()
            advanceUntilIdle()

            vm.delete("e1")
            advanceUntilIdle()

            coVerify(exactly = 1) { repo.delete("e1", 4) }
            assertEquals(EntityConflict.DELETE, vm.uiState.value.conflict)
            assertNull(vm.uiState.value.error)
            assertNull(vm.uiState.value.deletingId)
            assertEquals(1, vm.uiState.value.items.size)

            vm.onConflictDismissed()
            assertNull(vm.uiState.value.conflict)
        }

    @Test fun `update preserves the unmodeled source field while applying the form`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            val original = LifeEvent(
                id = "e1",
                entityId = UID,
                type = "moved",
                category = "family_relationships",
                description = "Moved to Madison",
                source = "manual",
                remind = true
            )
            coEvery { repo.listForContact(UID) } returns Result.success(listOf(original))
            coEvery { repo.update("e1", any(), any()) } returns Result.success(original)
            val vm = vm()
            advanceUntilIdle()

            vm.update(
                original,
                LifeEventFormData(
                    type = "relocated",
                    category = "family_relationships",
                    description = "Moved to Chicago",
                    date = null,
                    relatedEntityIds = emptyList(),
                    remind = false
                )
            )
            advanceUntilIdle()

            coVerify {
                repo.update(
                    "e1",
                    match {
                        it.source == "manual" && it.type == "relocated" &&
                            it.description == "Moved to Chicago" &&
                            // Cleared fields persist as cleared, not carried forward.
                            it.date == null && it.relatedEntityIds == null && it.remind == false
                    },
                    any()
                )
            }
        }

    @Test fun `uncategorized category is sent as null`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { repo.create(any()) } returns Result.success(LifeEvent(id = "e1"))
        val vm = vm()
        advanceUntilIdle()

        vm.create(
            LifeEventFormData(
                type = "got a new pet",
                category = null,
                description = "Adopted a cat"
            )
        )
        advanceUntilIdle()

        coVerify { repo.create(match { it.category == null && it.type == "got a new pet" }) }
    }

    // M18: related-contact resolution + search for the life-event form.
    @Test fun `onDialogOpened resolves the initial related contacts by uid`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            coEvery { contacts.resolveByUid(listOf("u1", "u2")) } returns Result.success(
                mapOf(
                    "u1" to com.mycorrhizal.crm.model.network.ContactSummary(
                        id = 1,
                        uid = "u1",
                        fn = "Alice"
                    ),
                    "u2" to com.mycorrhizal.crm.model.network.ContactSummary(
                        id = 2,
                        uid = "u2",
                        fn = "Bob"
                    )
                )
            )
            val vm = vm()
            advanceUntilIdle()

            vm.onDialogOpened(
                LifeEvent(id = "e1", entityId = UID, relatedEntityIds = listOf("u1", "u2"))
            )
            advanceUntilIdle()

            assertEquals(listOf("Alice", "Bob"), vm.relatedContacts.value.map { it.displayName })
        }

    @Test fun `related search excludes already-selected contacts`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            coEvery {
                contacts.listContacts(search = "a", limit = 25)
            } returns Result.success(
                com.mycorrhizal.crm.domain.repository.ContactsPage(
                    contacts = listOf(
                        com.mycorrhizal.crm.model.network.ContactSummary(
                            id = 1,
                            uid = "u1",
                            fn = "Alice"
                        ),
                        com.mycorrhizal.crm.model.network.ContactSummary(
                            id = 3,
                            uid = "u3",
                            fn = "Ava"
                        )
                    ),
                    nextCursor = null,
                    limit = 25,
                    sync = null
                )
            )
            val vm = vm()
            advanceUntilIdle()
            vm.addRelated(
                com.mycorrhizal.crm.model.network.ContactSummary(id = 1, uid = "u1", fn = "Alice")
            )

            vm.searchRelated("a")
            advanceUntilIdle()

            assertEquals(listOf("Ava"), vm.relatedSearchResults.value.map { it.displayName })
        }

    @Test fun `findById returns the loaded entity by id`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(
            listOf(
                LifeEvent(
                    id = "e1",
                    entityId = UID,
                    type = "moved",
                    description = "Moved to Madison"
                )
            )
        )
        val vm = vm()
        advanceUntilIdle()
        assertEquals("Moved to Madison", vm.findById("e1")?.description)
        assertNull(vm.findById("no-such-id"))
    }

    @Test fun `a successful delete clears the deleting flag for a later delete`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            val reload = CompletableDeferred<Result<List<LifeEvent>>>()
            var lists = 0
            coEvery { repo.listForContact(UID) } coAnswers {
                if (lists++ == 0) {
                    Result.success(
                        listOf(LifeEvent(id = "x1", entityId = UID, type = "moved", revision = 4))
                    )
                } else {
                    reload.await()
                }
            }
            coEvery { repo.delete("x1", any()) } returns Result.success(Unit)
            val vm = vm()
            advanceUntilIdle()

            vm.delete("x1")
            advanceUntilIdle()

            // The reload is still on the wire: the flag is clear and the row already gone.
            assertNull(vm.uiState.value.deletingId)
            assertTrue(vm.uiState.value.items.isEmpty())

            reload.complete(Result.success(emptyList()))
            advanceUntilIdle()
            vm.delete("x1")
            advanceUntilIdle()

            coVerify(exactly = 2) { repo.delete("x1", any()) }
        }
}

class GiftsViewModelTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    @get:Rule val utcTimezone = UtcTimezoneRule()
    private val repo = mockk<GiftRepository>()
    private val lifeEventRepo = mockk<LifeEventRepository>()
    private val activityRepo = mockk<ActivityRepository>()
    private val preferenceRepo = mockk<PreferenceRepository>()
    private val contacts = mockk<ContactRepository>()
    private fun vm(): GiftsViewModel {
        // load() always fetches the picker lists and clothing sizes; stub them
        // empty by default so tests that don't care don't trip on the missing answer.
        coEvery { lifeEventRepo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { activityRepo.listForContact(5, any(), any(), any(), any(), any()) } returns
            Result.success(ContactActivitiesPage(activities = emptyList(), nextCursor = null))
        coEvery { preferenceRepo.listForContact(UID) } returns Result.success(emptyList())
        return GiftsViewModel(
            repo,
            lifeEventRepo,
            activityRepo,
            preferenceRepo,
            contacts,
            SavedStateHandle(mapOf("contactId" to 5))
        )
    }

    @Test fun `loads gifts, picker lists, and exposes url`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(
            listOf(
                Gift(
                    id = "g1",
                    entityId = UID,
                    description = "Socks",
                    url = "https://example.com/socks"
                )
            )
        )
        val vm = vm()
        // Stub the pickers AFTER vm() so its defaults don't clobber them.
        coEvery { lifeEventRepo.listForContact(UID) } returns Result.success(
            listOf(LifeEvent(id = "le1", entityId = UID, type = "married"))
        )
        coEvery { activityRepo.listForContact(5, any(), any(), any(), any(), any()) } returns
            Result.success(
                ContactActivitiesPage(
                    activities = listOf(Activity(id = 7, title = "Coffee")),
                    nextCursor = null
                )
            )
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.items.size)
        assertEquals("Socks", vm.uiState.value.items[0].label)
        assertEquals("https://example.com/socks", vm.uiState.value.items[0].url)
        // The picker lists feed the gift form's life-event/activity selects.
        assertEquals("le1", vm.lifeEvents.value[0].id)
        assertEquals(7, vm.activities.value[0].id)
    }

    @Test fun `create posts the full field set`() = runTest(mainDispatcherRule.testDispatcher) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { repo.create(any()) } returns Result.success(Gift(id = "g1"))
        val vm = vm()
        advanceUntilIdle()

        vm.create(
            giftForm(
                status = GiftStatuses.PURCHASED,
                description = "Wool socks",
                url = "https://example.com/socks",
                notes = "Size L",
                occasion = "Birthday",
                date = "2026-08-10",
                valueCents = 2500,
                currency = "eur",
                lifeEventId = "le1",
                activityId = 7
            )
        )
        advanceUntilIdle()

        coVerify {
            repo.create(
                match {
                    it.entityId == UID && it.status == "purchased" && it.description == "Wool socks" &&
                        it.url == "https://example.com/socks" && it.notes == "Size L" &&
                        it.occasion == "Birthday" && it.date == "2026-08-10T00:00:00Z" &&
                        it.valueCents == 2500L && it.currency == "EUR" &&
                        it.lifeEventId == "le1" && it.activityId == 7
                }
            )
        }
    }

    @Test fun `update applies the form and clears fields the user emptied`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            val original = Gift(
                id = "g1",
                entityId = UID,
                status = "given",
                description = "Socks",
                url = "https://example.com/socks",
                notes = "Wool, size L",
                valueCents = 2500,
                currency = "USD"
            )
            coEvery { repo.listForContact(UID) } returns Result.success(listOf(original))
            coEvery { repo.update("g1", any()) } returns Result.success(original)
            val vm = vm()
            advanceUntilIdle()

            // The user cleared url/notes/value and changed the date.
            vm.update(
                original,
                giftForm(status = "given", description = "Wool socks", date = "2026-12-01")
            )
            advanceUntilIdle()

            coVerify {
                repo.update(
                    "g1",
                    match {
                        it.description == "Wool socks" && it.status == "given" &&
                            it.url == null && it.notes == null && it.valueCents == null &&
                            it.currency == null &&
                            it.date == "2026-12-01T00:00:00Z"
                    }
                )
            }
        }

    @Test fun `markGiven flips an idea gift to given and defaults the date to today`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            val idea = Gift(
                id = "g1",
                entityId = UID,
                status = GiftStatuses.IDEA,
                description = "Socks"
            )
            coEvery { repo.listForContact(UID) } returns Result.success(listOf(idea))
            coEvery {
                repo.update(
                    "g1",
                    any()
                )
            } returns Result.success(idea.copy(status = GiftStatuses.GIVEN))
            val vm = vm()
            advanceUntilIdle()

            vm.markGiven("g1")
            advanceUntilIdle()

            coVerify {
                repo.update(
                    "g1",
                    // A calendar day at UTC midnight (giftTodayIso), not an instant.
                    match {
                        it.status == GiftStatuses.GIVEN && it.date?.endsWith(
                            "T00:00:00Z"
                        ) == true
                    }
                )
            }
        }

    @Test fun `markGiven keeps an existing date`() = runTest(mainDispatcherRule.testDispatcher) {
        stubContact(contacts)
        val gift = Gift(
            id = "g1",
            entityId = UID,
            status = GiftStatuses.IDEA,
            description = "Socks",
            date = "2026-01-01T00:00:00Z"
        )
        coEvery { repo.listForContact(UID) } returns Result.success(listOf(gift))
        coEvery {
            repo.update(
                "g1",
                any()
            )
        } returns Result.success(gift.copy(status = GiftStatuses.GIVEN))
        val vm = vm()
        advanceUntilIdle()

        vm.markGiven("g1")
        advanceUntilIdle()

        coVerify { repo.update("g1", match { it.date == "2026-01-01T00:00:00Z" }) }
    }

    @Test fun `markGiven is a no-op for an already-given or received gift`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            val given = Gift(
                id = "g1",
                entityId = UID,
                status = GiftStatuses.GIVEN,
                description = "Socks"
            )
            val received = Gift(
                id = "g2",
                entityId = UID,
                status = GiftStatuses.RECEIVED,
                description = "Mug"
            )
            coEvery { repo.listForContact(UID) } returns Result.success(listOf(given, received))
            val vm = vm()
            advanceUntilIdle()

            vm.markGiven("g1")
            vm.markGiven("g2")
            advanceUntilIdle()

            coVerify(exactly = 0) { repo.update(any(), any()) }
        }

    @Test fun `clearing the gift date persists as cleared`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            val original = Gift(
                id = "g1",
                entityId = UID,
                status = "given",
                description = "Socks",
                date = "2026-01-01T00:00:00Z"
            )
            coEvery { repo.listForContact(UID) } returns Result.success(listOf(original))
            coEvery { repo.update("g1", any()) } returns Result.success(original)
            val vm = vm()
            advanceUntilIdle()

            // The user emptied the date field.
            vm.update(original, giftForm(status = "given", description = "Socks", date = null))
            advanceUntilIdle()

            coVerify { repo.update("g1", match { it.date == null }) }
        }

    @Test fun `findById returns the loaded entity by id`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(
            listOf(Gift(id = "g1", entityId = UID, description = "Socks"))
        )
        val vm = vm()
        advanceUntilIdle()
        assertEquals("Socks", vm.findById("g1")?.description)
        assertNull(vm.findById("no-such-id"))
    }

    @Test fun `missing contact id surfaces an error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { contacts.getContact(0) } returns Result.failure(ApiError.Client(404, "gone"))
        val vm = GiftsViewModel(
            repo,
            lifeEventRepo,
            activityRepo,
            preferenceRepo,
            contacts,
            SavedStateHandle(mapOf("contactId" to 0))
        )
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isLoading)
    }

    // Clothing sizes + gift preferences: web's ClothingSizesPanel and its
    // Gifts-tab jewelry/flowers/color/fragrance/cause/gift-avoid panel are
    // surfaced in the Gifts tab ("check this right before buying"), not
    // Preferences. Both are derived from one fetch (loadGiftsTabPreferences).

    @Test fun `clothing-size preferences are surfaced for the dedicated panel`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            val vm = vm()
            // Stub AFTER vm() so its emptyList() default doesn't clobber this.
            coEvery { preferenceRepo.listForContact(UID) } returns Result.success(
                listOf(
                    Preference(id = "p1", entityId = UID, category = "food", value = "spicy"),
                    Preference(
                        id = "c1",
                        entityId = UID,
                        category = "clothing_size",
                        key = "ring",
                        value = "7"
                    )
                )
            )
            advanceUntilIdle()
            // Only the clothing_size row is exposed here — plain preferences aren't.
            assertEquals(listOf("7"), vm.clothingSizes.value.map { it.value })
            assertEquals(listOf("ring"), vm.clothingSizes.value.map { it.key })
        }

    @Test fun `gift-relevant preferences are surfaced for the dedicated panel`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            val vm = vm()
            coEvery { preferenceRepo.listForContact(UID) } returns Result.success(
                listOf(
                    Preference(id = "p1", entityId = UID, category = "food", value = "spicy"),
                    Preference(
                        id = "p2",
                        entityId = UID,
                        category = "jewelry_metal",
                        key = "favorite",
                        value = "gold"
                    ),
                    Preference(id = "p3", entityId = UID, category = "dislike", value = "candles"),
                    Preference(id = "c1", entityId = UID, category = "clothing_size", value = "M")
                )
            )
            advanceUntilIdle()
            // Only the gift-shopping-relevant categories are exposed here —
            // plain preferences and clothing sizes (own panel) aren't.
            assertEquals(
                setOf("gold", "candles"),
                vm.giftPreferences.value.map { it.value }.toSet()
            )
        }

    @Test fun `createClothingSize posts a clothing_size preference with the type as key`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            coEvery { preferenceRepo.create(any()) } returns Result.success(Preference(id = "c1"))
            val vm = vm()
            advanceUntilIdle()

            vm.createClothingSize("Ring", "7")
            advanceUntilIdle()

            coVerify {
                preferenceRepo.create(
                    match { it.category == "clothing_size" && it.key == "Ring" && it.value == "7" }
                )
            }
        }

    @Test fun `createClothingSize with a blank type sends no key`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { preferenceRepo.create(any()) } returns Result.success(Preference(id = "c1"))
        val vm = vm()
        advanceUntilIdle()

        vm.createClothingSize("", "42")
        advanceUntilIdle()

        coVerify {
            preferenceRepo.create(
                match { it.category == "clothing_size" && it.key == null && it.value == "42" }
            )
        }
    }

    @Test fun `createGiftPreference posts the form's category key value and notes`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            coEvery { preferenceRepo.create(any()) } returns Result.success(Preference(id = "p1"))
            val vm = vm()
            advanceUntilIdle()

            vm.createGiftPreference(
                PreferenceFormData(
                    category = "jewelry_metal",
                    key = "allergy",
                    value = "Nickel",
                    notes = "Rash"
                )
            )
            advanceUntilIdle()

            coVerify {
                preferenceRepo.create(
                    match {
                        it.entityId == UID && it.category == "jewelry_metal" && it.key == "allergy" &&
                            it.value == "Nickel" && it.notes == "Rash"
                    }
                )
            }
        }

    @Test fun `deleteGiftPreference removes the preference and reloads`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            val vm = vm()
            // Stub AFTER vm() so its emptyList() default doesn't clobber this.
            coEvery { preferenceRepo.listForContact(UID) } returns Result.success(
                listOf(
                    Preference(id = "p1", entityId = UID, category = "flowers", value = "Peonies")
                )
            )
            coEvery { preferenceRepo.delete("p1") } returns Result.success(Unit)
            advanceUntilIdle()
            assertEquals(1, vm.giftPreferences.value.size)

            vm.deleteGiftPreference("p1")
            advanceUntilIdle()

            coVerify { preferenceRepo.delete("p1") }
        }

    @Test fun `cached gifts set the saved-data banner and last synced time`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(
            listOf(
                Gift(
                    id = "g1",
                    entityId = UID,
                    description = "Socks",
                    servedFromCache = true,
                    lastSyncedAt = "2026-12-18T12:00:00Z"
                )
            )
        )
        val vm = vm()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.showingSavedData)
        assertEquals("2026-12-18T12:00:00Z", vm.uiState.value.lastSyncedAt)
    }

    @Test fun `a live gifts load clears the saved-data banner`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(
            listOf(Gift(id = "g1", entityId = UID, description = "Socks"))
        )
        val vm = vm()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.showingSavedData)
        assertNull(vm.uiState.value.lastSyncedAt)
    }

    @Test fun `a successful delete clears the deleting flag for a later delete`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            val reload = CompletableDeferred<Result<List<Gift>>>()
            var lists = 0
            coEvery { repo.listForContact(UID) } coAnswers {
                if (lists++ == 0) {
                    Result.success(
                        listOf(Gift(id = "x1", entityId = UID, description = "Socks"))
                    )
                } else {
                    reload.await()
                }
            }
            coEvery { repo.delete("x1") } returns Result.success(Unit)
            val vm = vm()
            advanceUntilIdle()

            vm.delete("x1")
            advanceUntilIdle()

            // The reload is still on the wire: the flag is clear and the row already gone.
            assertNull(vm.uiState.value.deletingId)
            assertTrue(vm.uiState.value.items.isEmpty())

            reload.complete(Result.success(emptyList()))
            advanceUntilIdle()
            vm.delete("x1")
            advanceUntilIdle()

            coVerify(exactly = 2) { repo.delete("x1") }
        }

    @Test fun `a delete requested while one is in flight is ignored and a failure clears the flag`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns
                Result.success(listOf(Gift(id = "x1", entityId = UID, description = "Socks")))
            val gate = CompletableDeferred<Result<Unit>>()
            coEvery { repo.delete(any()) } coAnswers { gate.await() }
            val vm = vm()
            advanceUntilIdle()

            vm.delete("x1")
            advanceUntilIdle()
            vm.delete("x2")
            advanceUntilIdle()
            coVerify(exactly = 0) { repo.delete("x2") }

            gate.complete(Result.failure(ApiError.Server(500, "boom")))
            advanceUntilIdle()
            assertNull(vm.uiState.value.deletingId)
            assertNotNull(vm.uiState.value.error)
            assertEquals(1, vm.uiState.value.items.size)
        }
}

class PreferencesViewModelTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()
    private val repo = mockk<PreferenceRepository>()
    private val contacts = mockk<ContactRepository>()
    private fun vm() = PreferencesViewModel(
        repo,
        contacts,
        SavedStateHandle(mapOf("contactId" to 5))
    )

    @Test fun `loads preferences grouped by section`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(
            listOf(
                Preference(
                    id = "p1",
                    entityId = UID,
                    category = "food",
                    key = "allergy",
                    value = "peanuts"
                ),
                Preference(
                    id = "p2",
                    entityId = UID,
                    category = "media_movie",
                    value = "Neon Genesis"
                ),
                Preference(id = "p3", entityId = UID, category = "hobby", value = "pottery")
            )
        )
        val vm = vm()
        advanceUntilIdle()
        assertEquals(3, vm.uiState.value.items.size)
        // M18: section grouping mirrors web's PreferenceList (food+drink / media / hobby).
        assertEquals(
            listOf("food_drink", "media", "hobby"),
            vm.uiState.value.items.map { it.sectionKey }
        )
        assertEquals("food: allergy · peanuts", vm.uiState.value.items[0].label)
        // #1755: the UI localizes from the raw category token, not from the English label.
        assertEquals(EntityLabelFamily.PREFERENCE, vm.uiState.value.items[0].labelFamily)
        assertEquals("food", vm.uiState.value.items[0].labelToken)
        // The localised row title re-attaches this to the translated category, so it
        // must carry the key (and notes) the raw English label had.
        // #2942: the key travels separately so the UI shows its translated label, never "key = value".
        assertEquals("peanuts", vm.uiState.value.items[0].labelDetail)
        assertEquals("allergy", vm.uiState.value.items[0].labelKey)
    }

    @Test fun `preference detail keeps the value and notes and never uses key equals value`() {
        assertEquals(
            "peanuts\nsevere",
            preferenceDetail(
                Preference(
                    id = "p1",
                    entityId = UID,
                    category = "food",
                    key = "allergy",
                    value = "peanuts",
                    notes = "severe"
                )
            )
        )
        assertEquals(
            "pottery",
            preferenceDetail(
                Preference(id = "p2", entityId = UID, category = "hobby", value = "pottery")
            )
        )
    }

    @Test fun `an unrecognized category falls to the other section`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(
            listOf(
                Preference(
                    id = "p1",
                    entityId = UID,
                    category = "ancient_category",
                    value = "legacy data"
                )
            )
        )
        val vm = vm()
        advanceUntilIdle()
        assertEquals(listOf("other"), vm.uiState.value.items.map { it.sectionKey })
    }

    @Test fun `interleaved preferences are sorted into contiguous sections`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            // Server order is updated_at desc, which interleaves sections; the
            // ViewModel must group them contiguously so the scaffold's
            // change-detecting headers can't repeat (review-pass fix).
            coEvery { repo.listForContact(UID) } returns Result.success(
                listOf(
                    Preference(
                        id = "p1",
                        entityId = UID,
                        category = "media_movie",
                        value = "Movie"
                    ),
                    Preference(id = "p2", entityId = UID, category = "food", value = "spicy"),
                    Preference(id = "p3", entityId = UID, category = "drink", value = "tea"),
                    Preference(id = "p4", entityId = UID, category = "hobby", value = "pottery"),
                    Preference(
                        id = "p5",
                        entityId = UID,
                        category = "media_music_artist",
                        value = "Album"
                    )
                )
            )
            val vm = vm()
            advanceUntilIdle()
            // Each section appears exactly once, in order (food_drink, media, hobby).
            assertEquals(
                listOf("food_drink", "food_drink", "media", "media", "hobby"),
                vm.uiState.value.items.map { it.sectionKey }
            )
        }

    @Test fun `clothing-size preferences are excluded from the grouped list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(
                listOf(
                    Preference(id = "p1", entityId = UID, category = "food", value = "spicy"),
                    // Surfaced on the Gifts screen instead (GiftsViewModelTest).
                    Preference(id = "c1", entityId = UID, category = "clothing_size", value = "M")
                )
            )
            val vm = vm()
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.items.size)
            assertEquals("food: spicy", vm.uiState.value.items[0].label)
        }

    @Test fun `gift-shopping-relevant preferences are excluded from the grouped list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(
                listOf(
                    Preference(id = "p1", entityId = UID, category = "food", value = "spicy"),
                    // Surfaced on the Gifts screen instead (GiftsViewModelTest) — see
                    // PreferenceSection.GIFTS_TAB's doc comment.
                    Preference(
                        id = "p2",
                        entityId = UID,
                        category = "jewelry_metal",
                        value = "gold"
                    ),
                    Preference(id = "p3", entityId = UID, category = "flowers", value = "Peonies"),
                    Preference(id = "p4", entityId = UID, category = "dislike", value = "candles")
                )
            )
            val vm = vm()
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.items.size)
            assertEquals("food: spicy", vm.uiState.value.items[0].label)
        }

    @Test fun `create sends category, key, value, notes and sensitivity`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { repo.create(any()) } returns Result.success(Preference(id = "p1"))
        val vm = vm()
        advanceUntilIdle()

        vm.create(
            PreferenceFormData(
                category = "drink",
                key = "favorite",
                value = "matcha",
                notes = "Iced only",
                sensitivity = PreferenceSensitivities.PRIVATE
            )
        )
        advanceUntilIdle()

        coVerify {
            repo.create(
                match {
                    it.entityId == UID && it.category == "drink" && it.key == "favorite" &&
                        it.value == "matcha" && it.notes == "Iced only" &&
                        it.sensitivity == "private"
                }
            )
        }
    }

    // Issue #246: a hobby preference carries its proficiency level to the wire.
    @Test fun `create sends the level for a hobby preference`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { repo.create(any()) } returns Result.success(Preference(id = "p1"))
        val vm = vm()
        advanceUntilIdle()

        vm.create(
            PreferenceFormData(category = "hobby", value = "Piano", level = PreferenceLevels.HIGH)
        )
        advanceUntilIdle()

        coVerify {
            repo.create(
                match { it.category == "hobby" && it.value == "Piano" && it.level == "high" }
            )
        }
    }

    @Test fun `create drops a level on a category that does not support one`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            coEvery { repo.create(any()) } returns Result.success(Preference(id = "p1"))
            val vm = vm()
            advanceUntilIdle()

            // The UI never offers a level for food, but guard the wire anyway —
            // the backend rejects it, so a stray value must not be sent.
            vm.create(
                PreferenceFormData(
                    category = "food",
                    value = "Pizza",
                    level = PreferenceLevels.HIGH
                )
            )
            advanceUntilIdle()

            coVerify { repo.create(match { it.category == "food" && it.level == null }) }
        }

    @Test fun `update sends the hobby level`() = runTest(mainDispatcherRule.testDispatcher) {
        stubContact(contacts)
        val original = Preference(id = "p1", entityId = UID, category = "hobby", value = "Piano")
        coEvery { repo.listForContact(UID) } returns Result.success(listOf(original))
        coEvery { repo.update("p1", any()) } returns Result.success(original)
        val vm = vm()
        advanceUntilIdle()

        vm.update(
            original,
            PreferenceFormData(
                category = "hobby",
                value = "Piano",
                level = PreferenceLevels.MEDIUM
            )
        )
        advanceUntilIdle()

        coVerify { repo.update("p1", match { it.category == "hobby" && it.level == "medium" }) }
    }

    @Test fun `update preserves unmodeled fields while the form is authoritative`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            val original = Preference(
                id = "p1", entityId = UID, category = "food", key = "allergy", value = "peanuts",
                notes = "Since childhood", source = "manual", confidence = 0.5, sensitivity = "private"
            )
            coEvery { repo.listForContact(UID) } returns Result.success(listOf(original))
            coEvery { repo.update("p1", any()) } returns Result.success(original)
            val vm = vm()
            advanceUntilIdle()

            // The user cleared the key and notes, and changed sensitivity back to normal.
            vm.update(
                original,
                PreferenceFormData(
                    category = "food",
                    key = null,
                    value = "tree nuts",
                    notes = null,
                    sensitivity = PreferenceSensitivities.NORMAL
                )
            )
            advanceUntilIdle()

            coVerify {
                repo.update(
                    "p1",
                    match {
                        it.value == "tree nuts" && it.key == null && it.notes == null &&
                            it.sensitivity == "normal" &&
                            it.source == "manual" && it.confidence == 0.5
                    }
                )
            }
        }

    @Test fun `findById returns the loaded entity by id`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(
            listOf(Preference(id = "p1", entityId = UID, category = "food", value = "peanuts"))
        )
        val vm = vm()
        advanceUntilIdle()
        assertEquals("food", vm.findById("p1")?.category)
        assertNull(vm.findById("no-such-id"))
    }

    @Test fun `a successful delete clears the deleting flag for a later delete`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            val reload = CompletableDeferred<Result<List<Preference>>>()
            var lists = 0
            coEvery { repo.listForContact(UID) } coAnswers {
                if (lists++ == 0) {
                    Result.success(
                        listOf(
                            Preference(id = "x1", entityId = UID, category = "food", value = "tea")
                        )
                    )
                } else {
                    reload.await()
                }
            }
            coEvery { repo.delete("x1") } returns Result.success(Unit)
            val vm = vm()
            advanceUntilIdle()

            vm.delete("x1")
            advanceUntilIdle()

            // The reload is still on the wire: the flag is clear and the row already gone.
            assertNull(vm.uiState.value.deletingId)
            assertTrue(vm.uiState.value.items.isEmpty())

            reload.complete(Result.success(emptyList()))
            advanceUntilIdle()
            vm.delete("x1")
            advanceUntilIdle()

            coVerify(exactly = 2) { repo.delete("x1") }
        }
}

class ConversationAgendaViewModelTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()
    private val repo = mockk<ConversationAgendaRepository>()
    private val activityRepo = mockk<ActivityRepository>()
    private val contacts = mockk<ContactRepository>()
    private fun vm(): ConversationAgendaViewModel {
        coEvery { activityRepo.listForContact(5, any(), any(), any(), any(), any()) } returns
            Result.success(ContactActivitiesPage(activities = emptyList(), nextCursor = null))
        return ConversationAgendaViewModel(
            repo,
            activityRepo,
            contacts,
            SavedStateHandle(mapOf("contactId" to 5))
        )
    }

    @Test fun `loads agenda items split into open and discussed sections`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(
                listOf(
                    ConversationAgenda(
                        id = "a1",
                        entityId = UID,
                        content = "Ask about the move",
                        referenceUrl = "https://example.com/listing"
                    ),
                    ConversationAgenda(
                        id = "a2",
                        entityId = UID,
                        content = "Discuss the wedding",
                        discussedAt = "2026-08-01T10:00:00Z"
                    )
                )
            )
            val vm = vm()
            advanceUntilIdle()
            assertEquals(2, vm.uiState.value.items.size)
            assertEquals(listOf("open", "discussed"), vm.uiState.value.items.map { it.sectionKey })
            assertEquals("https://example.com/listing", vm.uiState.value.items[0].url)
        }

    @Test fun `interleaved open and discussed items are sorted into contiguous sections`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            // Server order is updated_at desc — discussing bumps updated_at, so
            // a discussed item can sort FIRST between open items; the
            // ViewModel must group open-then-discussed contiguously.
            coEvery { repo.listForContact(UID) } returns Result.success(
                listOf(
                    ConversationAgenda(
                        id = "a1",
                        entityId = UID,
                        content = "Done",
                        discussedAt = "2026-08-01T10:00:00Z"
                    ),
                    ConversationAgenda(id = "a2", entityId = UID, content = "Open 1"),
                    ConversationAgenda(
                        id = "a3",
                        entityId = UID,
                        content = "Done 2",
                        discussedAt = "2026-08-02T10:00:00Z"
                    )
                )
            )
            val vm = vm()
            advanceUntilIdle()
            assertEquals(
                listOf("open", "discussed", "discussed"),
                vm.uiState.value.items.map { it.sectionKey }
            )
        }

    @Test fun `create sends the reference url`() = runTest(mainDispatcherRule.testDispatcher) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { repo.create(any()) } returns Result.success(ConversationAgenda(id = "a1"))
        val vm = vm()
        advanceUntilIdle()

        vm.create("Ask about the move", "https://example.com/listing")
        advanceUntilIdle()

        coVerify {
            repo.create(
                match {
                    it.entityId == UID && it.content == "Ask about the move" &&
                        it.referenceUrl == "https://example.com/listing"
                }
            )
        }
    }

    @Test fun `update applies a cleared reference url as cleared`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        val original = ConversationAgenda(
            id = "a1",
            entityId = UID,
            content = "Ask about the move",
            referenceUrl = "https://example.com/listing"
        )
        coEvery { repo.listForContact(UID) } returns Result.success(listOf(original))
        coEvery { repo.update("a1", any()) } returns Result.success(original)
        val vm = vm()
        advanceUntilIdle()

        vm.update(original, "Ask about the new place", null)
        advanceUntilIdle()

        coVerify {
            repo.update(
                "a1",
                match { it.referenceUrl == null && it.content == "Ask about the new place" }
            )
        }
    }

    @Test fun `markDiscussed links the chosen activity`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { repo.discuss("a1", 7) } returns Result.success(
            ConversationAgenda(id = "a1", entityId = UID, content = "Ask", activityId = 7)
        )
        val vm = vm()
        advanceUntilIdle()

        vm.markDiscussed("a1", 7)
        advanceUntilIdle()

        coVerify { repo.discuss("a1", 7) }
    }

    @Test fun `markDiscussed without an activity links none`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { repo.discuss("a1", null) } returns Result.success(
            ConversationAgenda(id = "a1", entityId = UID, content = "Ask")
        )
        val vm = vm()
        advanceUntilIdle()

        vm.markDiscussed("a1", null)
        advanceUntilIdle()

        coVerify { repo.discuss("a1", null) }
    }

    @Test fun `findById returns the loaded entity by id`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubContact(contacts)
        coEvery { repo.listForContact(UID) } returns Result.success(
            listOf(ConversationAgenda(id = "a1", entityId = UID, content = "Ask about the move"))
        )
        val vm = vm()
        advanceUntilIdle()
        assertEquals("Ask about the move", vm.findById("a1")?.content)
        assertNull(vm.findById("no-such-id"))
    }

    @Test fun `a successful delete clears the deleting flag for a later delete`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            val reload = CompletableDeferred<Result<List<ConversationAgenda>>>()
            var lists = 0
            coEvery { repo.listForContact(UID) } coAnswers {
                if (lists++ == 0) {
                    Result.success(
                        listOf(ConversationAgenda(id = "x1", entityId = UID, content = "Ask"))
                    )
                } else {
                    reload.await()
                }
            }
            coEvery { repo.delete("x1") } returns Result.success(Unit)
            val vm = vm()
            advanceUntilIdle()

            vm.delete("x1")
            advanceUntilIdle()

            // The reload is still on the wire: the flag is clear and the row already gone.
            assertNull(vm.uiState.value.deletingId)
            assertTrue(vm.uiState.value.items.isEmpty())

            reload.complete(Result.success(emptyList()))
            advanceUntilIdle()
            vm.delete("x1")
            advanceUntilIdle()

            coVerify(exactly = 2) { repo.delete("x1") }
        }

    @Test fun `a second markDiscussed while one is in flight is ignored`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            val gate = CompletableDeferred<Result<ConversationAgenda>>()
            coEvery { repo.discuss("a1", 7) } coAnswers { gate.await() }
            coEvery { repo.discuss("a2", 8) } returns
                Result.success(ConversationAgenda(id = "a2"))
            val vm = vm()
            advanceUntilIdle()

            vm.markDiscussed("a1", 7)
            // Before the launched request has even started, and again once it is on the wire.
            vm.markDiscussed("a2", 8)
            advanceUntilIdle()
            vm.markDiscussed("a2", 8)
            advanceUntilIdle()

            coVerify(exactly = 0) { repo.discuss("a2", 8) }
            assertEquals("a1", vm.discussingId.value)
            gate.complete(Result.success(ConversationAgenda(id = "a1")))
            advanceUntilIdle()
            assertNull(vm.discussingId.value)
        }

    @Test fun `closing the form does not end the in-flight state and a failure does`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            val gate = CompletableDeferred<Result<ConversationAgenda>>()
            coEvery { repo.discuss("a1", null) } coAnswers { gate.await() }
            val vm = vm()
            advanceUntilIdle()

            vm.openDiscuss("a1")
            vm.markDiscussed("a1", null)
            advanceUntilIdle()
            vm.dismissDiscuss()
            advanceUntilIdle()

            assertNull(vm.pendingDiscussId.value)
            assertEquals("a1", vm.discussingId.value)
            vm.markDiscussed("a2", null)
            advanceUntilIdle()
            coVerify(exactly = 0) { repo.discuss("a2", null) }

            gate.complete(Result.failure(ApiError.Server(500, "boom")))
            advanceUntilIdle()
            assertNull(vm.discussingId.value)
            assertNotNull(vm.uiState.value.error)
        }

    @Test fun `a running delete does not block marking another item`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubContact(contacts)
            coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
            val gate = CompletableDeferred<Result<Unit>>()
            coEvery { repo.delete("a1") } coAnswers { gate.await() }
            coEvery { repo.discuss("a2", null) } returns
                Result.success(ConversationAgenda(id = "a2"))
            val vm = vm()
            advanceUntilIdle()

            vm.delete("a1")
            advanceUntilIdle()
            vm.markDiscussed("a2", null)
            advanceUntilIdle()

            coVerify(exactly = 1) { repo.discuss("a2", null) }
            gate.complete(Result.success(Unit))
            advanceUntilIdle()
        }
}

// --- M18 pure helpers ---

class GiftDateHelpersTest {
    @get:Rule val utcTimezone = UtcTimezoneRule()

    @Test fun `giftDateToIso writes the picked calendar day at UTC midnight in any zone`() {
        // A gift date is a calendar day (ADR 0015's 2026-10-23 amendment); it
        // used to be the device's local midnight, which this assertion could
        // not tell apart from UTC midnight on a UTC test JVM.
        val saved = TimeZone.getDefault()
        try {
            for (zone in listOf("Europe/Berlin", "America/Chicago", "Pacific/Auckland")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                assertEquals(zone, "2026-08-10T00:00:00Z", giftDateToIso("2026-08-10"))
            }
        } finally {
            TimeZone.setDefault(saved)
        }
    }

    @Test fun `giftDateToIso rejects malformed or blank input`() {
        assertEquals(null, giftDateToIso("not-a-date"))
        assertEquals(null, giftDateToIso("  "))
    }

    @Test fun `giftDateFromIso reads a calendar day by its UTC date, a legacy instant in the zone`() {
        val chicago = ZoneId.of("America/Chicago")
        val berlin = ZoneId.of("Europe/Berlin")
        // UTC midnight is the calendar day itself, even west of UTC.
        assertEquals("2026-08-10", giftDateFromIso("2026-08-10T00:00:00Z", chicago))
        assertEquals("2026-08-10", giftDateFromIso("2026-08-10T00:00:00.000Z", berlin))
        // A pre-normalization Berlin local midnight (22:00Z the day before).
        assertEquals("2026-08-10", giftDateFromIso("2026-08-09T22:00:00.000Z", berlin))
    }

    @Test fun `giftTodayIso is the device's local today, not the UTC date of now`() {
        // 20:30 on 22 Oct in Chicago is already 01:30Z on the 23rd.
        assertEquals(
            "2026-10-22T00:00:00Z",
            giftTodayIso(Instant.parse("2026-10-23T01:30:00Z"), ZoneId.of("America/Chicago"))
        )
        // 00:30 on 23 Oct in Berlin is still 22:30Z on the 22nd.
        assertEquals(
            "2026-10-23T00:00:00Z",
            giftTodayIso(Instant.parse("2026-10-22T22:30:00Z"), ZoneId.of("Europe/Berlin"))
        )
    }

    @Test fun `giftDateFromIso tolerates blank and garbage`() {
        assertEquals("", giftDateFromIso(null))
        assertEquals("", giftDateFromIso(""))
        assertEquals("", giftDateFromIso("garbage"))
    }

    @Test fun `preferenceSection groups food and drink together`() {
        assertEquals("food_drink", preferenceSection("food"))
        assertEquals("food_drink", preferenceSection("drink"))
        assertEquals("media", preferenceSection("media_movie"))
        assertEquals("media", preferenceSection("media_music_artist"))
        assertEquals("hobby", preferenceSection("hobby"))
        assertEquals("jewelry", preferenceSection("jewelry_metal"))
        assertEquals("gift_preferences", preferenceSection("flowers"))
        assertEquals("gift_avoid", preferenceSection("dislike"))
        // Legacy plain "media" (superseded by media_movie/media_tv/...) and
        // clothing_size (its own panel, not in PreferenceCategory.CONFIG at
        // all) both fall to the catch-all.
        assertEquals("other", preferenceSection("media"))
        assertEquals("other", preferenceSection("clothing_size"))
    }

    // Issue #2445: the catch-all categories group into the right screen
    // sections and every configured category has a localized label.
    @Test fun `other categories group into their sections`() {
        assertEquals("media", preferenceSection("media_other"))
        assertEquals("jewelry", preferenceSection("jewelry_other"))
        assertEquals("gift_preferences", preferenceSection("gift_other"))
    }

    @Test fun `every configured preference category has a label resource`() {
        com.mycorrhizal.crm.model.registry.PreferenceCategory.CONFIG.forEach {
            assertNotNull(it.category, preferenceCategoryLabelRes(it.category))
        }
    }
}

/**
 * A FAILED contact fetch (offline, 404, server error) says nothing about the contact's VCard UID,
 * so each of the four screens that resolve the UID first shows the real reason-coded error with a
 * Retry (`loadError`), never "Contact has no VCard UID" -- that message is only for a contact that
 * loaded with a blank UID (the last test).
 */
class ContactFetchFailureTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()
    private val contacts = mockk<ContactRepository>()
    private val failure = ApiError.Client(
        409,
        "raw-body-not-shown",
        ErrorReason(ErrorReasonCode.FEED_LIMIT_REACHED, mapOf("max" to 50.0))
    )

    private fun failThenSucceed() {
        coEvery { contacts.getContact(5) } returnsMany listOf(
            Result.failure(failure),
            Result.success(ContactRecordResponse(id = 5, card = Card(uid = UID)))
        )
    }

    private fun assertLoadError(state: EntityListUiState) {
        assertFalse(state.isLoading)
        assertNull(state.errorRes)
        assertEquals(failure, state.loadError)
        assertTrue(state.items.isEmpty())
    }

    @Test fun `life events show the fetch error and Retry reloads`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val repo = mockk<LifeEventRepository>()
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        failThenSucceed()
        val vm = LifeEventsViewModel(repo, contacts, SavedStateHandle(mapOf("contactId" to 5)))
        advanceUntilIdle()
        assertLoadError(vm.uiState.value)
        coVerify(exactly = 0) { repo.listForContact(any()) }

        vm.load()
        advanceUntilIdle()
        assertNull(vm.uiState.value.loadError)
        assertEquals(UID, vm.uiState.value.entityId)
        coVerify(exactly = 2) { contacts.getContact(5) }
    }

    @Test fun `gifts show the fetch error and Retry reloads`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val repo = mockk<GiftRepository>()
        val lifeEventRepo = mockk<LifeEventRepository>()
        val activityRepo = mockk<ActivityRepository>()
        val preferenceRepo = mockk<PreferenceRepository>()
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { lifeEventRepo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { activityRepo.listForContact(5, any(), any(), any(), any(), any()) } returns
            Result.success(ContactActivitiesPage(activities = emptyList(), nextCursor = null))
        coEvery { preferenceRepo.listForContact(UID) } returns Result.success(emptyList())
        failThenSucceed()
        val vm = GiftsViewModel(
            repo,
            lifeEventRepo,
            activityRepo,
            preferenceRepo,
            contacts,
            SavedStateHandle(mapOf("contactId" to 5))
        )
        advanceUntilIdle()
        assertLoadError(vm.uiState.value)
        coVerify(exactly = 0) { repo.listForContact(any()) }

        vm.load()
        advanceUntilIdle()
        assertNull(vm.uiState.value.loadError)
        coVerify(exactly = 2) { contacts.getContact(5) }
    }

    @Test fun `preferences show the fetch error and Retry reloads`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val repo = mockk<PreferenceRepository>()
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        failThenSucceed()
        val vm = PreferencesViewModel(repo, contacts, SavedStateHandle(mapOf("contactId" to 5)))
        advanceUntilIdle()
        assertLoadError(vm.uiState.value)
        coVerify(exactly = 0) { repo.listForContact(any()) }

        vm.load()
        advanceUntilIdle()
        assertNull(vm.uiState.value.loadError)
        coVerify(exactly = 2) { contacts.getContact(5) }
    }

    @Test fun `conversation agenda shows the fetch error and Retry reloads`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val repo = mockk<ConversationAgendaRepository>()
        val activityRepo = mockk<ActivityRepository>()
        coEvery { repo.listForContact(UID) } returns Result.success(emptyList())
        coEvery { activityRepo.listForContact(5, any(), any(), any(), any(), any()) } returns
            Result.success(ContactActivitiesPage(activities = emptyList(), nextCursor = null))
        failThenSucceed()
        val vm = ConversationAgendaViewModel(
            repo,
            activityRepo,
            contacts,
            SavedStateHandle(mapOf("contactId" to 5))
        )
        advanceUntilIdle()
        assertLoadError(vm.uiState.value)
        coVerify(exactly = 0) { repo.listForContact(any()) }

        vm.load()
        advanceUntilIdle()
        assertNull(vm.uiState.value.loadError)
        coVerify(exactly = 2) { contacts.getContact(5) }
    }

    @Test fun `a contact that loaded without a uid keeps the no-vcard-uid message`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val repo = mockk<LifeEventRepository>()
        coEvery { contacts.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(uid = null, name = Name(full = "No Uid")))
        )
        val vm = LifeEventsViewModel(repo, contacts, SavedStateHandle(mapOf("contactId" to 5)))
        advanceUntilIdle()
        assertEquals(
            com.mycorrhizal.crm.ui.R.string.entities_error_no_vcard_uid,
            vm.uiState.value.errorRes
        )
        assertNull(vm.uiState.value.loadError)
        coVerify(exactly = 0) { repo.listForContact(any()) }
    }
}
