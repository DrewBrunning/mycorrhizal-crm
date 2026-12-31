package com.mycorrhizal.crm.feature.timeline

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.data.share.ShareDraftHolder
import com.mycorrhizal.crm.domain.repository.ContactNotesPage
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ContactsPage
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.model.network.Card
import com.mycorrhizal.crm.model.network.ContactFlat
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.Name
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteImage
import com.mycorrhizal.crm.model.network.NoteInput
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

class NotesViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val noteRepository = mockk<NoteRepository>()

    private fun viewModel(contactId: Int = 5): NotesViewModel = NotesViewModel(
        noteRepository,
        FakeUnsentRepository(),
        SavedStateHandle(mapOf("contactId" to contactId))
    )

    @Test
    fun `loads the contact's notes on init`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery {
            noteRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(
                notes = listOf(
                    Note(id = 3, content = "Loves climbing"),
                    Note(id = 4, content = "Met at conference")
                ),
                nextCursor = null
            )
        )

        val vm = viewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertEquals(2, state.notes.size)
        // No dates here: the id tie-break (newest first) orders them (#2616).
        assertEquals("Met at conference", state.notes[0].content)
        assertNull(state.error)
    }

    // Issue #2616: the server pages by updated_at; the list shows the note's own date, newest
    // first, id breaking ties.
    @Test
    fun `notes are listed by note date newest first with id breaking ties`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery {
                noteRepository.listForContact(5, null, null, null, null, null)
            } returns Result.success(
                ContactNotesPage(
                    notes = listOf(
                        Note(id = 1, date = "2026-11-05T00:00:00Z"),
                        Note(id = 2, date = "2026-11-08T00:00:00Z"),
                        Note(id = 3, date = "2026-10-24T00:00:00Z"),
                        Note(id = 4, date = "2026-11-12T00:00:00Z"),
                        Note(id = 5, date = "2026-11-05T00:00:00Z")
                    ),
                    nextCursor = null
                )
            )

            val vm = viewModel()
            advanceUntilIdle()

            assertEquals(listOf(4, 2, 5, 1, 3), vm.uiState.value.notes.map { it.id })
        }

    @Test
    fun `missing contact id sets an error`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = viewModel(contactId = 0)
        advanceUntilIdle()

        assertEquals(R.string.note_error_missing_id, vm.uiState.value.errorRes)
    }

    @Test
    fun `failure surfaces the display message`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery {
            noteRepository.listForContact(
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
        assertTrue(vm.uiState.value.notes.isEmpty())
    }

    @Test
    fun `search change debounces and reloads with the query`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            noteRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(
                notes = listOf(Note(id = 3, content = "Loves climbing")),
                nextCursor = null
            )
        )
        coEvery {
            noteRepository.listForContact(
                5,
                null,
                null,
                "climb",
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(
                notes = listOf(Note(id = 3, content = "Loves climbing")),
                nextCursor = null
            )
        )

        val vm = viewModel()
        advanceUntilIdle()
        vm.onSearchChange("climb")
        advanceUntilIdle()

        assertEquals("climb", vm.uiState.value.searchQuery)
        coVerify { noteRepository.listForContact(5, null, null, "climb", null, null) }
    }

    @Test
    fun `date filters reload with the bounds`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery {
            noteRepository.listForContact(
                any(),
                any(),
                any(),
                any(),
                any(),
                any()
            )
        } returns Result.success(
            ContactNotesPage(notes = emptyList(), nextCursor = null)
        )

        val vm = viewModel()
        advanceUntilIdle()
        vm.onFromDateChange("2026-08-01")
        vm.onToDateChange("2026-08-10")
        advanceUntilIdle()

        coVerify { noteRepository.listForContact(5, null, null, null, "2026-08-01", "2026-08-10") }
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `load more appends the next page without duplicating`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            noteRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(
                notes = listOf(Note(id = 3, content = "One"), Note(id = 4, content = "Two")),
                nextCursor = "cursor-1"
            )
        )
        coEvery {
            noteRepository.listForContact(
                5,
                "cursor-1",
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(notes = listOf(Note(id = 5, content = "Three")), nextCursor = null)
        )

        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.notes.size)

        vm.loadMore()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(3, state.notes.size)
        // No dates: the id tie-break (newest first) orders the pages together (#2616).
        assertEquals(listOf(5, 4, 3), state.notes.map { it.id })
        assertNull(state.nextCursor)
        assertFalse(state.isLoadingMore)
    }

    @Test
    fun `a superseding load cancels the in-flight request so stale results never win`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val staleGate = CompletableDeferred<Unit>()
        coEvery {
            noteRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(notes = listOf(Note(id = 1, content = "all")), nextCursor = null)
        )
        coEvery { noteRepository.listForContact(5, null, null, "a", null, null) } coAnswers {
            staleGate.await()
            Result.success(
                ContactNotesPage(notes = listOf(Note(id = 1, content = "stale")), nextCursor = null)
            )
        }
        coEvery {
            noteRepository.listForContact(
                5,
                null,
                null,
                "ab",
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(notes = listOf(Note(id = 2, content = "fresh")), nextCursor = null)
        )

        val vm = viewModel()
        advanceUntilIdle() // initial load
        vm.onSearchChange("a")
        advanceUntilIdle() // debounce fires → load("a") starts and suspends on the gate
        vm.onSearchChange("ab")
        advanceUntilIdle() // debounce fires → load("ab") supersedes
        staleGate.complete(Unit) // the stale request would land here if it weren't cancelled
        advanceUntilIdle()

        // The stale "a" result must NOT overwrite the fresh "ab" result.
        assertEquals(listOf(2), vm.uiState.value.notes.map { it.id })
        assertEquals("fresh", vm.uiState.value.notes.single().content)
    }

    @Test
    fun `load more is ignored while the list is reloading`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val reloadGate = CompletableDeferred<Unit>()
        coEvery {
            noteRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(
                notes = listOf(Note(id = 1, content = "One")),
                nextCursor = "cursor-1"
            )
        )
        coEvery { noteRepository.listForContact(5, null, null, "x", null, null) } coAnswers {
            reloadGate.await()
            Result.success(ContactNotesPage(notes = emptyList(), nextCursor = null))
        }

        val vm = viewModel()
        advanceUntilIdle()
        vm.onSearchChange("x")
        advanceUntilIdle() // reload in flight, gated
        assertTrue(vm.uiState.value.isLoading)

        vm.loadMore() // must be a no-op while isLoading

        coVerify(
            exactly = 0
        ) { noteRepository.listForContact(5, "cursor-1", null, "x", null, null) }
        reloadGate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `delete removes the item on success`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery {
            noteRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(
                notes = listOf(Note(id = 3, content = "One"), Note(id = 4, content = "Two")),
                nextCursor = null
            )
        )
        coEvery { noteRepository.delete(3, any()) } returns Result.success(Unit)

        val vm = viewModel()
        advanceUntilIdle()
        vm.delete(3)
        advanceUntilIdle()

        assertEquals(listOf(4), vm.uiState.value.notes.map { it.id })
        assertNull(vm.uiState.value.deletingId)
    }

    @Test
    fun `delete failure keeps the item`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery {
            noteRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(notes = listOf(Note(id = 3, content = "One")), nextCursor = null)
        )
        coEvery {
            noteRepository.delete(
                3,
                any()
            )
        } returns Result.failure(ApiError.Client(500, "boom"))

        val vm = viewModel()
        advanceUntilIdle()
        vm.delete(3)
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.notes.size)
        assertEquals("boom", vm.uiState.value.error?.message)
        assertNull(vm.uiState.value.deletingId)
    }

    @Test
    fun `loads each note's images after the page lands`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            noteRepository.listForContact(
                5,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(
                notes = listOf(Note(id = 3, content = "Loves climbing")),
                nextCursor = null
            )
        )
        coEvery { noteRepository.listImages(3) } returns Result.success(
            listOf(NoteImage(id = 9, noteId = 3, thumbnailUrl = "/thumb"))
        )

        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(listOf(9), vm.uiState.value.imagesByNote[3]?.map { it.id })
    }

    @Test
    fun `cached contact notes set the saved-data banner and last synced time`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            noteRepository.listForContact(5, null, null, null, null, null)
        } returns Result.success(
            ContactNotesPage(
                notes = listOf(Note(id = 3, content = "Saved", contactId = 5)),
                nextCursor = null,
                servedFromCache = true,
                lastSyncedAt = "2026-12-18T12:00:00Z"
            )
        )

        val vm = viewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.showingSavedData)
        assertEquals("2026-12-18T12:00:00Z", state.lastSyncedAt)
    }

    // Issue #4422: note image bytes are never cached (ADR 0048), so saved notes must not each
    // fire an image request that can only fail and be retried.
    @Test
    fun `saved notes never request their images`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery {
            noteRepository.listForContact(5, null, null, null, null, null)
        } returns Result.success(
            ContactNotesPage(
                notes = (1..20).map { Note(id = it, content = "Saved $it", servedFromCache = true) },
                nextCursor = null,
                servedFromCache = true
            )
        )
        coEvery { noteRepository.listImages(any()) } returns Result.success(emptyList())

        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(20, vm.uiState.value.notes.size)
        assertFalse(vm.uiState.value.isLoading)
        coVerify(exactly = 0) { noteRepository.listImages(any()) }
    }

    @Test
    fun `only the live notes of a mixed page request their images`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            noteRepository.listForContact(5, null, null, null, null, null)
        } returns Result.success(
            ContactNotesPage(
                notes = listOf(
                    Note(id = 3, content = "Saved", servedFromCache = true),
                    Note(id = 4, content = "Live")
                ),
                nextCursor = null
            )
        )
        coEvery { noteRepository.listImages(any()) } answers {
            Result.success(listOf(NoteImage(id = 9, noteId = firstArg())))
        }

        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(setOf(4), vm.uiState.value.imagesByNote.keys)
        coVerify(exactly = 0) { noteRepository.listImages(3) }
        coVerify(exactly = 1) { noteRepository.listImages(4) }
    }

    @Test
    fun `a live reload after saved notes requests their images`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            noteRepository.listForContact(5, null, null, null, null, null)
        } returnsMany listOf(
            Result.success(
                ContactNotesPage(
                    notes = listOf(Note(id = 3, content = "Saved", servedFromCache = true)),
                    nextCursor = null,
                    servedFromCache = true
                )
            ),
            Result.success(
                ContactNotesPage(
                    notes = listOf(Note(id = 3, content = "Live")),
                    nextCursor = null
                )
            )
        )
        coEvery { noteRepository.listImages(3) } returns
            Result.success(listOf(NoteImage(id = 9, noteId = 3)))

        val vm = viewModel()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.showingSavedData)
        assertTrue(vm.uiState.value.imagesByNote.isEmpty())

        vm.load()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.showingSavedData)
        assertEquals(listOf(9), vm.uiState.value.imagesByNote[3]?.map { it.id })
        coVerify(exactly = 1) { noteRepository.listImages(3) }
    }

    @Test
    fun `a live contact notes load clears the saved-data banner`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            noteRepository.listForContact(5, null, null, null, null, null)
        } returns Result.success(
            ContactNotesPage(notes = listOf(Note(id = 3, content = "Live")), nextCursor = null)
        )

        val vm = viewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.showingSavedData)
        assertNull(vm.uiState.value.lastSyncedAt)
    }

    @Test
    fun `a filter change during load more clears the loading-more flag`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val gate = CompletableDeferred<Unit>()
        coEvery { noteRepository.listForContact(5, null, null, null, null, null) } returns
            Result.success(ContactNotesPage(notes = listOf(Note(id = 1)), nextCursor = "cursor-1"))
        coEvery { noteRepository.listForContact(5, "cursor-1", null, null, null, null) } coAnswers {
            gate.await()
            Result.success(ContactNotesPage(notes = emptyList(), nextCursor = null))
        }
        coEvery { noteRepository.listForContact(5, null, null, "a", null, null) } returns
            Result.success(
                ContactNotesPage(notes = listOf(Note(id = 2)), nextCursor = "cursor-2")
            )
        coEvery { noteRepository.listForContact(5, "cursor-2", null, "a", null, null) } returns
            Result.success(ContactNotesPage(notes = listOf(Note(id = 3)), nextCursor = null))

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
        coVerify { noteRepository.listForContact(5, "cursor-2", null, "a", null, null) }
        assertFalse(vm.uiState.value.isLoadingMore)
        assertTrue(vm.uiState.value.notes.any { it.id == 3 })
    }

    @Test
    fun `a failed filter reload after a cancelled page still allows load more`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val gate = CompletableDeferred<Unit>()
        coEvery { noteRepository.listForContact(5, null, null, null, null, null) } returns
            Result.success(ContactNotesPage(notes = listOf(Note(id = 1)), nextCursor = "cursor-1"))
        coEvery { noteRepository.listForContact(5, "cursor-1", null, null, null, null) } coAnswers {
            gate.await()
            Result.success(ContactNotesPage(notes = emptyList(), nextCursor = null))
        }
        coEvery { noteRepository.listForContact(5, null, null, "a", null, null) } returns
            Result.failure(
                ApiError.Client(500, "boom")
            )
        coEvery { noteRepository.listForContact(5, "cursor-1", null, "a", null, null) } returns
            Result.success(ContactNotesPage(notes = listOf(Note(id = 3)), nextCursor = null))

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
        coVerify { noteRepository.listForContact(5, "cursor-1", null, "a", null, null) }
        assertFalse(vm.uiState.value.isLoadingMore)
        assertTrue(vm.uiState.value.notes.any { it.id == 3 })
    }
}

class NoteFormViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val noteRepository = mockk<NoteRepository>()
    private val contactRepository = mockk<ContactRepository>()

    @Before
    fun setUp() {
        // Create mode resolves the route contact's name (best-effort); the
        // failure fallback is enough for tests that don't assert the label.
        coEvery {
            contactRepository.getContact(
                any()
            )
        } returns Result.failure(RuntimeException("offline"))
    }

    private val shareDrafts = ShareDraftHolder()

    private fun createViewModel(
        contactId: Int = 5,
        noteId: Int? = null,
        prefill: String? = null
    ): NoteFormViewModel {
        val handle = SavedStateHandle(
            mapOf<String, Any?>(
                "contactId" to contactId
            ).toMutableMap().apply {
                if (noteId != null) put("noteId", noteId)
                if (prefill != null) put("prefill", prefill)
            }
        )
        return NoteFormViewModel(
            noteRepository,
            contactRepository,
            shareDrafts,
            FakeUnsentRepository(notes = noteRepository),
            FakeRecoveryRepository(),
            handle
        )
    }

    @Test
    fun `prefill key sets the content once and consumes the draft`() {
        val key = shareDrafts.put("shared snippet")
        val vm = createViewModel(prefill = key)
        assertEquals("shared snippet", vm.uiState.value.content)
        // Single use: the draft is gone, so a replay of the same key prefills nothing.
        assertEquals("", createViewModel(prefill = key).uiState.value.content)
    }

    @Test
    fun `prefill does not save anything by itself`() {
        createViewModel(prefill = shareDrafts.put("shared snippet"))
        coVerify(exactly = 0) { noteRepository.create(any(), any(), any()) }
        coVerify(exactly = 0) { noteRepository.createUnassigned(any(), any()) }
    }

    @Test
    fun `unknown prefill key leaves the content empty`() {
        assertEquals("", createViewModel(prefill = "nope").uiState.value.content)
    }

    @Test
    fun `edit mode ignores a prefill key and leaves the draft held`() {
        coEvery { noteRepository.get(9) } returns Result.failure(RuntimeException("offline"))
        val key = shareDrafts.put("shared snippet")
        val vm = createViewModel(noteId = 9, prefill = key)
        assertEquals("", vm.uiState.value.content)
        assertEquals("shared snippet", shareDrafts.take(key))
    }

    @Test
    fun `create mode starts empty`() {
        val vm = createViewModel()
        val state = vm.uiState.value
        assertFalse(state.isEdit)
        assertEquals(5, state.contactId)
        assertNull(state.noteId)
        // M19: the route contact is the default assignment.
        assertEquals(5, state.targetContactId)
    }

    @Test
    fun `save without content is blocked`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = createViewModel()
        vm.onDateChange("2026-08-10T14:00:00Z")
        vm.save()
        advanceUntilIdle()

        assertEquals(R.string.note_error_content, vm.uiState.value.errorRes)
        coVerify(exactly = 0) { noteRepository.create(any(), any(), any()) }
    }

    @Test
    fun `save without a date is blocked`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = createViewModel()
        vm.onContentChange("Loves climbing")
        vm.save()
        advanceUntilIdle()

        assertEquals(R.string.note_error_date_required, vm.uiState.value.errorRes)
        coVerify(exactly = 0) { noteRepository.create(any(), any(), any()) }
    }

    @Test
    fun `save in create mode calls create with the target contact id`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            noteRepository.create(
                5,
                any(),
                any()
            )
        } returns Result.success(Note(id = 3, content = "Loves climbing"))

        val vm = createViewModel()
        vm.onContentChange("Loves climbing")
        vm.onDateChange("2026-08-10T14:00:00Z")
        vm.save()
        advanceUntilIdle()

        coVerify {
            noteRepository.create(
                5,
                match<NoteInput> { input ->
                    input.content == "Loves climbing" &&
                        input.date == "2026-08-10T14:00:00Z" &&
                        input.contactId == 5
                },
                any()
            )
        }
        assertEquals(NoteFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `save in edit mode hydrates and calls update`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(id = 3, content = "Loves climbing", date = "2026-08-10T14:00:00Z")
        )
        coEvery {
            noteRepository.update(
                3,
                any(),
                any()
            )
        } returns Result.success(Note(id = 3, content = "Loves climbing"))

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()

        assertEquals("Loves climbing", vm.uiState.value.content)

        vm.onContentChange("Loves rock climbing")
        vm.save()
        advanceUntilIdle()

        coVerify {
            noteRepository.update(
                3,
                match<NoteInput> { input -> input.content == "Loves rock climbing" },
                any()
            )
        }
        assertEquals(NoteFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `edit mode keeps the loaded note's uuid so it can be shared`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(id = 3, content = "Loves climbing", date = "2026-08-10T14:00:00Z", uuid = "n-uuid")
        )

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()

        assertEquals("n-uuid", vm.uiState.value.uuid)
        assertFalse("loading the uuid must not dirty the form", vm.uiState.value.isDirty)
    }

    @Test
    fun `create mode has no uuid to share`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()
        assertNull(vm.uiState.value.uuid)
    }

    @Test
    fun `a date-only value is sent as the UTC-midnight calendar day`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            noteRepository.create(
                5,
                any(),
                any()
            )
        } returns Result.success(Note(id = 3, content = "Loves climbing"))

        val vm = createViewModel()
        vm.onContentChange("Loves climbing")
        vm.onDateChange("2026-08-10")
        vm.save()
        advanceUntilIdle()

        coVerify {
            noteRepository.create(5, match { it.date == "2026-08-10T00:00:00Z" }, any())
        }
    }

    @Test
    fun `failed save surfaces the error and stays`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { noteRepository.create(any(), any(), any()) } returns Result.failure(
            ApiError.Client(409, "duplicate")
        )

        val vm = createViewModel()
        vm.onContentChange("Loves climbing")
        vm.onDateChange("2026-08-10T14:00:00Z")
        vm.save()
        advanceUntilIdle()

        assertEquals("duplicate", vm.uiState.value.error?.message)
        assertFalse(vm.uiState.value.isSaving)
        assertNull(vm.events.value)
    }

    // M19: contact reassignment.
    @Test
    fun `selecting a contact reassigns the note and save targets it`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            noteRepository.create(
                9,
                any(),
                any()
            )
        } returns Result.success(Note(id = 3, content = "Loves climbing"))

        val vm = createViewModel()
        vm.selectContact(ContactSummary(id = 9, firstname = "Dana", lastname = "Lee"))
        assertEquals(9, vm.uiState.value.targetContactId)
        assertEquals("Dana Lee", vm.uiState.value.targetContactName)

        vm.onContentChange("Loves climbing")
        vm.onDateChange("2026-08-10T14:00:00Z")
        vm.save()
        advanceUntilIdle()

        coVerify {
            noteRepository.create(
                9,
                match<NoteInput> { input -> input.contactId == 9 },
                any()
            )
        }
    }

    @Test
    fun `clearing the contact creates an unassigned note`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            noteRepository.createUnassigned(
                any(),
                any()
            )
        } returns Result.success(Note(id = 3, content = "Loves climbing"))

        val vm = createViewModel()
        vm.clearContact()
        assertNull(vm.uiState.value.targetContactId)

        vm.onContentChange("Loves climbing")
        vm.onDateChange("2026-08-10T14:00:00Z")
        vm.save()
        advanceUntilIdle()

        coVerify {
            noteRepository.createUnassigned(
                match<NoteInput> { input -> input.contactId == null },
                any()
            )
        }
        assertEquals(NoteFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `edit hydrates the loaded note's contact for reassignment`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(
                id = 3,
                content = "Loves climbing",
                date = "2026-08-10T14:00:00Z",
                contactId = 9
            )
        )
        coEvery { contactRepository.getContact(9) } returns Result.success(
            ContactRecordResponse(id = 9, card = Card(name = Name(full = "Dana Lee")))
        )

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()

        assertEquals(9, vm.uiState.value.targetContactId)
        assertEquals("Dana Lee", vm.uiState.value.targetContactName)
    }

    // Regression: the note API never populates the nested `contact` (GetNote
    // has no Preload — it serializes a zero-valued struct), so reading the
    // assigned contact's name off the note gives "#0". The name must come from
    // the repository instead; the flat contact_id is the only reliable field.
    @Test
    fun `edit contact name is resolved via the repository, never the empty nested contact`() =
        runTest(
            mainDispatcherRule.testDispatcher
        ) {
            coEvery { noteRepository.get(3) } returns Result.success(
                Note(
                    id = 3,
                    content = "Loves climbing",
                    date = "2026-08-10T14:00:00Z",
                    contactId = 9,
                    // The real API sends a zero-valued contact here (id 0, blank names).
                    contact = ContactFlat(id = 0, firstname = null, lastname = null)
                )
            )
            coEvery { contactRepository.getContact(9) } returns Result.success(
                ContactRecordResponse(id = 9, card = Card(name = Name(full = "Dana Lee")))
            )

            val vm = createViewModel(noteId = 3)
            advanceUntilIdle()

            assertEquals(9, vm.uiState.value.targetContactId)
            assertEquals("Dana Lee", vm.uiState.value.targetContactName)
        }

    @Test
    fun `edit clearing the contact sends a null contact_id to unfile the note`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(
                id = 3,
                content = "Loves climbing",
                date = "2026-08-10T14:00:00Z",
                contactId = 9,
                contact = ContactFlat(id = 9, firstname = "Dana", lastname = "Lee")
            )
        )
        coEvery {
            noteRepository.update(
                3,
                any(),
                any()
            )
        } returns Result.success(Note(id = 3, content = "Loves climbing"))

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()
        vm.clearContact()
        assertNull(vm.uiState.value.targetContactId)

        vm.save()
        advanceUntilIdle()

        coVerify {
            noteRepository.update(
                3,
                match<NoteInput> { input -> input.contactId == null },
                any()
            )
        }
        assertEquals(NoteFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `edit reassigning to another contact sends the new contact_id`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(
                id = 3,
                content = "Loves climbing",
                date = "2026-08-10T14:00:00Z",
                contactId = 9,
                contact = ContactFlat(id = 9, firstname = "Dana", lastname = "Lee")
            )
        )
        coEvery {
            noteRepository.update(
                3,
                any(),
                any()
            )
        } returns Result.success(Note(id = 3, content = "Loves climbing"))

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()
        vm.selectContact(ContactSummary(id = 12, firstname = "Bob", lastname = "Smith"))

        vm.save()
        advanceUntilIdle()

        coVerify {
            noteRepository.update(
                3,
                match<NoteInput> { input -> input.contactId == 12 },
                any()
            )
        }
    }

    @Test
    fun `contact search debounces and only the latest query reaches the repository`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            contactRepository.listContacts(
                search = "al",
                limit = 25
            )
        } returns Result.success(
            ContactsPage(
                contacts = listOf(ContactSummary(id = 9, firstname = "Dana", lastname = "Lee")),
                nextCursor = null,
                limit = 25,
                sync = null
            )
        )

        val vm = createViewModel()
        vm.searchContacts("a")
        vm.searchContacts("al") // supersedes the "a" search before its debounce fires
        advanceUntilIdle()

        coVerify(exactly = 1) { contactRepository.listContacts(search = "al", limit = 25) }
        coVerify(exactly = 0) { contactRepository.listContacts(search = "a", limit = 25) }
        assertEquals(1, vm.uiState.value.contactSearchResults.size)
    }

    @Test
    fun `edit mode loads the note's images`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(id = 3, content = "Loves climbing", date = "2026-08-10T14:00:00Z")
        )
        coEvery { noteRepository.listImages(3) } returns Result.success(
            listOf(NoteImage(id = 9, noteId = 3))
        )

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()

        assertEquals(listOf(9), vm.uiState.value.images.map { it.id })
    }

    @Test
    fun `create mode uploads queued images after the note is created`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.createUnassigned(any(), any()) } returns Result.success(
            Note(id = 12, content = "Loves climbing")
        )
        coEvery {
            noteRepository.uploadImage(12, "a.jpg", "image/jpeg", any())
        } returns Result.success(NoteImage(id = 1, noteId = 12))

        val vm = createViewModel(contactId = 0)
        vm.onContentChange("Loves climbing")
        vm.onDateChange("2026-08-10")
        vm.addImages(listOf(PendingNoteImage("a.jpg", "image/jpeg", byteArrayOf(1))))
        assertEquals(1, vm.uiState.value.pendingImages.size)

        vm.save()
        advanceUntilIdle()

        coVerify { noteRepository.uploadImage(12, "a.jpg", "image/jpeg", any()) }
        assertEquals(NoteFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `an image-only note is created empty with awaiting_images and its photos upload`() =
        runTest(
            mainDispatcherRule.testDispatcher
        ) {
            coEvery { noteRepository.createUnassigned(any(), any()) } returns
                Result.success(Note(id = 12, content = ""))
            coEvery {
                noteRepository.uploadImage(12, "a.jpg", "image/jpeg", any())
            } returns Result.success(NoteImage(id = 1, noteId = 12))

            val vm = createViewModel(contactId = 0)
            vm.onDateChange("2026-08-10")
            vm.addImages(listOf(PendingNoteImage("a.jpg", "image/jpeg", byteArrayOf(1))))
            vm.save()
            advanceUntilIdle()

            coVerify {
                noteRepository.createUnassigned(
                    match<NoteInput> { it.content == "" && it.awaitingImages == true },
                    any()
                )
            }
            coVerify { noteRepository.uploadImage(12, "a.jpg", "image/jpeg", any()) }
            assertEquals(NoteFormEvent.Saved, vm.events.value)
        }

    @Test
    fun `a note with text never sends awaiting_images`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.createUnassigned(any(), any()) } returns
            Result.success(Note(id = 12, content = "hi"))
        coEvery { noteRepository.uploadImage(any(), any(), any(), any()) } returns
            Result.success(NoteImage(id = 1, noteId = 12))

        val vm = createViewModel(contactId = 0)
        vm.onContentChange("hi")
        vm.onDateChange("2026-08-10")
        vm.addImages(listOf(PendingNoteImage("a.jpg", "image/jpeg", byteArrayOf(1))))
        vm.save()
        advanceUntilIdle()

        coVerify {
            noteRepository.createUnassigned(
                match<NoteInput> { it.awaitingImages == null },
                any()
            )
        }
    }

    // #2369 Android parity: the editable lightbox PATCHes an image's sensitivity.
    @Test
    fun `setting an image's sensitivity stores the server's row`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(id = 3, content = "Loves climbing", date = "2026-08-10T14:00:00Z")
        )
        coEvery { noteRepository.listImages(3) } returns Result.success(
            listOf(
                NoteImage(id = 9, noteId = 3, sensitivity = "normal"),
                NoteImage(id = 10, noteId = 3, sensitivity = "normal")
            )
        )
        coEvery { noteRepository.setImageSensitivity(3, 9, "private") } returns
            Result.success(NoteImage(id = 9, noteId = 3, sensitivity = "private"))

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()
        vm.setImageSensitivity(9, "private")
        advanceUntilIdle()

        assertEquals(
            listOf("private", "normal"),
            vm.uiState.value.images.map { it.sensitivity }
        )
        assertNull(vm.uiState.value.sensitivityFailedImageId)
        assertFalse(vm.uiState.value.imagesBusy)
    }

    @Test
    fun `a failed sensitivity change keeps the row and flags the image`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(id = 3, content = "Loves climbing", date = "2026-08-10T14:00:00Z")
        )
        coEvery { noteRepository.listImages(3) } returns Result.success(
            listOf(NoteImage(id = 9, noteId = 3, sensitivity = "normal"))
        )
        coEvery { noteRepository.setImageSensitivity(3, 9, "secret") } returns
            Result.failure(ApiError.Client(500, "boom"))

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()
        vm.setImageSensitivity(9, "secret")
        advanceUntilIdle()

        assertEquals("normal", vm.uiState.value.images.single().sensitivity)
        assertEquals(9, vm.uiState.value.sensitivityFailedImageId)
        assertFalse(vm.uiState.value.imagesBusy)
    }

    @Test
    fun `deleting an image removes it from the form`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(id = 3, content = "Loves climbing", date = "2026-08-10T14:00:00Z")
        )
        coEvery { noteRepository.listImages(3) } returns Result.success(
            listOf(NoteImage(id = 9, noteId = 3))
        )
        coEvery { noteRepository.deleteImage(3, 9) } returns Result.success(Unit)

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()
        vm.deleteImage(9)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.images.isEmpty())
    }

    @Test
    fun `edit mode uploads picked images immediately`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(id = 3, content = "Loves climbing", date = "2026-08-10T14:00:00Z")
        )
        coEvery { noteRepository.listImages(3) } returns Result.success(emptyList())
        coEvery { noteRepository.uploadImage(3, "a.jpg", "image/jpeg", any()) } returns
            Result.success(NoteImage(id = 9, noteId = 3))

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()
        vm.addImages(listOf(PendingNoteImage("a.jpg", "image/jpeg", byteArrayOf(1))))
        advanceUntilIdle()

        coVerify { noteRepository.uploadImage(3, "a.jpg", "image/jpeg", any()) }
        assertTrue(vm.uiState.value.pendingImages.isEmpty())
    }

    @Test
    fun `an image load failure surfaces the error and keeps the form usable`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(id = 3, content = "Loves climbing", date = "2026-08-10T14:00:00Z")
        )
        coEvery { noteRepository.listImages(3) } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.imagesLoading)
        assertTrue(vm.uiState.value.images.isEmpty())
        assertEquals("boom", vm.uiState.value.error?.message)
        assertEquals("Loves climbing", vm.uiState.value.content)
    }

    @Test
    fun `a delete image failure surfaces the error and keeps the row`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(
            Note(id = 3, content = "Loves climbing", date = "2026-08-10T14:00:00Z")
        )
        coEvery { noteRepository.listImages(3) } returns Result.success(
            listOf(NoteImage(id = 9, noteId = 3))
        )
        coEvery { noteRepository.deleteImage(3, 9) } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()
        vm.deleteImage(9)
        advanceUntilIdle()

        assertEquals("boom", vm.uiState.value.error?.message)
        assertEquals(1, vm.uiState.value.images.size)
    }

    private fun TestScope.filledCreateForm(vararg names: String): NoteFormViewModel {
        val vm = createViewModel(contactId = 0)
        vm.onContentChange("Text")
        vm.onDateChange("2026-01-01T00:00:00Z")
        vm.addImages(names.map { PendingNoteImage(it, "image/jpeg", byteArrayOf(1)) })
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `create with pending images does not report saved before uploads finish`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val gate = CompletableDeferred<Unit>()
        coEvery { noteRepository.createUnassigned(any(), any()) } returns Result.success(
            Note(id = 12, content = "Text")
        )
        coEvery { noteRepository.uploadImage(12, any(), any(), any()) } coAnswers {
            gate.await()
            Result.success(NoteImage(id = 1, noteId = 12))
        }

        val vm = filledCreateForm("a.jpg")
        vm.save()
        advanceUntilIdle()

        assertNull(vm.events.value)
        assertTrue(vm.uiState.value.isSaving)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(NoteFormEvent.Saved, vm.events.value)
        assertTrue(vm.uiState.value.pendingImages.isEmpty())
    }

    @Test
    fun `a failed pending image upload is surfaced and does not report saved`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.createUnassigned(any(), any()) } returns Result.success(
            Note(id = 12, content = "Text")
        )
        coEvery { noteRepository.uploadImage(12, any(), any(), any()) } returns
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
        coEvery { noteRepository.createUnassigned(any(), any()) } returns Result.success(
            Note(id = 12, content = "Text")
        )
        coEvery { noteRepository.uploadImage(12, any(), any(), any()) } returns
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
        coEvery { noteRepository.createUnassigned(any(), any()) } returns Result.success(
            Note(id = 12, content = "Text")
        )
        coEvery { noteRepository.uploadImage(12, "a.jpg", any(), any()) } returns
            Result.success(NoteImage(id = 1, noteId = 12))
        coEvery { noteRepository.uploadImage(12, "b.jpg", any(), any()) } returnsMany listOf(
            Result.failure(ApiError.Client(400, "bad image")),
            Result.success(NoteImage(id = 1, noteId = 12))
        )

        val vm = filledCreateForm("a.jpg", "b.jpg")
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("b.jpg"), vm.uiState.value.pendingImages.map { it.fileName })
        assertNull(vm.events.value)

        vm.save()
        advanceUntilIdle()

        coVerify(exactly = 1) { noteRepository.createUnassigned(any(), any()) }
        coVerify(exactly = 3) { noteRepository.uploadImage(12, any(), any(), any()) }
        assertEquals(NoteFormEvent.Saved, vm.events.value)
        assertTrue(vm.uiState.value.pendingImages.isEmpty())
    }

    @Test
    fun `one failing photo does not block the others and photos added mid-upload upload too`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val gate = CompletableDeferred<Unit>()
            coEvery { noteRepository.createUnassigned(any(), any()) } returns Result.success(
                Note(id = 12, content = "Text")
            )
            coEvery { noteRepository.uploadImage(12, "a.jpg", any(), any()) } coAnswers {
                gate.await()
                Result.failure(ApiError.Client(400, "bad image"))
            }
            coEvery { noteRepository.uploadImage(12, "b.jpg", any(), any()) } returns
                Result.success(NoteImage(id = 1, noteId = 12))
            coEvery { noteRepository.uploadImage(12, "c.jpg", any(), any()) } returns
                Result.success(NoteImage(id = 1, noteId = 12))

            val vm = filledCreateForm("a.jpg", "b.jpg")
            vm.save()
            advanceUntilIdle()
            vm.addImages(listOf(PendingNoteImage("c.jpg", "image/jpeg", byteArrayOf(1))))
            gate.complete(Unit)
            advanceUntilIdle()

            coVerify(exactly = 1) { noteRepository.uploadImage(12, "a.jpg", any(), any()) }
            coVerify(exactly = 1) { noteRepository.uploadImage(12, "c.jpg", any(), any()) }
            assertEquals(listOf("a.jpg"), vm.uiState.value.pendingImages.map { it.fileName })
            assertNull(vm.events.value)
        }

    @Test
    fun `an edit upload failing with a non-ApiError exception surfaces an error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { noteRepository.get(3) } returns Result.success(Note(id = 3, content = "Text"))
        coEvery { noteRepository.listImages(3) } returns Result.success(emptyList())
        coEvery { noteRepository.uploadImage(3, any(), any(), any()) } returns
            Result.failure(IllegalStateException("boom"))

        val vm = createViewModel(noteId = 3)
        advanceUntilIdle()
        vm.addImages(listOf(PendingNoteImage("a.jpg", "image/jpeg", byteArrayOf(1))))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error != null)
    }
}
