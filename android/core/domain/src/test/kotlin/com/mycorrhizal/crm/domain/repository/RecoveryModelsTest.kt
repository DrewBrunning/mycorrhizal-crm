package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.NoteInput
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryModelsTest {

    @Test
    fun `the badge counts unsent items and unseen losses only`() {
        val summary = UnsentSummary(unsent = 2, losses = 5, unseenLosses = 3, dropped = 7)

        assertEquals(5, summary.badge)
        assertEquals(2, summary.unsent)
        assertEquals(5, summary.losses)
        assertEquals(3, summary.unseenLosses)
        assertEquals(7, summary.dropped)
        assertTrue(summary.available)
    }

    @Test
    fun `there is something to list for an unsent item, a loss or a dropped count`() {
        assertTrue(UnsentSummary(unsent = 1).hasSomethingToList)
        assertTrue(UnsentSummary(losses = 1).hasSomethingToList)
        assertTrue(UnsentSummary(dropped = 1).hasSomethingToList)
        assertFalse(UnsentSummary().hasSomethingToList)
        assertFalse(UnsentSummary(available = false).hasSomethingToList)
    }

    @Test
    fun `no losses is an empty list with nothing dropped`() {
        assertTrue(Losses().entries.isEmpty())
        assertEquals(0, Losses().dropped)
    }

    @Test
    fun `a lost entry keeps what was captured`() {
        val note = NoteInput(content = "n", date = "2026-01-01")
        val activity = ActivityInput(title = "a", date = "2026-01-01")
        val at = Instant.EPOCH
        val item = LostItem(
            id = "l",
            kind = LostKind.CALL,
            reason = LossReason.EVICTED,
            contacts = emptyList(),
            content = LostContent.Interaction("+1555", missed = true, saveAs = activity),
            lostAt = at,
            mayHaveBeenSent = true,
            seen = false
        )

        assertEquals("l", item.id)
        assertEquals(LostKind.CALL, item.kind)
        assertEquals(LossReason.EVICTED, item.reason)
        assertTrue(item.contacts.isEmpty())
        assertEquals(at, item.lostAt)
        assertTrue(item.mayHaveBeenSent)
        assertFalse(item.seen)
        val interaction = item.content as LostContent.Interaction
        assertEquals("+1555", interaction.phoneNumber)
        assertTrue(interaction.missed)
        assertSame(activity, interaction.saveAs)
        assertSame(note, LostContent.Note(note).input)
        assertSame(activity, LostContent.Activity(activity).input)
        assertEquals("raw", LostContent.Raw("raw").text)
    }
}
