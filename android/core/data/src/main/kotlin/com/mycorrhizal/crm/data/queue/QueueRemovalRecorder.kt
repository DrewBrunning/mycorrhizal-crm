package com.mycorrhizal.crm.data.queue

import androidx.room.withTransaction
import com.mycorrhizal.crm.data.session.QueueOwnerCleanup
import java.io.IOException
import java.time.Clock

/**
 * ADR 0052: a different user's sign-in removes the previous owner's unsent items and
 * recovery entries, and keeps only an owner key, a count and a date to tell them.
 */
class QueueRemovalRecorder(
    private val queue: QueueDatabaseHolder,
    private val notices: QueueRemovedNoticeStore,
    private val clock: Clock
) : QueueOwnerCleanup {
    /** Throws when the queue cannot be opened, so the removal stays owed (issue #4419). */
    override suspend fun removeOtherOwners(ownerKey: String) {
        queue.use { db ->
            db.withTransaction {
                val writes = db.pendingWriteDao()
                val recovery = db.recoveryDao()
                (writes.otherOwners(ownerKey) + recovery.otherOwners(ownerKey))
                    .groupBy({ it.ownerKey }, { it.count })
                    // Saved first: a notice that cannot be written rolls the deletes back.
                    .forEach { (owner, counts) ->
                        notices.save(QueueRemovedNotice(owner, counts.sum(), clock.millis()))
                    }
                writes.deleteOtherOwners(ownerKey)
                recovery.deleteOtherOwners(ownerKey)
            }
        } ?: throw IOException("The unsent-items database could not be opened")
    }

    override suspend fun forgetProfile(profileId: String) = notices.deleteProfile(profileId)
}
