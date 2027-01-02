package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.domain.repository.NotesScope
import com.mycorrhizal.crm.model.network.Gift
import com.mycorrhizal.crm.model.network.GiftInput
import com.mycorrhizal.crm.model.network.GiftsPage
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.model.network.NotesPage
import com.mycorrhizal.crm.model.network.OccasionEvent
import com.mycorrhizal.crm.model.network.OccasionEventInput
import com.mycorrhizal.crm.model.network.OccasionEventsResponse
import com.mycorrhizal.crm.network.ApiClient
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #4611: a list response that was requested before a newer list, edit, create or delete
 * must not overwrite it in the offline mirror.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ListWriteOrderRepositoryTest {

    private lateinit var db: AppDatabase
    private val apiClient: ApiClient = mockk()

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    }

    @After
    fun teardown() {
        db.close()
    }

    /** Answers the first request only once [release] is completed, later ones at once. */
    private class HeldFirst<T>(private val first: T, private val later: T) {
        val release = CompletableDeferred<Unit>()
        private var calls = 0

        suspend fun answer(): T = if (calls++ == 0) {
            release.await()
            first
        } else {
            later
        }
    }

    /** Runs [list] up to its held request, then [meanwhile], then lets the response land. */
    private suspend fun <T> CoroutineScope.overtake(
        held: HeldFirst<*>,
        list: suspend () -> T,
        meanwhile: suspend () -> Unit
    ) {
        val pending = async(start = CoroutineStart.UNDISPATCHED) { list() }
        meanwhile()
        held.release.complete(Unit)
        pending.await()
    }

    // -- Occasion events --

    private fun events(vararg items: OccasionEvent) =
        Result.success(OccasionEventsResponse(occasionEvents = items.toList()))

    private fun event(id: String, title: String) =
        OccasionEvent(id = id, title = title, startsAt = "2026-07-04T15:00:00Z")

    private val eventInput = OccasionEventInput(title = "New", startsAt = "2026-07-04T15:00:00Z")

    private fun holdEvents(later: List<OccasionEvent> = emptyList()) = HeldFirst(
        events(event("e1", "Old"), event("e2", "Gone")),
        events(*later.toTypedArray())
    ).also { held ->
        coEvery { apiClient.listOccasionEvents(any(), any(), any()) } coAnswers { held.answer() }
    }

    private suspend fun eventTitles() =
        db.cachedOccasionEventDao().getAll().associate { it.id to it.title }

    @Test
    fun `a late event list keeps a newer edit, create and delete`() = runTest {
        val repository = OccasionEventRepositoryImpl(apiClient, db.cachedOccasionEventDao())
        val held = holdEvents()
        coEvery { apiClient.updateOccasionEvent("e1", eventInput) } returns
            Result.success(event("e1", "New"))
        coEvery { apiClient.createOccasionEvent(eventInput) } returns
            Result.success(event("e3", "Created"))
        coEvery { apiClient.deleteOccasionEvent("e2") } returns Result.success(Unit)

        overtake(held, { repository.list() }) {
            repository.update("e1", eventInput)
            repository.create(eventInput)
            repository.delete("e2")
        }

        assertEquals(mapOf("e1" to "New", "e3" to "Created"), eventTitles())
    }

    @Test
    fun `an older event list does not overwrite a newer one`() = runTest {
        val repository = OccasionEventRepositoryImpl(apiClient, db.cachedOccasionEventDao())
        val held = holdEvents(later = listOf(event("e1", "New")))

        overtake(held, { repository.list() }) { repository.list() }

        assertEquals(mapOf("e1" to "New"), eventTitles())
    }

    // -- Gifts --

    private fun gifts(vararg items: Gift) = Result.success(GiftsPage(gifts = items.toList()))

    private fun gift(id: String, description: String) =
        Gift(id = id, entityId = "c1", occasion = "birthday", description = description)

    private val giftInput = GiftInput(entityId = "c1", occasion = "birthday", description = "New")

    private fun holdGifts(later: List<Gift> = emptyList()) = HeldFirst(
        gifts(gift("g1", "Old"), gift("g2", "Gone")),
        gifts(*later.toTypedArray())
    ).also { held ->
        coEvery { apiClient.listGifts(entityId = "c1", cursor = any(), limit = any()) } coAnswers
            { held.answer() }
    }

    private suspend fun giftDescriptions() =
        db.cachedGiftDao().getForContact("c1").associate { it.id to it.description }

    @Test
    fun `a late gift list keeps a newer edit, create and delete`() = runTest {
        val repository = GiftRepositoryImpl(apiClient, db.cachedGiftDao())
        val held = holdGifts()
        coEvery { apiClient.updateGift("g1", giftInput) } returns Result.success(gift("g1", "New"))
        coEvery { apiClient.createGift(giftInput) } returns Result.success(gift("g3", "Created"))
        coEvery { apiClient.deleteGift("g2") } returns Result.success(Unit)

        overtake(held, { repository.listForContact("c1") }) {
            repository.update("g1", giftInput)
            repository.create(giftInput)
            repository.delete("g2")
        }

        assertEquals(mapOf("g1" to "New", "g3" to "Created"), giftDescriptions())
    }

    @Test
    fun `an older gift list does not overwrite a newer one`() = runTest {
        val repository = GiftRepositoryImpl(apiClient, db.cachedGiftDao())
        val held = holdGifts(later = listOf(gift("g1", "New")))

        overtake(held, { repository.listForContact("c1") }) { repository.listForContact("c1") }

        assertEquals(mapOf("g1" to "New"), giftDescriptions())
    }

    // -- Notes --

    private fun notes(vararg items: Note) =
        Result.success(NotesPage(notesRaw = items.toList(), total = items.size))

    private fun holdNotes(later: List<Note> = emptyList()) = HeldFirst(
        notes(Note(id = 1, content = "Old"), Note(id = 2, content = "Gone")),
        notes(*later.toTypedArray())
    ).also { held ->
        coEvery { apiClient.listNotes(any(), any(), any(), any(), any()) } coAnswers
            { held.answer() }
    }

    private suspend fun noteContents() =
        db.cachedNoteDao().getAll().associate { it.id to it.content }

    @Test
    fun `a late note list keeps a newer edit, create and delete`() = runTest {
        val repository = NoteRepositoryImpl(apiClient, db.cachedNoteDao())
        val held = holdNotes()
        val input = NoteInput(content = "New")
        coEvery { apiClient.updateNote(1, input, null) } returns
            Result.success(Note(id = 1, content = "New"))
        coEvery { apiClient.createUnassignedNote(input, null) } returns
            Result.success(Note(id = 3, content = "Created"))
        coEvery { apiClient.deleteNote(2, null) } returns Result.success(Unit)

        overtake(held, { repository.listNotes(NotesScope.ALL) }) {
            repository.update(1, input, null)
            repository.createUnassigned(input, null)
            repository.delete(2, null)
        }

        assertEquals(mapOf(1 to "New", 3 to "Created"), noteContents())
    }

    @Test
    fun `an older note list does not overwrite a newer one`() = runTest {
        val repository = NoteRepositoryImpl(apiClient, db.cachedNoteDao())
        val held = holdNotes(later = listOf(Note(id = 1, content = "New")))

        overtake(held, { repository.listNotes(NotesScope.ALL) }) {
            repository.listNotes(NotesScope.ALL)
        }

        assertEquals(mapOf(1 to "New"), noteContents())
    }

    // The two lists share rows, so the order holds across scopes too.
    @Test
    fun `an older list of one scope does not overwrite a newer list of another`() = runTest {
        val repository = NoteRepositoryImpl(apiClient, db.cachedNoteDao())
        val held = HeldFirst(
            notes(Note(id = 1, content = "Old")),
            notes(Note(id = 1, content = "New"))
        )
        coEvery { apiClient.listNotes(any(), any(), any(), any(), any()) } coAnswers
            { held.answer() }

        overtake(held, { repository.listNotes(NotesScope.ALL) }) {
            repository.listNotes(NotesScope.UNFILED)
        }

        assertEquals(mapOf(1 to "New"), noteContents())
    }
}
