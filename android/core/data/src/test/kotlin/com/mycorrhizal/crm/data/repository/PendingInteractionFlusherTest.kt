package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.session.OutboxHold
import com.mycorrhizal.crm.data.session.SessionTransitionGate
import com.mycorrhizal.crm.domain.repository.PendingInteraction
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.ServerHealth
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.QueuedCreateKind
import com.mycorrhizal.crm.network.QueuedCreateOutcome
import com.squareup.moshi.Moshi
import io.mockk.MockKMatcherScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0028 Decision 1 extracted the outbox→server mapping out of
 * `InteractionSyncWorker` (feature:tracking) into this core:data class so the
 * profile-switch drain reuses it. This pins the mapping's behavior in the
 * module that now owns it.
 */
class PendingInteractionFlusherTest {

    private val repository = mockk<PendingInteractionRepository>(relaxed = true)
    private val api = mockk<ApiClient>()
    private val gate = SessionTransitionGate()
    private val hold = OutboxHold()
    private val moshi = Moshi.Builder().build()
    private val inputs = moshi.adapter(ActivityInput::class.java)
    private val clock = Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC)
    private val flusher =
        PendingInteractionFlusher(repository, api, gate, hold, moshi, clock)

    init {
        retention(48)
    }

    private fun retention(hours: Int?) {
        coEvery { api.getHealth() } returns Result.success(
            ServerHealth(version = "2.0.0", idempotencyRetentionHours = hours)
        )
    }

    private fun MockKMatcherScope.input(predicate: (ActivityInput) -> Boolean): String =
        match { predicate(inputs.fromJson(it)!!) }

    private fun answer(outcome: QueuedCreateOutcome, key: String? = null) {
        coEvery {
            api.sendQueuedCreate(any(), any(), any(), key?.let { eq(it) } ?: any())
        } returns outcome
    }

    private fun saved(id: Int) = QueuedCreateOutcome.SavedActivity(Activity(id = id))

    private fun refused(code: Int, keyReused: Boolean = false) =
        QueuedCreateOutcome.Refused(ApiError.Client(code, "refused"), keyReused)

    private fun sentCalls(times: Int) =
        coVerify(exactly = times) { api.sendQueuedCreate(any(), any(), any(), any()) }

    private fun interaction(
        id: Long = 1,
        kind: String = "call",
        direction: String? = "incoming",
        contactId: Int? = 7,
        key: String? = "key-1",
        firstSentAt: Long? = null,
        keyWindowHours: Int? = null
    ) = PendingInteraction(
        id = id,
        timestampMillis = 1_700_000_000_000,
        kind = kind,
        direction = direction,
        phoneNumber = "+15550100",
        matchedContactId = contactId,
        idempotencyKey = key,
        firstSentAt = firstSentAt,
        keyWindowHours = keyWindowHours
    )

    private fun queued(vararg rows: PendingInteraction) {
        coEvery { repository.unsynced() } returns rows.toList()
    }

    @Test
    fun `an empty outbox drains immediately`() = runTest {
        coEvery { repository.unsynced() } returns emptyList()

        assertEquals(0, flusher.flush())
        assertTrue(flusher.drain())
        sentCalls(0)
    }

    @Test
    fun `a call row syncs with its key and is marked`() = runTest {
        coEvery { repository.unsynced() } returnsMany listOf(listOf(interaction()), emptyList())
        coEvery {
            api.sendQueuedCreate(
                QueuedCreateKind.ACTIVITY,
                "/api/v1/activities",
                input {
                    it.type == "call" && it.title == "Call" &&
                        it.contactIds == listOf(7) && it.externalRef == "device:1"
                },
                "key-1"
            )
        } returns saved(99)

        assertEquals(0, flusher.flush())
        coVerify { repository.markSynced(1, any()) }
        coVerify { repository.deleteSynced() }
    }

    @Test
    fun `a message row maps to a bodyless message activity`() = runTest {
        coEvery { repository.unsynced() } returnsMany listOf(
            listOf(interaction(kind = "message", direction = "incoming")),
            emptyList()
        )
        answer(saved(5))

        flusher.flush()

        coVerify(exactly = 1) {
            api.sendQueuedCreate(
                any(),
                any(),
                input {
                    it.type == "message" && it.title == "Message" && it.description == null
                },
                "key-1"
            )
        }
    }

    @Test
    fun `a 404 on a linked contact drops the link and retries once with a new key`() = runTest {
        coEvery { repository.unsynced() } returnsMany listOf(listOf(interaction()), emptyList())
        val keys = mutableListOf<String>()
        val bodies = mutableListOf<String>()
        coEvery {
            api.sendQueuedCreate(any(), any(), capture(bodies), capture(keys))
        } returnsMany listOf(refused(404), saved(1))

        flusher.flush()

        assertEquals(listOf(listOf(7), null), bodies.map { inputs.fromJson(it)!!.contactIds })
        assertEquals("key-1", keys[0])
        assertNotEquals("key-1", keys[1])
        coVerifyOrder {
            repository.markFirstSent(1, NOW, 48)
            repository.clearMatchedContact(1, keys[1])
            repository.markFirstSent(1, NOW, 48)
            repository.markSynced(1, any())
        }
    }

    @Test
    fun `a 404 without a contact leaves the row as it was`() = runTest {
        queued(interaction(contactId = null))
        answer(refused(404))

        flusher.flush()

        sentCalls(1)
        coVerify { repository.clearFirstSent(1) }
        coVerify(exactly = 0) { repository.markFailedPermanently(any()) }
        coVerify(exactly = 0) { repository.clearMatchedContact(any(), any()) }
    }

    @Test
    fun `an outcome that saved nothing leaves the row never sent`() = runTest {
        for (outcome in listOf(
            QueuedCreateOutcome.NotTransmitted,
            QueuedCreateOutcome.RetryLater,
            QueuedCreateOutcome.Unauthorized,
            refused(403)
        )) {
            io.mockk.clearMocks(repository, answers = false)
            queued(interaction())
            answer(outcome)

            flusher.flush()

            coVerifyOrder {
                repository.markFirstSent(1, NOW, 48)
                repository.clearFirstSent(1)
            }
            coVerify(exactly = 0) { repository.recordFailedAttempt(any()) }
            coVerify(exactly = 0) { repository.markFailedPermanently(any()) }
            coVerify(exactly = 0) { repository.markSynced(any(), any()) }
        }
    }

    @Test
    fun `an outcome that saved nothing keeps an earlier doubt`() = runTest {
        for (outcome in listOf(QueuedCreateOutcome.NotTransmitted, refused(403))) {
            queued(interaction(firstSentAt = NOW - HOUR, keyWindowHours = 48))
            answer(outcome)

            flusher.flush()
        }

        coVerify(exactly = 0) { repository.clearFirstSent(any()) }
        coVerify(exactly = 0) { repository.markFirstSent(any(), any(), any()) }
    }

    @Test
    fun `an uncertain or running attempt counts as sent and not as a failure`() = runTest {
        for (outcome in listOf(
            QueuedCreateOutcome.Uncertain(serverError = false),
            QueuedCreateOutcome.InProgress
        )) {
            io.mockk.clearMocks(repository, answers = false)
            queued(interaction())
            answer(outcome)

            flusher.flush()

            coVerify { repository.markFirstSent(1, NOW, 48) }
            coVerify(exactly = 0) { repository.clearFirstSent(any()) }
            coVerify(exactly = 0) { repository.recordFailedAttempt(any()) }
            coVerify(exactly = 0) { repository.markFailedPermanently(any()) }
            coVerify(exactly = 0) { repository.markSynced(any(), any()) }
        }
    }

    @Test
    fun `an unreadable answer of an unknown kind counts as sent`() = runTest {
        queued(interaction())
        answer(QueuedCreateOutcome.SavedNote(mockk()))

        flusher.flush()

        coVerify(exactly = 0) { repository.markSynced(any(), any()) }
        coVerify(exactly = 0) { repository.clearFirstSent(any()) }
    }

    @Test
    fun `a result the server no longer holds parks the row`() = runTest {
        queued(interaction())
        answer(QueuedCreateOutcome.ResultUnavailable)

        flusher.flush()

        coVerify { repository.markFailedPermanently(1) }
    }

    @Test
    fun `an uncertain row inside the window is sent again with the same key`() = runTest {
        retention(24)
        coEvery { repository.unsynced() } returnsMany listOf(
            listOf(interaction(firstSentAt = NOW - HOUR, keyWindowHours = 24)),
            emptyList()
        )
        answer(saved(3), key = "key-1")

        flusher.flush()

        coVerify { repository.markSynced(1, Instant.ofEpochMilli(NOW).toString()) }
        coVerify(exactly = 0) { repository.markFirstSent(any(), any(), any()) }
    }

    @Test
    fun `the window ends an hour before the retention does`() = runTest {
        retention(24)
        answer(saved(3))

        queued(interaction(firstSentAt = NOW - 23 * HOUR + 1, keyWindowHours = 24))
        flusher.flush()
        sentCalls(1)

        queued(interaction(firstSentAt = NOW - 23 * HOUR, keyWindowHours = 24))
        flusher.flush()
        sentCalls(1)
        coVerify(exactly = 1) { repository.markFailedPermanently(1) }
    }

    @Test
    fun `an uncertain row older than the retention is parked without a request`() = runTest {
        retention(24)
        queued(interaction(firstSentAt = NOW - 25 * HOUR, keyWindowHours = 24))

        flusher.flush()

        sentCalls(0)
        coVerify { repository.markFailedPermanently(1) }
    }

    @Test
    fun `the shorter of the advertised and the current retention applies`() = runTest {
        retention(720)
        queued(interaction(firstSentAt = NOW - 25 * HOUR, keyWindowHours = 24))

        flusher.flush()

        sentCalls(0)
        coVerify { repository.markFailedPermanently(1) }
    }

    @Test
    fun `calls never sent are all sent however old they are`() = runTest {
        retention(1)
        val rows = (1L..20L).map {
            interaction(id = it, key = "k$it").copy(timestampMillis = NOW - 7 * 24 * HOUR + it)
        }
        coEvery { repository.unsynced() } returnsMany listOf(rows, emptyList())
        answer(saved(1))

        flusher.flush()

        sentCalls(20)
        coVerify(exactly = 20) { repository.markSynced(any(), any()) }
        coVerify(exactly = 0) { repository.markFailedPermanently(any()) }
    }

    @Test
    fun `a server that advertises no retention gets 24 hours`() = runTest {
        retention(null)
        queued(interaction())
        answer(QueuedCreateOutcome.Uncertain(serverError = false))
        flusher.flush()
        coVerify { repository.markFirstSent(1, NOW, 24) }

        queued(interaction(firstSentAt = NOW - 25 * HOUR, keyWindowHours = 24))
        flusher.flush()

        sentCalls(1)
        coVerify { repository.markFailedPermanently(1) }
    }

    @Test
    fun `a server that never forgets keys is retried at any age`() = runTest {
        retention(0)
        queued(interaction(firstSentAt = NOW - 999 * HOUR, keyWindowHours = 0))
        answer(saved(1))

        flusher.flush()

        sentCalls(1)
    }

    @Test
    fun `nothing changes while the server does not answer`() = runTest {
        coEvery { api.getHealth() } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))
        queued(interaction(firstSentAt = NOW - 999 * HOUR, keyWindowHours = 24))

        assertEquals(1, flusher.flush())

        sentCalls(0)
        coVerify(exactly = 0) { repository.markFailedPermanently(any()) }
    }

    @Test
    fun `an unknown kind is skipped`() = runTest {
        coEvery { repository.unsynced() } returns listOf(interaction(kind = "weird"))

        flusher.flush()

        sentCalls(0)
    }

    @Test
    fun `a keyless row is backfilled before syncing`() = runTest {
        coEvery { repository.unsynced() } returnsMany listOf(
            listOf(interaction(key = null)),
            emptyList()
        )
        coEvery { repository.setIdempotencyKey(1, any()) } returns Unit
        answer(saved(1))

        flusher.flush()

        coVerify { repository.setIdempotencyKey(1, any()) }
        coVerify { repository.markSynced(1, any()) }
    }

    @Test
    fun `the worker flush waits for an in-progress session transition`() = runTest {
        coEvery { repository.unsynced() } returns emptyList()

        gate.mutex.lock()
        val flushing = async { flusher.flush() }
        advanceUntilIdle()
        assertTrue("flush must not run during a switch/logout", flushing.isActive)
        coVerify(exactly = 0) { repository.unsynced() }

        gate.mutex.unlock()
        advanceUntilIdle()
        assertEquals(0, flushing.await())
    }

    @Test
    fun `drain does not take the gate because the transition already holds it`() = runTest {
        coEvery { repository.unsynced() } returns emptyList()

        gate.mutex.lock()
        assertTrue(flusher.drain())
        gate.mutex.unlock()
    }

    @Test
    fun `a 422 row is marked permanent and the next row still syncs`() = runTest {
        val a = interaction(id = 1, key = "key-a")
        val b = interaction(id = 2, key = "key-b")
        coEvery { repository.unsynced() } returnsMany listOf(listOf(a, b), emptyList())
        answer(refused(422, keyReused = true), key = "key-a")
        answer(saved(2), key = "key-b")

        flusher.flush()

        coVerify(exactly = 1) { repository.markFailedPermanently(1) }
        coVerify(exactly = 1) { repository.markSynced(2, any()) }
        coVerify(exactly = 0) { repository.markSynced(1, any()) }
    }

    @Test
    fun `a 400 row is marked permanent`() = runTest {
        coEvery { repository.unsynced() } returnsMany listOf(listOf(interaction()), emptyList())
        answer(refused(400))

        flusher.flush()

        coVerify(exactly = 1) { repository.markFailedPermanently(1) }
    }

    @Test
    fun `a server error counts an attempt, counts as sent and stays retryable`() = runTest {
        queued(interaction())
        coEvery { repository.recordFailedAttempt(1) } returns 3
        answer(QueuedCreateOutcome.Uncertain(serverError = true))

        assertEquals(1, flusher.flush())
        assertFalse(flusher.drain())

        coVerify(exactly = 2) { repository.recordFailedAttempt(1) }
        coVerify(exactly = 0) { repository.markFailedPermanently(any()) }
        coVerify(exactly = 0) { repository.clearFirstSent(any()) }
    }

    @Test
    fun `the 20th server error marks the row permanent`() = runTest {
        queued(interaction())
        coEvery { repository.recordFailedAttempt(1) } returns 20
        answer(QueuedCreateOutcome.Uncertain(serverError = true))

        flusher.flush()

        coVerify(exactly = 1) { repository.markFailedPermanently(1) }
    }

    // --- Issue #4340: the periodic sync pauses while an account move runs ---

    @Test
    fun `while held the periodic flush sends nothing and reports what is waiting`() = runTest {
        coEvery { repository.unsynced() } returns listOf(interaction(1), interaction(2))
        hold.hold()

        assertEquals(2, flusher.flush())

        sentCalls(0)
        coVerify(exactly = 0) { repository.markSynced(any(), any()) }
    }

    @Test
    fun `a flush already waiting for the gate honours a hold set meanwhile`() = runTest {
        coEvery { repository.unsynced() } returns listOf(interaction())
        gate.mutex.lock()
        val waiting = async { flusher.flush() }
        runCurrent()

        hold.hold()
        gate.mutex.unlock()

        assertEquals(1, waiting.await())
        sentCalls(0)
    }

    @Test
    fun `drain still sends while held, and release resumes the periodic flush`() = runTest {
        answer(saved(9))
        coEvery { repository.unsynced() } returnsMany
            listOf(listOf(interaction()), emptyList(), listOf(interaction()), emptyList())
        hold.hold()
        assertTrue(flusher.drain())
        sentCalls(1)

        hold.release()
        assertEquals(0, flusher.flush())
        sentCalls(2)
    }

    private companion object {
        const val NOW = 1_800_000_000_000
        const val HOUR = 3_600_000L
    }
}
