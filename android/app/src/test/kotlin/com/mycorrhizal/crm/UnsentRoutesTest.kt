package com.mycorrhizal.crm

import com.mycorrhizal.crm.domain.repository.LossReason
import com.mycorrhizal.crm.domain.repository.LostContent
import com.mycorrhizal.crm.domain.repository.LostItem
import com.mycorrhizal.crm.domain.repository.LostKind
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentState
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class UnsentRoutesTest {

    private fun item(kind: UnsentKind, contacts: List<UnsentContact>) = UnsentItem(
        localId = "abc",
        kind = kind,
        contacts = contacts,
        note = null,
        activity = null,
        entryDate = null,
        createdAt = Instant.EPOCH,
        state = UnsentState.PENDING,
        neverSent = true,
        serverKeepsFailing = false,
        failure = null,
        canRetryFailure = false
    )

    @Test
    fun `an unsent item opens its form on its first contact, or none`() {
        assertEquals(
            "contacts/7/notes/new?queuedId=abc",
            unsentEditRoute(item(UnsentKind.NOTE, listOf(UnsentContact(7, "Bo"))))
        )
        assertEquals(
            "contacts/0/activities/new?queuedId=abc",
            unsentEditRoute(item(UnsentKind.ACTIVITY, emptyList()))
        )
    }

    private fun lost(kind: LostKind, contacts: List<UnsentContact>) = LostItem(
        id = "l1",
        kind = kind,
        reason = LossReason.DISCARDED,
        contacts = contacts,
        content = LostContent.Raw(""),
        lostAt = Instant.EPOCH,
        mayHaveBeenSent = false,
        seen = true
    )

    @Test
    fun `save again opens the create form for the entry's kind`() {
        assertEquals(
            "contacts/7/notes/new?recoveryId=l1",
            recoveryRoute(lost(LostKind.NOTE, listOf(UnsentContact(7, "Bo"))))
        )
        listOf(LostKind.ACTIVITY, LostKind.CALL, LostKind.MESSAGE).forEach { kind ->
            assertEquals(
                "contacts/0/activities/new?recoveryId=l1",
                recoveryRoute(lost(kind, emptyList()))
            )
        }
    }
}
