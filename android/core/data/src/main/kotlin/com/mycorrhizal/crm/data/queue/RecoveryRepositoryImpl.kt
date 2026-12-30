package com.mycorrhizal.crm.data.queue

import android.database.SQLException
import android.util.Log
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.Losses
import com.mycorrhizal.crm.domain.repository.LostItem
import com.mycorrhizal.crm.domain.repository.RecoveryRepository
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.domain.repository.UnsentSummary
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

@Singleton
class RecoveryRepositoryImpl @Inject constructor(
    private val sessionManager: SessionManager,
    private val queue: QueueDatabaseHolder,
    private val unsent: UnsentRepository,
    private val decoder: RecoveryEntryDecoder
) : RecoveryRepository {

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeSummary(): Flow<UnsentSummary?> =
        sessionManager.observeQueueKey(queue).flatMapLatest { key ->
            if (key == null) {
                flowOf(null)
            } else {
                // Not null: that would hide that nothing is known.
                summary(key.ownerKey, key.serverUrl)
                    .orOnQueryFailure(UnsentSummary(available = false), TAG)
            }
        }

    private fun summary(ownerKey: String, serverUrl: String): Flow<UnsentSummary> = flow {
        val opened = queue.use { db ->
            val dao = db.recoveryDao()
            emitAll(
                combine(
                    unsent.observeItems(),
                    heldCount(db, ownerKey, serverUrl),
                    dao.observeByOwner(ownerKey),
                    dao.observeDroppedCount(ownerKey)
                ) { items, held, entries, dropped ->
                    UnsentSummary(
                        unsent = items.size + held,
                        losses = entries.size,
                        unseenLosses = entries.count { !it.seen },
                        dropped = dropped
                    )
                }
            )
        }
        if (opened == null) emit(UnsentSummary(available = false))
    }

    /**
     * Issue #4327: what waits for another server address: every queued row of this owner, and
     * the calls and texts of the group being asked about.
     */
    private fun heldCount(db: QueueDatabase, ownerKey: String, serverUrl: String): Flow<Int> =
        combine(
            db.pendingWriteDao().observeByOwner(ownerKey),
            sessionManager.observeHeldInteractions()
        ) { rows, calls -> rows.count { it.serverUrl != serverUrl } + (calls?.count ?: 0) }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeLosses(): Flow<Losses> =
        sessionManager.observeQueueKey(queue).flatMapLatest { key ->
            if (key == null) {
                flowOf(Losses())
            } else {
                losses(key.ownerKey).orOnQueryFailure(Losses(), TAG)
            }
        }

    private fun losses(ownerKey: String): Flow<Losses> = flow {
        val opened = queue.use { db ->
            val dao = db.recoveryDao()
            emitAll(
                combine(
                    dao.observeByOwner(ownerKey),
                    dao.observeDroppedCount(ownerKey)
                ) { entries, dropped -> Losses(entries.map(decoder::item), dropped) }
            )
        }
        if (opened == null) emit(Losses())
    }

    override suspend fun get(id: String): LostItem? = withOwner { dao, owner ->
        dao.getById(owner, id)?.let(decoder::item)
    }

    override suspend fun markSeen() {
        withOwner { dao, owner -> dao.markAllSeen(owner) }
    }

    override suspend fun remove(id: String) {
        withOwner { dao, owner -> dao.deleteById(owner, id) }
    }

    override suspend fun removeAll() {
        withOwner { dao, owner -> dao.deleteAll(owner) }
    }

    override suspend fun retryOpen() {
        queue.use { }
    }

    override suspend fun deleteUnreadable() = queue.deleteUnreadable()

    /**
     * Runs [block] with the signed-in user's key, or returns null when there is none. A database
     * failure also returns null: a change then leaves everything as it was.
     */
    private suspend fun <T> withOwner(block: suspend (RecoveryDao, String) -> T): T? {
        val owner = sessionManager.queueOwner()?.ownerKey ?: return null
        return try {
            queue.use { block(it.recoveryDao(), owner) }
        } catch (e: SQLException) {
            // Issue #4417. The type only: the message could carry queued content.
            Log.e(TAG, "An operation on a lost item failed: ${e.javaClass.name}")
            null
        }
    }

    private companion object {
        const val TAG = "RecoveryRepositoryImpl"
    }
}
