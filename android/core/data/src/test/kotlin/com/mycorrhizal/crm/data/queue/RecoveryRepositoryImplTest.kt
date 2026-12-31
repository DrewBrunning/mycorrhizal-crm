package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.domain.repository.LossReason
import com.mycorrhizal.crm.domain.repository.Losses
import com.mycorrhizal.crm.domain.repository.LostContent
import com.mycorrhizal.crm.domain.repository.LostKind
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentSummary
import com.mycorrhizal.crm.network.NetworkFactory
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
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
class RecoveryRepositoryImplTest {

    private val h = QueueEngineHarness()
    private val recovery =
        RecoveryRepositoryImpl(
            h.manager,
            h.holder,
            h.repository,
            RecoveryEntryDecoder(NetworkFactory.moshi(), h.codec)
        )

    @After
    fun tearDown() = h.close()

    private val entries get() = h.db.recoveryDao()

    private fun entry(
        id: String,
        owner: String = QueueEngineHarness.OWNER,
        source: String = RecoverySource.QUEUE,
        kind: String = QueueKind.NOTE,
        content: String = """{"content":"hi","date":"2026-03-04","contact_id":42}""",
        reason: String = RecoveryReason.DISCARDED,
        lostAt: Long = 1
    ) = recoveryEntry(id, owner, source, id, content, lostAt).copy(
        kind = kind,
        reason = reason,
        contacts = """[{"id":42,"name":"Ann"}]"""
    )

    @Test
    fun `a queued note and an activity are read back with their fields`() = h.run {
        h.signIn()
        entries.insert(entry("n", lostAt = 2))
        entries.insert(
            entry(
                "a",
                kind = QueueKind.ACTIVITY,
                content = """{"title":"Lunch","date":"2026-03-04","contact_ids":[42]}"""
            )
        )

        val (note, activity) = recovery.observeLosses().first().entries

        assertEquals(LostKind.NOTE, note.kind)
        assertEquals("hi", (note.content as LostContent.Note).input.content)
        assertEquals(listOf(UnsentContact(42, "Ann")), note.contacts)
        assertEquals(LossReason.DISCARDED, note.reason)
        assertEquals("Lunch", (activity.content as LostContent.Activity).input.title)
        assertEquals(activity, recovery.get("a"))
    }

    @Test
    fun `an evicted call and message become the activity the outbox would have sent`() = h.run {
        h.signIn()
        val missed =
            """{"timestampMillis":1772582400000,"direction":"missed","phoneNumber":"+4912"}"""
        entries.insert(
            entry(
                "c",
                source = RecoverySource.INTERACTION,
                kind = QueueKind.CALL,
                content = missed,
                reason = RecoveryReason.EVICTED,
                lostAt = 2
            )
        )
        entries.insert(
            entry(
                "m",
                source = RecoverySource.INTERACTION,
                kind = QueueKind.MESSAGE,
                content = """{"timestampMillis":1772582400000}"""
            )
        )

        val (call, message) = recovery.observeLosses().first().entries

        val lost = call.content as LostContent.Interaction
        assertEquals(LostKind.CALL, call.kind)
        assertEquals(LossReason.EVICTED, call.reason)
        assertEquals("+4912", lost.phoneNumber)
        assertTrue(lost.missed)
        assertEquals("Missed call", lost.saveAs.title)
        assertEquals("call", lost.saveAs.type)
        assertEquals("2026-03-04T00:00:00Z", lost.saveAs.date)
        assertEquals(listOf(42), lost.saveAs.contactIds)
        assertNull(lost.saveAs.externalRef)
        assertEquals("Message", (message.content as LostContent.Interaction).saveAs.title)
    }

    @Test
    fun `an unreadable or undecodable entry shows its raw text`() = h.run {
        h.signIn()
        entries.insert(entry("u", reason = RecoveryReason.UNREADABLE, lostAt = 2))
        entries.insert(entry("broken", content = "not json"))
        entries.insert(entry("odd", kind = "poll", reason = "later", content = "x", lostAt = 0))

        val (unreadable, broken, odd) = recovery.observeLosses().first().entries

        assertTrue((unreadable.content as LostContent.Raw).text.startsWith("{\"content\""))
        assertEquals("not json", (broken.content as LostContent.Raw).text)
        assertEquals(LostKind.OTHER, odd.kind)
        assertEquals(LossReason.UNREADABLE, odd.reason)
    }

    @Test
    fun `the summary counts unsent items and losses of the signed-in user only`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        h.insert(pendingWrite("other", ownerKey = "p1:2"))
        entries.insert(entry("mine").copy(seen = false))
        entries.insert(entry("theirs", owner = "p1:2").copy(seen = false))
        entries.addDropped(QueueEngineHarness.OWNER, 3)

        assertEquals(
            UnsentSummary(unsent = 1, losses = 1, unseenLosses = 1, dropped = 3),
            recovery.observeSummary().first()
        )
        assertEquals(listOf("mine"), recovery.observeLosses().first().entries.map { it.id })
        assertEquals(3, recovery.observeLosses().first().dropped)
        assertNull(recovery.get("theirs"))

        recovery.markSeen()
        recovery.remove("theirs")
        assertEquals(1, recovery.observeSummary().first()?.badge)
        assertEquals(false, entries.getById("p1:2", "theirs")?.seen)

        recovery.removeAll()
        assertEquals(UnsentSummary(unsent = 1), recovery.observeSummary().first())
        assertEquals(1, entries.countByOwner("p1:2"))
    }

    @Test
    fun `remove takes one entry`() = h.run {
        h.signIn()
        entries.insert(entry("a"))
        entries.insert(entry("b"))

        recovery.remove("a")

        assertEquals(listOf("b"), recovery.observeLosses().first().entries.map { it.id })
    }

    @Test
    fun `signed out there is no queue to show`() = h.run {
        h.manager.init()

        assertNull(recovery.observeSummary().first())
        assertEquals(0, recovery.observeLosses().first().entries.size)
    }

    @Test
    fun `an unreadable row moves to the losses with its text`() = h.run {
        h.signIn()
        h.insert(pendingWrite("body").copy(body = "{typed text", firstSentAt = 5))
        h.insert(pendingWrite("who").copy(contacts = "garbage"))
        h.insert(pendingWrite("busy").copy(body = "{", state = PendingWriteState.SENDING))
        h.insert(pendingWrite("fine"))

        val shown = h.repository.observeItems().first { it.size == 1 }
        advanceUntilIdle()

        assertEquals(listOf("fine"), shown.map { it.localId })
        assertNull(h.row("body"))
        assertNull(h.row("who"))
        assertTrue(h.row("busy") != null)
        val lost = recovery.observeLosses().first().entries.associateBy { it.lostAt to it.content }
        val moved = entries.observeByOwner(QueueEngineHarness.OWNER).first()
            .associateBy { it.sourceId }
        assertEquals(2, lost.size)
        assertEquals("{typed text", moved.getValue("body").content)
        assertEquals(RecoveryReason.UNREADABLE, moved.getValue("body").reason)
        assertEquals(true, moved.getValue("body").mayHaveBeenSent)
        assertEquals(false, moved.getValue("body").seen)
        assertEquals("""[{"id":42,"name":"Ann"}]""", moved.getValue("body").contacts)
        assertEquals("[]", moved.getValue("who").contacts)
        assertEquals(false, moved.getValue("who").mayHaveBeenSent)
    }

    @Test
    fun `a database that cannot be opened is reported and kept until asked to delete`() = h.run {
        h.signIn()
        val file = File.createTempFile("queue", ".db").apply { writeText("not a database") }
        var broken = true
        val holder = QueueDatabaseHolder(
            dbFile = file,
            opener = { if (broken) error("wrong key") else h.db },
            dispatcher = h.dispatcher
        )
        val unopened = RecoveryRepositoryImpl(
            h.manager,
            holder,
            h.repository,
            RecoveryEntryDecoder(NetworkFactory.moshi(), h.codec)
        )

        assertEquals(
            UnsentSummary(available = false),
            unopened.observeSummary().first { it?.available == false }
        )
        assertEquals(0, unopened.observeLosses().first().entries.size)
        unopened.retryOpen()
        assertNull(unopened.get("any"))
        assertTrue(file.exists())

        unopened.deleteUnreadable()

        assertEquals(false, file.exists())
        broken = false
        unopened.retryOpen()
        assertEquals(true, unopened.observeSummary().first()?.available)
    }

    // --- issue #4417: the database opens, but an operation on it fails -------------

    @Test
    fun `losses that cannot be marked as seen stay new`() = h.run {
        h.signIn()
        entries.insert(entry("a").copy(seen = false))
        h.refuse("UPDATE", LOSSES)

        recovery.markSeen()

        assertEquals(false, entries.getById(QueueEngineHarness.OWNER, "a")?.seen)
        h.assertLoggedTypeOnly()
    }

    @Test
    fun `an entry that cannot be removed stays listed`() = h.run {
        h.signIn()
        entries.insert(entry("a"))
        h.refuse("DELETE", LOSSES)

        recovery.remove("a")

        assertEquals(listOf("a"), recovery.observeLosses().first().entries.map { it.id })
        h.assertLoggedTypeOnly()
    }

    @Test
    fun `when not everything can be removed, everything stays`() = h.run {
        h.signIn()
        entries.insert(entry("a"))
        entries.addDropped(QueueEngineHarness.OWNER, 3)
        // The second of the two deletes.
        h.refuse("DELETE", "recovery_dropped")

        recovery.removeAll()

        val losses = recovery.observeLosses().first()
        assertEquals(listOf("a"), losses.entries.map { it.id })
        assertEquals(3, losses.dropped)
        h.assertLoggedTypeOnly()
    }

    @Test
    fun `an entry that cannot be read counts as absent`() = h.run {
        h.signIn()
        entries.insert(entry("a"))
        h.drop(LOSSES)

        assertNull(recovery.get("a"))
        h.assertReadFailureLoggedTypeOnly()
    }

    @Test
    fun `losses that cannot be read are listed as none`() = h.run {
        h.signIn()
        entries.insert(entry("a"))
        h.drop(LOSSES)

        assertEquals(Losses(), recovery.observeLosses().first())
        h.assertReadFailureLoggedTypeOnly()
    }

    /** As when the database does not open: never "nothing is waiting", which is not known. */
    @Test
    fun `a summary that cannot be read says unavailable`() = h.run {
        h.signIn()
        entries.insert(entry("a").copy(seen = false))
        h.drop(LOSSES)

        assertEquals(UnsentSummary(available = false), recovery.observeSummary().first())
        h.assertReadFailureLoggedTypeOnly()
    }

    @Test
    fun `a summary whose queued items cannot be read says unavailable`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        h.dropQueue()

        val summary = recovery.observeSummary().first { it?.available == false }

        assertEquals(UnsentSummary(available = false), summary)
    }

    @Test
    fun `a cancellation is not taken for a database failure`() = h.run {
        h.signIn()
        val holder = mockk<QueueDatabaseHolder>()
        coEvery { holder.use(any<suspend (QueueDatabase) -> Any?>()) } throws
            CancellationException("left")
        val cancelled = RecoveryRepositoryImpl(
            h.manager,
            holder,
            h.repository,
            RecoveryEntryDecoder(NetworkFactory.moshi(), h.codec)
        )

        listOf<suspend () -> Any?>(
            { cancelled.get("a") },
            { cancelled.markSeen() },
            { cancelled.remove("a") },
            { cancelled.removeAll() }
        ).forEachIndexed { index, change ->
            val outcome = runCatching { change() }
            assertTrue("$index: $outcome", outcome.exceptionOrNull() is CancellationException)
        }
    }

    private companion object {
        const val LOSSES = "recovery_entries"
    }
}
