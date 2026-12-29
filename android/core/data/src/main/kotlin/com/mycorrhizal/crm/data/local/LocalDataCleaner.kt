package com.mycorrhizal.crm.data.local

import android.content.Context
import com.mycorrhizal.crm.data.queue.QueueDatabaseHolder
import com.mycorrhizal.crm.data.session.SessionDataCleaner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Issue #385: wipes the device's cached user data when the session ends
 * (logout, or account removal surfacing as an invalid token). The Room mirror
 * is a server-rebuildable cache, so [AppDatabase.clearAllTables] — which drops
 * every row including the FTS4 index, then rebuilds it — fully purges offline
 * PII; the cached profile-photo/attachment files (Coil's disk cache + the
 * FileProvider's vCard share staging, both under [Context.cacheDir]) are
 * deleted alongside so the "stolen device" story leaves no recoverable contact
 * data outside the (now encrypted) database.
 *
 * The not-yet-synced `pending_interactions` outbox is intentionally cleared
 * by [clear] too, and so is the queue of unsent notes and activities
 * ([QueueDatabaseHolder], ADR 0052): an explicit sign-out is a hand-over of the
 * device, and the privacy wipe takes precedence. A session EXPIRY is not a
 * hand-over, so [clearKeepingOutbox] (issue #3453) keeps the owner-tagged rows
 * and, like [clearKeepingQueue], leaves the queue alone.
 */
class LocalDataCleaner(
    private val context: Context,
    private val database: AppDatabase,
    private val queue: QueueDatabaseHolder,
    private val guard: CacheSessionGuard = CacheSessionGuard()
) : SessionDataCleaner {

    override suspend fun clear() {
        withContext(Dispatchers.IO) {
            // Issue #2065: quiesce cache writers — see CacheSessionGuard.
            guard.wipe {
                wipeCache()
                // ADR 0052: throws when the data could not be removed, so the wipe stays owed.
                queue.wipe()
            }
        }
    }

    override suspend fun clearLateWrites() = clearKeepingQueue()

    override suspend fun clearKeepingQueue() {
        withContext(Dispatchers.IO) { guard.wipe { wipeCache() } }
    }

    /**
     * Issue #3453: an EXPIRED session keeps the owner-tagged unsynced outbox
     * (and, untouched here, the call/SMS watermarks) so queued interactions are
     * not lost; everything else is wiped as in [clear], and the queue database is
     * not touched. Rows are re-inserted with their ids, so the `device:<id>`
     * external ref and the idempotency key stay stable and a later flush cannot
     * duplicate a server activity.
     */
    override suspend fun clearKeepingOutbox() {
        withContext(Dispatchers.IO) {
            guard.wipe {
                val retained = database.pendingInteractionDao().getAllUnsynced()
                database.clearAllTables()
                retained.forEach { database.pendingInteractionDao().insert(it) }
                context.cacheDir.deleteRecursively()
            }
        }
    }

    private fun wipeCache() {
        database.clearAllTables()
        context.cacheDir.deleteRecursively()
    }
}
