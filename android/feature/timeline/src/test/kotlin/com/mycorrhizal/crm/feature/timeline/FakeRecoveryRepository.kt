package com.mycorrhizal.crm.feature.timeline

import com.mycorrhizal.crm.domain.repository.LossReason
import com.mycorrhizal.crm.domain.repository.Losses
import com.mycorrhizal.crm.domain.repository.LostContent
import com.mycorrhizal.crm.domain.repository.LostItem
import com.mycorrhizal.crm.domain.repository.LostKind
import com.mycorrhizal.crm.domain.repository.RecoveryRepository
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentSummary
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.NoteInput
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakeRecoveryRepository(vararg initial: LostItem) : RecoveryRepository {
    val losses = MutableStateFlow(Losses(initial.toList()))
    val available = MutableStateFlow(true)

    /** Every change asked for. */
    val calls = mutableListOf<String>()

    var deleteFails = false

    override fun observeSummary(): Flow<UnsentSummary?> =
        available.map { UnsentSummary(available = it) }

    override fun observeLosses(): Flow<Losses> = losses

    override suspend fun get(id: String): LostItem? =
        losses.value.entries.firstOrNull { it.id == id }

    override suspend fun markSeen() {
        calls += "markSeen"
        losses.value = losses.value.copy(
            entries = losses.value.entries.map { it.copy(seen = true) }
        )
    }

    override suspend fun remove(id: String) {
        calls += "remove:$id"
        losses.value = losses.value.copy(entries = losses.value.entries.filterNot { it.id == id })
    }

    override suspend fun removeAll() {
        calls += "removeAll"
        losses.value = Losses()
    }

    override suspend fun retryOpen() {
        calls += "retryOpen"
    }

    override suspend fun deleteUnreadable() {
        calls += "deleteUnreadable"
        if (deleteFails) throw java.io.IOException("locked")
        available.value = true
    }
}

/** 2026-11-05T12:00:00Z. */
private const val LOST_AT = 1_793_880_000_000

private fun lost(
    id: String,
    kind: LostKind,
    content: LostContent,
    vararg contacts: UnsentContact,
    reason: LossReason = LossReason.DISCARDED,
    mayHaveBeenSent: Boolean = false,
    seen: Boolean = true
) = LostItem(
    id = id,
    kind = kind,
    reason = reason,
    contacts = contacts.toList(),
    content = content,
    lostAt = Instant.ofEpochMilli(LOST_AT),
    mayHaveBeenSent = mayHaveBeenSent,
    seen = seen
)

fun lostNote(
    id: String,
    vararg contacts: UnsentContact,
    text: String = "lost $id",
    mayHaveBeenSent: Boolean = false,
    seen: Boolean = true
) = lost(
    id,
    LostKind.NOTE,
    LostContent.Note(NoteInput(content = text, date = "2026-03-04T00:00:00Z")),
    *contacts,
    mayHaveBeenSent = mayHaveBeenSent,
    seen = seen
)

fun lostActivity(id: String, vararg contacts: UnsentContact) = lost(
    id,
    LostKind.ACTIVITY,
    LostContent.Activity(
        ActivityInput(
            title = "Lunch",
            type = "meal",
            date = "2026-03-04T00:00:00Z",
            endDate = "2026-03-05T00:00:00Z",
            description = "about the trip",
            location = "Utrecht",
            contactIds = contacts.map { it.id },
            externalRef = "geopulse:stay:1"
        )
    ),
    *contacts
)

fun lostCall(id: String, vararg contacts: UnsentContact) = lost(
    id,
    LostKind.CALL,
    LostContent.Interaction(
        phoneNumber = "+4912345",
        missed = true,
        saveAs = ActivityInput(
            title = "Missed call",
            type = "call",
            date = "2026-03-04T10:15:00Z",
            contactIds = contacts.map { it.id }.takeIf { it.isNotEmpty() }
        )
    ),
    *contacts,
    reason = LossReason.EVICTED,
    mayHaveBeenSent = true
)

fun lostMessage(id: String, vararg contacts: UnsentContact) = lost(
    id,
    LostKind.MESSAGE,
    LostContent.Interaction(
        phoneNumber = "+4967890",
        missed = false,
        saveAs = ActivityInput(
            title = "Message",
            type = "message",
            date = "2026-03-04T10:15:00Z",
            contactIds = contacts.map { it.id }.takeIf { it.isNotEmpty() }
        )
    ),
    *contacts,
    reason = LossReason.EVICTED,
    mayHaveBeenSent = true
)

fun unreadable(id: String) = lost(
    id,
    LostKind.NOTE,
    LostContent.Raw("{raw $id"),
    reason = LossReason.UNREADABLE
)
