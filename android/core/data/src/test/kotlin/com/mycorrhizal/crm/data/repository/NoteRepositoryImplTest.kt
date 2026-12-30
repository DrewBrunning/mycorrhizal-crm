package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheScopes
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CacheSurfaces
import com.mycorrhizal.crm.data.local.CachedNote
import com.mycorrhizal.crm.domain.repository.NotesScope
import com.mycorrhizal.crm.model.network.ContactFlat
import com.mycorrhizal.crm.model.network.ContactNotesResponse
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteImage
import com.mycorrhizal.crm.model.network.NoteImagesResponse
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.model.network.NotesPage
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoteRepositoryImplTest {

    private lateinit var db: AppDatabase
    private lateinit var apiClient: ApiClient
    private lateinit var repository: NoteRepositoryImpl
    private lateinit var guard: CacheSessionGuard

    private val fixedClock: Clock =
        Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC)
    private val syncedAt = "2026-12-20T12:00:00Z"

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        apiClient = mockk()
        guard = CacheSessionGuard()
        repository = NoteRepositoryImpl(apiClient, db.cachedNoteDao(), fixedClock, guard)
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `creates send the caller's idempotency key`() = runTest {
        coEvery { apiClient.createNote(5, any(), "k1") } returns Result.success(Note(id = 1))
        coEvery { apiClient.createUnassignedNote(any(), "k2") } returns Result.success(Note(id = 2))

        assertTrue(repository.create(5, NoteInput(content = "a"), "k1").isSuccess)
        assertTrue(repository.createUnassigned(NoteInput(content = "b"), "k2").isSuccess)
    }

    @Test
    fun `a note mirrored during a list pass is not pruned`() = runTest {
        coEvery { apiClient.listNotes(null, any(), any(), any(), any()) } returns
            Result.success(NotesPage(notesRaw = listOf(Note(id = 1)), nextCursor = "n", total = 2))
        coEvery { apiClient.listNotes("n", any(), any(), any(), any()) } returns
            Result.success(NotesPage(notesRaw = listOf(Note(id = 2)), nextCursor = null, total = 2))

        repository.listNotes(NotesScope.ALL)
        repository.mirrorCreated(Note(id = 99, content = "queued"), 42, guard.epoch())
        repository.listNotes(NotesScope.ALL, cursor = "n")

        val cached = db.cachedNoteDao().getAll()
        assertEquals(setOf(1, 2, 99), cached.map { it.id }.toSet())
        assertEquals(42, cached.first { it.id == 99 }.contactId)
    }

    @Test
    fun `a note created in an ended session is not mirrored`() = runTest {
        val epoch = guard.epoch()
        guard.advance()

        repository.mirrorCreated(Note(id = 99), null, epoch)

        assertEquals(emptyList<CachedNote>(), db.cachedNoteDao().getAll())
    }

    @Test
    fun `listForContact caches notes and returns them`() = runTest {
        coEvery {
            apiClient.listContactNotes(
                5,
                any(),
                any(),
                any(),
                any(),
                any(),
                any()
            )
        } returns Result.success(
            ContactNotesResponse(
                notes = listOf(
                    Note(id = 3, content = "Loves climbing"),
                    Note(id = 4, content = "Met at conference")
                )
            )
        )

        val result = repository.listForContact(5)

        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrThrow().notes.size)

        val cached = db.cachedNoteDao().getAll()
        assertEquals(2, cached.size)
        assertEquals("Loves climbing", cached[0].content)
    }

    @Test
    fun `listForContact propagates a 404`() = runTest {
        coEvery {
            apiClient.listContactNotes(
                999,
                any(),
                any(),
                any(),
                any(),
                any(),
                any()
            )
        } returns Result.failure(
            ApiError.Client(404, "Contact not found")
        )

        val result = repository.listForContact(999)

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertEquals(404, (error as ApiError.Client).code)
    }

    // M19: the page carries the T17 next_cursor for "load more".
    @Test
    fun `listForContact carries the next cursor`() = runTest {
        coEvery {
            apiClient.listContactNotes(
                5,
                any(),
                any(),
                any(),
                any(),
                any(),
                any()
            )
        } returns Result.success(
            ContactNotesResponse(
                notes = listOf(Note(id = 3, content = "Loves climbing")),
                nextCursor = "cursor-2"
            )
        )

        val result = repository.listForContact(5)

        assertTrue(result.isSuccess)
        assertEquals("cursor-2", result.getOrThrow().nextCursor)
    }

    // Issue #2797 / backend #2813: a contact's notes are ordered by the note's own date, and the
    // sort-specific cursor means every page (first and load-more) must send the same sort.
    @Test
    fun `listForContact asks for date order on the first page and on load-more`() = runTest {
        coEvery {
            apiClient.listContactNotes(5, null, 25, null, null, null, "date")
        } returns Result.success(
            ContactNotesResponse(
                notes = listOf(Note(id = 3, content = "Newest dated")),
                nextCursor = "date-cursor-2"
            )
        )
        coEvery {
            apiClient.listContactNotes(5, "date-cursor-2", 25, null, null, null, "date")
        } returns Result.success(
            ContactNotesResponse(notes = listOf(Note(id = 2, content = "Older dated")))
        )

        val first = repository.listForContact(5, limit = 25)
        val second = repository.listForContact(
            5,
            cursor = first.getOrThrow().nextCursor,
            limit = 25
        )

        assertEquals(listOf(3), first.getOrThrow().notes.map { it.id })
        assertEquals(listOf(2), second.getOrThrow().notes.map { it.id })
        coVerify(exactly = 1) {
            apiClient.listContactNotes(5, null, 25, null, null, null, "date")
        }
        coVerify(exactly = 1) {
            apiClient.listContactNotes(5, "date-cursor-2", 25, null, null, null, "date")
        }
    }

    // M19: delete drops the local cache row after a successful server soft delete.
    @Test
    fun `delete removes the cached row on success`() = runTest {
        db.cachedNoteDao().upsertAll(
            listOf(CachedNote(id = 3, content = "Loves climbing", date = null, deleted = false))
        )
        coEvery { apiClient.deleteNote(3) } returns Result.success(Unit)

        val result = repository.delete(3, null)

        assertTrue(result.isSuccess)
        assertTrue(db.cachedNoteDao().getAll().isEmpty())
    }

    // M19: a failed delete must not clear the local cache (the item stays).
    @Test
    fun `delete failure leaves the cached row`() = runTest {
        db.cachedNoteDao().upsertAll(
            listOf(CachedNote(id = 3, content = "Loves climbing", date = null, deleted = false))
        )
        coEvery { apiClient.deleteNote(3) } returns Result.failure(ApiError.Client(500, "boom"))

        val result = repository.delete(3, null)

        assertTrue(result.isFailure)
        assertEquals(1, db.cachedNoteDao().getAll().size)
    }

    /** The unfiled inbox request: first page, ordered by note date (issue #2616). */
    private suspend fun listUnfiledByDate() = apiClient.listNotes(
        cursor = null,
        limit = null,
        scope = "unfiled",
        includeContacts = false,
        sort = "date"
    )

    // M9: the Notes drawer inbox — GET /notes, the N4 unfiled-notes queue.
    @Test
    fun `listNotes UNFILED caches notes and carries the queue depth`() = runTest {
        coEvery { listUnfiledByDate() } returns Result.success(
            NotesPage(
                notesRaw = listOf(Note(id = 3, content = "Buy milk")),
                nextCursor = "cursor-2",
                total = 12
            )
        )

        val result = repository.listNotes(NotesScope.UNFILED)

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertEquals(1, page.notes.size)
        assertEquals("cursor-2", page.nextCursor)
        assertEquals(12, page.total)
        assertEquals("Buy milk", db.cachedNoteDao().getById(3)?.content)
    }

    // Trap-#8 (`/CLAUDE.md`): GetUnassignedNotes marshals a nil Go slice as JSON `null`, not
    // `[]`, when there are zero unfiled notes. NotesPage's raw field must be nullable so this
    // doesn't crash Moshi — this is the repository-level proof (ApiClientTest covers the parse).
    @Test
    fun `listNotes tolerates a null notes list`() = runTest {
        coEvery { listUnfiledByDate() } returns Result.success(
            NotesPage(notesRaw = null, total = 0)
        )

        val result = repository.listNotes(NotesScope.UNFILED)

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().notes.isEmpty())
        assertTrue(db.cachedNoteDao().getAll().isEmpty())
    }

    // Issue #2224: the default Notes view is every note, with the contact filled in.
    @Test
    fun `listNotes ALL asks for scope all with contacts and date order and pages by cursor`() =
        runTest {
            coEvery { apiClient.listNotes("c1", 25, "all", true, "date") } returns Result.success(
                NotesPage(
                    notesRaw = listOf(
                        Note(
                            id = 8,
                            content = "Met at the fair",
                            contactId = 5,
                            contact = ContactFlat(id = 5, firstname = "Ada", lastname = "Lovelace")
                        )
                    ),
                    nextCursor = null,
                    total = 40
                )
            )

            val result = repository.listNotes(NotesScope.ALL, cursor = "c1", limit = 25)

            val page = result.getOrThrow()
            assertEquals("Ada Lovelace", page.notes.single().contact?.displayName)
            assertEquals(40, page.total)
        }

    @Test
    fun `create caches the created note`() = runTest {
        coEvery { apiClient.createNote(5, any()) } returns Result.success(
            Note(id = 3, content = "Loves climbing")
        )

        val result = repository.create(5, NoteInput(content = "Loves climbing"))

        assertTrue(result.isSuccess)
        assertEquals("Loves climbing", db.cachedNoteDao().getById(3)?.content)
    }

    // M19: creating an unassigned note (POST /notes) mirrors into the cache.
    @Test
    fun `createUnassigned caches the created note`() = runTest {
        coEvery { apiClient.createUnassignedNote(any()) } returns Result.success(
            Note(id = 3, content = "Loves climbing", contactId = null)
        )

        val result = repository.createUnassigned(NoteInput(content = "Loves climbing"))

        assertTrue(result.isSuccess)
        assertEquals("Loves climbing", db.cachedNoteDao().getById(3)?.content)
    }

    @Test
    fun `update caches the updated note`() = runTest {
        coEvery { apiClient.updateNote(3, any()) } returns Result.success(
            Note(id = 3, content = "Loves rock climbing")
        )

        val result = repository.update(3, NoteInput(content = "Loves rock climbing"), null)

        assertTrue(result.isSuccess)
        assertEquals("Loves rock climbing", db.cachedNoteDao().getById(3)?.content)
    }

    @Test
    fun `create propagates a validation failure`() = runTest {
        coEvery { apiClient.createNote(5, any()) } returns Result.failure(
            ApiError.Client(400, "Note content is required")
        )

        val result = repository.create(5, NoteInput(content = ""))

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertEquals(400, (error as ApiError.Client).code)
    }

    // Issue #1665 / ADR 0008: the revision is forwarded as If-Match; a 412 changes nothing locally.
    @Test
    fun `update and delete forward the revision`() = runTest {
        coEvery {
            apiClient.updateNote(
                3,
                any(),
                5
            )
        } returns Result.success(Note(id = 3, content = "x"))
        coEvery { apiClient.deleteNote(3, 5) } returns Result.success(Unit)

        assertTrue(repository.update(3, NoteInput(content = "x"), 5).isSuccess)
        assertTrue(repository.delete(3, 5).isSuccess)

        io.mockk.coVerify(exactly = 1) { apiClient.updateNote(3, any(), 5) }
        io.mockk.coVerify(exactly = 1) { apiClient.deleteNote(3, 5) }
    }

    @Test
    fun `a 412 delete keeps the cached row and returns the typed conflict`() = runTest {
        db.cachedNoteDao().upsertAll(
            listOf(CachedNote(id = 3, content = "Loves climbing", date = null, deleted = false))
        )
        coEvery {
            apiClient.deleteNote(
                3,
                5
            )
        } returns Result.failure(ApiError.PreconditionFailed("stale"))

        val result = repository.delete(3, 5)

        assertTrue(result.exceptionOrNull() is ApiError.PreconditionFailed)
        assertEquals(1, db.cachedNoteDao().getAll().size)
    }

    @Test
    fun `listImages returns the note's images`() = runTest {
        coEvery { apiClient.listNoteImages(3) } returns Result.success(
            NoteImagesResponse(imagesRaw = listOf(NoteImage(id = 9, noteId = 3)))
        )

        val result = repository.listImages(3)

        assertTrue(result.isSuccess)
        assertEquals(listOf(9), result.getOrThrow().map { it.id })
    }

    @Test
    fun `uploadImage forwards the bytes to the API`() = runTest {
        coEvery {
            apiClient.uploadNoteImage(3, "a.jpg", "image/jpeg", any())
        } returns Result.success(NoteImage(id = 9, noteId = 3))

        val result = repository.uploadImage(3, "a.jpg", "image/jpeg", byteArrayOf(1))

        assertEquals(9, result.getOrThrow().id)
    }

    @Test
    fun `deleteImage forwards the image id`() = runTest {
        coEvery { apiClient.deleteNoteImage(3, 9) } returns Result.success(Unit)

        assertTrue(repository.deleteImage(3, 9).isSuccess)
    }

    @Test
    fun `setImageSensitivity forwards the image id and level`() = runTest {
        coEvery { apiClient.patchNoteImageSensitivity(3, 9, "secret") } returns Result.success(
            NoteImage(id = 9, noteId = 3, sensitivity = "secret")
        )

        val result = repository.setImageSensitivity(3, 9, "secret")

        assertEquals("secret", result.getOrThrow().sensitivity)
    }

    // --- ADR 0048 offline reads ------------------------------------------------

    private fun stubContactNotes(contactId: Int, notes: List<Note>, nextCursor: String? = null) {
        coEvery {
            apiClient.listContactNotes(
                contactId,
                null,
                null,
                null,
                null,
                null,
                "date"
            )
        } returns Result.success(ContactNotesResponse(notes = notes, nextCursor = nextCursor))
    }

    @Test
    fun `contact notes round-trip uuid contact revision and updatedAt`() = runTest {
        stubContactNotes(
            5,
            listOf(
                Note(
                    id = 3,
                    uuid = "note-uuid",
                    content = "Loves climbing",
                    date = "2026-12-01",
                    contactId = 5,
                    revision = 4,
                    updatedAt = "2026-12-02T00:00:00Z"
                )
            )
        )

        repository.listForContact(5)

        val cached = db.cachedNoteDao().getById(3)!!
        assertEquals("note-uuid", cached.uuid)
        assertEquals(5, cached.contactId)
        assertEquals(4, cached.revision)
        assertEquals("2026-12-02T00:00:00Z", cached.updatedAt)
        assertEquals("Loves climbing", cached.content)
    }

    @Test
    fun `a contact note and an unassigned note both round-trip`() = runTest {
        stubContactNotes(5, listOf(Note(id = 3, content = "On contact", contactId = 5)))
        coEvery { listUnfiledByDate() } returns Result.success(
            NotesPage(
                notesRaw = listOf(Note(id = 4, content = "Unassigned", contactId = null)),
                total = 1
            )
        )

        repository.listForContact(5)
        repository.listNotes(NotesScope.UNFILED)

        assertEquals(5, db.cachedNoteDao().getById(3)?.contactId)
        assertNull(db.cachedNoteDao().getById(4)?.contactId)
        // The contact timeline filter sees only its own note; the inbox sees the unassigned one.
        assertEquals(listOf(3), db.cachedNoteDao().getForContact(5).map { it.id })
        assertEquals(listOf(4), db.cachedNoteDao().getUnassigned().map { it.id })
    }

    @Test
    fun `a note moved between contacts updates contactId`() = runTest {
        stubContactNotes(5, listOf(Note(id = 3, content = "Moving", contactId = 5)))
        repository.listForContact(5)
        assertEquals(5, db.cachedNoteDao().getById(3)?.contactId)

        val moved = Note(id = 3, content = "Moving", contactId = 6)
        coEvery {
            apiClient.updateNote(3, NoteInput(content = "Moving", contactId = 6), 4)
        } returns Result.success(moved)
        repository.update(3, NoteInput(content = "Moving", contactId = 6), 4)

        assertEquals(6, db.cachedNoteDao().getById(3)?.contactId)
        assertTrue(db.cachedNoteDao().getForContact(5).isEmpty())
        assertEquals(listOf(3), db.cachedNoteDao().getForContact(6).map { it.id })
    }

    @Test
    fun `full resync removes notes deleted elsewhere`() = runTest {
        stubContactNotes(
            5,
            listOf(
                Note(id = 3, content = "Keep", contactId = 5),
                Note(id = 4, content = "Gone", contactId = 5)
            )
        )
        repository.listForContact(5)
        assertEquals(2, db.cachedNoteDao().getForContact(5).size)

        stubContactNotes(5, listOf(Note(id = 3, content = "Keep", contactId = 5)))
        repository.listForContact(5)

        assertEquals(listOf(3), db.cachedNoteDao().getForContact(5).map { it.id })
    }

    @Test
    fun `connectivity failure serves cached notes flagged with last synced time`() = runTest {
        stubContactNotes(5, listOf(Note(id = 3, content = "Saved", contactId = 5)))
        repository.listForContact(5)
        assertEquals(
            syncedAt,
            db.cachedNoteDao().getSyncState(
                CacheSurfaces.NOTES,
                CacheScopes.contact(5)
            )?.lastSyncedAt
        )

        coEvery {
            apiClient.listContactNotes(5, null, null, null, null, null, "date")
        } returns Result.failure(ApiError.Network(java.io.IOException("offline")))

        val result = repository.listForContact(5)

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page.servedFromCache)
        assertEquals(syncedAt, page.lastSyncedAt)
        assertEquals(listOf(3), page.notes.map { it.id })
        assertTrue(page.notes.single().servedFromCache)
    }

    @Test
    fun `notes inbox connectivity failure serves the cached scope`() = runTest {
        coEvery { listUnfiledByDate() } returns Result.success(
            NotesPage(notesRaw = listOf(Note(id = 4, content = "Unassigned")), total = 1)
        )
        repository.listNotes(NotesScope.UNFILED)

        coEvery { listUnfiledByDate() } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )
        val result = repository.listNotes(NotesScope.UNFILED)

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page.servedFromCache)
        assertEquals(syncedAt, page.lastSyncedAt)
        assertEquals(listOf(4), page.notes.map { it.id })
        // Issue #4422: the screens decide per note whether to fetch its images.
        assertTrue(page.notes.single().servedFromCache)
        assertEquals(1, page.total)
    }

    @Test
    fun `404 and validation failures never serve cached notes`() = runTest {
        stubContactNotes(5, listOf(Note(id = 3, content = "Saved", contactId = 5)))
        repository.listForContact(5)

        coEvery {
            apiClient.listContactNotes(5, null, null, null, null, null, "date")
        } returns Result.failure(ApiError.Client(404, "Gone"))
        val notFound = repository.listForContact(5)
        assertTrue(notFound.isFailure)
        assertEquals(404, (notFound.exceptionOrNull() as ApiError.Client).code)

        coEvery {
            apiClient.listContactNotes(5, null, null, null, null, null, "date")
        } returns Result.failure(ApiError.Client(400, "Validation"))
        val invalid = repository.listForContact(5)
        assertTrue(invalid.isFailure)
    }

    @Test
    fun `empty cache plus failure is the normal error not an empty state`() = runTest {
        coEvery {
            apiClient.listContactNotes(5, null, null, null, null, null, "date")
        } returns Result.failure(ApiError.Network(java.io.IOException("offline")))

        val result = repository.listForContact(5)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is ApiError.Network)
    }

    @Test
    fun `retry success replaces the cache and clears the cached flag`() = runTest {
        stubContactNotes(5, listOf(Note(id = 3, content = "Old", contactId = 5)))
        repository.listForContact(5)
        coEvery {
            apiClient.listContactNotes(5, null, null, null, null, null, "date")
        } returns Result.failure(ApiError.Network(java.io.IOException("offline")))
        assertTrue(repository.listForContact(5).getOrThrow().servedFromCache)

        stubContactNotes(5, listOf(Note(id = 3, content = "Fresh", contactId = 5)))
        val fresh = repository.listForContact(5).getOrThrow()

        assertFalse(fresh.servedFromCache)
        assertNull(fresh.lastSyncedAt)
        assertEquals("Fresh", db.cachedNoteDao().getById(3)?.content)
    }

    @Test
    fun `sync state records attempts and result count`() = runTest {
        stubContactNotes(5, listOf(Note(id = 3, content = "One", contactId = 5)))
        repository.listForContact(5)
        val afterSuccess = db.cachedNoteDao().getSyncState(
            CacheSurfaces.NOTES,
            CacheScopes.contact(5)
        )!!
        assertEquals("success", afterSuccess.lastResult)
        assertEquals(syncedAt, afterSuccess.lastAttemptAt)
        assertEquals(1, afterSuccess.rowCount)
        assertTrue(afterSuccess.approxBytes > 0)

        coEvery {
            apiClient.listContactNotes(5, null, null, null, null, null, "date")
        } returns Result.failure(ApiError.Client(404, "Gone"))
        repository.listForContact(5)
        val afterError = db.cachedNoteDao().getSyncState(
            CacheSurfaces.NOTES,
            CacheScopes.contact(5)
        )!!
        assertEquals("error", afterError.lastResult)
        assertEquals(syncedAt, afterError.lastSyncedAt)
    }

    @Test
    fun `complete notes inbox replaces the whole all-notes mirror`() = runTest {
        stubContactNotes(5, listOf(Note(id = 3, content = "Contact", contactId = 5)))
        repository.listForContact(5)

        coEvery { apiClient.listNotes(null, null, "all", true, "date") } returns Result.success(
            NotesPage(
                notesRaw = listOf(Note(id = 8, content = "Fresh", contactId = 5)),
                nextCursor = null,
                total = 1
            )
        )
        repository.listNotes(NotesScope.ALL)

        assertEquals(listOf(8), db.cachedNoteDao().getAll().map { it.id })
    }

    @Test
    fun `notes inbox ALL connectivity failure serves all cached notes`() = runTest {
        stubContactNotes(5, listOf(Note(id = 3, content = "Saved", contactId = 5)))
        repository.listForContact(5)
        coEvery { apiClient.listNotes(null, null, "all", true, "date") } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )

        val page = repository.listNotes(NotesScope.ALL).getOrThrow()

        assertTrue(page.servedFromCache)
        assertEquals(listOf(3), page.notes.map { it.id })
        // Issue #4422: the screens decide per note whether to fetch its images.
        assertTrue(page.notes.single().servedFromCache)
    }

    @Test
    fun `empty inbox cache plus failure is the normal error`() = runTest {
        coEvery { apiClient.listNotes(null, null, "all", true, "date") } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )

        assertTrue(repository.listNotes(NotesScope.ALL).isFailure)
    }

    @Test
    fun `get caches a live note and falls back to the mirror offline`() = runTest {
        coEvery { apiClient.getNote(7) } returns Result.success(
            Note(
                id = 7,
                uuid = "u7",
                content = "Live",
                date = "2026-12-01",
                contactId = 5,
                revision = 2,
                updatedAt = "2026-12-02T00:00:00Z"
            )
        )
        assertEquals("Live", repository.get(7).getOrThrow().content)

        coEvery { apiClient.getNote(7) } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )
        val saved = repository.get(7).getOrThrow()

        assertEquals("Live", saved.content)
        assertTrue(saved.servedFromCache)
        assertEquals(5, saved.contactId)
        assertEquals(2, saved.revision)
    }

    @Test
    fun `get 404 never falls back to the cached note`() = runTest {
        db.cachedNoteDao().upsert(CachedNote(id = 7, content = "Saved"))
        coEvery { apiClient.getNote(7) } returns Result.failure(ApiError.Client(404, "gone"))

        assertTrue(repository.get(7).isFailure)
    }

    // --- #3361 review: complete crawls, per-scope freshness, offline filters ---

    private val offline = ApiError.Network(java.io.IOException("offline"))

    private fun note(
        id: Int,
        contactId: Int? = null,
        date: String? = null,
        content: String? = null
    ) = Note(id = id, contactId = contactId, date = date, content = content ?: "n$id")

    private fun allPage(cursor: String?, next: String?, vararg notes: Note) {
        coEvery { apiClient.listNotes(cursor, any(), "all", true, "date") } returns
            Result.success(NotesPage(notesRaw = notes.toList(), nextCursor = next))
    }

    private fun allFails(cursor: String?) {
        coEvery { apiClient.listNotes(cursor, any(), "all", true, "date") } returns
            Result.failure(offline)
    }

    private fun contactPage(contactId: Int, cursor: String?, next: String?, vararg notes: Note) {
        coEvery {
            apiClient.listContactNotes(contactId, cursor, any(), any(), any(), any(), "date")
        } returns Result.success(ContactNotesResponse(notes = notes.toList(), nextCursor = next))
    }

    private fun contactFails(contactId: Int) {
        coEvery {
            apiClient.listContactNotes(contactId, any(), any(), any(), any(), any(), "date")
        } returns Result.failure(offline)
    }

    private suspend fun cachedIds() = db.cachedNoteDao().getAll().map { it.id }.sorted()

    private suspend fun offlineAllSyncedAt(): String? {
        allFails(null)
        return repository.listNotes(NotesScope.ALL).getOrThrow().lastSyncedAt
    }

    @Test
    fun `a note deleted elsewhere is removed once the last page has been reached`() = runTest {
        db.cachedNoteDao().upsert(CachedNote(id = 99, content = "gone"))
        allPage(null, "c1", note(1))
        allPage("c1", null, note(2))

        repository.listNotes(NotesScope.ALL)
        assertEquals(listOf(1, 99), cachedIds())
        repository.listNotes(NotesScope.ALL, cursor = "c1")

        assertEquals(listOf(1, 2), cachedIds())
        assertEquals(syncedAt, offlineAllSyncedAt())
    }

    @Test
    fun `a failed later page removes nothing and a retry of it completes the pass`() = runTest {
        db.cachedNoteDao().upsert(CachedNote(id = 99, content = "gone"))
        allPage(null, "c1", note(1))
        allFails("c1")
        repository.listNotes(NotesScope.ALL)

        assertTrue(repository.listNotes(NotesScope.ALL, cursor = "c1").isFailure)
        assertEquals(listOf(1, 99), cachedIds())

        allPage("c1", null, note(2))
        repository.listNotes(NotesScope.ALL, cursor = "c1")
        assertEquals(listOf(1, 2), cachedIds())
    }

    @Test
    fun `a page from a superseded pass never removes rows`() = runTest {
        db.cachedNoteDao().upsert(CachedNote(id = 99, content = "gone"))
        allPage(null, "old", note(1))
        repository.listNotes(NotesScope.ALL)
        allPage(null, "new", note(3))
        repository.listNotes(NotesScope.ALL)

        allPage("old", null, note(2))
        repository.listNotes(NotesScope.ALL, cursor = "old")

        assertEquals(listOf(1, 2, 3, 99), cachedIds())
    }

    @Test
    fun `a repeating cursor removes nothing`() = runTest {
        db.cachedNoteDao().upsert(CachedNote(id = 99, content = "gone"))
        allPage(null, "c1", note(1))
        allPage("c1", "c1", note(2))
        repository.listNotes(NotesScope.ALL)
        repository.listNotes(NotesScope.ALL, cursor = "c1")
        allPage("c1", null, note(3))
        repository.listNotes(NotesScope.ALL, cursor = "c1")

        assertEquals(listOf(1, 2, 3, 99), cachedIds())
    }

    @Test
    fun `a note created during a pass is not removed when the pass ends`() = runTest {
        allPage(null, "c1", note(1))
        allPage("c1", null, note(2))
        coEvery { apiClient.createUnassignedNote(any()) } returns Result.success(note(5))

        repository.listNotes(NotesScope.ALL)
        repository.createUnassigned(NoteInput(content = "n5"))
        repository.listNotes(NotesScope.ALL, cursor = "c1")

        assertEquals(listOf(1, 2, 5), cachedIds())
    }

    @Test
    fun `a contact's notes reconcile across pages without touching other notes`() = runTest {
        db.cachedNoteDao().upsert(CachedNote(id = 99, content = "gone", contactId = 5))
        db.cachedNoteDao().upsert(CachedNote(id = 50, content = "other", contactId = 6))
        contactPage(5, null, "c1", note(1, contactId = 5))
        contactPage(5, "c1", null, note(2, contactId = 5))

        repository.listForContact(5)
        repository.listForContact(5, cursor = "c1")

        assertEquals(listOf(1, 2, 50), cachedIds())
    }

    @Test
    fun `loading one contact does not refresh the all-notes time`() = runTest {
        contactPage(5, null, null, note(1, contactId = 5))
        repository.listForContact(5)

        assertNull(offlineAllSyncedAt())
    }

    @Test
    fun `an unfiled load does not refresh the all-notes time`() = runTest {
        coEvery { listUnfiledByDate() } returns Result.success(
            NotesPage(notesRaw = listOf(note(4)))
        )
        repository.listNotes(NotesScope.UNFILED)

        assertNull(offlineAllSyncedAt())
    }

    @Test
    fun `a complete all-notes pass counts for a contact and the unfiled list`() = runTest {
        allPage(null, null, note(1, contactId = 5), note(2))
        repository.listNotes(NotesScope.ALL)
        contactFails(5)
        coEvery { listUnfiledByDate() } returns Result.failure(offline)

        assertEquals(syncedAt, repository.listForContact(5).getOrThrow().lastSyncedAt)
        assertEquals(syncedAt, repository.listNotes(NotesScope.UNFILED).getOrThrow().lastSyncedAt)
    }

    private suspend fun seedContactNotes() {
        db.cachedNoteDao().upsertAll(
            listOf(
                CachedNote(
                    id = 1,
                    contactId = 5,
                    content = "Likes TEA",
                    date = "2026-03-01T10:00:00Z"
                ),
                CachedNote(
                    id = 2,
                    contactId = 5,
                    content = "Coffee",
                    date = "2026-05-10T23:00:00Z"
                ),
                CachedNote(
                    id = 3,
                    contactId = 5,
                    content = "green tea",
                    date = "2026-05-10T23:00:00Z"
                )
            )
        )
        contactFails(5)
    }

    @Test
    fun `an offline search filters the saved notes`() = runTest {
        seedContactNotes()

        val page = repository.listForContact(5, search = " tea ").getOrThrow()

        assertEquals(listOf(3, 1), page.notes.map { it.id })
        assertTrue(page.servedFromCache)
    }

    @Test
    fun `offline date bounds are inclusive`() = runTest {
        seedContactNotes()

        val inRange = repository.listForContact(5, fromDate = "2026-05-10", toDate = "2026-05-10")
        assertEquals(listOf(3, 2), inRange.getOrThrow().notes.map { it.id })
        val before = repository.listForContact(5, toDate = "2026-03-01")
        assertEquals(listOf(1), before.getOrThrow().notes.map { it.id })
    }

    @Test
    fun `an offline search with no match is an empty saved result not an error`() = runTest {
        seedContactNotes()

        val page = repository.listForContact(5, search = "juice").getOrThrow()

        assertTrue(page.notes.isEmpty())
        assertTrue(page.servedFromCache)
    }

    @Test
    fun `offline notes keep the server order of date then id descending`() = runTest {
        seedContactNotes()

        val page = repository.listForContact(5).getOrThrow()

        assertEquals(listOf(3, 2, 1), page.notes.map { it.id })
    }

    @Test
    fun `a response landing after the session cache was wiped does not repopulate it`() = runTest {
        coEvery {
            apiClient.listContactNotes(5, any(), any(), any(), any(), any(), any())
        } coAnswers {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                guard.wipe { db.clearAllTables() }
            }
            Result.success(ContactNotesResponse(notes = listOf(Note(id = 3, content = "Old"))))
        }

        val result = repository.listForContact(5)

        assertEquals(1, result.getOrThrow().notes.size)
        assertTrue(db.cachedNoteDao().getAll().isEmpty())
    }
}
