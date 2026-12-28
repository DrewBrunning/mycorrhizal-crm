package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.domain.repository.HeldGroup
import com.mycorrhizal.crm.domain.repository.HeldRows
import com.mycorrhizal.crm.domain.repository.MatchResult
import com.mycorrhizal.crm.domain.repository.UnsentSummary
import com.mycorrhizal.crm.network.NetworkFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #4327: notes and activities written for another server address. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HeldItemsRepositoryTest {

    private val h = QueueEngineHarness()

    @After
    fun tearDown() = h.close()

    private val old = "https://old.example.test"
    private val older = "https://older.example.test"
    private val live = QueueEngineHarness.URL

    private fun held(id: String, url: String = old, createdAt: Long = 1) =
        pendingWrite(id).copy(serverUrl = url, createdAt = createdAt)

    private suspend fun ids(): Map<String, String> {
        val rows = h.dao.observeByOwner(QueueEngineHarness.OWNER).first()
        return rows.associate { it.localId to it.serverUrl }
    }

    private suspend fun heldIds() = h.repository.observeHeld().first()?.items?.map { it.localId }

    @Test
    fun `held items are not listed with the live ones`() = h.run {
        h.signIn()
        h.insert(held("h1"))
        h.insert(pendingWrite("w1"))

        assertEquals(listOf("w1"), h.repository.observeItems().first().map { it.localId })
        val held = h.repository.observeHeld().first()!!
        assertEquals(old, held.oldServerUrl)
        assertEquals(live, held.newServerUrl)
        assertEquals(listOf("h1"), held.items.map { it.localId })
    }

    @Test
    fun `nothing held and nobody signed in are null`() = h.run {
        h.manager.init()
        h.insert(held("h1"))
        assertNull(h.repository.observeHeld().first())

        h.signIn()
        h.dao.deleteById(QueueEngineHarness.OWNER, "h1")
        h.insert(pendingWrite("w1"))
        assertNull(h.repository.observeHeld().first())
    }

    @Test
    fun `a queue that cannot be opened offers nothing held and nothing live`() = h.run {
        h.signIn()
        h.unavailable = true

        assertNull(h.repository.observeHeld().first())
        assertEquals(emptyList<String>(), h.repository.observeItems().first().map { it.localId })
    }

    @Test
    fun `a held row this build cannot read is moved to possible losses`() = h.run {
        h.signIn()
        h.insert(held("bad").copy(body = "not json"))

        assertNull(h.repository.observeHeld().first { it == null })
        advanceUntilIdle()

        assertEquals(1, h.db.recoveryDao().countByOwner(QueueEngineHarness.OWNER))
        assertTrue(ids().isEmpty())
    }

    @Test
    fun `two old addresses are offered one after the other, oldest first`() = h.run {
        h.signIn()
        h.online = false
        h.insert(held("b", url = old, createdAt = 2))
        h.insert(held("a", url = older, createdAt = 1))
        h.insert(held("c", url = old, createdAt = 3))

        assertEquals(listOf("a"), heldIds())
        h.repository.releaseHeld(older, live)
        assertEquals(listOf("b", "c"), heldIds())
        h.repository.releaseHeld(old, live)
        assertNull(heldIds())
    }

    @Test
    fun `release moves one owner's rows of one old address and sends them`() = h.run {
        h.signIn()
        h.insert(held("mine"))
        h.insert(held("elsewhere", url = older, createdAt = 2))
        h.insert(held("theirs").copy(ownerKey = "p1:2"))

        h.repository.releaseHeld(old, live)

        assertEquals(mapOf("mine" to live, "elsewhere" to older), ids())
        assertEquals(old, h.db.pendingWriteDao().getById("p1:2", "theirs")?.serverUrl)
        assertEquals(1, h.scheduled)
        h.sender.drainQueue()
        assertEquals(listOf("key-mine"), h.sent.map { it.key })
    }

    @Test
    fun `release does nothing once the address is no longer the one that was shown`() = h.run {
        h.signIn()
        h.insert(held("h1"))

        h.repository.releaseHeld(old, "https://gone.example.test")

        assertEquals(mapOf("h1" to old), ids())
        assertEquals(0, h.scheduled)
    }

    @Test
    fun `a released row past its window needs review and is not sent`() = h.run {
        h.signIn()
        h.insert(
            held("h1").copy(
                firstSentAt = h.clock.now.toEpochMilli() - 48 * 3_600_000,
                keyWindowHours = 24
            )
        )

        h.repository.releaseHeld(old, live)
        h.sender.drainQueue()

        assertEquals(emptyList<Sent>(), h.sent)
        assertEquals(PendingWriteState.NEEDS_REVIEW, h.row("h1")?.state)
    }

    @Test
    fun `a held item cannot be edited, retried, sent again or checked`() = h.run {
        h.signIn()
        h.insert(held("h1"))
        h.insert(held("f").copy(state = PendingWriteState.FAILED))
        h.insert(held("r").copy(state = PendingWriteState.NEEDS_REVIEW))

        assertNull(h.repository.beginEdit("h1"))
        assertFalse(h.repository.tryAgain("f"))
        assertFalse(h.repository.sendAgain("r"))
        assertFalse(h.repository.discard("h1"))
        assertEquals(MatchResult.UNKNOWN, h.repository.findMatch("h1"))
        assertEquals(3, ids().size)
    }

    @Test
    fun `discarding a held item records it as a possible loss`() = h.run {
        h.signIn()
        h.insert(held("h1").copy(firstSentAt = 1))
        h.insert(pendingWrite("w1"))

        assertTrue(h.repository.discardHeld("h1"))
        assertFalse("a live item is not a held one", h.repository.discardHeld("w1"))

        val entry = h.db.recoveryDao().observeByOwner(QueueEngineHarness.OWNER).first().single()
        assertEquals("h1", entry.sourceId)
        assertEquals(old, entry.serverUrl)
        assertEquals(RecoveryReason.DISCARDED, entry.reason)
        assertTrue(entry.mayHaveBeenSent)
        assertEquals(listOf("w1"), ids().keys.toList())
    }

    @Test
    fun `an address that only differs in spelling is sent without a question`() = h.run {
        h.signIn(url = "https://CRM.example.test/")
        h.insert(pendingWrite("w1"))

        assertNull(h.repository.observeHeld().first())
        h.sender.drainQueue()

        assertEquals(listOf("key-w1"), h.sent.map { it.key })
    }

    @Test
    fun `held items are on the Data badge and in the data at risk`() = h.run {
        h.signIn()
        h.insert(held("h1"))
        h.insert(held("h2", url = older))
        h.insert(pendingWrite("w1"))
        val recovery = RecoveryRepositoryImpl(
            h.manager,
            h.holder,
            h.repository,
            RecoveryEntryDecoder(NetworkFactory.moshi(), h.codec)
        )

        val summary: UnsentSummary = recovery.observeSummary().first { it?.unsent == 3 }!!

        assertEquals(3, summary.badge)
        assertTrue(summary.hasSomethingToList)
    }

    // --- the one question for both kinds ---------------------------------------

    private val outbox = FakeHeldOutbox()

    private suspend fun signInWithCalls(rows: List<HeldRows>) = HeldFixture(h, outbox).also {
        outbox.rows += rows
        it.signIn()
    }

    @Test
    fun `one held note and two held calls are one group of three`() = h.run {
        val f = signInWithCalls(listOf(HeldRows(old, 2)))
        h.insert(held("h1"))

        val group = f.held.observeQuestion().first { it?.items?.size == 1 }!!

        assertEquals(old, group.oldServerUrl)
        assertEquals(2, group.interactions)
        assertEquals(3, group.count)
    }

    @Test
    fun `calls for one address and notes for another are asked about separately`() = h.run {
        val f = signInWithCalls(listOf(HeldRows(older, 2)))
        h.online = false
        h.insert(held("h1"))

        val calls = f.held.observeGroup().first()!!
        assertEquals(HeldGroup(older, live, interactions = 2), calls)
        f.held.sameServer(calls)

        val notes = f.held.observeGroup().first { it?.interactions == 0 }!!
        assertEquals(old, notes.oldServerUrl)
        assertEquals(1, notes.count)
        assertEquals(old, ids()["h1"])
    }

    @Test
    fun `the same server releases both kinds`() = h.run {
        val f = signInWithCalls(listOf(HeldRows(old, 2)))
        h.online = false
        h.insert(held("h1"))
        val group = f.held.observeQuestion().first { it?.count == 3 }!!

        f.held.sameServer(group)
        advanceUntilIdle()

        assertEquals(listOf("release $old"), outbox.calls)
        assertEquals(live, ids()["h1"])
        assertNull(f.held.observeGroup().first())
    }

    @Test
    fun `not the same stops the question but keeps everything held`() = h.run {
        val f = signInWithCalls(listOf(HeldRows(old, 2)))
        h.insert(held("h1"))
        assertEquals(3, f.held.observeQuestion().first { it?.count == 3 }?.count)

        f.held.notTheSame()

        assertNull(f.held.observeQuestion().first())
        assertEquals(3, f.held.observeGroup().first { it?.count == 3 }?.count)
        assertEquals(emptyList<String>(), outbox.calls)
    }

    @Test
    fun `discard all empties the group and records the notes`() = h.run {
        val f = signInWithCalls(listOf(HeldRows(old, 2)))
        h.insert(held("h1"))
        h.insert(held("h2", createdAt = 2))
        val group = f.held.observeGroup().first { it?.count == 4 }!!

        f.held.discardAll(group)

        assertEquals(listOf("delete $old"), outbox.calls)
        assertTrue(ids().isEmpty())
        assertEquals(2, h.db.recoveryDao().countByOwner(QueueEngineHarness.OWNER))
        assertNull(f.held.observeGroup().first())
    }
}
