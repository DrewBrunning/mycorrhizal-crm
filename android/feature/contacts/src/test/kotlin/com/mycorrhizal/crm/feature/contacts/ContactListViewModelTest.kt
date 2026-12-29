package com.mycorrhizal.crm.feature.contacts

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.BulkOperationRepository
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ContactsPage
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.repository.TagRepository
import com.mycorrhizal.crm.model.network.BulkActions
import com.mycorrhizal.crm.model.network.BulkContactOperationInput
import com.mycorrhizal.crm.model.network.BulkOperationResult
import com.mycorrhizal.crm.model.network.ContactCounts
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.SearchNoteHit
import com.mycorrhizal.crm.model.network.SearchResult
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ContactListViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun page(vararg contacts: ContactSummary, nextCursor: String? = null): ContactsPage =
        ContactsPage(contacts = contacts.toList(), nextCursor = nextCursor, limit = 50, sync = null)

    /** [newViewModel]'s return value: the four collaborators tests commonly need. Kotlin
     *  destructuring only calls as many componentN() as the call site names, so existing
     *  `val (viewModel, contactRepository, _) = newViewModel()` sites are unaffected by
     *  [authRepository] having been added here. */
    private data class ListVmFixture(
        val viewModel: ContactListViewModel,
        val contactRepository: ContactRepository,
        val apiClient: ApiClient,
        val authRepository: AuthRepository,
        val appSettingsRepository: AppSettingsRepository
    )

    /** Fresh repository + ApiClient mocks and ViewModel; stubs the cache stream the VM collects
     *  on init, defaults /search to an empty (never-called-in-most-tests) result, stubs the
     *  M23 circle/tag list loads so the dropdown/picker state is deterministic, and stubs the
     *  T90/#831 session stream with [selfContactVCardUid] (null by default — no contact marked),
     *  or with [session] for a test that changes it. */
    private fun newViewModel(
        selfContactVCardUid: String? = null,
        savedState: SavedStateHandle = SavedStateHandle(),
        session: Flow<SessionState> = flowOf(
            SessionState(selfContactVCardUid = selfContactVCardUid)
        )
    ): ListVmFixture {
        val repo = mockk<ContactRepository>()
        val apiClient = mockk<ApiClient>()
        val circleRepository = mockk<CircleRepository>()
        val bulkRepository = mockk<BulkOperationRepository>()
        val tagRepository = mockk<TagRepository>()
        val authRepository = mockk<AuthRepository>()
        val appSettingsRepository = mockk<AppSettingsRepository>()
        coEvery { repo.observeContacts() } returns emptyFlow()
        coEvery { repo.searchLocal(any()) } returns emptyList()
        coEvery { repo.syncContacts() } returns Result.success(Unit)
        coEvery { repo.getContactCounts(any(), any(), any(), any()) } returns
            Result.success(ContactCounts())
        coEvery { apiClient.search(any(), any(), any()) } returns Result.success(SearchResult())
        coEvery { circleRepository.list() } returns Result.success(emptyList())
        coEvery { tagRepository.list() } returns Result.success(emptyList())
        every { authRepository.observeSession() } returns session
        every { appSettingsRepository.contactSortPreference() } returns flowOf(
            AppSettingsRepository.CONTACT_SORT_NAME
        )
        val viewModel = ContactListViewModel(
            repo,
            apiClient,
            circleRepository,
            bulkRepository,
            tagRepository,
            authRepository,
            appSettingsRepository,
            savedState
        )
        return ListVmFixture(viewModel, repo, apiClient, authRepository, appSettingsRepository)
    }

    // --- Issue #1762: sort control + persistence -----------------------------

    @Test
    fun `the list defaults to name-ascending and asks the server for it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val fixture = newViewModel()
            val viewModel = fixture.viewModel
            val contactRepository = fixture.contactRepository
            coEvery {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = null,
                    sort = "name",
                    order = "asc"
                )
            } returns Result.success(page(ContactSummary(id = 1, fn = "Alice")))

            advanceUntilIdle()

            assertEquals(ContactSort.NAME, viewModel.uiState.value.sort)
            coVerify {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = null,
                    sort = "name",
                    order = "asc"
                )
            }
        }

    @Test
    fun `a persisted sort is applied before the first page is fetched`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val contactRepository = mockk<ContactRepository>()
            val apiClient = mockk<ApiClient>()
            val circleRepository = mockk<CircleRepository>()
            val bulkRepository = mockk<BulkOperationRepository>()
            val tagRepository = mockk<TagRepository>()
            val authRepository = mockk<AuthRepository>()
            val appSettingsRepository = mockk<AppSettingsRepository>()
            coEvery { contactRepository.observeContacts() } returns emptyFlow()
            coEvery { contactRepository.searchLocal(any()) } returns emptyList()
            coEvery { contactRepository.syncContacts() } returns Result.success(Unit)
            coEvery { contactRepository.getContactCounts(any(), any(), any(), any()) } returns
                Result.success(ContactCounts())
            coEvery { apiClient.search(any(), any(), any()) } returns Result.success(SearchResult())
            coEvery { circleRepository.list() } returns Result.success(emptyList())
            coEvery { tagRepository.list() } returns Result.success(emptyList())
            every { authRepository.observeSession() } returns flowOf(SessionState())
            every { appSettingsRepository.contactSortPreference() } returns
                flowOf(AppSettingsRepository.CONTACT_SORT_RECENTLY_ADDED)
            coEvery {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = null,
                    sort = "created_at",
                    order = "desc"
                )
            } returns Result.success(page(ContactSummary(id = 9, fn = "Newest")))
            val viewModel = ContactListViewModel(
                contactRepository,
                apiClient,
                circleRepository,
                bulkRepository,
                tagRepository,
                authRepository,
                appSettingsRepository
            )

            advanceUntilIdle()

            assertEquals(ContactSort.RECENTLY_ADDED, viewModel.uiState.value.sort)
            coVerify {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = null,
                    sort = "created_at",
                    order = "desc"
                )
            }
        }

    @Test
    fun `changing the sort reloads from the first page and persists the choice`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val fixture = newViewModel()
            val viewModel = fixture.viewModel
            val contactRepository = fixture.contactRepository
            val appSettingsRepository = fixture.appSettingsRepository
            coEvery { appSettingsRepository.setContactSortPreference(any()) } returns Unit
            coEvery {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = null,
                    sort = "name",
                    order = "asc"
                )
            } returns Result.success(page(ContactSummary(id = 1, fn = "Alice")))
            coEvery {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = null,
                    sort = "created_at",
                    order = "desc"
                )
            } returns Result.success(page(ContactSummary(id = 2, fn = "Newest")))

            advanceUntilIdle()
            viewModel.onSortChange(ContactSort.RECENTLY_ADDED)
            advanceUntilIdle()

            assertEquals(ContactSort.RECENTLY_ADDED, viewModel.uiState.value.sort)
            coVerify {
                appSettingsRepository.setContactSortPreference(
                    AppSettingsRepository.CONTACT_SORT_RECENTLY_ADDED
                )
            }
            coVerify {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = null,
                    sort = "created_at",
                    order = "desc"
                )
            }
        }

    @Test
    fun `initial load fetches the first page`() = runTest(mainDispatcherRule.testDispatcher) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Alice")))

        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertEquals(1, state.contacts.size)
        assertEquals("Alice", state.contacts[0].fn)
    }

    @Test
    fun `refresh keeps the current rows visible while reloading`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Alice")))
        advanceUntilIdle()

        // Suspend the reload so the in-flight state is observable.
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } coAnswers {
            delay(1_000)
            Result.success(
                page(ContactSummary(id = 1, fn = "Alice"), ContactSummary(id = 2, fn = "Bob"))
            )
        }
        viewModel.refresh()
        runCurrent()

        val inFlight = viewModel.uiState.value
        assertTrue(inFlight.isLoading)
        assertEquals(1, inFlight.contacts.size)

        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.contacts.size)
    }

    @Test
    fun `initial load triggers the change-feed sync exactly once`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // Issue #959: opening the list is where the offline mirror reconciles
        // with the server's tombstones. A future refactor that drops this call
        // would silently reintroduce "deleted contacts linger offline".
        val (_, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Alice")))

        advanceUntilIdle()

        coVerify(exactly = 1) { contactRepository.syncContacts() }
    }

    @Test
    fun `error state sets the display message`() = runTest(mainDispatcherRule.testDispatcher) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.failure(ApiError.Server(500, "boom"))

        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.error is ApiError.Server)
    }

    @Test
    fun `401 error emits ForceLogout`() = runTest(mainDispatcherRule.testDispatcher) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.failure(ApiError.Client(401, "Invalid token"))

        viewModel.events.test {
            advanceUntilIdle()
            val event = awaitItem()
            assertTrue(event is ContactListEvent.ForceLogout)
        }
    }

    @Test
    fun `cursor pagination appends to the existing list`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Alice"), nextCursor = "cursor2"))
        coEvery {
            contactRepository.listContacts(
                cursor = "cursor2",
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 2, fn = "Bob"), nextCursor = null))

        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.contacts.size)

        viewModel.loadNextPage()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(2, state.contacts.size)
        assertFalse(state.pagination.hasMore)
    }

    @Test
    fun `loadNextPage is a no-op while already loading`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Alice"), nextCursor = "cursor2"))
        coEvery {
            contactRepository.listContacts(
                cursor = "cursor2",
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 2, fn = "Bob"), nextCursor = null))

        advanceUntilIdle()

        viewModel.loadNextPage()
        viewModel.loadNextPage() // second call while the first page request is in flight
        advanceUntilIdle()

        // Exactly one page-2 fetch appends Bob; the second call bailed on isLoadingMore.
        assertEquals(2, viewModel.uiState.value.contacts.size)
    }

    @Test
    fun `a stale next page in flight when a search lands is not appended to the new results`() =
        runTest(mainDispatcherRule.testDispatcher) {
            // Regression test for CrossTaskIntentE2eTest's LazyColumn crash ("Key "23" was
            // already used"): page 2 of the unfiltered list was still in flight when a search
            // link replaced the list. loadNextPage's request was not tied to loadContacts'
            // cancellation, so it appended old-query rows onto the search results — and where
            // they overlapped, a duplicate id crashed the list.
            val (viewModel, contactRepository, _) = newViewModel()
            coEvery {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = null,
                    sort = "name",
                    order = "asc"
                )
            } returns
                Result.success(page(ContactSummary(id = 1, fn = "Alice"), nextCursor = "cursor2"))
            coEvery {
                contactRepository.listContacts(
                    cursor = "cursor2",
                    limit = 50,
                    search = null,
                    sort = "name",
                    order = "asc"
                )
            } coAnswers {
                delay(5_000) // resolves after the search below has already replaced the list
                Result.success(page(ContactSummary(id = 23, fn = "Zed"), nextCursor = null))
            }
            coEvery {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = "zed",
                    sort = "name",
                    order = "asc"
                )
            } returns
                Result.success(page(ContactSummary(id = 23, fn = "Zed")))
            advanceUntilIdle()

            viewModel.loadNextPage()
            runCurrent()
            assertTrue(viewModel.uiState.value.pagination.isLoadingMore)

            viewModel.onSearchQueryChange("zed")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(listOf(23), state.contacts.map { it.id })
            assertFalse(
                "the cancelled page-2 must not leave pagination stuck",
                state.pagination.isLoadingMore
            )
        }

    @Test
    fun `a next page repeating an already-listed contact does not duplicate it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            // Keyset pagination can re-serve a row whose sort key changed between page fetches
            // (renamed mid-scroll). The list is keyed by id, so a repeat would crash it.
            val (viewModel, contactRepository, _) = newViewModel()
            coEvery {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = null,
                    sort = "name",
                    order = "asc"
                )
            } returns
                Result.success(page(ContactSummary(id = 1, fn = "Alice"), nextCursor = "cursor2"))
            coEvery {
                contactRepository.listContacts(
                    cursor = "cursor2",
                    limit = 50,
                    search = null,
                    sort = "name",
                    order = "asc"
                )
            } returns
                Result.success(
                    page(ContactSummary(id = 1, fn = "Alice"), ContactSummary(id = 2, fn = "Bob"))
                )
            advanceUntilIdle()

            viewModel.loadNextPage()
            advanceUntilIdle()

            assertEquals(listOf(1, 2), viewModel.uiState.value.contacts.map { it.id })
        }

    @Test
    fun `a search arriving while the initial load is still in flight is not dropped`() =
        runTest(mainDispatcherRule.testDispatcher) {
            // Regression test for the Android E2E flake in ArchiveDeleteAuditTest: the initial
            // (unfiltered) load — fired by init/ON_RESUME — was still in flight when the
            // debounced search's own loadContacts() call landed. loadContacts() used to guard
            // reentrancy with `if (state.isLoading) return`, which silently dropped the search's
            // call and left the screen showing whatever the stale unfiltered load produced,
            // with nothing left to ever retry the search. loadContacts() must instead cancel the
            // in-flight call and let the newer one win, the same way onSearchQueryChange already
            // does for searchJob.
            val (viewModel, contactRepository, _) = newViewModel()
            coEvery {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = null,
                    sort = "name",
                    order = "asc"
                )
            } coAnswers {
                delay(1_000) // still in flight when the search below arrives
                Result.success(page(ContactSummary(id = 1, fn = "Stale")))
            }
            coEvery {
                contactRepository.listContacts(
                    cursor = null,
                    limit = 50,
                    search = "ali",
                    sort = "name",
                    order = "asc"
                )
            } returns
                Result.success(page(ContactSummary(id = 2, fn = "Alicia")))

            // Let the ViewModel's init-time loadContacts() start and suspend mid-flight.
            runCurrent()

            // A search lands before that first load resolves.
            viewModel.onSearchQueryChange("ali")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals("ali", state.searchQuery)
            assertEquals(1, state.contacts.size)
            assertEquals("Alicia", state.contacts[0].fn)
        }

    @Test
    fun `search query is forwarded to the repository`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page())
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "ali",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 3, fn = "Alicia")))

        advanceUntilIdle()

        viewModel.onSearchQueryChange("ali")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("ali", state.searchQuery)
        assertEquals(1, state.contacts.size)
        assertEquals("Alicia", state.contacts[0].fn)
    }

    // Issue #4403: replacing a query is a clear followed by typing, and the rows pass through
    // "everything" and "nothing" before the answer. A wait that checks "target shown" and then
    // "decoy gone" separately passes on those two states, so E2E has to check both at once.
    @Test
    fun `clearing and retyping a search shows every row then no row before the filtered page`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, repo, _) = newViewModel()
            val target = ContactSummary(id = 1, fn = "Target")
            val decoy = ContactSummary(id = 2, fn = "Decoy")
            coEvery {
                repo.listContacts(
                    any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
                )
            } coAnswers {
                val search = arg<String?>(2)
                delay(100)
                Result.success(
                    if (search == null) page(decoy, target) else page(target)
                )
            }
            advanceUntilIdle()

            viewModel.onSearchQueryChange("")
            runCurrent() // Main.immediate in the app: the clear reloads before the next keystroke
            viewModel.onSearchQueryChange("Target")
            advanceTimeBy(200)
            assertEquals(listOf(decoy, target), viewModel.uiState.value.visibleContacts())

            advanceTimeBy(150) // the 300 ms debounce has fired; its request is in flight
            assertEquals(emptyList<ContactSummary>(), viewModel.uiState.value.visibleContacts())

            advanceUntilIdle()
            assertEquals(listOf(target), viewModel.uiState.value.visibleContacts())
        }

    @Test
    fun `clearing the search reloads the full list`() = runTest(mainDispatcherRule.testDispatcher) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Alice")))
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "bob",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page())

        advanceUntilIdle()
        viewModel.onSearchQueryChange("bob")
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.contacts.size)

        viewModel.onSearchQueryChange("")
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.contacts.size)
    }

    @Test
    fun `clicking a contact emits navigation event`() = runTest(mainDispatcherRule.testDispatcher) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 42, fn = "Alice")))

        viewModel.events.test {
            advanceUntilIdle()
            viewModel.onContactClick(42)
            val event = awaitItem()
            assertTrue(event is ContactListEvent.NavigateToContact)
            assertEquals(42, (event as ContactListEvent.NavigateToContact).contactId)
        }
    }

    @Test
    fun `network failure falls back to the local FTS cache for the query`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "dav",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))
        coEvery { contactRepository.searchLocal("dav") } returns
            listOf(ContactSummary(id = 1, fn = "David Smith"))

        viewModel.onSearchQueryChange("dav")
        advanceUntilIdle()

        // The offline FTS results surface into the list.
        assertEquals("David Smith", viewModel.uiState.value.contacts.firstOrNull()?.fn)
    }

    @Test
    fun `serving cached rows after a failed refresh raises the saved data flag`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))
        coEvery { contactRepository.searchLocal("") } returns
            listOf(ContactSummary(id = 1, fn = "David Smith"))

        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.showingSavedData)
    }

    @Test
    fun `a failed refresh with nothing cached does not claim to show saved data`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))

        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showingSavedData)
    }

    @Test
    fun `a successful refresh clears the saved data flag`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returnsMany listOf(
            Result.failure(ApiError.Network(java.io.IOException("offline"))),
            Result.success(page(ContactSummary(id = 1, fn = "Alice")))
        )
        coEvery { contactRepository.searchLocal("") } returns
            listOf(ContactSummary(id = 1, fn = "Alice"))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.showingSavedData)

        viewModel.refresh()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showingSavedData)
    }

    @Test
    fun `offline fallback applies the circle archived and favorites filters`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))
        coEvery { contactRepository.searchLocal("") } returns listOf(
            ContactSummary(id = 1, fn = "Match", circles = listOf("Family"), isFavorite = true),
            ContactSummary(
                id = 2,
                fn = "Other circle",
                circles = listOf("Work"),
                isFavorite = true
            ),
            ContactSummary(
                id = 3,
                fn = "Archived",
                circles = listOf("Family"),
                archived = true,
                isFavorite = true
            ),
            ContactSummary(id = 4, fn = "Not starred", circles = listOf("Family"))
        )

        viewModel.onCircleFilterChange("Family")
        viewModel.onIncludeFavoritesChange(true)
        advanceUntilIdle()

        assertEquals(listOf(1), viewModel.uiState.value.contacts.map { it.id })

        viewModel.onIncludeArchivedChange(true)
        advanceUntilIdle()

        assertEquals(listOf(1, 3), viewModel.uiState.value.contacts.map { it.id })
    }

    @Test
    fun `a stale offline fallback cannot overwrite a newer online result`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, _) = newViewModel()
        var calls = 0
        coEvery {
            contactRepository.listContacts(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            if (calls++ == 0) {
                Result.failure(ApiError.Network(java.io.IOException("offline")))
            } else {
                Result.success(page(ContactSummary(id = 9, fn = "Online")))
            }
        }
        coEvery { contactRepository.searchLocal(any()) } coAnswers {
            delay(1_000)
            listOf(ContactSummary(id = 1, fn = "Stale cache"))
        }

        viewModel.loadContacts()
        runCurrent()
        viewModel.loadContacts()
        advanceUntilIdle()

        assertEquals(listOf(9), viewModel.uiState.value.contacts.map { it.id })
    }

    @Test
    fun `network failure with no local matches leaves the list empty`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, _) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "zzz",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))
        coEvery { contactRepository.searchLocal("zzz") } returns emptyList()

        viewModel.onSearchQueryChange("zzz")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.contacts.isEmpty())
    }

    @Test
    fun `a note match populates the cross-entity search result`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, apiClient) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "mom",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page())
        coEvery { apiClient.search("mom", null, null) } returns Result.success(
            SearchResult(
                resolvedRelation = "parent_of",
                notes = listOf(
                    SearchNoteHit(
                        id = 1,
                        content = "called mom",
                        contactId = 5,
                        contactName = "Dana"
                    )
                )
            )
        )

        viewModel.onSearchQueryChange("mom")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("parent_of", state.searchResult?.resolvedRelation)
        assertEquals(1, state.searchResult?.notes?.size)
        assertEquals("Dana", state.searchResult?.notes?.first()?.contactName)
    }

    @Test
    fun `search keeps the entity hits from GET search`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, apiClient) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "acme",
                sort = "name",
                order = "asc"
            )
        } returns Result.success(page())
        coEvery { apiClient.search("acme", null, null) } returns Result.success(
            SearchResult(
                entities = listOf(
                    com.mycorrhizal.crm.model.network.SearchEntityHit(
                        id = "e1",
                        kind = "organisation",
                        name = "Acme Corp",
                        sensitivity = "private"
                    )
                )
            )
        )

        viewModel.onSearchQueryChange("acme")
        advanceUntilIdle()

        val hit = viewModel.uiState.value.searchResult?.entities?.single()
        assertEquals("e1", hit?.id)
        assertEquals("Acme Corp", hit?.name)
        assertEquals("organisation", hit?.kind)
        assertEquals("private", hit?.sensitivity)
    }

    @Test
    fun `a one-character query fires no cross-entity search request`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, apiClient) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "a",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page())

        viewModel.onSearchQueryChange("a")
        advanceUntilIdle()

        coVerify(exactly = 0) { apiClient.search(any(), any(), any()) }
        assertNull(viewModel.uiState.value.searchResult)
    }

    @Test
    fun `offline hides the cross-entity section without a section-level error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // T87: /search has no local mirror — unlike the contact list (which falls back to the
        // Room FTS4 cache via searchLocal), a genuine offline failure just clears the section
        // rather than showing its own error state. A realistic airplane-mode scenario: both the
        // primary list fetch and the cross-entity search fail; the list still resolves from
        // cache, and the section is absent (SearchNotesActivitiesSection's `if (searchResult ==
        // null) return` renders nothing, never an error) rather than double-erroring.
        val (viewModel, contactRepository, apiClient) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "dav",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))
        coEvery { contactRepository.searchLocal("dav") } returns
            listOf(ContactSummary(id = 1, fn = "David Smith"))
        coEvery { apiClient.search("dav", null, null) } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))

        viewModel.onSearchQueryChange("dav")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("David Smith", state.contacts.firstOrNull()?.fn)
        assertNull(state.searchResult)
    }

    @Test
    fun `an empty cross-entity result is not treated as an error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, apiClient) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "zzz",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page())
        coEvery { apiClient.search("zzz", null, null) } returns Result.success(SearchResult())

        viewModel.onSearchQueryChange("zzz")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNull(state.error)
        assertEquals(0, state.searchResult?.notes?.size)
        assertEquals(0, state.searchResult?.activities?.size)
    }

    @Test
    fun `rapid typing debounces to one cross-entity search request`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, apiClient) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = any(),
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page())

        viewModel.onSearchQueryChange("d")
        viewModel.onSearchQueryChange("da")
        viewModel.onSearchQueryChange("dav")
        advanceUntilIdle()

        // Each keystroke cancels the prior debounce (same searchJob) — only the last
        // query's request survives, not one per keystroke.
        coVerify(exactly = 1) { apiClient.search(any(), any(), any()) }
        coVerify(exactly = 1) { apiClient.search("dav", null, null) }
    }

    @Test
    fun `clearing the search also clears the cross-entity result`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, apiClient) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "mom",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page())
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page())
        coEvery { apiClient.search("mom", null, null) } returns
            Result.success(
                SearchResult(notes = listOf(SearchNoteHit(id = 1, content = "called mom")))
            )

        viewModel.onSearchQueryChange("mom")
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.searchResult?.notes?.size)

        viewModel.onSearchQueryChange("")
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.searchResult)
    }

    // --- M23: circle filter -------------------------------------------------

    @Test
    fun `circle filter is forwarded to the repository and resets pagination`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        // First unfiltered page pages forward; the filtered request must start fresh (cursor null).
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Alice"), nextCursor = "cursor2"))
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                circle = "Friends",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 2, fn = "Bob")))

        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.contacts.size)

        viewModel.onCircleFilterChange("Friends")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("Friends", state.circleFilter)
        assertEquals(1, state.contacts.size)
        assertEquals("Bob", state.contacts[0].fn)
        // A filter change is a fresh query, not a filtered page appended onto the previous list.
        assertNull(state.pagination.nextCursor)
        coVerify {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                circle = "Friends",
                sort = "name",
                order = "asc"
            )
        }
    }

    @Test
    fun `clearing the circle filter reloads the full list`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                circle = "Friends",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 2, fn = "Bob")))
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Alice")))

        viewModel.onCircleFilterChange("Friends")
        advanceUntilIdle()
        assertEquals("Bob", viewModel.uiState.value.contacts.firstOrNull()?.fn)

        viewModel.onCircleFilterChange(null)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNull(state.circleFilter)
        assertEquals("Alice", state.contacts.firstOrNull()?.fn)
    }

    // --- M23: archived toggle -------------------------------------------------

    @Test
    fun `archived toggle is forwarded to the repository`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                includeArchived = true,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Alice", archived = true)))

        viewModel.onIncludeArchivedChange(true)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.includeArchived)
        assertEquals(1, state.contacts.size)
        coVerify {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                includeArchived = true,
                sort = "name",
                order = "asc"
            )
        }
    }

    // --- Issue #212: favorites filter + star toggle (web #173) --------------

    @Test
    fun `favorites toggle is forwarded to the repository`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                favorites = true,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Alice", isFavorite = true)))

        viewModel.onIncludeFavoritesChange(true)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.includeFavorites)
        assertEquals(1, state.contacts.size)
        coVerify {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                favorites = true,
                sort = "name",
                order = "asc"
            )
        }
    }

    @Test
    fun `changing the favorites toggle clears the selection`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, uid = "u1", fn = "Alice")))
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                favorites = true,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page())

        advanceUntilIdle()
        viewModel.toggleSelection(1)
        assertEquals(setOf(1), viewModel.uiState.value.selected)

        viewModel.onIncludeFavoritesChange(true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.selected.isEmpty())
    }

    @Test
    fun `toggleFavorite flips the star optimistically and calls the repository`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val alice = ContactSummary(id = 1, fn = "Alice", isFavorite = false)
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(alice))
        coEvery { contactRepository.favoriteContact(1) } returns Result.success(Unit)

        advanceUntilIdle()
        viewModel.toggleFavorite(alice)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.contacts.first().isFavorite)
        coVerify(exactly = 1) { contactRepository.favoriteContact(1) }
    }

    @Test
    fun `toggleFavorite on a favorite calls unfavorite and keeps the flip`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val alice = ContactSummary(id = 1, fn = "Alice", isFavorite = true)
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(alice))
        coEvery { contactRepository.unfavoriteContact(1) } returns Result.success(Unit)

        advanceUntilIdle()
        viewModel.toggleFavorite(alice)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.contacts.first().isFavorite)
        coVerify(exactly = 1) { contactRepository.unfavoriteContact(1) }
    }

    @Test
    fun `toggleFavorite rolls back on failure so the star can't disagree with the DB`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val alice = ContactSummary(id = 1, fn = "Alice", isFavorite = false)
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(alice))
        coEvery {
            contactRepository.favoriteContact(
                1
            )
        } returns Result.failure(ApiError.Server(500, "boom"))

        advanceUntilIdle()
        viewModel.toggleFavorite(alice)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.contacts.first().isFavorite)
        assertTrue(viewModel.uiState.value.error is ApiError.Server)
    }

    // --- T90 / issue #831: "Mark as Me" self-contact pointer (web parity) ---

    @Test
    fun `state exposes the self contact vcard uid from the session`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val fixture = newViewModel(selfContactVCardUid = "u1")
        coEvery {
            fixture.contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, uid = "u1", fn = "Alice")))

        advanceUntilIdle()

        assertEquals("u1", fixture.viewModel.uiState.value.selfContactVCardUid)
    }

    // Issue #3897 TC4: Settings > Account > Clear changes the session while this list is open.
    @Test
    fun `the self contact is gone from the open list once it is cleared in Settings`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val session = MutableStateFlow(SessionState(selfContactVCardUid = "u1"))
        val fixture = newViewModel(session = session)
        coEvery {
            fixture.contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, uid = "u1", fn = "Alice")))
        advanceUntilIdle()
        assertEquals("u1", fixture.viewModel.uiState.value.selfContactVCardUid)

        session.update { it.copy(selfContactVCardUid = null) }
        advanceUntilIdle()

        assertNull(fixture.viewModel.uiState.value.selfContactVCardUid)
    }

    @Test
    fun `state has no self contact vcard uid when none is marked`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val fixture = newViewModel(selfContactVCardUid = null)
        coEvery {
            fixture.contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, uid = "u1", fn = "Alice")))

        advanceUntilIdle()

        assertNull(fixture.viewModel.uiState.value.selfContactVCardUid)
    }

    @Test
    fun `unfavoriting under the favorites filter removes the row`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val alice = ContactSummary(id = 1, fn = "Alice", isFavorite = true)
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                favorites = true,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(alice))
        coEvery { contactRepository.unfavoriteContact(1) } returns Result.success(Unit)

        viewModel.onIncludeFavoritesChange(true)
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.contacts.size)

        viewModel.toggleFavorite(alice)
        advanceUntilIdle()

        // It no longer matches the favorites-only lens — an empty star would be stale UI.
        assertTrue(viewModel.uiState.value.contacts.isEmpty())
    }

    // Issue #4166: the list reload fired by the search debounce (or ON_RESUME, or
    // pull-to-refresh) can be served before the star's POST commits; its stale page
    // must not undo the star.
    @Test
    fun `a reload answered while the star is still in flight does not undo it`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val alice = ContactSummary(id = 1, fn = "Alice", isFavorite = false)
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns Result.success(page(alice))
        val post = CompletableDeferred<Result<Unit>>()
        coEvery { contactRepository.favoriteContact(1) } coAnswers { post.await() }
        advanceUntilIdle()

        viewModel.toggleFavorite(alice)
        runCurrent()
        viewModel.loadContacts()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.contacts.single().isFavorite)

        post.complete(Result.success(Unit))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.contacts.single().isFavorite)
    }

    @Test
    fun `a stale page landing after the star settled does not undo it`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val alice = ContactSummary(id = 1, fn = "Alice", isFavorite = false)
        val slow = CompletableDeferred<Result<ContactsPage>>()
        var calls = 0
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } coAnswers { if (calls++ == 0) Result.success(page(alice)) else slow.await() }
        coEvery { contactRepository.favoriteContact(1) } returns Result.success(Unit)
        advanceUntilIdle()

        viewModel.loadContacts(keepItems = true)
        runCurrent()
        viewModel.toggleFavorite(alice)
        advanceUntilIdle()
        slow.complete(Result.success(page(alice)))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.contacts.single().isFavorite)
    }

    @Test
    fun `a next page requested before the star settled does not undo it`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val bob = ContactSummary(id = 2, fn = "Bob", isFavorite = false)
        val slow = CompletableDeferred<Result<ContactsPage>>()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns Result.success(page(ContactSummary(id = 1, fn = "Alice"), nextCursor = "c1"))
        coEvery {
            contactRepository.listContacts(
                cursor = "c1",
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } coAnswers { slow.await() }
        coEvery { contactRepository.favoriteContact(2) } returns Result.success(Unit)
        advanceUntilIdle()

        viewModel.loadNextPage()
        runCurrent()
        // Bob is starred from elsewhere in the UI (a search hit) while the page is in flight.
        viewModel.toggleFavorite(bob)
        advanceUntilIdle()
        slow.complete(Result.success(page(bob)))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.contacts.single { it.id == 2 }.isFavorite)
    }

    @Test
    fun `a reload started after the star settled takes the server value`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val alice = ContactSummary(id = 1, fn = "Alice", isFavorite = false)
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns Result.success(page(alice))
        coEvery { contactRepository.favoriteContact(1) } returns Result.success(Unit)
        advanceUntilIdle()
        viewModel.toggleFavorite(alice)
        advanceUntilIdle()

        // Un-starred on another client since.
        viewModel.loadContacts()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.contacts.single().isFavorite)
    }

    @Test
    fun `a failed star is not re-applied to a reload that overlapped it`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val alice = ContactSummary(id = 1, fn = "Alice", isFavorite = false)
        val slow = CompletableDeferred<Result<ContactsPage>>()
        var calls = 0
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } coAnswers { if (calls++ == 0) Result.success(page(alice)) else slow.await() }
        coEvery { contactRepository.favoriteContact(1) } returns Result.failure(
            ApiError.Server(500, "boom")
        )
        advanceUntilIdle()

        viewModel.loadContacts(keepItems = true)
        runCurrent()
        viewModel.toggleFavorite(alice)
        advanceUntilIdle()
        slow.complete(Result.success(page(alice)))
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.contacts.single().isFavorite)
    }

    @Test
    fun `a stale favorites page does not bring back a row that was just unfavorited`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val alice = ContactSummary(id = 1, fn = "Alice", isFavorite = true)
        val slow = CompletableDeferred<Result<ContactsPage>>()
        var calls = 0
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                favorites = true,
                sort = "name",
                order = "asc"
            )
        } coAnswers { if (calls++ == 0) Result.success(page(alice)) else slow.await() }
        coEvery { contactRepository.unfavoriteContact(1) } returns Result.success(Unit)
        viewModel.onIncludeFavoritesChange(true)
        advanceUntilIdle()

        viewModel.loadContacts(keepItems = true)
        runCurrent()
        viewModel.toggleFavorite(alice)
        advanceUntilIdle()
        slow.complete(Result.success(page(alice)))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.contacts.isEmpty())
    }

    // --- M23: selection is cleared when the visible set changes (test case 3) ---

    @Test
    fun `changing the circle filter clears the selection`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(
                page(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice"),
                    ContactSummary(id = 2, uid = "u2", fn = "Bob")
                )
            )
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                circle = "Friends",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 3, uid = "u3", fn = "Carol")))

        advanceUntilIdle()
        viewModel.toggleSelection(1)
        assertEquals(setOf(1), viewModel.uiState.value.selected)

        viewModel.onCircleFilterChange("Friends")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.selected.isEmpty())
    }

    @Test
    fun `changing the archived toggle clears the selection`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, uid = "u1", fn = "Alice")))
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                includeArchived = true,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page())

        advanceUntilIdle()
        viewModel.toggleSelection(1)
        assertEquals(setOf(1), viewModel.uiState.value.selected)

        viewModel.onIncludeArchivedChange(true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.selected.isEmpty())
    }

    @Test
    fun `changing the search query clears the selection`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, uid = "u1", fn = "Alice")))
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "ali",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page())

        advanceUntilIdle()
        viewModel.toggleSelection(1)
        assertEquals(setOf(1), viewModel.uiState.value.selected)

        viewModel.onSearchQueryChange("ali")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.selected.isEmpty())
    }

    // --- Issue #3258: count-bearing quick filters (web #3255) -----------------

    @Test
    fun `counts are loaded for the current list scope`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns Result.success(page(ContactSummary(id = 1, fn = "Alice")))
        val counts = ContactCounts(all = 12, favorites = 3, hasContactInfo = 5)
        coEvery {
            contactRepository.getContactCounts(
                search = null,
                circle = null,
                includeArchived = null,
                archived = null
            )
        } returns Result.success(counts)

        advanceUntilIdle()

        assertEquals(counts, viewModel.uiState.value.counts)
    }

    @Test
    fun `an offline counts failure hides the numbers`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
            )
        } returns Result.success(page(ContactSummary(id = 1, fn = "Alice")))
        coEvery { contactRepository.getContactCounts(any(), any(), any(), any()) } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))

        advanceUntilIdle()

        assertNull(viewModel.uiState.value.counts)
    }

    @Test
    fun `counts refetch when search circle or archived changes and forward that scope`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val (viewModel, contactRepository) = newViewModel()
            coEvery {
                contactRepository.listContacts(
                    any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
                )
            } returns Result.success(page(ContactSummary(id = 1, fn = "Alice")))
            coEvery { contactRepository.getContactCounts(any(), any(), any(), any()) } returns
                Result.success(ContactCounts())

            advanceUntilIdle()

            viewModel.onCircleFilterChange("Friends")
            advanceUntilIdle()
            coVerify(exactly = 1) {
                contactRepository.getContactCounts(
                    search = null,
                    circle = "Friends",
                    includeArchived = null,
                    archived = null
                )
            }

            viewModel.onIncludeArchivedChange(true)
            advanceUntilIdle()
            coVerify(exactly = 1) {
                contactRepository.getContactCounts(
                    search = null,
                    circle = "Friends",
                    includeArchived = true,
                    archived = null
                )
            }

            viewModel.onSearchQueryChange("ann")
            advanceUntilIdle()
            coVerify(exactly = 1) {
                contactRepository.getContactCounts(
                    search = "ann",
                    circle = "Friends",
                    includeArchived = true,
                    archived = null
                )
            }
        }

    @Test
    fun `a stale counts response cannot overwrite a newer scope`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns Result.success(page(ContactSummary(id = 1, fn = "Alice")))
        val stale = CompletableDeferred<Result<ContactCounts>>()
        val current = CompletableDeferred<Result<ContactCounts>>()
        var calls = 0
        coEvery { contactRepository.getContactCounts(any(), any(), any(), any()) } coAnswers {
            if (calls++ == 0) stale.await() else current.await()
        }

        runCurrent()
        viewModel.onCircleFilterChange("Friends")
        runCurrent()
        current.complete(Result.success(ContactCounts(all = 2)))
        advanceUntilIdle()

        stale.complete(Result.success(ContactCounts(all = 99)))
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.counts?.all)
    }

    @Test
    fun `the has-contact-info filter is forwarded and forwarded to counts`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns Result.success(page(ContactSummary(id = 1, fn = "Alice")))
        coEvery { contactRepository.getContactCounts(any(), any(), any(), any()) } returns
            Result.success(ContactCounts())

        advanceUntilIdle()
        viewModel.onHasContactInfoChange(true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.hasContactInfo)
        coVerify(exactly = 1) {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                circle = null,
                circleLegacy = null,
                includeArchived = null,
                favorites = null,
                hasContactInfo = true,
                sort = "name",
                order = "asc"
            )
        }
    }

    // --- M23: inline bulk selection --------------------------------------------

    @Test
    fun `select all selects every loaded contact`() = runTest(mainDispatcherRule.testDispatcher) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(
                page(ContactSummary(id = 1, fn = "Alice"), ContactSummary(id = 2, fn = "Bob"))
            )

        advanceUntilIdle()
        viewModel.toggleSelectAll()

        assertEquals(setOf(1, 2), viewModel.uiState.value.selected)
    }

    @Test
    fun `select all toggles off when every loaded contact is selected`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(
                page(ContactSummary(id = 1, fn = "Alice"), ContactSummary(id = 2, fn = "Bob"))
            )

        advanceUntilIdle()
        viewModel.toggleSelectAll()
        viewModel.toggleSelectAll()

        assertTrue(viewModel.uiState.value.selected.isEmpty())
    }

    @Test
    fun `select all preserves out-of-page selections while adding the loaded page`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(
                page(ContactSummary(id = 1, fn = "Alice"), ContactSummary(id = 2, fn = "Bob"))
            )

        advanceUntilIdle()
        // A selection can outlive the rows that carried it (web keys by uid precisely
        // because of this) — select an id not on the loaded page, then select-all must ADD
        // the page to the existing selection, never replace it.
        viewModel.toggleSelection(99)
        viewModel.toggleSelectAll()

        assertEquals(setOf(99, 1, 2), viewModel.uiState.value.selected)
    }

    @Test
    fun `a bulk action runs with the selected uids and clears the selection on success`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val bulkRepository = mockk<BulkOperationRepository>()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(
                page(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice"),
                    ContactSummary(id = 2, uid = "u2", fn = "Bob")
                )
            )
        coEvery {
            bulkRepository.run(
                match { it.action == "archive" && it.vcardUids.toSet() == setOf("u1", "u2") }
            )
        } returns Result.success(
            BulkOperationResult(action = "archive", total = 2, succeeded = 2, failed = 0)
        )

        // Recreate with the stubbed bulk repo so runBulkAction verifies against it.
        // (The helper's bulk repo is anonymous, so this test wires its own.)
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.search(any(), any(), any()) } returns Result.success(SearchResult())
        val circleRepository = mockk<CircleRepository>()
        coEvery { circleRepository.list() } returns Result.success(emptyList())
        val tagRepository = mockk<TagRepository>()
        coEvery { tagRepository.list() } returns Result.success(emptyList())
        val authRepository = mockk<AuthRepository>()
        every { authRepository.observeSession() } returns flowOf(SessionState())
        val appSettingsRepository = mockk<AppSettingsRepository>()
        every { appSettingsRepository.contactSortPreference() } returns flowOf(
            AppSettingsRepository.CONTACT_SORT_NAME
        )
        val vm = ContactListViewModel(
            contactRepository,
            apiClient,
            circleRepository,
            bulkRepository,
            tagRepository,
            authRepository,
            appSettingsRepository
        )

        advanceUntilIdle()
        vm.toggleSelection(1)
        vm.toggleSelection(2)
        vm.runBulkAction("archive")
        advanceUntilIdle()

        assertEquals(2, vm.uiState.value.bulkResult?.succeeded)
        assertTrue(vm.uiState.value.selected.isEmpty())
    }

    @Test
    fun `a failed bulk action leaves the selection untouched and surfaces the error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val bulkRepository = mockk<BulkOperationRepository>()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, uid = "u1", fn = "Alice")))
        coEvery {
            bulkRepository.run(match { it.action == "archive" })
        } returns Result.failure(ApiError.Client(400, "boom"))
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.search(any(), any(), any()) } returns Result.success(SearchResult())
        val circleRepository = mockk<CircleRepository>()
        coEvery { circleRepository.list() } returns Result.success(emptyList())
        val tagRepository = mockk<TagRepository>()
        coEvery { tagRepository.list() } returns Result.success(emptyList())
        val authRepository = mockk<AuthRepository>()
        every { authRepository.observeSession() } returns flowOf(SessionState())
        val appSettingsRepository = mockk<AppSettingsRepository>()
        every { appSettingsRepository.contactSortPreference() } returns flowOf(
            AppSettingsRepository.CONTACT_SORT_NAME
        )
        val vm = ContactListViewModel(
            contactRepository,
            apiClient,
            circleRepository,
            bulkRepository,
            tagRepository,
            authRepository,
            appSettingsRepository
        )

        advanceUntilIdle()
        vm.toggleSelection(1)
        vm.runBulkAction("archive")
        advanceUntilIdle()

        assertEquals(setOf(1), vm.uiState.value.selected)
        assertEquals("boom", vm.uiState.value.error?.message)
    }

    // --- Issue #2140: bulk field edit ----------------------------------------

    @Test
    fun `bulk field edit sends only filled and cleared fields and omits the rest`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val bulkRepository = mockk<BulkOperationRepository>()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns Result.success(page(ContactSummary(id = 1, uid = "u1", fn = "Alice")))
        val sent = slot<BulkContactOperationInput>()
        coEvery { bulkRepository.run(capture(sent)) } returns Result.success(
            BulkOperationResult(action = "update_fields", total = 1, succeeded = 1, failed = 0)
        )
        val vm = rebuildWithBulk(contactRepository, bulkRepository)

        advanceUntilIdle()
        vm.toggleSelection(1)
        vm.runBulkFieldEdit(
            values = mapOf("organization" to "  Acme  ", "department" to "   ", "role" to "x"),
            clear = setOf("job_title", "role")
        )
        advanceUntilIdle()

        assertEquals(BulkActions.UPDATE_FIELDS, sent.captured.action)
        assertEquals(mapOf("organization" to "Acme"), sent.captured.set)
        assertEquals(listOf("job_title", "role"), sent.captured.clear)
        assertEquals(null, sent.captured.customSet)
        assertEquals(null, sent.captured.customClear)
        assertEquals(1, vm.uiState.value.bulkResult?.succeeded)
    }

    @Test
    fun `bulk field edit with nothing filled or cleared sends nothing`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository) = newViewModel()
        val bulkRepository = mockk<BulkOperationRepository>()
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns Result.success(page(ContactSummary(id = 1, uid = "u1", fn = "Alice")))
        val vm = rebuildWithBulk(contactRepository, bulkRepository)

        advanceUntilIdle()
        vm.toggleSelection(1)
        vm.runBulkFieldEdit(values = mapOf("organization" to " "), clear = emptySet())
        advanceUntilIdle()

        coVerify(exactly = 0) { bulkRepository.run(any()) }
    }

    private fun rebuildWithBulk(
        contactRepository: ContactRepository,
        bulkRepository: BulkOperationRepository
    ): ContactListViewModel {
        coEvery { contactRepository.getContactCounts(any(), any(), any(), any()) } returns
            Result.success(ContactCounts())
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.search(any(), any(), any()) } returns Result.success(SearchResult())
        val circleRepository = mockk<CircleRepository>()
        coEvery { circleRepository.list() } returns Result.success(emptyList())
        val tagRepository = mockk<TagRepository>()
        coEvery { tagRepository.list() } returns Result.success(emptyList())
        val authRepository = mockk<AuthRepository>()
        every { authRepository.observeSession() } returns flowOf(SessionState())
        val appSettingsRepository = mockk<AppSettingsRepository>()
        every { appSettingsRepository.contactSortPreference() } returns flowOf(
            AppSettingsRepository.CONTACT_SORT_NAME
        )
        return ContactListViewModel(
            contactRepository,
            apiClient,
            circleRepository,
            bulkRepository,
            tagRepository,
            authRepository,
            appSettingsRepository
        )
    }

    // ADR 0029 §4 / issue #1269: mycorrhizal://search?q=… arrives as a `search` nav arg.
    @Test
    fun `a search saved-state arg prefills the query and runs the scoped search`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (viewModel, contactRepository, apiClient) =
            newViewModel(
                savedState = SavedStateHandle(mapOf(ContactListViewModel.SEARCH_ARG to "ann"))
            )
        coEvery {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "ann",
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Ann")))

        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("ann", state.searchQuery)
        assertEquals(listOf("Ann"), state.contacts.map { it.fn })
        coVerify {
            contactRepository.listContacts(
                cursor = null,
                limit = 50,
                search = "ann",
                sort = "name",
                order = "asc"
            )
        }
        coVerify { apiClient.search(any(), any(), any()) }
        // It filters the list; it never opens a result or selects anything.
        assertTrue(state.selected.isEmpty())
    }

    @Test
    fun `an absent or blank search saved-state arg leaves the list unfiltered`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (blank, blankRepo, _) =
            newViewModel(
                savedState = SavedStateHandle(mapOf(ContactListViewModel.SEARCH_ARG to "  "))
            )
        coEvery {
            blankRepo.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        } returns
            Result.success(page(ContactSummary(id = 1, fn = "Alice")))
        advanceUntilIdle()
        assertEquals("", blank.uiState.value.searchQuery)
        coVerify {
            blankRepo.listContacts(
                cursor = null,
                limit = 50,
                search = null,
                sort = "name",
                order = "asc"
            )
        }
    }
}
