package com.mycorrhizal.crm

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
}
