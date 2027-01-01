package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.data.session.PendingWipeException
import com.mycorrhizal.crm.data.session.SwitchProfileResult
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.ServerHealth
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.QueuedCreateOutcome
import io.mockk.coEvery
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.withTimeout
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
class PendingWriteDrainTest {

    private val h = QueueEngineHarness()

    @After
    fun tearDown() = h.close()

    private fun keys() = h.sent.map { it.key }
    private fun now() = h.clock.now.toEpochMilli()

    private suspend fun insertThree() {
        h.insert(pendingWrite("w3", createdAt = 3))
        h.insert(pendingWrite("w1", createdAt = 1))
        h.insert(pendingWrite("w2", createdAt = 2))
    }

    @Test
    fun `a pass sends oldest first`() = h.run {
        h.signIn()
        insertThree()

        h.sender.drainQueue()

        assertEquals(listOf("key-w1", "key-w2", "key-w3"), keys())
        assertEquals(0, h.dao.countByOwner(QueueEngineHarness.OWNER))
    }

    @Test
    fun `an empty queue asks the server nothing`() = h.run {
        h.signIn()
        h.insert(pendingWrite(state = PendingWriteState.FAILED))

        h.sender.drainQueue()

        assertEquals(0, h.healthCalls)
    }

    @Test
    fun `a failed health check changes nothing`() = h.run {
        h.signIn()
        h.insert(pendingWrite(state = PendingWriteState.SENDING))
        h.healthFails = true

        h.sender.drainQueue()

        assertEquals(emptyList<Sent>(), h.sent)
        assertEquals(PendingWriteState.SENDING, h.row()!!.state)
        assertEquals(24, h.manager.queueOwner()!!.retentionHours)
    }

    @Test
    fun `the pass records the advertised retention and obeys a lowered one`() = h.run {
        h.signIn()
        h.insert(
            pendingWrite().copy(
                firstSentAt = now() - Duration.ofHours(5).toMillis(),
                keyWindowHours = 24
            )
        )
        h.retention = 4

        h.sender.drainQueue()

        assertEquals(4, h.manager.queueOwner()!!.retentionHours)
        assertEquals(PendingWriteState.NEEDS_REVIEW, h.row()!!.state)
        assertEquals(emptyList<Sent>(), h.sent)
    }

    @Test
    fun `no connection, 401 and 429 end the pass`() {
        listOf(
            QueuedCreateOutcome.NotTransmitted,
            QueuedCreateOutcome.Unauthorized,
            QueuedCreateOutcome.RetryLater
        ).forEach { outcome ->
            h.run {
                h.db.clearAllTables()
                h.sent.clear()
                h.signIn()
                insertThree()
                h.answer = { outcome }

                h.sender.drainQueue()

                assertEquals("$outcome", listOf("key-w1"), keys())
            }
        }
    }

    @Test
    fun `one bad item does not block the rest`() = h.run {
        h.signIn()
        insertThree()
        h.answer = {
            if (it.key == "key-w1") {
                QueuedCreateOutcome.Refused(ApiError.Client(400, "bad"), keyReused = false)
            } else {
                h.savedNote()
            }
        }

        h.sender.drainQueue()

        assertEquals(listOf("key-w1", "key-w2", "key-w3"), keys())
        assertEquals(PendingWriteState.FAILED, h.row("w1")!!.state)
        assertNull(h.row("w2"))
    }

    @Test
    fun `a row is not retried before its backoff ends`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        h.answer = { QueuedCreateOutcome.Uncertain(serverError = true) }

        h.sender.drainQueue()
        h.clock.advance(Duration.ofMinutes(15).minusMillis(1))
        h.sender.drainQueue()
        assertEquals(1, h.sent.size)

        h.clock.advance(Duration.ofMillis(1))
        h.sender.drainQueue()
        assertEquals(2, h.sent.size)
    }

    @Test
    fun `a server that keeps failing is named after 20 answers and still retried`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        h.retention = 0
        h.answer = { QueuedCreateOutcome.Uncertain(serverError = true) }

        repeat(19) {
            h.sender.drainQueue()
            h.clock.advance(Duration.ofHours(4))
        }
        assertEquals(false, h.codec.item(h.row()!!)!!.serverKeepsFailing)
        h.sender.drainQueue()
        assertEquals(true, h.codec.item(h.row()!!)!!.serverKeepsFailing)

        h.clock.advance(Duration.ofHours(4))
        h.sender.drainQueue()
        assertEquals(21, h.sent.size)
    }

    @Test
    fun `a never sent note is sent once at any age`() = h.run {
        h.signIn()
        h.insert(pendingWrite(createdAt = now() - Duration.ofDays(10).toMillis()))

        h.sender.drainQueue()

        assertEquals(1, h.sent.size)
        assertNull(h.row())
    }

    @Test
    fun `a second pass while one runs is dropped`() = h.run {
        h.signIn()
        insertThree()
        h.answerAfter(1_000, h.savedNote())

        launch { h.sender.drainQueue() }
        launch { h.sender.drainQueue() }
        advanceUntilIdle()

        assertEquals(1, h.healthCalls)
        assertEquals(3, h.sent.size)

        h.sender.drainQueue()
        h.insert(pendingWrite("w4"))
        h.sender.drainQueue()
        assertEquals(2, h.healthCalls)
    }

    @Test
    fun `a pass takes the session gate for each row, not for the whole queue`() = h.run {
        h.signIn()
        insertThree()
        h.answerAfter(1_000, h.savedNote())
        var sentWhenSignedOut = -1

        launch { h.sender.drainQueue() }
        testScheduler.advanceTimeBy(500)
        launch {
            h.manager.clearSession(retainOutbox = true)
            sentWhenSignedOut = h.sent.size
        }
        advanceUntilIdle()

        assertEquals("signing out waits for one row only", 1, sentWhenSignedOut)
        assertEquals(1, h.sent.size)
        assertEquals(2, h.dao.countByOwner(QueueEngineHarness.OWNER))
    }

    /** Issue #4419: the first user's rows are still there when their removal failed. */
    @Test
    fun `a pass sends nothing more once another user has signed in`() = h.run {
        h.signIn()
        insertThree()
        h.answerAfter(1_000, h.savedNote())

        launch { h.sender.drainQueue() }
        testScheduler.advanceTimeBy(500)
        // Both wait for the gate, so the pass finds the second user and never nobody.
        launch { h.manager.clearSession(retainOutbox = true) }
        launch {
            h.manager.setSession(QueueEngineHarness.URL, "jwt-2", SessionState(userId = 2))
        }
        advanceUntilIdle()

        assertEquals("p1:2", h.manager.queueOwner()?.ownerKey)
        assertEquals(listOf("key-w1"), keys())
        assertEquals(pendingWrite("w2", createdAt = 2), h.row("w2"))
        assertEquals(pendingWrite("w3", createdAt = 3), h.row("w3"))
    }

    /** Issue #4416: the wrong server's retention would allow a repeat after its key is gone. */
    @Test
    fun `a retention answered after a profile switch is not saved for the new profile`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        val other = h.manager.addRemoteProfile("other", "https://other.example.test")
        coEvery { h.apiClient.getHealth() } coAnswers {
            delay(1_000)
            Result.success(ServerHealth(idempotencyRetentionHours = 720))
        }

        launch { h.sender.drainQueue() }
        testScheduler.advanceTimeBy(500)
        h.manager.switchProfile(other.id, discardPending = true, drainFirst = false)
        advanceUntilIdle()

        assertEquals(other.id, h.manager.activeProfileId())
        assertEquals(
            mapOf("p1" to 720, other.id to null),
            h.manager.profiles().associate { it.id to it.idempotencyRetentionHours }
        )
        assertEquals(emptyList<Sent>(), h.sent)
    }

    /** Issues #4413 and #4414: the drain moves the row, so the question and the wipe see a loss. */
    @Test
    fun `an unreadable item is asked about in a switch and survives a refused one`() = h.run {
        h.signIn()
        h.insert(pendingWrite().copy(body = "{typed text"))
        val other = h.manager.addRemoteProfile("other", "https://other.example.test")

        assertEquals(
            SwitchProfileResult.NeedsConfirmation(DataAtRisk(0, 0, possibleLosses = 1)),
            h.manager.switchProfile(other.id)
        )
        h.wipeFails = true
        val refused = runCatching {
            h.manager.switchProfile(other.id, discardPending = true)
        }.exceptionOrNull()

        assertTrue("$refused", refused is PendingWipeException)
        assertEquals(QueueEngineHarness.OWNER, h.manager.queueOwner()?.ownerKey)
        val lost = h.db.recoveryDao().observeByOwner(QueueEngineHarness.OWNER).first().single()
        assertEquals(RecoveryReason.UNREADABLE, lost.reason)
        assertEquals("{typed text", lost.content)
        assertEquals(emptyList<Sent>(), h.sent)
    }

    /** Issues #4418 and #4419: the rows' owner is back, but their removal is still owed. */
    @Test
    fun `nothing is sent, listed or offered for sending while a removal is owed`() = h.run {
        h.signIn()
        val row = pendingWrite().copy(firstSentAt = now(), keyWindowHours = 24)
        h.insert(row)
        h.cleanupFails = true
        listOf(2, 1).forEach { user ->
            h.manager.clearSession(retainOutbox = true)
            h.manager.setSession(QueueEngineHarness.URL, "jwt-$user", SessionState(userId = user))
        }

        h.sender.drainQueue()
        assertEquals(SendResult.Kept(endsPass = true), h.sender.sendNow("w1"))

        assertEquals(emptyList<Sent>(), h.sent)
        assertEquals(0, h.healthCalls)
        assertEquals(row, h.row())
        assertEquals(emptyList<String>(), h.repository.observeItems().first().map { it.localId })
        assertEquals(DataAtRisk(1, 0, 0, sendable = 0), h.manager.dataAtRisk())
    }

    @Test
    fun `switching profile sends the queue while it holds the gate`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        val other = h.manager.addRemoteProfile("other", "https://other.example.test")
        h.retention = 8

        withTimeout(60_000) { h.manager.switchProfile(other.id, discardPending = true) }

        assertEquals(listOf("key-w1"), keys())
        assertEquals(8, h.manager.profiles().first { it.id == "p1" }.idempotencyRetentionHours)
    }

    @Test
    fun `switching profile drains even while a background pass waits for the gate`() = h.run {
        h.signIn()
        insertThree()
        val other = h.manager.addRemoteProfile("other", "https://other.example.test")
        h.answerAfter(1_000, h.savedNote())

        launch { h.sender.drainQueue() }
        testScheduler.advanceTimeBy(500)
        launch { h.manager.switchProfile(other.id, discardPending = true) }
        advanceUntilIdle()

        assertEquals(listOf("key-w1", "key-w2", "key-w3"), keys())
    }

    @Test
    fun `a row that cannot be applied does not stop the pass`() = h.run {
        h.signIn()
        insertThree()
        io.mockk.coEvery { h.notes.mirrorCreated(any(), any(), any()) } throws
            IllegalStateException("disk full") andThen Unit

        h.sender.drainQueue()

        assertEquals(3, h.sent.size)
        assertTrue(h.row("w1") != null)
        assertNull(h.row("w2"))
    }
}
