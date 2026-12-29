package com.mycorrhizal.crm.data.session

import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.queue.QueueDatabaseHolder
import com.mycorrhizal.crm.data.queue.QueueHolds
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import java.time.Clock
import kotlin.coroutines.cancellation.CancellationException

/** Counts what a wipe would delete. Takes no session lock. */
fun interface DataAtRiskSource {
    /** [owner] is who the queue is sent as, or null; it bounds [DataAtRisk.sendable] only. */
    suspend fun count(owner: QueueOwner?): DataAtRisk
}

/** [DataAtRiskSource] over both databases, every owner included (issue #4326). */
class DatabaseDataAtRiskSource(
    private val database: AppDatabase,
    private val queue: QueueDatabaseHolder,
    private val holds: QueueHolds,
    private val clock: Clock
) : DataAtRiskSource {

    override suspend fun count(owner: QueueOwner?): DataAtRisk {
        val interactions = readOrNull { database.pendingInteractionDao().countAllUnsynced() }
        val queued = readOrNull {
            queue.use { db ->
                db.pendingWriteDao().countsByOwner().sumOf { it.count } to
                    db.recoveryDao().countsByOwner().sumOf { it.count }
            }
        }
        // Issue #4418: what a send would take on now, by the drain's own rules.
        val sendableInteractions =
            readOrNull { database.pendingInteractionDao().getUnsynced().size }
        val sendableWrites = owner?.let { readOrNull { sendableWrites(it) } }
        return DataAtRisk(
            unsentItems = queued?.first ?: 0,
            interactions = interactions ?: 0,
            possibleLosses = queued?.second ?: 0,
            unreadable = interactions == null || queued == null,
            sendable = (sendableInteractions ?: 0) + (sendableWrites ?: 0)
        )
    }

    private suspend fun sendableWrites(owner: QueueOwner): Int? = queue.use { db ->
        db.pendingWriteDao()
            .dueIds(owner.ownerKey, owner.serverUrl, clock.millis())
            .count { !holds.isHeld(it) }
    }

    // detekt(TooGenericExceptionCaught): any failure to read means the content is unknown.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun <T> readOrNull(read: suspend () -> T): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
