package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.domain.repository.EditOutcome
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.model.network.ServerHealth
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.QueuedCreateKind
import com.mycorrhizal.crm.network.QueuedCreateOutcome
import io.mockk.coEvery
import io.mockk.coVerify
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PendingWriteSenderTest {

    private val h = QueueEngineHarness()

    @After
    fun tearDown() = h.close()

    private fun now() = h.clock.now.toEpochMilli()

    /** A row that may have reached the server an hour ago, with one 5xx behind it. */
    private fun maybeSent() = pendingWrite().copy(
        firstSentAt = now() - Duration.ofHours(1).toMillis(),
        keyWindowHours = 8,
        serverErrors = 1
    )

    private fun send(
        start: PendingWrite,
        outcome: QueuedCreateOutcome
    ): Pair<SendResult, PendingWrite?> {
        var result: SendResult = SendResult.Kept()
        var row: PendingWrite? = null
        h.run {
            h.db.clearAllTables()
            h.signIn()
            h.insert(start)
            h.answer = { outcome }
            result = h.sender.sendNow("w1")
            row = h.row()
        }
        return result to row
    }

    /** `firstSentAt` is cleared only when this attempt was the only possible send. */
    private fun assertClearedOnlyIfFirst(
        outcome: QueuedCreateOutcome,
        state: String,
        result: SendResult
    ) {
        val (fresh, freshRow) = send(pendingWrite(), outcome)
        assertEquals(result, fresh)
        assertEquals(state, freshRow!!.state)
        assertNull(freshRow.firstSentAt)
        assertNull(freshRow.keyWindowHours)

        val before = maybeSent()
        val (old, oldRow) = send(before, outcome)
        assertEquals(result, old)
        assertEquals(state, oldRow!!.state)
        assertEquals(before.firstSentAt, oldRow.firstSentAt)
        assertEquals(before.keyWindowHours, oldRow.keyWindowHours)
        assertEquals(1, oldRow.serverErrors)
    }

    private fun assertKept(outcome: QueuedCreateOutcome, state: String, result: SendResult) {
        val (fresh, freshRow) = send(pendingWrite(), outcome)
        assertEquals(result, fresh)
        assertEquals(state, freshRow!!.state)
        assertEquals(now(), freshRow.firstSentAt)
        assertEquals(24, freshRow.keyWindowHours)

        val before = maybeSent()
        val (old, oldRow) = send(before, outcome)
        assertEquals(result, old)
        assertEquals(state, oldRow!!.state)
        assertEquals(before.firstSentAt, oldRow.firstSentAt)
        assertEquals(before.keyWindowHours, oldRow.keyWindowHours)
    }

    @Test
    fun `a saved note is mirrored and removed`() {
        listOf(pendingWrite(), null).forEach { start ->
            val (result, row) = send(start ?: maybeSent(), h.savedNote(7))
            assertEquals(7, (result as SendResult.SavedNote).note.id)
            assertNull(row)
        }
        coVerify(exactly = 2) { h.notes.mirrorCreated(match { it.id == 7 }, 42, any()) }
    }

    @Test
    fun `a saved activity is mirrored and removed`() {
        val start = pendingWrite().copy(
            kind = QueueKind.ACTIVITY,
            path = "/api/v1/activities"
        )
        val (result, row) = send(start, h.savedActivity(9))

        assertEquals(9, (result as SendResult.SavedActivity).activity.id)
        assertNull(row)
        coVerify { h.activities.mirrorCreated(any<Activity>(), any()) }
        coVerify {
            h.apiClient.sendQueuedCreate(
                QueuedCreateKind.ACTIVITY,
                start.path,
                start.body,
                start.idempotencyKey
            )
        }
    }

    @Test
    fun `not transmitted stays pending and ends the pass`() = assertClearedOnlyIfFirst(
        QueuedCreateOutcome.NotTransmitted,
        PendingWriteState.PENDING,
        SendResult.Kept(endsPass = true)
    )

    @Test
    fun `retry later stays pending and ends the pass`() = assertClearedOnlyIfFirst(
        QueuedCreateOutcome.RetryLater,
        PendingWriteState.PENDING,
        SendResult.Kept(endsPass = true)
    )

    @Test
    fun `unauthorized stays pending and ends the pass`() = assertClearedOnlyIfFirst(
        QueuedCreateOutcome.Unauthorized,
        PendingWriteState.PENDING,
        SendResult.Kept(endsPass = true)
    )

    @Test
    fun `an uncertain answer keeps the doubt`() = assertKept(
        QueuedCreateOutcome.Uncertain(serverError = false),
        PendingWriteState.PENDING,
        SendResult.Kept()
    )

    @Test
    fun `an attempt still running on the server keeps the doubt`() = assertKept(
        QueuedCreateOutcome.InProgress,
        PendingWriteState.PENDING,
        SendResult.Kept()
    )

    @Test
    fun `a 5xx keeps the doubt, counts and backs off`() {
        val outcome = QueuedCreateOutcome.Uncertain(serverError = true)
        assertKept(outcome, PendingWriteState.PENDING, SendResult.Kept())

        val (_, fresh) = send(pendingWrite(), outcome)
        assertEquals(1, fresh!!.serverErrors)
        assertEquals(now() + Duration.ofMinutes(15).toMillis(), fresh.nextAttemptAt)
        val (_, second) = send(maybeSent(), outcome)
        assertEquals(2, second!!.serverErrors)
        assertEquals(now() + Duration.ofMinutes(30).toMillis(), second.nextAttemptAt)
    }

    @Test
    fun `the backoff stops growing at four hours`() {
        listOf(3 to 120L, 4 to 240L, 200 to 240L).forEach { (before, minutes) ->
            val (_, row) = send(
                pendingWrite().copy(serverErrors = before),
                QueuedCreateOutcome.Uncertain(serverError = true)
            )
            assertEquals(now() + Duration.ofMinutes(minutes).toMillis(), row!!.nextAttemptAt)
        }
    }

    @Test
    fun `an unavailable result needs review`() = assertKept(
        QueuedCreateOutcome.ResultUnavailable,
        PendingWriteState.NEEDS_REVIEW,
        SendResult.Kept()
    )

    @Test
    fun `a refusal fails the row with its codes and clears only a first send`() {
        val error = ApiError.Client(
            404,
            "Contact not found",
            reason = ErrorReason("not_found", mapOf("id" to 42.0)),
            errorCode = "NOT_FOUND"
        )
        val outcome = QueuedCreateOutcome.Refused(error, keyReused = false)
        assertClearedOnlyIfFirst(outcome, PendingWriteState.FAILED, SendResult.Refused(error))

        val (_, row) = send(pendingWrite(), outcome)
        val item = h.codec.item(row!!)!!
        val failure = item.failure as ApiError.Client
        assertEquals(404, failure.code)
        assertEquals("NOT_FOUND", failure.errorCode)
        assertEquals(error.reason, failure.reason)
        assertTrue(item.canRetryFailure)
        assertTrue("the server's text is not stored", "Contact not found" !in row.failure!!)
    }

    @Test
    fun `a reused key fails for good and keeps the doubt`() {
        val error = ApiError.Client(422, "reused", errorCode = "IDEMPOTENCY_KEY_REUSED")
        val outcome = QueuedCreateOutcome.Refused(error, keyReused = true)
        assertKept(outcome, PendingWriteState.FAILED, SendResult.Refused(error))

        val (_, row) = send(pendingWrite(), outcome)
        assertEquals(false, h.codec.item(row!!)!!.canRetryFailure)
    }

    @Test
    fun `the first send is stored before the request leaves`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        var during: PendingWrite? = null
        h.answer = {
            during = h.row()
            h.savedNote()
        }

        h.sender.sendNow("w1")

        assertEquals(now(), during!!.firstSentAt)
        assertEquals(24, during!!.keyWindowHours)
        assertEquals(PendingWriteState.SENDING, during!!.state)
        assertEquals(listOf(Sent(during!!.path, during!!.body, during!!.idempotencyKey)), h.sent)
    }

    @Test
    fun `rows of another owner or another address are not sent`() = h.run {
        h.signIn()
        h.insert(pendingWrite("w1", ownerKey = "p1:2"))
        h.insert(pendingWrite("w2").copy(serverUrl = "https://other.example.test"))

        h.sender.sendNow("w1")
        h.sender.sendNow("w2")

        assertEquals(emptyList<Sent>(), h.sent)
        assertNull(h.row("w2")!!.firstSentAt)
    }

    @Test
    fun `nothing is sent while signed out`() = h.run {
        h.manager.init()
        h.insert(pendingWrite())

        assertEquals(SendResult.Kept(endsPass = true), h.sender.sendNow("w1"))
        assertEquals(emptyList<Sent>(), h.sent)
    }

    @Test
    fun `a row left sending by a dead process is sent again and still counts as sent`() = h.run {
        h.signIn()
        val left = maybeSent().copy(state = PendingWriteState.SENDING)
        h.insert(left)
        h.answer = { QueuedCreateOutcome.NotTransmitted }

        h.sender.sendNow("w1")

        assertEquals(left.idempotencyKey, h.sent.single().key)
        assertEquals(PendingWriteState.PENDING, h.row()!!.state)
        assertEquals(left.firstSentAt, h.row()!!.firstSentAt)
    }

    @Test
    fun `an item open in an editor is left alone`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        h.holds.hold("w1")

        h.sender.sendNow("w1")
        assertEquals(emptyList<Sent>(), h.sent)

        h.holds.release("w1")
        h.sender.sendNow("w1")
        assertEquals(1, h.sent.size)
    }

    @Test
    fun `a row past its window needs review instead of being sent`() = h.run {
        h.signIn()
        h.insert(
            maybeSent().copy(
                firstSentAt = now() - Duration.ofHours(23).toMillis(),
                keyWindowHours = 24
            )
        )

        h.sender.sendNow("w1")

        assertEquals(emptyList<Sent>(), h.sent)
        assertEquals(PendingWriteState.NEEDS_REVIEW, h.row()!!.state)
    }

    @Test
    fun `a sent row needs review when the server stops saying how long it keeps keys`() = h.run {
        h.signIn(retentionHours = null)
        h.retention = null
        h.insert(maybeSent())

        h.sender.sendNow("w1")

        assertEquals(PendingWriteState.NEEDS_REVIEW, h.row()!!.state)
    }

    @Test
    fun `failed and needs review rows are not sent by a pass`() = h.run {
        h.signIn()
        h.insert(pendingWrite("w1", state = PendingWriteState.FAILED))
        h.insert(pendingWrite("w2", state = PendingWriteState.NEEDS_REVIEW))

        h.sender.drainQueue()

        assertEquals(emptyList<Sent>(), h.sent)
    }

    @Test
    fun `a crash after mirroring replays with the same key and bytes`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        var crash = true
        coEvery { h.notes.mirrorCreated(any(), any(), any()) } coAnswers {
            if (crash) error("killed")
        }

        assertNotNull(runCatching { h.sender.sendNow("w1") }.exceptionOrNull())
        assertEquals(PendingWriteState.SENDING, h.row()!!.state)
        assertEquals(now(), h.row()!!.firstSentAt)

        crash = false
        h.sender.sendNow("w1")

        assertEquals(h.sent[0], h.sent[1])
        assertNull(h.row())
    }

    @Test
    fun `a refusal a pass recorded first still reaches the saving form`() = h.run {
        h.signIn()
        val error = ApiError.Client(400, "bad", errorCode = "VALIDATION_ERROR")
        h.insert(
            pendingWrite(state = PendingWriteState.FAILED).copy(failure = h.codec.failure(error))
        )

        val result = h.sender.sendNow("w1") as SendResult.Refused

        assertEquals("VALIDATION_ERROR", (result.error as ApiError.Client).errorCode)
        assertEquals(emptyList<Sent>(), h.sent)
    }

    @Test
    fun `nothing the user typed reaches the log`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        h.answer = {
            QueuedCreateOutcome.Refused(ApiError.Client(400, "secret detail"), keyReused = false)
        }
        ShadowLog.clear()

        h.sender.drainQueue()

        val logged = ShadowLog.getLogs()
            .filter { it.tag == "PendingWriteSender" }
            .joinToString("\n") { it.msg }
        assertTrue(logged, "w1 note: Refused" in logged)
        listOf("hello", "Ann", "/api/", "secret").forEach { assertTrue(logged, it !in logged) }
    }

    @Test
    fun `the mirror is told the session it was sent in`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        val epoch = h.guard.epoch()

        h.sender.sendNow("w1")

        coVerify { h.notes.mirrorCreated(any(), 42, epoch) }
    }

    @Test
    fun `an item being edited is skipped until the editor closes`() = h.run {
        h.signIn()
        h.insert(pendingWrite("held"))
        h.insert(pendingWrite("other", createdAt = 2_000))
        h.repository.beginEdit("held")

        h.sender.drainQueue()

        assertEquals(listOf("key-other"), h.sent.map { it.key })

        h.repository.endEdit("held")
        h.sender.drainQueue()

        assertEquals(listOf("key-other", "key-held"), h.sent.map { it.key })
    }

    // Issue #4414: a row this build cannot decode goes to the possible losses, never to the server.

    private val unreadable = listOf(
        pendingWrite().copy(body = "{typed text"),
        pendingWrite().copy(contacts = "garbage")
    )

    private suspend fun losses() =
        h.db.recoveryDao().observeByOwner(QueueEngineHarness.OWNER).first()

    private fun assertMovedUnsent(row: PendingWrite, send: suspend () -> Unit) = h.run {
        h.db.clearAllTables()
        h.signIn()
        h.insert(row)

        send()

        assertEquals("never sent", emptyList<Sent>(), h.sent)
        assertNull(h.row())
        val lost = losses().single()
        assertEquals("w1", lost.sourceId)
        assertEquals(RecoveryReason.UNREADABLE, lost.reason)
        assertEquals(false, lost.seen)
        assertEquals(row.body, lost.content)
        assertEquals(row.firstSentAt != null, lost.mayHaveBeenSent)
    }

    @Test
    fun `a pass moves an unreadable row to the losses without sending it`() =
        unreadable.forEach { row -> assertMovedUnsent(row) { h.sender.drainQueue() } }

    @Test
    fun `sending an unreadable row now moves it to the losses`() = unreadable.forEach { row ->
        assertMovedUnsent(row) { assertEquals(SendResult.Kept(), h.sender.sendNow("w1")) }
    }

    @Test
    fun `an unreadable row left sending by a dead process may have been sent`() {
        val left = maybeSent().copy(body = "{typed text", state = PendingWriteState.SENDING)

        assertMovedUnsent(left) { h.sender.drainQueue() }
    }

    @Test
    fun `an unreadable row does not stop the rest of the pass`() = h.run {
        h.signIn()
        h.insert(pendingWrite("bad").copy(body = "{typed text"))
        h.insert(pendingWrite("good", createdAt = 2_000))

        h.sender.drainQueue()

        assertEquals(listOf("key-good"), h.sent.map { it.key })
        assertEquals(listOf("bad"), losses().map { it.sourceId })
    }

    @Test
    fun `an unreadable row that cannot be moved is kept and still not sent`() = h.run {
        h.signIn()
        val row = unreadable.first()
        h.insert(row)
        h.db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER no_losses BEFORE INSERT ON recovery_entries " +
                "BEGIN SELECT RAISE(ABORT, 'disk full'); END"
        )

        assertEquals(SendResult.Kept(), h.sender.sendNow("w1"))
        h.sender.drainQueue()

        assertEquals(emptyList<Sent>(), h.sent)
        assertEquals(row, h.row())
        assertEquals(emptyList<RecoveryEntry>(), losses())
    }

    // Issue #4416: a repeat the user asks for obeys the retention the server advertises now.

    /** Safe to repeat under the 720 hours it was sent with, but not under 24. */
    private fun sentThirtyHoursAgo() = pendingWrite().copy(
        firstSentAt = now() - Duration.ofHours(30).toMillis(),
        keyWindowHours = 720
    )

    @Test
    fun `sending now obeys a retention lowered since the first send`() = h.run {
        h.signIn(retentionHours = 720)
        h.insert(sentThirtyHoursAgo())
        h.retention = 24

        assertEquals(SendResult.Kept(), h.sender.sendNow("w1"))

        assertEquals(emptyList<Sent>(), h.sent)
        assertEquals(PendingWriteState.NEEDS_REVIEW, h.row()!!.state)
        assertEquals(1, h.healthCalls)
        assertEquals(24, h.manager.queueOwner()!!.retentionHours)
    }

    @Test
    fun `trying again obeys a retention lowered since the first send`() = h.run {
        h.signIn(retentionHours = 720)
        h.insert(sentThirtyHoursAgo())
        h.retention = 24

        assertTrue(h.repository.tryAgain("w1"))
        advanceUntilIdle()

        assertEquals(emptyList<Sent>(), h.sent)
        assertEquals(PendingWriteState.NEEDS_REVIEW, h.row()!!.state)
        assertEquals(1, h.healthCalls)
    }

    @Test
    fun `a row that may have been sent is left unchanged when the server does not answer`() =
        h.run {
            h.signIn(retentionHours = 720)
            val row = sentThirtyHoursAgo()
            h.insert(row)
            h.healthFails = true

            assertEquals(SendResult.Kept(), h.sender.sendNow("w1"))

            assertEquals(emptyList<Sent>(), h.sent)
            assertEquals(row, h.row())
            assertEquals(720, h.manager.queueOwner()!!.retentionHours)
        }

    @Test
    fun `a repeat still inside the advertised retention is sent with the same key`() = h.run {
        h.signIn(retentionHours = 720)
        h.insert(sentThirtyHoursAgo())
        h.retention = 48

        h.sender.sendNow("w1")

        assertEquals(1, h.healthCalls)
        assertEquals(48, h.manager.queueOwner()!!.retentionHours)
        assertEquals(listOf("key-w1"), h.sent.map { it.key })
        assertNull(h.row())
    }

    @Test
    fun `a first send asks only for the save`() = h.run {
        h.signIn()
        h.insert(pendingWrite())

        h.sender.sendNow("w1")

        assertEquals(1, h.sent.size)
        assertEquals(0, h.healthCalls)
    }

    @Test
    fun `an edited row is a first send again`() = h.run {
        h.signIn(retentionHours = 720)
        h.insert(sentThirtyHoursAgo().copy(state = PendingWriteState.FAILED))
        h.retention = 24

        assertEquals(
            EditOutcome.SAVED,
            h.repository.saveEdit("w1", emptyList(), NoteInput(content = "new"), null)
        )

        assertEquals(1, h.sent.size)
        assertTrue(h.sent.single().key != "key-w1")
        assertEquals(0, h.healthCalls)
    }

    @Test
    fun `a slow health answer does not hold up a sign-out`() = h.run {
        h.signIn(retentionHours = 720)
        h.insert(sentThirtyHoursAgo())
        coEvery { h.apiClient.getHealth() } coAnswers {
            delay(30_000)
            Result.success(ServerHealth(idempotencyRetentionHours = 720))
        }
        val start = currentTime
        var signedOutAfter = -1L

        launch { h.sender.sendNow("w1") }
        testScheduler.advanceTimeBy(500)
        launch {
            h.manager.clearSession(retainOutbox = true)
            signedOutAfter = currentTime - start
        }
        advanceUntilIdle()

        coVerify(exactly = 1) { h.apiClient.getHealth() }
        assertEquals(500L, signedOutAfter)
        assertEquals("signed out before the answer", emptyList<Sent>(), h.sent)
    }
}
