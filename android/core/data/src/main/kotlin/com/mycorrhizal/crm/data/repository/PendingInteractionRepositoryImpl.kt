package com.mycorrhizal.crm.data.repository

import androidx.room.withTransaction
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.PendingInteractionDao
import com.mycorrhizal.crm.data.queue.OutboxLossRecorder
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.HeldRows
import com.mycorrhizal.crm.domain.repository.OUTBOX_UNSYNCED_CAP
import com.mycorrhizal.crm.domain.repository.OutboxOwnership
import com.mycorrhizal.crm.domain.repository.PendingInteraction as DomainPendingInteraction
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import java.util.UUID
import java.util.logging.Logger
import javax.inject.Inject
import javax.inject.Provider
import kotlin.coroutines.cancellation.CancellationException

/**
 * Room-backed [PendingInteractionRepository].
 *
 * ANDROID-02 (issue #479): `record()` is the single write path into the
 * outbox, so it is where both the retry-key assignment and the bounded-queue
 * policy live:
 *
 *  - Every row gets an [idempotencyKey] (a fresh UUID) when none is supplied.
 *    The sync worker sends it as the CON-04/ADR-0010 `Idempotency-Key` header,
 *    so an ambiguous-failure retry replays server-side instead of duplicating
 *    the Activity. The key is assigned here — the moment the logical operation
 *    enters the outbox — not by the worker, so it is stable for the row's whole
 *    life and unique across a user's devices (each device has its own UUIDs).
 *
 *  - The unsynced queue is bounded at [OUTBOX_UNSYNCED_CAP]: after every
 *    insert, the oldest unsynced rows past the cap are evicted, each one first
 *    copied to Possible losses (issue #4329; see [trimToCap]). The cap is a deliberate decision (issue #479 recommended
 *    action 7) — an outbox that grows without limit while offline is a storage
 *    problem and eventually a crash, and keeping the *newest* interactions (a
 *    user is likeliest to care about the call they just made) while dropping
 *    the oldest is the least-bad behavior at the limit. Reaching the cap
 *    requires roughly [OUTBOX_UNSYNCED_CAP] captures with no successful sync
 *    in between — months of offline call/SMS tracking at normal volumes.
 */
class PendingInteractionRepositoryImpl @Inject constructor(
    private val dao: PendingInteractionDao,
    private val database: AppDatabase,
    private val losses: OutboxLossRecorder,
    private val sessionManager: Provider<SessionManager>
) : PendingInteractionRepository,
    OutboxOwnership {
    override suspend fun record(interaction: DomainPendingInteraction) {
        dao.insert(interaction.toEntity())
        trimToCap()
    }

    override suspend fun unsynced(): List<DomainPendingInteraction> =
        dao.getUnsynced().map { it.toDomain() }

    override suspend fun markSynced(id: Long, syncedAt: String) {
        dao.markSynced(id, syncedAt)
    }

    override suspend fun deleteSynced() {
        dao.deleteSynced()
    }

    override suspend fun recordIfNew(interaction: DomainPendingInteraction): Boolean {
        val phoneNumber = interaction.phoneNumber
        val inserted = database.withTransaction {
            if (phoneNumber != null &&
                dao.countExact(interaction.kind, phoneNumber, interaction.timestampMillis) > 0
            ) {
                false
            } else {
                dao.insert(interaction.toEntity())
                true
            }
        }
        if (inserted) trimToCap()
        return inserted
    }

    /**
     * Issue #4329: drops the rows past the cap. The recovery list is another database, so the
     * entry is written first and the row deleted second: a crash in between records it, and the
     * next trim deletes it without a second entry. A row that cannot be recorded stays, up to
     * twice the cap.
     */
    // detekt(TooGenericExceptionCaught): whatever stops the copy, the row must not be deleted,
    // and the capture that triggered the trim is already stored.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun trimToCap() {
        val past = dao.pastCap(OUTBOX_UNSYNCED_CAP)
        if (past.isEmpty()) return
        val recorded = try {
            val liveOwner = if (past.all { it.ownerKey != null }) {
                null
            } else {
                // A capture can start the process: without this there is no owner yet.
                val session = sessionManager.get()
                session.awaitHydrated()
                session.queueOwner()
            }
            losses.record(past, evicted = true, liveOwner = liveOwner)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: nothing that could carry what was captured reaches the log.
            logger.warning("Could not record the calls and texts past the cap: ${e.javaClass.name}")
            false
        }
        if (recorded) {
            dao.deleteByIds(past.map { it.id })
        } else {
            dao.trimUnsynced(OUTBOX_UNSYNCED_CAP * 2)
        }
    }

    override suspend fun assignOwner(ownerKey: String, serverUrl: String) {
        dao.assignOwner(ownerKey, serverUrl)
    }

    override suspend fun adoptOwner(ownerKey: String, serverUrl: String) {
        database.withTransaction {
            dao.deleteOwnedByOthers(ownerKey)
            dao.releaseOwned(ownerKey, serverUrl)
        }
    }

    override suspend fun retainedCount(): Int = dao.countRetained()

    override suspend fun held(ownerKey: String): HeldRows? = dao.firstRetainedGroup(ownerKey)

    override suspend fun releaseHeld(ownerKey: String, serverUrl: String?) =
        dao.releaseOwned(ownerKey, serverUrl)

    override suspend fun deleteHeld(ownerKey: String, serverUrl: String?) {
        val rows = dao.owned(ownerKey, serverUrl)
        // Throwing leaves them held, and the next sign-in asks again.
        check(losses.record(rows, evicted = false)) { "Possible losses cannot be opened" }
        dao.deleteByIds(rows.map { it.id })
    }

    override suspend fun setIdempotencyKey(id: Long, key: String) {
        dao.setIdempotencyKey(id, key)
    }

    override suspend fun clearMatchedContact(id: Long, newKey: String) {
        dao.clearMatchedContact(id, newKey)
    }

    override suspend fun markFirstSent(id: Long, firstSentAt: Long, keyWindowHours: Int) {
        dao.setFirstSent(id, firstSentAt, keyWindowHours)
    }

    override suspend fun clearFirstSent(id: Long) {
        dao.setFirstSent(id, null, null)
    }

    override suspend fun recordFailedAttempt(id: Long): Int = database.withTransaction {
        dao.incrementAttempts(id)
        dao.attemptsOf(id) ?: 0
    }

    override suspend fun markFailedPermanently(id: Long) {
        dao.markFailedPermanently(id)
    }

    override suspend fun failedPermanentlyCount(): Int = dao.countFailedPermanently()

    private companion object {
        val logger: Logger = Logger.getLogger("PendingInteractionRepository")
    }
}

private fun com.mycorrhizal.crm.data.local.PendingInteraction.toDomain(): DomainPendingInteraction =
    DomainPendingInteraction(
        id = id,
        timestampMillis = timestampMillis,
        kind = kind,
        direction = direction,
        phoneNumber = phoneNumber,
        matchedContactId = matchedContactId,
        synced = synced,
        syncedAt = syncedAt,
        idempotencyKey = idempotencyKey,
        attempts = attempts,
        failedPermanently = failedPermanently,
        firstSentAt = firstSentAt,
        keyWindowHours = keyWindowHours
    )

private fun DomainPendingInteraction.toEntity(): com.mycorrhizal.crm.data.local.PendingInteraction =
    com.mycorrhizal.crm.data.local.PendingInteraction(
        id = id,
        timestampMillis = timestampMillis,
        kind = kind,
        direction = direction,
        phoneNumber = phoneNumber,
        matchedContactId = matchedContactId,
        synced = synced,
        syncedAt = syncedAt,
        idempotencyKey = idempotencyKey ?: UUID.randomUUID().toString(),
        attempts = attempts,
        failedPermanently = failedPermanently,
        firstSentAt = firstSentAt,
        keyWindowHours = keyWindowHours
    )
