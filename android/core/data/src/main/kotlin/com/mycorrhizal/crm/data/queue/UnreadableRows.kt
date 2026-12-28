package com.mycorrhizal.crm.data.queue

import android.database.SQLException
import android.util.Log
import androidx.room.withTransaction
import java.time.Clock
import java.util.UUID

/**
 * ADR 0052: a row this build cannot decode, left by an app update, becomes a recovery entry with
 * its raw text. One being sent is left for the send to finish. A failed move keeps the row.
 */
internal suspend fun QueueDatabase.moveUnreadable(
    rows: List<PendingWrite>,
    codec: QueueRowCodec,
    clock: Clock
) {
    rows.filter { it.state != PendingWriteState.SENDING && !codec.isReadable(it) }.forEach { seen ->
        try {
            withTransaction {
                val row = pendingWriteDao().getById(seen.ownerKey, seen.localId)
                    ?.takeIf { it.state != PendingWriteState.SENDING && !codec.isReadable(it) }
                    ?: return@withTransaction
                recoveryDao().insert(
                    RecoveryEntry(
                        id = UUID.randomUUID().toString(),
                        ownerKey = row.ownerKey,
                        serverUrl = row.serverUrl,
                        source = RecoverySource.QUEUE,
                        sourceId = row.localId,
                        reason = RecoveryReason.UNREADABLE,
                        kind = row.kind,
                        contacts = row.contacts.takeIf(codec::isContactList) ?: "[]",
                        content = row.body,
                        lostAt = clock.millis(),
                        mayHaveBeenSent = row.firstSentAt != null,
                        seen = false
                    )
                )
                pendingWriteDao().deleteInState(row.ownerKey, row.localId, row.state)
            }
        } catch (e: SQLException) {
            // The type only: nothing that could carry queued content reaches the log.
            Log.e("UnreadableRows", "An unreadable item could not be moved: ${e.javaClass.name}")
        }
    }
}
