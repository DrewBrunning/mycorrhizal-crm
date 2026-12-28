package com.mycorrhizal.crm.data.session

import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.queue.QueueDatabaseHolder
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import kotlin.coroutines.cancellation.CancellationException

/** Counts what a wipe would delete. Takes no session lock. */
fun interface DataAtRiskSource {
    suspend fun count(): DataAtRisk
}

/** [DataAtRiskSource] over both databases, every owner included (issue #4326). */
class DatabaseDataAtRiskSource(
    private val database: AppDatabase,
    private val queue: QueueDatabaseHolder
) : DataAtRiskSource {

    override suspend fun count(): DataAtRisk {
        val interactions = readOrNull { database.pendingInteractionDao().countAllUnsynced() }
        val queued = readOrNull {
            queue.use { db ->
                db.pendingWriteDao().countsByOwner().sumOf { it.count } to
                    db.recoveryDao().countsByOwner().sumOf { it.count }
            }
        }
        return DataAtRisk(
            unsentItems = queued?.first ?: 0,
            interactions = interactions ?: 0,
            possibleLosses = queued?.second ?: 0,
            unreadable = interactions == null || queued == null
        )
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
