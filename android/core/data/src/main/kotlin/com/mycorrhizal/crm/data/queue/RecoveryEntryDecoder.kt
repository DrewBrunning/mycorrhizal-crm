package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.data.repository.PendingInteractionFlusher
import com.mycorrhizal.crm.domain.repository.LossReason
import com.mycorrhizal.crm.domain.repository.LostContent
import com.mycorrhizal.crm.domain.repository.LostItem
import com.mycorrhizal.crm.domain.repository.LostKind
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.NoteInput
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import java.time.Instant
import javax.inject.Inject

/** What `recovery_entries.content` holds for a call or text. */
@JsonClass(generateAdapter = true)
data class StoredInteraction(
    val timestampMillis: Long,
    val direction: String? = null,
    val phoneNumber: String? = null
)

/** How a stored loss is shown. Anything this build cannot read is shown as its text. */
class RecoveryEntryDecoder @Inject constructor(moshi: Moshi, private val codec: QueueRowCodec) {
    private val noteAdapter = moshi.adapter(NoteInput::class.java)
    private val activityAdapter = moshi.adapter(ActivityInput::class.java)
    private val interactionAdapter = moshi.adapter(StoredInteraction::class.java)

    fun item(entry: RecoveryEntry): LostItem {
        val kind = when (entry.kind) {
            QueueKind.NOTE -> LostKind.NOTE
            QueueKind.ACTIVITY -> LostKind.ACTIVITY
            QueueKind.CALL -> LostKind.CALL
            QueueKind.MESSAGE -> LostKind.MESSAGE
            else -> LostKind.OTHER
        }
        val reason = when (entry.reason) {
            RecoveryReason.DISCARDED -> LossReason.DISCARDED
            RecoveryReason.EVICTED -> LossReason.EVICTED
            else -> LossReason.UNREADABLE
        }
        val contacts = codec.contacts(entry.contacts)
        val content = content(entry, kind, contacts.firstOrNull()?.id)
        return LostItem(
            id = entry.id,
            kind = kind,
            reason = reason,
            contacts = contacts,
            content = content.takeIf { entry.reason != RecoveryReason.UNREADABLE }
                ?: LostContent.Raw(entry.content),
            lostAt = Instant.ofEpochMilli(entry.lostAt),
            mayHaveBeenSent = entry.mayHaveBeenSent,
            seen = entry.seen
        )
    }

    private fun content(entry: RecoveryEntry, kind: LostKind, contactId: Int?): LostContent {
        val decoded = runCatching {
            when (kind) {
                LostKind.NOTE -> noteAdapter.fromJson(entry.content)?.let(LostContent::Note)

                LostKind.ACTIVITY ->
                    activityAdapter.fromJson(entry.content)?.let(LostContent::Activity)

                LostKind.CALL, LostKind.MESSAGE ->
                    interactionAdapter.fromJson(entry.content)
                        ?.let { interaction(it, entry.kind, contactId) }

                LostKind.OTHER -> null
            }
        }.getOrNull()
        return decoded ?: LostContent.Raw(entry.content)
    }

    private fun interaction(stored: StoredInteraction, kind: String, contactId: Int?) =
        LostContent.Interaction(
            phoneNumber = stored.phoneNumber,
            missed = stored.direction == PendingInteractionFlusher.DIR_MISSED,
            saveAs = PendingInteractionFlusher.activityFor(
                kind = kind,
                direction = stored.direction,
                timestampMillis = stored.timestampMillis,
                contactId = contactId,
                externalRef = null
            )
        )
}
