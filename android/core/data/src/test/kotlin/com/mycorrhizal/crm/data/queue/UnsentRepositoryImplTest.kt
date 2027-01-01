package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.data.session.PendingWipeException
import com.mycorrhizal.crm.domain.repository.SaveOutcome
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.QueuedCreateOutcome
import io.mockk.coEvery
import io.mockk.coVerify
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Duration
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UnsentRepositoryImplTest {

    private val h = QueueEngineHarness()
    private val ann = UnsentContact(42, "Ann")
    private val note = NoteInput(content = "hello", date = "2026-03-04", contactId = 42)

    @After
    fun tearDown() = h.close()

    private suspend fun save(contact: UnsentContact? = ann) =
        h.repository.createNote(contact, note, "form-1")

    private suspend fun rows() = h.dao.observeByOwner(QueueEngineHarness.OWNER).first()

    private fun refusal() =
        QueuedCreateOutcome.Refused(ApiError.Client(400, "bad"), keyReused = false)

    private fun directSaves(result: Result<Note> = Result.success(Note(id = 5))) {
        coEvery { h.notes.create(any(), any(), any()) } returns result
    }

    @Test
    fun `offline, a note is queued without a request`() = h.run {
        h.signIn()
        h.online = false

        val outcome = save()
        advanceUntilIdle()

        val row = rows().single()
        assertEquals(SaveOutcome.Queued(row.localId), outcome)
        assertEquals(emptyList<Sent>(), h.sent)
        assertNull(row.firstSentAt)
        assertEquals("/api/v1/contacts/42/notes", row.path)
        assertEquals(QueueEngineHarness.URL, row.serverUrl)
        assertEquals("""{"content":"hello","date":"2026-03-04","contact_id":42}""", row.body)
        assertEquals("2026-03-04", row.entryDate)
        assertEquals(h.clock.now.toEpochMilli(), row.createdAt)
        assertTrue(row.idempotencyKey != "form-1" && row.idempotencyKey != row.localId)
        assertEquals(1, h.scheduled)
    }

    @Test
    fun `an unassigned note and an activity get their own paths`() = h.run {
        h.signIn()
        h.online = false

        save(contact = null)
        h.clock.advance(Duration.ofSeconds(1))
        h.repository.createActivity(
            listOf(ann),
            ActivityInput(title = "Call", date = "2026-03-04", contactIds = listOf(42)),
            "form-2"
        )

        val (unassigned, activity) = rows()
        assertEquals("/api/v1/notes", unassigned.path)
        assertEquals("[]", unassigned.contacts)
        assertEquals("/api/v1/activities", activity.path)
        assertEquals(QueueKind.ACTIVITY, activity.kind)

        val items = h.repository.observeItems().first()
        assertEquals(listOf(UnsentKind.NOTE, UnsentKind.ACTIVITY), items.map { it.kind })
        assertEquals("hello", items[0].note?.content)
        assertEquals("Call", items[1].activity?.title)
        assertEquals(listOf(ann), items[1].contacts)
        assertEquals(UnsentState.PENDING, items[1].state)
        assertEquals(true, items[1].neverSent)
    }

    @Test
    fun `online, a saved note is returned and nothing stays`() = h.run {
        h.signIn()

        val outcome = save()

        assertEquals(7, (outcome as SaveOutcome.Saved).entity.id)
        assertEquals(emptyList<PendingWrite>(), rows())
        advanceUntilIdle()
        assertEquals(0, h.scheduled)
    }

    @Test
    fun `online, a saved activity is returned`() = h.run {
        h.signIn()
        h.answer = { h.savedActivity(9) }

        val outcome = h.repository.createActivity(emptyList(), ActivityInput(title = "Call"), "f")

        assertEquals(9, (outcome as SaveOutcome.Saved<Activity>).entity.id)
    }

    @Test
    fun `an answer just inside five seconds is returned`() = h.run {
        h.signIn()
        h.answerAfter(4_999, h.savedNote())

        assertTrue(save() is SaveOutcome.Saved)
    }

    @Test
    fun `a slow server leaves the note queued and then removes it`() = h.run {
        h.signIn()
        h.answerAfter(8_000, h.savedNote())
        val started = testScheduler.currentTime

        val outcome = save()

        assertTrue("$outcome", outcome is SaveOutcome.Queued)
        assertEquals(5_000, testScheduler.currentTime - started)
        assertEquals(1, rows().size)
        assertEquals("a send is asked for before the slow attempt ends", 1, h.scheduled)
        advanceUntilIdle()
        assertEquals(emptyList<PendingWrite>(), rows())
    }

    @Test
    fun `a refusal in time returns the error and keeps nothing`() = h.run {
        h.signIn()
        h.answer = { refusal() }

        val outcome = save()

        assertEquals(400, ((outcome as SaveOutcome.Refused).error as ApiError.Client).code)
        assertEquals(emptyList<PendingWrite>(), rows())
        assertTrue(h.db.recoveryDao().countByOwner(QueueEngineHarness.OWNER) == 0)
    }

    @Test
    fun `a late refusal leaves the item failed`() = h.run {
        h.signIn()
        h.answerAfter(8_000, refusal())

        assertTrue(save() is SaveOutcome.Queued)
        advanceUntilIdle()

        assertEquals(PendingWriteState.FAILED, rows().single().state)
    }

    @Test
    fun `leaving the form does not cancel the send`() = h.run {
        h.signIn()
        h.answerAfter(3_000, refusal())

        val caller = launch { save() }
        advanceTimeBy(1_000)
        runCurrent()
        caller.cancelAndJoin()
        advanceUntilIdle()

        assertEquals(PendingWriteState.FAILED, rows().single().state)
    }

    // Issue #4328: leaving the screen must not lose the write, wherever the save has got to.
    @Test
    fun `leaving before the row is stored still stores and sends it`() = h.run {
        h.signIn()
        var caller: Job? = null
        h.clock.onRead = { caller?.cancel() }

        caller = launch { save() }
        advanceUntilIdle()

        assertEquals(1, h.sent.size)
    }

    @Test
    fun `leaving does not cancel a direct save`() = h.run {
        h.signIn(retentionHours = null)
        var finished = false
        coEvery { h.notes.create(any(), any(), any()) } coAnswers {
            delay(1_000)
            finished = true
            Result.success(Note(id = 5))
        }

        val caller = launch { save() }
        advanceTimeBy(100)
        runCurrent()
        caller.cancel()
        advanceUntilIdle()

        assertTrue(finished)
    }

    @Test
    fun `an attempt that needs a later retry is queued and scheduled`() = h.run {
        h.signIn()
        h.answer = { QueuedCreateOutcome.Uncertain(serverError = true) }

        val outcome = save()
        advanceUntilIdle()

        assertTrue(outcome is SaveOutcome.Queued)
        assertEquals(1, h.scheduled)
    }

    @Test
    fun `an attempt that throws still leaves the note queued`() = h.run {
        h.signIn()
        coEvery { h.notes.mirrorCreated(any(), any(), any()) } throws IllegalStateException("x")

        val outcome = save()
        advanceUntilIdle()

        assertTrue(outcome is SaveOutcome.Queued)
        assertEquals(1, rows().size)
        assertEquals(1, h.scheduled)
    }

    @Test
    fun `a server without a retention gets a direct save with the form key`() = h.run {
        h.signIn(retentionHours = null)
        directSaves()

        assertTrue(save() is SaveOutcome.Saved)

        coVerify { h.notes.create(42, note, "form-1") }
        assertEquals(emptyList<PendingWrite>(), rows())
    }

    @Test
    fun `signed out, the save goes direct`() = h.run {
        h.manager.init()
        coEvery { h.notes.createUnassigned(any(), any()) } returns
            Result.failure(ApiError.Client(401, "no"))

        val outcome = save(contact = null)

        assertTrue(outcome is SaveOutcome.Refused)
        coVerify { h.notes.createUnassigned(note, "form-1") }
    }

    @Test
    fun `an unavailable queue database saves directly`() = h.run {
        h.signIn()
        h.unavailable = true
        coEvery { h.activities.create(any(), any()) } returns
            Result.failure(IOException("offline"))
        val input = ActivityInput(title = "Call")

        val outcome = h.repository.createActivity(emptyList(), input, "form-9")

        assertTrue((outcome as SaveOutcome.Refused).error is ApiError.Network)
        coVerify { h.activities.create(input, "form-9") }
    }

    private suspend fun fill(count: Int) = repeat(count) {
        h.insert(pendingWrite("old$it", state = PendingWriteState.FAILED))
    }

    @Test
    fun `the 200th item is queued and the next is refused offline`() = h.run {
        h.signIn()
        h.online = false
        fill(199)

        assertTrue(save() is SaveOutcome.Queued)
        assertEquals(SaveOutcome.QueueFull, save())
        assertEquals(200, h.dao.countByOwner(QueueEngineHarness.OWNER))
    }

    @Test
    fun `at the cap a note is still saved directly`() = h.run {
        h.signIn()
        fill(200)
        directSaves()

        assertTrue(save() is SaveOutcome.Saved)
        coVerify { h.notes.create(42, note, "form-1") }
        assertEquals(200, h.dao.countByOwner(QueueEngineHarness.OWNER))
    }

    @Test
    fun `at the cap a connection failure or 5xx means the queue is full`() = h.run {
        h.signIn()
        fill(200)
        listOf(
            IOException("down"),
            SocketTimeoutException("slow"),
            ApiError.Server(503, "busy")
        ).forEach { failure ->
            directSaves(Result.failure(failure))
            assertEquals("$failure", SaveOutcome.QueueFull, save())
        }
        directSaves(Result.failure(ApiError.Client(400, "bad")))
        assertTrue(save() is SaveOutcome.Refused)
    }

    @Test
    fun `a sign-out during a save leaves no text behind`() = h.run {
        h.signIn()
        h.online = false
        // The row is stamped after the owner is read, so the session ends between the two.
        h.clock.onRead = { h.guard.advance() }

        val outcome = save()

        assertEquals(401, ((outcome as SaveOutcome.Refused).error as ApiError.Client).code)
        assertEquals(emptyList<PendingWrite>(), rows())
    }

    /** Issue #4413: the session stays, so its queue must keep working. */
    @Test
    fun `saving and sending go on after a switch whose wipe failed`() = h.run {
        h.signIn()
        h.online = false
        val other = h.manager.addRemoteProfile("other", "https://other.example.test")
        h.wipeFails = true
        val refused = runCatching {
            h.manager.switchProfile(other.id, discardPending = true)
        }.exceptionOrNull()
        assertTrue("$refused", refused is PendingWipeException)

        val outcome = save()

        val row = rows().single()
        assertEquals(SaveOutcome.Queued(row.localId), outcome)
        h.sender.drainQueue()
        assertEquals(listOf(row.idempotencyKey), h.sent.map { it.key })
        assertEquals(emptyList<PendingWrite>(), rows())
    }

    /** Issue #4419: nobody owns the queue meanwhile, so nothing new may be added to it. */
    @Test
    fun `a save goes direct while another user's removal is owed`() = h.run {
        h.signIn()
        h.manager.clearSession(retainOutbox = true)
        h.cleanupFails = true
        h.manager.setSession(QueueEngineHarness.URL, "jwt-2", SessionState(userId = 2))
        directSaves()

        assertEquals(SaveOutcome.Saved(Note(id = 5)), save())

        coVerify(exactly = 1) { h.notes.create(42, note, "form-1") }
        assertEquals(0, h.dao.countByOwner("p1:2"))
        assertEquals(emptyList<Sent>(), h.sent)
    }

    @Test
    fun `items of another user or address are not listed`() = h.run {
        h.signIn()
        h.insert(pendingWrite("mine"))
        h.insert(pendingWrite("theirs", ownerKey = "p1:2"))
        h.insert(pendingWrite("moved").copy(serverUrl = "https://old.example.test"))
        h.insert(pendingWrite("odd", createdAt = 2_000).copy(body = "not json"))

        assertEquals(listOf("mine"), h.repository.observeItems().first().map { it.localId })

        h.manager.clearSession(retainOutbox = true)
        assertEquals(emptyList<String>(), h.repository.observeItems().first().map { it.localId })
    }

    // --- issue #4417: the database opens, but an operation on it fails -------------

    @Test
    fun `a note that cannot be stored is saved directly`() = h.run {
        h.signIn()
        h.refuse("INSERT")
        directSaves()

        val outcome = save()
        advanceUntilIdle()

        assertEquals(SaveOutcome.Saved(Note(id = 5)), outcome)
        coVerify(exactly = 1) { h.notes.create(42, note, "form-1") }
        assertEquals("no queued send", emptyList<Sent>(), h.sent)
        assertEquals(emptyList<PendingWrite>(), rows())
        h.assertLoggedTypeOnly()
    }

    @Test
    fun `an item that cannot be stored offline is refused, so the form keeps it`() = h.run {
        h.signIn()
        h.online = false
        h.refuse("INSERT")
        directSaves(Result.failure(IOException("offline")))
        coEvery { h.activities.create(any(), any()) } returns
            Result.failure(IOException("offline"))

        val savedNote = save()
        val savedActivity =
            h.repository.createActivity(listOf(ann), ActivityInput(title = "Call"), "form-2")

        assertTrue((savedNote as SaveOutcome.Refused).error is ApiError.Network)
        assertTrue((savedActivity as SaveOutcome.Refused).error is ApiError.Network)
    }

    @Test
    fun `a queue that cannot be counted saves directly`() = h.run {
        h.signIn()
        h.dropQueue()
        directSaves()

        assertEquals(SaveOutcome.Saved(Note(id = 5)), save())
        coVerify(exactly = 1) { h.notes.create(42, note, "form-1") }
    }

    @Test
    fun `a refusal is still returned when its item cannot be removed`() = h.run {
        h.signIn()
        h.refuse("DELETE")
        h.answer = { refusal() }

        val outcome = save()

        assertEquals(400, ((outcome as SaveOutcome.Refused).error as ApiError.Client).code)
        assertEquals(PendingWriteState.FAILED, rows().single().state)
        h.assertLoggedTypeOnly()
    }

    @Test
    fun `items that cannot be read are listed as none`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        h.dropQueue()

        assertEquals(emptyList<UnsentItem>(), h.repository.observeItems().first())
        h.assertReadFailureLoggedTypeOnly()
    }

    @Test
    fun `held items that cannot be read are not asked about`() = h.run {
        h.signIn()
        h.insert(pendingWrite().copy(serverUrl = "https://old.example.test"))
        assertEquals(1, h.repository.observeHeld().first()?.items?.size)
        h.dropQueue()

        assertNull(h.repository.observeHeld().first())
        h.assertReadFailureLoggedTypeOnly()
    }

    @Test
    fun `a list that stops being readable becomes empty and still follows the session`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        val seen = mutableListOf<List<String>>()
        val collector = launch {
            h.repository.observeItems().collect { items -> seen += items.map { it.localId } }
        }
        advanceUntilIdle()
        assertEquals(listOf(listOf("w1")), seen)

        // The change makes the open query run again, on a table that is gone by then.
        h.insert(pendingWrite("w2"))
        h.dropQueue()
        advanceUntilIdle()

        assertEquals(emptyList<String>(), seen.last())
        assertTrue("still collecting", collector.isActive)
        collector.cancelAndJoin()
    }

    @Test
    fun `a cancelled read is not taken for an empty list`() = h.run {
        h.signIn()
        h.insert(pendingWrite().copy(body = "not json"))
        // Read while the unreadable row is moved, inside the query's flow.
        h.clock.onRead = { throw CancellationException("left") }
        val seen = mutableListOf<Any?>()

        val items = launch { h.repository.observeItems().collect { seen.add(it) } }
        val held = launch { h.repository.observeHeld().collect { seen.add(it) } }
        advanceUntilIdle()

        assertEquals(emptyList<Any?>(), seen)
        items.cancelAndJoin()
        held.cancelAndJoin()
    }
}
