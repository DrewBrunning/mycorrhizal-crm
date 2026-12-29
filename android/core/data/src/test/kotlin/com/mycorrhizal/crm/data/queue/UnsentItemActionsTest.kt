package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.domain.repository.EditOutcome
import com.mycorrhizal.crm.domain.repository.MatchResult
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.ContactNotesResponse
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.QueuedCreateOutcome
import io.mockk.coEvery
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UnsentItemActionsTest {

    private val h = QueueEngineHarness()
    private val bo = UnsentContact(7, "Bo")
    private val edited = NoteInput(content = "new text", date = "2026-03-05", contactId = 7)

    @After
    fun tearDown() = h.close()

    private val refusedRow = pendingWrite(state = PendingWriteState.FAILED).copy(
        failure = """{"status":404}""",
        serverErrors = 3,
        nextAttemptAt = 99
    )
    private val neverSent = pendingWrite().copy(serverErrors = 2, nextAttemptAt = 99)
    private val maybeSent = pendingWrite().copy(
        firstSentAt = h.clock.now.toEpochMilli() - 1_000,
        keyWindowHours = 24,
        serverErrors = 2,
        nextAttemptAt = Long.MAX_VALUE
    )
    private val review = maybeSent.copy(state = PendingWriteState.NEEDS_REVIEW)

    private suspend fun given(row: PendingWrite, online: Boolean = false) {
        h.signIn()
        h.online = online
        h.insert(row)
    }

    private suspend fun recovery() =
        h.db.recoveryDao().observeByOwner(QueueEngineHarness.OWNER).first()

    private suspend fun save() = h.repository.saveEdit("w1", listOf(bo), edited, null)

    @Test
    fun `only a never-sent or refused item can be edited`() = h.run {
        h.signIn()
        h.online = false
        listOf(neverSent to true, refusedRow to true, maybeSent to false, review to false)
            .forEachIndexed { index, (row, editable) ->
                h.insert(row.copy(localId = "r$index"))
                val item = h.repository.beginEdit("r$index")
                assertEquals("row $index", editable, item != null)
                assertEquals("row $index", editable, h.holds.isHeld("r$index"))
                assertEquals(
                    "row $index",
                    if (editable) EditOutcome.SAVED else EditOutcome.CHANGED,
                    h.repository.saveEdit("r$index", listOf(bo), edited, null)
                )
            }
        assertNull(h.repository.beginEdit("gone"))
        assertEquals(
            EditOutcome.CHANGED,
            h.repository.saveEdit("gone", listOf(bo), edited, null)
        )
    }

    @Test
    fun `an edit replaces the row under a new key and clears its history`() = h.run {
        given(refusedRow.copy(firstSentAt = 5, keyWindowHours = 24))

        assertEquals(EditOutcome.SAVED, save())

        val row = h.row()!!
        assertEquals(refusedRow.createdAt, row.createdAt)
        assertEquals("/api/v1/contacts/7/notes", row.path)
        assertEquals("""{"content":"new text","date":"2026-03-05","contact_id":7}""", row.body)
        assertEquals("""[{"id":7,"name":"Bo"}]""", row.contacts)
        assertEquals("2026-03-05", row.entryDate)
        assertNotEquals(refusedRow.idempotencyKey, row.idempotencyKey)
        assertEquals(PendingWriteState.PENDING, row.state)
        assertNull(row.firstSentAt)
        assertNull(row.keyWindowHours)
        assertNull(row.nextAttemptAt)
        assertNull(row.failure)
        assertEquals(0, row.serverErrors)
        assertEquals(emptyList<RecoveryEntry>(), recovery())
        assertEquals(emptyList<Sent>(), h.sent)
    }

    @Test
    fun `an edit of the wrong kind writes nothing`() = h.run {
        given(neverSent)

        listOf(ActivityInput(title = "x"), null).forEach { activity ->
            assertEquals(
                "$activity",
                EditOutcome.CHANGED,
                h.repository.saveEdit("w1", emptyList(), null, activity)
            )
        }

        assertEquals(neverSent, h.row())
    }

    @Test
    fun `an activity can be edited`() = h.run {
        given(neverSent.copy(kind = QueueKind.ACTIVITY, body = """{"title":"a"}"""))

        assertEquals(
            EditOutcome.SAVED,
            h.repository.saveEdit("w1", listOf(bo), null, ActivityInput(title = "b"))
        )

        assertEquals("/api/v1/activities", h.row()!!.path)
        assertTrue(h.row()!!.body.contains(""""title":"b""""))
    }

    @Test
    fun `an edit is sent at once, and a refusal leaves the row failed`() = h.run {
        given(neverSent, online = true)
        h.answer = {
            QueuedCreateOutcome.Refused(ApiError.Client(400, "bad"), keyReused = false)
        }
        h.repository.beginEdit("w1")

        assertEquals(EditOutcome.SAVED, save())

        assertEquals(1, h.sent.size)
        assertEquals(PendingWriteState.FAILED, h.row()!!.state)
    }

    @Test
    fun `try again keeps the key, the bytes and the server error count`() = h.run {
        given(refusedRow, online = true)
        h.answer = { QueuedCreateOutcome.Uncertain(serverError = false) }

        assertTrue(h.repository.tryAgain("w1"))
        advanceUntilIdle()

        assertEquals(Sent(refusedRow.path, refusedRow.body, "key-w1"), h.sent.single())
        assertEquals(3, h.row()!!.serverErrors)
        assertNull(h.row()!!.failure)
    }

    @Test
    fun `try again is for refused and maybe-sent items only`() = h.run {
        h.signIn()
        h.online = false
        val reused = refusedRow.copy(
            failure = """{"status":422,"errorCode":"IDEMPOTENCY_KEY_REUSED"}"""
        )
        listOf(maybeSent to true, neverSent to false, review to false, reused to false)
            .forEachIndexed { index, (row, allowed) ->
                h.insert(row.copy(localId = "r$index"))
                assertEquals("row $index", allowed, h.repository.tryAgain("r$index"))
            }
        assertFalse(h.repository.tryAgain("gone"))
        assertNull(h.row("r0")!!.nextAttemptAt)
        assertEquals(maybeSent.firstSentAt, h.row("r0")!!.firstSentAt)
    }

    @Test
    fun `a failed item past the retry window becomes needs review`() = h.run {
        given(refusedRow.copy(firstSentAt = 0, keyWindowHours = 24), online = true)

        assertTrue(h.repository.tryAgain("w1"))
        advanceUntilIdle()

        assertEquals(PendingWriteState.NEEDS_REVIEW, h.row()!!.state)
        assertEquals(emptyList<Sent>(), h.sent)
    }

    @Test
    fun `send again starts over under a new key`() = h.run {
        given(review)

        assertTrue(h.repository.sendAgain("w1"))

        val row = h.row()!!
        assertNotEquals("key-w1", row.idempotencyKey)
        assertEquals(PendingWriteState.PENDING, row.state)
        assertEquals(review.body, row.body)
        assertNull(row.firstSentAt)
        assertNull(row.keyWindowHours)
        assertNull(row.nextAttemptAt)
        assertEquals(0, row.serverErrors)
        assertFalse("only needs-review items", h.repository.sendAgain("w1"))
        assertFalse(h.repository.sendAgain("gone"))
    }

    @Test
    fun `discard moves the item to possible losses from any state`() = h.run {
        h.signIn()
        val rows = listOf(neverSent, maybeSent, refusedRow, review)
        rows.forEachIndexed { index, row ->
            h.insert(row.copy(localId = "r$index"))
            assertTrue(h.repository.discard("r$index"))
            assertNull(h.row("r$index"))
        }

        val lost = recovery().sortedBy { it.sourceId }
        assertEquals(listOf("r0", "r1", "r2", "r3"), lost.map { it.sourceId })
        assertEquals(listOf(false, true, false, true), lost.map { it.mayHaveBeenSent })
        assertTrue(lost.all { it.seen && it.source == RecoverySource.QUEUE })
        assertTrue(
            lost.all { it.reason == RecoveryReason.DISCARDED && it.content == neverSent.body }
        )
    }

    @Test
    fun `discarding an item that was sent meanwhile records nothing`() = h.run {
        given(neverSent)
        h.dao.deleteById(QueueEngineHarness.OWNER, "w1")

        assertFalse(h.repository.discard("w1"))
        assertEquals(emptyList<RecoveryEntry>(), recovery())
    }

    @Test
    fun `a discard that cannot remove the row records nothing`() = h.run {
        given(neverSent)
        h.refuse("DELETE")

        assertFalse(h.repository.discard("w1"))

        assertEquals(neverSent, h.row())
        assertEquals(emptyList<RecoveryEntry>(), recovery())
        h.assertLoggedTypeOnly()
    }

    @Test
    fun `another user's or address's item is out of reach`() = h.run {
        h.signIn()
        h.insert(pendingWrite("theirs", ownerKey = "p1:2"))
        h.insert(pendingWrite("moved").copy(serverUrl = "https://old.example.test"))

        listOf("theirs", "moved").forEach {
            assertNull(h.repository.beginEdit(it))
            assertFalse(h.repository.discard(it))
            assertEquals(MatchResult.UNKNOWN, h.repository.findMatch(it))
        }
    }

    @Test
    fun `a row left sending by a dead process counts as maybe sent`() = h.run {
        given(maybeSent.copy(state = PendingWriteState.SENDING))

        assertNull(h.repository.beginEdit("w1"))
        assertTrue(h.repository.tryAgain("w1"))
    }

    @Test
    fun `finding a match never removes the item`() = h.run {
        given(review)
        coEvery {
            h.apiClient.listContactNotes(any(), any(), any(), any(), any(), any(), any())
        } returns Result.success(
            ContactNotesResponse(listOf(Note(content = "hello", contactId = 42)))
        )

        assertEquals(MatchResult.MATCH, h.repository.findMatch("w1"))

        assertNotNull(h.row())
    }

    // --- issue #4417: the database opens, but an operation on it fails -------------

    @Test
    fun `an edit that cannot be stored changes nothing and stays held`() = h.run {
        given(refusedRow, online = true)
        assertNotNull(h.repository.beginEdit("w1"))
        h.refuse("UPDATE")

        assertEquals(EditOutcome.FAILED, save())
        advanceUntilIdle()

        assertEquals(refusedRow, h.row())
        assertTrue("the editor is still open", h.holds.isHeld("w1"))
        assertEquals(emptyList<Sent>(), h.sent)
        h.assertLoggedTypeOnly()
    }

    @Test
    fun `an edit that could not be stored can be saved again`() = h.run {
        given(refusedRow)
        assertNotNull(h.repository.beginEdit("w1"))
        h.refuse("UPDATE")
        assertEquals(EditOutcome.FAILED, save())

        h.allow("UPDATE")

        assertEquals(EditOutcome.SAVED, save())
        assertEquals("""{"content":"new text","date":"2026-03-05","contact_id":7}""", h.row()?.body)
    }

    @Test
    fun `a retry that cannot be stored sends nothing`() = h.run {
        given(refusedRow, online = true)
        h.insert(review.copy(localId = "w2"))
        h.refuse("UPDATE")

        assertFalse(h.repository.tryAgain("w1"))
        assertFalse(h.repository.sendAgain("w2"))
        advanceUntilIdle()

        assertEquals(emptyList<Sent>(), h.sent)
        assertEquals(refusedRow, h.row())
    }

    @Test
    fun `an item that cannot be read counts as absent`() = h.run {
        given(neverSent)
        h.dropQueue()

        assertNull(h.repository.beginEdit("w1"))
        assertFalse(h.holds.isHeld("w1"))
        assertEquals(EditOutcome.FAILED, save())
        assertFalse(h.repository.tryAgain("w1"))
        assertFalse(h.repository.sendAgain("w1"))
        assertFalse(h.repository.discard("w1"))
        assertFalse(h.repository.discardHeld("w1"))
        assertEquals(MatchResult.UNKNOWN, h.repository.findMatch("w1"))
    }

    @Test
    fun `held items that cannot be released stay held and nothing is sent`() = h.run {
        val old = "https://old.example.test"
        given(neverSent.copy(serverUrl = old))
        h.refuse("UPDATE")
        val scheduled = h.scheduled

        h.repository.releaseHeld(old, QueueEngineHarness.URL)
        advanceUntilIdle()

        assertEquals(old, h.row()!!.serverUrl)
        assertEquals(scheduled, h.scheduled)
        h.assertLoggedTypeOnly()
    }

    @Test
    fun `a cancellation is not taken for a database failure`() = h.run {
        given(neverSent)
        h.clock.onRead = { throw CancellationException("left") }

        val outcome = runCatching { h.repository.discard("w1") }

        assertTrue("$outcome", outcome.exceptionOrNull() is CancellationException)
        h.clock.onRead = {}
        assertEquals(neverSent, h.row())
    }
}
