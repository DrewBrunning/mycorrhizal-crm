package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.session.OutboxHold
import com.mycorrhizal.crm.data.session.SessionTransitionGate
import com.mycorrhizal.crm.domain.repository.PendingInteraction
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    private val flusher = PendingInteractionFlusher(repository, api, gate, hold)

    private fun interaction(
        id: Long = 1,
        kind: String = "call",
        direction: String? = "incoming",
        contactId: Int? = 7,
        key: String? = "key-1"
    ) = PendingInteraction(
        id = id,
        timestampMillis = 1_700_000_000_000,
        kind = kind,
        direction = direction,
        phoneNumber = "+15550100",
        matchedContactId = contactId,
        idempotencyKey = key
    )

    @Test
    fun `an empty outbox drains immediately`() = runTest {
        coEvery { repository.unsynced() } returns emptyList()

        assertEquals(0, flusher.flush())
        assertTrue(flusher.drain())
        coVerify(exactly = 0) { api.createActivity(any(), any()) }
    }

    @Test
    fun `a call row syncs with its key and is marked`() = runTest {
        coEvery { repository.unsynced() } returnsMany listOf(listOf(interaction()), emptyList())
        coEvery {
            api.createActivity(
                match {
                    it.type == "call" && it.title == "Call" && it.contactIds == listOf(
                        7
                    ) && it.externalRef == "device:1"
                },
                "key-1"
            )
        } returns Result.success(Activity(id = 99))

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
        coEvery {
            api.createActivity(
                match { it.type == "message" && it.title == "Message" && it.description == null },
                "key-1"
            )
        } returns Result.success(Activity(id = 5))

        flusher.flush()

        coVerify(exactly = 1) { api.createActivity(match { it.title == "Message" }, "key-1") }
    }

    @Test
    fun `a 404 on a linked contact drops the link and retries unassociated`() = runTest {
        coEvery { repository.unsynced() } returnsMany listOf(listOf(interaction()), emptyList())
        coEvery {
            api.createActivity(match { it.contactIds == listOf(7) }, "key-1")
        } returns Result.failure(ApiError.Client(404, "One or more contacts not found"))
        coEvery {
            api.createActivity(match { it.contactIds == null }, "key-1")
        } returns Result.success(Activity(id = 1))

        flusher.flush()

        coVerify { repository.clearMatchedContact(1) }
        coVerify { repository.markSynced(1, any()) }
    }

    @Test
    fun `a network failure leaves the row queued`() = runTest {
        coEvery { repository.unsynced() } returns listOf(interaction())
        coEvery {
            api.createActivity(
                any(),
                any()
            )
        } returns Result.failure(ApiError.Server(500, "boom"))

        assertEquals(1, flusher.flush())
        assertFalse(flusher.drain())
        coVerify(exactly = 0) { repository.markSynced(any(), any()) }
    }

    @Test
    fun `an unknown kind is skipped`() = runTest {
        coEvery { repository.unsynced() } returns listOf(interaction(kind = "weird"))

        flusher.flush()

        coVerify(exactly = 0) { api.createActivity(any(), any()) }
    }

    @Test
    fun `a keyless row is backfilled before syncing`() = runTest {
        coEvery { repository.unsynced() } returnsMany listOf(
            listOf(interaction(key = null)),
            emptyList()
        )
        coEvery { repository.setIdempotencyKey(1, any()) } returns Unit
        coEvery { api.createActivity(any(), any()) } returns Result.success(Activity(id = 1))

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
        coEvery { api.createActivity(any(), "key-a") } returns
            Result.failure(ApiError.Client(422, "invalid"))
        coEvery { api.createActivity(any(), "key-b") } returns Result.success(Activity(id = 2))

        flusher.flush()

        coVerify(exactly = 1) { repository.markFailedPermanently(1) }
        coVerify(exactly = 1) { repository.markSynced(2, any()) }
        coVerify(exactly = 0) { repository.markSynced(1, any()) }
    }

    @Test
    fun `a 400 row is marked permanent`() = runTest {
        coEvery { repository.unsynced() } returnsMany listOf(listOf(interaction()), emptyList())
        coEvery { api.createActivity(any(), any()) } returns
            Result.failure(ApiError.Client(400, "bad"))

        flusher.flush()

        coVerify(exactly = 1) { repository.markFailedPermanently(1) }
    }

    @Test
    fun `a 500 increments attempts and keeps the row retryable`() = runTest {
        coEvery { repository.unsynced() } returns listOf(interaction())
        coEvery { repository.recordFailedAttempt(1) } returns 3
        coEvery { api.createActivity(any(), any()) } returns
            Result.failure(ApiError.Server(500, "boom"))

        flusher.flush()

        coVerify(exactly = 1) { repository.recordFailedAttempt(1) }
        coVerify(exactly = 0) { repository.markFailedPermanently(any()) }
    }

    @Test
    fun `the 20th failed 5xx attempt marks the row permanent`() = runTest {
        coEvery { repository.unsynced() } returns listOf(interaction())
        coEvery { repository.recordFailedAttempt(1) } returns 20
        coEvery { api.createActivity(any(), any()) } returns
            Result.failure(ApiError.Server(503, "down"))

        flusher.flush()

        coVerify(exactly = 1) { repository.markFailedPermanently(1) }
    }

    @Test
    fun `connectivity failures and other statuses do not count as attempts`() = runTest {
        coEvery { repository.unsynced() } returns listOf(interaction())
        for (error in listOf(
            ApiError.Network(java.io.IOException("offline")),
            ApiError.Client(401, "expired"),
            ApiError.Client(429, "slow down")
        )) {
            coEvery { api.createActivity(any(), any()) } returns Result.failure(error)
            flusher.flush()
        }

        coVerify(exactly = 0) { repository.recordFailedAttempt(any()) }
        coVerify(exactly = 0) { repository.markFailedPermanently(any()) }
    }

    // --- Issue #4340: the periodic sync pauses while an account move runs ---

    @Test
    fun `while held the periodic flush sends nothing and reports what is waiting`() = runTest {
        coEvery { repository.unsynced() } returns listOf(interaction(1), interaction(2))
        hold.hold()

        assertEquals(2, flusher.flush())

        coVerify(exactly = 0) { api.createActivity(any(), any()) }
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
        coVerify(exactly = 0) { api.createActivity(any(), any()) }
    }

    @Test
    fun `drain still sends while held, and release resumes the periodic flush`() = runTest {
        coEvery { api.createActivity(any(), any()) } returns Result.success(Activity(id = 9))
        coEvery { repository.unsynced() } returnsMany
            listOf(listOf(interaction()), emptyList(), listOf(interaction()), emptyList())
        hold.hold()
        assertTrue(flusher.drain())
        coVerify(exactly = 1) { api.createActivity(any(), any()) }

        hold.release()
        assertEquals(0, flusher.flush())
        coVerify(exactly = 2) { api.createActivity(any(), any()) }
    }
}
