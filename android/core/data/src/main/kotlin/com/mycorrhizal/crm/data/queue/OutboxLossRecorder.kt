package com.mycorrhizal.crm.data.queue

import androidx.room.withTransaction
import com.mycorrhizal.crm.data.local.CachedContactDao
import com.mycorrhizal.crm.data.local.PendingInteraction
import com.mycorrhizal.crm.data.session.QueueOwner
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.squareup.moshi.Moshi
import java.time.Clock
import java.util.UUID
import javax.inject.Inject

/** ADR 0052: copies calls and texts that leave the outbox unsynced into `recovery_entries`. */
class OutboxLossRecorder @Inject constructor(
    private val queue: QueueDatabaseHolder,
    private val contacts: CachedContactDao,
    private val codec: QueueRowCodec,
    moshi: Moshi,
    private val clock: Clock
) {
    private val adapter = moshi.adapter(StoredInteraction::class.java)

    /**
     * Records [rows] for the owner they are tagged with, else [liveOwner]; a row with neither has
     * nobody to show it to and is skipped. Returns false, having recorded nothing, when the queue
     * database cannot be opened. A row already recorded is left as it is.
     *
     * [evicted] is true for rows the outbox dropped by itself and false for the user's discard.
     */
    suspend fun record(
        rows: List<PendingInteraction>,
        evicted: Boolean,
        liveOwner: QueueOwner? = null
    ): Boolean {
        val owned = rows.mapNotNull { row ->
            val ownerKey = row.ownerKey ?: liveOwner?.ownerKey ?: return@mapNotNull null
            val serverUrl =
                if (row.ownerKey != null) row.ownerServerUrl.orEmpty() else liveOwner!!.serverUrl
            Triple(row, ownerKey, serverUrl)
        }
        if (owned.isEmpty()) return true
        val names = contacts.getByIds(owned.mapNotNull { it.first.matchedContactId }.distinct())
            .associate { contact ->
                contact.id to contact.displayName.takeUnless { it == "#${contact.id}" }
            }
        val lostAt = clock.millis()
        return queue.use { db ->
            db.withTransaction {
                val dao = db.recoveryDao()
                owned.forEach { (row, ownerKey, serverUrl) ->
                    dao.insertCapped(
                        RecoveryEntry(
                            id = UUID.randomUUID().toString(),
                            ownerKey = ownerKey,
                            serverUrl = serverUrl,
                            source = RecoverySource.INTERACTION,
                            sourceId = row.idempotencyKey
                                ?: "id:${row.id}:${row.timestampMillis}",
                            reason = if (evicted) {
                                RecoveryReason.EVICTED
                            } else {
                                RecoveryReason.DISCARDED
                            },
                            kind = row.kind,
                            contacts = codec.contacts(
                                listOfNotNull(
                                    row.matchedContactId?.let { UnsentContact(it, names[it]) }
                                )
                            ),
                            content = adapter.toJson(
                                StoredInteraction(
                                    row.timestampMillis,
                                    row.direction,
                                    row.phoneNumber
                                )
                            ),
                            lostAt = lostAt,
                            // The outbox does not record whether a row was attempted.
                            mayHaveBeenSent = true,
                            seen = !evicted
                        )
                    )
                }
            }
        } != null
    }
}
