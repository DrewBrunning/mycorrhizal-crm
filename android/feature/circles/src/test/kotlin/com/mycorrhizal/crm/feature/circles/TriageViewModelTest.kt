package com.mycorrhizal.crm.feature.circles

import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ContactsPage
import com.mycorrhizal.crm.domain.repository.TagRepository
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.CircleMember
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.ContactTag
import com.mycorrhizal.crm.model.network.Tag
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TriageViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val contactRepository = mockk<ContactRepository>()
    private val circleRepository = mockk<CircleRepository>()
    private val tagRepository = mockk<TagRepository>()

    private fun viewModel(): TriageViewModel =
        TriageViewModel(contactRepository, circleRepository, tagRepository)

    private fun contactsPage(vararg uids: String): ContactsPage = ContactsPage(
        contacts = uids.mapIndexed { i, uid ->
            ContactSummary(
                id = i + 1,
                uid = uid,
                fn = "Contact $i"
            )
        },
        nextCursor = null,
        limit = 500,
        sync = null
    )

    /**
     * Like the real repositories: `list()` answers with one page of at most 100 (the server
     * clamps a larger limit) and does not say that there is more; `listAll()` has every row.
     */
    private fun serverCircles(all: List<Circle>) {
        coEvery { circleRepository.list(any(), any()) } answers {
            Result.success(all.take(minOf(secondArg(), PAGE)))
        }
        coEvery { circleRepository.listAll() } returns Result.success(all)
    }

    private fun serverTags(all: List<Tag>) {
        coEvery { tagRepository.list(any(), any()) } answers {
            Result.success(all.take(minOf(secondArg(), PAGE)))
        }
        coEvery { tagRepository.listAll() } returns Result.success(all)
    }

    /**
     * The contacts carrying [legacy], in pages of at most 100 whatever limit is asked for; the
     * last page has an empty cursor. [failFrom] makes the page starting at that row fail.
     */
    private fun serverContacts(legacy: String, uids: List<String>, failFrom: Int? = null) {
        coEvery {
            contactRepository.listContacts(
                cursor = any(),
                limit = any(),
                circleLegacy = legacy
            )
        } answers {
            val start = firstArg<String?>()?.toInt() ?: 0
            if (failFrom != null && start >= failFrom) {
                Result.failure(ApiError.Server(500, "boom"))
            } else {
                val end = minOf(start + minOf(secondArg(), PAGE), uids.size)
                Result.success(
                    contactsPage(*uids.subList(start, end).toTypedArray())
                        .copy(nextCursor = if (end < uids.size) "$end" else "")
                )
            }
        }
    }

    private fun legacyStrings(vararg names: String) {
        coEvery { contactRepository.listLegacyCircles() } returns Result.success(names.toList())
    }

    /** Creates and member adds that always work; ids are "new-circle" and "new-tag". */
    private fun writesSucceed() {
        coEvery { circleRepository.create(any()) } answers {
            Result.success(Circle(id = "new-circle", name = firstArg()))
        }
        coEvery { tagRepository.create(any()) } answers {
            Result.success(Tag(id = "new-tag", name = firstArg()))
        }
        coEvery { circleRepository.addMember(any(), any()) } answers {
            Result.success(CircleMember(circleId = firstArg(), memberVCardUid = secondArg()))
        }
        coEvery { tagRepository.addContact(any(), any()) } answers {
            Result.success(ContactTag(tagId = firstArg(), contactVCardUid = secondArg()))
        }
    }

    @Test
    fun `load collects legacy strings with per-string counts sorted descending`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.listLegacyCircles() } returns Result.success(
                listOf("Friends", "Ski club")
            )
            coEvery {
                contactRepository.listContacts(
                    circleLegacy = "Friends",
                    limit = any()
                )
            } returns
                Result.success(contactsPage("u1", "u2", "u3"))
            coEvery {
                contactRepository.listContacts(
                    circleLegacy = "Ski club",
                    limit = any()
                )
            } returns
                Result.success(contactsPage("u4", "u5"))

            val vm = viewModel()
            advanceUntilIdle()

            val items = vm.uiState.value.items
            // Friends has 3 contacts, Ski club 2 — sorted count-descending.
            assertEquals(listOf("Friends", "Ski club"), items.map { it.original })
            assertEquals(3, items[0].contactCount)
            assertEquals(2, items[1].contactCount)
            // Default classification is Circle (web's default).
            assertEquals(TriageClassification.CIRCLE, items[0].classification)
        }

    @Test
    fun `a failed legacy fetch surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { contactRepository.listLegacyCircles() } returns
            Result.failure(com.mycorrhizal.crm.network.ApiError.Client(500, "boom"))

        val vm = viewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals("boom", vm.uiState.value.error?.message)
    }

    @Test
    fun `classify and rename update the items`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { contactRepository.listLegacyCircles() } returns Result.success(
            listOf("Friends")
        )
        coEvery {
            contactRepository.listContacts(
                circleLegacy = "Friends",
                limit = any()
            )
        } returns
            Result.success(contactsPage("u1"))
        val vm = viewModel()
        advanceUntilIdle()

        vm.setClassification(0, TriageClassification.TAG)
        vm.setName(0, "Old friends")

        val item = vm.uiState.value.items[0]
        assertEquals(TriageClassification.TAG, item.classification)
        assertEquals("Old friends", item.name)
    }

    @Test
    fun `apply creates circles and tags then adds their members`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.listLegacyCircles() } returns Result.success(
                listOf("Friends", "Ski club")
            )
            coEvery {
                contactRepository.listContacts(
                    circleLegacy = "Friends",
                    limit = any()
                )
            } returns
                Result.success(contactsPage("u1"))
            coEvery {
                contactRepository.listContacts(
                    circleLegacy = "Ski club",
                    limit = any()
                )
            } returns
                Result.success(contactsPage("u2"))
            serverCircles(emptyList())
            serverTags(emptyList())
            coEvery {
                circleRepository.create(
                    "Friends"
                )
            } returns Result.success(Circle(id = "c1", name = "Friends"))
            coEvery {
                tagRepository.create(
                    "Ski club"
                )
            } returns Result.success(Tag(id = "t1", name = "Ski club"))
            coEvery { circleRepository.addMember("c1", "u1") } returns Result.success(
                com.mycorrhizal.crm.model.network.CircleMember(
                    circleId = "c1",
                    memberVCardUid = "u1"
                )
            )
            coEvery { tagRepository.addContact("t1", "u2") } returns Result.success(
                com.mycorrhizal.crm.model.network.ContactTag(tagId = "t1", contactVCardUid = "u2")
            )

            val vm = viewModel()
            advanceUntilIdle()
            // Ski club -> tag, Friends stays a circle (index 1 = Ski club;
            // equal counts keep the original order).
            vm.setClassification(1, TriageClassification.TAG)
            vm.apply()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertTrue(state.done)
            assertEquals(1, state.appliedCircles)
            assertEquals(1, state.appliedTags)
            coVerify { circleRepository.create("Friends") }
            coVerify { tagRepository.create("Ski club") }
            coVerify { circleRepository.addMember("c1", "u1") }
            coVerify { tagRepository.addContact("t1", "u2") }
        }

    @Test
    fun `apply reuses an existing entity of the same name so a re-run cannot duplicate`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.listLegacyCircles() } returns Result.success(
                listOf("Friends")
            )
            coEvery {
                contactRepository.listContacts(
                    circleLegacy = "Friends",
                    limit = any()
                )
            } returns
                Result.success(contactsPage("u1"))
            serverCircles(listOf(Circle(id = "c9", name = "Friends")))
            serverTags(emptyList())
            coEvery { circleRepository.addMember("c9", "u1") } returns Result.success(
                com.mycorrhizal.crm.model.network.CircleMember(
                    circleId = "c9",
                    memberVCardUid = "u1"
                )
            )

            val vm = viewModel()
            advanceUntilIdle()
            vm.apply()
            advanceUntilIdle()

            coVerify(exactly = 0) { circleRepository.create("Friends") }
            coVerify { circleRepository.addMember("c9", "u1") }
        }

    @Test
    fun `skipped items are never created`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { contactRepository.listLegacyCircles() } returns Result.success(
            listOf("Obsolete")
        )
        coEvery {
            contactRepository.listContacts(
                circleLegacy = "Obsolete",
                limit = any()
            )
        } returns
            Result.success(contactsPage("u1"))
        serverCircles(emptyList())
        serverTags(emptyList())

        val vm = viewModel()
        advanceUntilIdle()
        vm.setClassification(0, TriageClassification.SKIP)

        assertFalse(vm.uiState.value.hasWork)
        vm.apply()
        advanceUntilIdle()

        // Nothing to do: apply returns early without creating or marking done.
        assertFalse(vm.uiState.value.done)
        coVerify(exactly = 0) { circleRepository.create(any()) }
        coVerify(exactly = 0) { tagRepository.create(any()) }
    }

    @Test
    fun `member-add failures are counted, not fatal`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.listLegacyCircles() } returns Result.success(
                listOf("Friends")
            )
            coEvery {
                contactRepository.listContacts(
                    circleLegacy = "Friends",
                    limit = any()
                )
            } returns
                Result.success(contactsPage("u1", "u2"))
            serverCircles(emptyList())
            serverTags(emptyList())
            coEvery {
                circleRepository.create(
                    "Friends"
                )
            } returns Result.success(Circle(id = "c1", name = "Friends"))
            coEvery { circleRepository.addMember("c1", "u1") } returns Result.success(
                com.mycorrhizal.crm.model.network.CircleMember(
                    circleId = "c1",
                    memberVCardUid = "u1"
                )
            )
            coEvery { circleRepository.addMember("c1", "u2") } returns
                Result.failure(com.mycorrhizal.crm.network.ApiError.Client(500, "boom"))

            val vm = viewModel()
            advanceUntilIdle()
            vm.apply()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertTrue(state.done)
            assertEquals(1, state.memberAddFailures)
            // The entity was still created; the failure did not abort the apply.
            coVerify { circleRepository.create("Friends") }
        }

    @Test
    fun `a failed create falls back to a fresh name lookup before counting the item as failed`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { contactRepository.listLegacyCircles() } returns Result.success(
                listOf("Friends")
            )
            coEvery {
                contactRepository.listContacts(
                    circleLegacy = "Friends",
                    limit = any()
                )
            } returns
                Result.success(contactsPage("u1"))
            serverCircles(listOf(Circle(id = "c9", name = "Friends")))
            serverTags(emptyList())
            // The create itself fails (e.g. a duplicate race); the fresh list
            // still finds the existing entity — matching web's duplicate-as-
            // success, and members still get added.
            coEvery { circleRepository.create("Friends") } returns
                Result.failure(com.mycorrhizal.crm.network.ApiError.Client(409, "exists"))
            coEvery { circleRepository.addMember("c9", "u1") } returns Result.success(
                com.mycorrhizal.crm.model.network.CircleMember(
                    circleId = "c9",
                    memberVCardUid = "u1"
                )
            )

            val vm = viewModel()
            advanceUntilIdle()
            vm.apply()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertTrue(state.done)
            assertEquals(0, state.failedItems)
            coVerify { circleRepository.addMember("c9", "u1") }
        }

    // Issue #4438: the server returns at most 100 rows a page, whatever limit is asked for.

    @Test
    fun `load counts the contacts of every page`() = runTest(mainDispatcherRule.testDispatcher) {
        legacyStrings("Few", "Many")
        serverContacts("Few", uids(1..150))
        serverContacts("Many", uids(1..250))

        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(
            listOf("Many" to 250, "Few" to 150),
            vm.uiState.value.items.map { it.original to it.contactCount }
        )
    }

    @Test
    fun `load reports a contact count that cannot be read, on any page, and keeps the item`() =
        runTest(mainDispatcherRule.testDispatcher) {
            listOf(0, 100).forEach { failFrom ->
                legacyStrings("Broken", "Fine")
                serverContacts("Broken", uids(1..250), failFrom = failFrom)
                serverContacts("Fine", uids(1..2))

                val vm = viewModel()
                advanceUntilIdle()

                val state = vm.uiState.value
                assertEquals(
                    listOf("Fine" to 2, "Broken" to 0),
                    state.items.map { it.original to it.contactCount }
                )
                assertEquals("boom", state.error?.message)
                assertFalse(state.isLoading)
            }
        }

    @Test
    fun `a repeated contacts cursor is an error, not an endless load`() =
        runTest(mainDispatcherRule.testDispatcher) {
            legacyStrings("Friends")
            var requests = 0
            coEvery {
                contactRepository.listContacts(
                    cursor = any(),
                    limit = any(),
                    circleLegacy = "Friends"
                )
            } answers {
                // Ends a walk that ignores the repeat, so the test fails instead of hanging.
                val next = if (++requests < 10) "same" else ""
                Result.success(contactsPage("u$requests").copy(nextCursor = next))
            }

            val vm = viewModel()
            advanceUntilIdle()

            assertEquals(2, requests)
            assertTrue(vm.uiState.value.error is ApiError.Parse)
            assertEquals(listOf(0), vm.uiState.value.items.map { it.contactCount })
        }

    @Test
    fun `apply reuses a circle and a tag that are past the first page`() =
        runTest(mainDispatcherRule.testDispatcher) {
            legacyStrings("Friends", "Ski club")
            serverContacts("Friends", uids(1..1))
            serverContacts("Ski club", uids(2..2))
            serverCircles(manyCircles() + Circle(id = "c-friends", name = "Friends"))
            serverTags(manyTags() + Tag(id = "t-ski", name = "Ski club"))
            writesSucceed()

            val vm = viewModel()
            advanceUntilIdle()
            vm.setClassification(1, TriageClassification.TAG)
            vm.apply()
            advanceUntilIdle()

            assertOutcome(vm, circles = 1, tags = 1, failed = 0)
            coVerify(exactly = 0) { circleRepository.create(any()) }
            coVerify(exactly = 0) { tagRepository.create(any()) }
            coVerify(exactly = 1) { circleRepository.addMember("c-friends", "u1") }
            coVerify(exactly = 1) { tagRepository.addContact("t-ski", "u2") }
        }

    @Test
    fun `the lookup after a refused create finds a circle and a tag past the first page`() =
        runTest(mainDispatcherRule.testDispatcher) {
            legacyStrings("Friends", "Ski club")
            serverContacts("Friends", uids(1..1))
            serverContacts("Ski club", uids(2..2))
            serverCircles(manyCircles())
            serverTags(manyTags())
            writesSucceed()
            // Another client creates each one between the first lookup and the create.
            coEvery { circleRepository.create("Friends") } answers {
                serverCircles(manyCircles() + Circle(id = "c-friends", name = "Friends"))
                Result.failure(ApiError.Client(409, "exists"))
            }
            coEvery { tagRepository.create("Ski club") } answers {
                serverTags(manyTags() + Tag(id = "t-ski", name = "Ski club"))
                Result.failure(ApiError.Client(409, "exists"))
            }

            val vm = viewModel()
            advanceUntilIdle()
            vm.setClassification(1, TriageClassification.TAG)
            vm.apply()
            advanceUntilIdle()

            assertOutcome(vm, circles = 1, tags = 1, failed = 0)
            coVerify(exactly = 1) { circleRepository.addMember("c-friends", "u1") }
            coVerify(exactly = 1) { tagRepository.addContact("t-ski", "u2") }
        }

    @Test
    fun `apply adds the contacts of every page`() = runTest(mainDispatcherRule.testDispatcher) {
        legacyStrings("Friends", "Ski club")
        serverContacts("Friends", uids(1..250))
        serverContacts("Ski club", uids(301..401))
        serverCircles(emptyList())
        serverTags(emptyList())
        writesSucceed()
        val inCircle = mutableListOf<String>()
        val inTag = mutableListOf<String>()
        coEvery { circleRepository.addMember("new-circle", capture(inCircle)) } returns
            Result.success(CircleMember(circleId = "new-circle"))
        coEvery { tagRepository.addContact("new-tag", capture(inTag)) } returns
            Result.success(ContactTag(tagId = "new-tag"))

        val vm = viewModel()
        advanceUntilIdle()
        vm.setClassification(
            vm.uiState.value.items.indexOfFirst { it.original == "Ski club" },
            TriageClassification.TAG
        )
        vm.apply()
        advanceUntilIdle()

        assertOutcome(vm, circles = 1, tags = 1, failed = 0)
        assertEquals(uids(1..250), inCircle)
        assertEquals(uids(301..401), inTag)
    }

    @Test
    fun `an item whose contacts fail on a later page is counted as failed`() =
        runTest(mainDispatcherRule.testDispatcher) {
            legacyStrings("Friends", "Ski club", "Book club")
            serverContacts("Friends", uids(1..250))
            serverContacts("Ski club", uids(1..250))
            serverContacts("Book club", uids(501..501))
            serverCircles(emptyList())
            serverTags(emptyList())
            writesSucceed()

            val vm = viewModel()
            advanceUntilIdle()
            vm.setClassification(1, TriageClassification.TAG)
            serverContacts("Friends", uids(1..250), failFrom = 100)
            serverContacts("Ski club", uids(1..250), failFrom = 100)
            vm.apply()
            advanceUntilIdle()

            // Only "Book club" worked; the others must not look complete.
            assertOutcome(vm, circles = 1, tags = 0, failed = 2)
            coVerify(exactly = 1) { circleRepository.addMember("new-circle", "u501") }
        }

    @Test
    fun `an item whose contacts fail on the first page is counted as failed`() =
        runTest(mainDispatcherRule.testDispatcher) {
            legacyStrings("Friends")
            serverContacts("Friends", uids(1..1))
            serverCircles(emptyList())
            serverTags(emptyList())
            writesSucceed()

            val vm = viewModel()
            advanceUntilIdle()
            serverContacts("Friends", uids(1..1), failFrom = 0)
            vm.apply()
            advanceUntilIdle()

            assertOutcome(vm, circles = 0, tags = 0, failed = 1)
        }

    @Test
    fun `when the circles cannot all be read the circle items fail and the tags still apply`() =
        runTest(mainDispatcherRule.testDispatcher) {
            legacyStrings("Friends", "Ski club")
            serverContacts("Friends", uids(1..1))
            serverContacts("Ski club", uids(2..2))
            serverCircles(manyCircles())
            // The first page is readable, a later one is not.
            coEvery { circleRepository.listAll() } returns
                Result.failure(ApiError.Server(500, "boom"))
            serverTags(emptyList())
            writesSucceed()

            val vm = viewModel()
            advanceUntilIdle()
            vm.setClassification(1, TriageClassification.TAG)
            vm.apply()
            advanceUntilIdle()

            assertOutcome(vm, circles = 0, tags = 1, failed = 1)
            coVerify(exactly = 0) { circleRepository.create(any()) }
            coVerify(exactly = 1) { tagRepository.addContact("new-tag", "u2") }
        }

    @Test
    fun `when the tags cannot all be read the tag items fail and the circles still apply`() =
        runTest(mainDispatcherRule.testDispatcher) {
            legacyStrings("Friends", "Ski club")
            serverContacts("Friends", uids(1..1))
            serverContacts("Ski club", uids(2..2))
            serverCircles(emptyList())
            serverTags(manyTags())
            coEvery { tagRepository.listAll() } returns
                Result.failure(ApiError.Server(500, "boom"))
            writesSucceed()

            val vm = viewModel()
            advanceUntilIdle()
            vm.setClassification(1, TriageClassification.TAG)
            vm.apply()
            advanceUntilIdle()

            assertOutcome(vm, circles = 1, tags = 0, failed = 1)
            coVerify(exactly = 0) { tagRepository.create(any()) }
            coVerify(exactly = 1) { circleRepository.addMember("new-circle", "u1") }
        }

    private fun assertOutcome(vm: TriageViewModel, circles: Int, tags: Int, failed: Int) {
        val state = vm.uiState.value
        assertTrue("the apply pass did not finish", state.done)
        assertEquals(
            "applied circles, applied tags, failed items",
            Triple(circles, tags, failed),
            Triple(state.appliedCircles, state.appliedTags, state.failedItems)
        )
    }

    private fun uids(numbers: IntRange) = numbers.map { "u$it" }

    private fun manyCircles() = (1..PAGE).map { Circle(id = "c$it", name = "Circle $it") }

    private fun manyTags() = (1..PAGE).map { Tag(id = "t$it", name = "Tag $it") }

    private companion object {
        /** The server's largest page (GetCursorParams in backend/controllers). */
        const val PAGE = 100
    }
}
