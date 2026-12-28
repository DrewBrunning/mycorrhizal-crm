package com.mycorrhizal.crm.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.mycorrhizal.crm.domain.repository.HeldRows

@Dao
interface PendingInteractionDao {
    @Insert
    suspend fun insert(interaction: PendingInteraction): Long

    /**
     * Live, retryable rows only: rows retained across a session expiry (#3453) wait for their
     * owner's login, and rows parked as permanently failed (#3454) never retry.
     */
    @Query(
        "SELECT * FROM pending_interactions WHERE synced = 0 AND ownerKey IS NULL " +
            "AND failedPermanently = 0 ORDER BY timestampMillis ASC"
    )
    suspend fun getUnsynced(): List<PendingInteraction>

    /** Issue #3453: stamps the live unsynced rows with the expiring session's owner. */
    @Query(
        "UPDATE pending_interactions SET ownerKey = :ownerKey, ownerServerUrl = :serverUrl " +
            "WHERE synced = 0 AND ownerKey IS NULL"
    )
    suspend fun assignOwner(ownerKey: String, serverUrl: String?)

    /** Issue #3453: a different user signed in — their predecessor's retained rows are not theirs. */
    @Query("DELETE FROM pending_interactions WHERE ownerKey IS NOT NULL AND ownerKey != :ownerKey")
    suspend fun deleteOwnedByOthers(ownerKey: String)

    /**
     * Issue #3453: the retained rows of this owner recorded for [serverUrl] are live again.
     * `IS` so that null matches the rows with no recorded address (#4316).
     */
    @Query(
        "UPDATE pending_interactions SET ownerKey = NULL, ownerServerUrl = NULL " +
            "WHERE ownerKey = :ownerKey AND ownerServerUrl IS :serverUrl"
    )
    suspend fun releaseOwned(ownerKey: String, serverUrl: String?)

    /** Issue #4316: one address's retained rows, which the user is discarding. */
    @Query(
        "SELECT * FROM pending_interactions " +
            "WHERE synced = 0 AND ownerKey = :ownerKey AND ownerServerUrl IS :serverUrl"
    )
    suspend fun owned(ownerKey: String, serverUrl: String?): List<PendingInteraction>

    /** Issue #4316: every unsynced row retained for some owner, parked ones included. */
    @Query("SELECT COUNT(*) FROM pending_interactions WHERE synced = 0 AND ownerKey IS NOT NULL")
    suspend fun countRetained(): Int

    /** Issue #4316: the oldest address group still retained for this owner. */
    @Query(
        "SELECT ownerServerUrl AS serverUrl, COUNT(*) AS count FROM pending_interactions " +
            "WHERE synced = 0 AND ownerKey = :ownerKey " +
            "GROUP BY ownerServerUrl ORDER BY MIN(id) LIMIT 1"
    )
    suspend fun firstRetainedGroup(ownerKey: String): HeldRows?

    /** Issue #4326: every unsynced row, tagged or not and parked ones included. */
    @Query("SELECT COUNT(*) FROM pending_interactions WHERE synced = 0")
    suspend fun countAllUnsynced(): Int

    /** Issue #3453: every unsynced row, retained or live — the cleaner snapshots these. */
    @Query("SELECT * FROM pending_interactions WHERE synced = 0 ORDER BY id ASC")
    suspend fun getAllUnsynced(): List<PendingInteraction>

    @Query("UPDATE pending_interactions SET synced = 1, syncedAt = :syncedAt WHERE id = :id")
    suspend fun markSynced(id: Long, syncedAt: String)

    @Query("SELECT COUNT(*) FROM pending_interactions WHERE synced = 0 AND failedPermanently = 0")
    suspend fun countUnsynced(): Int

    /** Issue #3454: counts one more failed 5xx attempt on the row. */
    @Query("UPDATE pending_interactions SET attempts = attempts + 1 WHERE id = :id")
    suspend fun incrementAttempts(id: Long)

    @Query("SELECT attempts FROM pending_interactions WHERE id = :id")
    suspend fun attemptsOf(id: Long): Int?

    /** Issue #3454: parks a row the server will never accept; it leaves [getUnsynced]. */
    @Query("UPDATE pending_interactions SET failedPermanently = 1 WHERE id = :id")
    suspend fun markFailedPermanently(id: Long)

    /** Issue #3454: live parked rows (a retained owner's rows are not this session's to show). */
    @Query(
        "SELECT COUNT(*) FROM pending_interactions WHERE synced = 0 AND failedPermanently = 1 " +
            "AND ownerKey IS NULL"
    )
    suspend fun countFailedPermanently(): Int

    @Query("DELETE FROM pending_interactions WHERE synced = 1")
    suspend fun deleteSynced()

    /** ANDROID-02 (issue #479): backfills a row that somehow has no retry key yet. */
    @Query("UPDATE pending_interactions SET idempotencyKey = :key WHERE id = :id")
    suspend fun setIdempotencyKey(id: Long, key: String)

    /**
     * ANDROID-02 (issue #479): drops a stale contact link on reconnect (ADR-0009). The body
     * changes, so the row gets a new key and counts as never sent (#4330), in one statement.
     */
    @Query(
        "UPDATE pending_interactions SET matchedContactId = NULL, idempotencyKey = :newKey, " +
            "firstSentAt = NULL, keyWindowHours = NULL WHERE id = :id"
    )
    suspend fun clearMatchedContact(id: Long, newKey: String)

    /** Issue #4330: stores, or with nulls forgets, the first send that may have arrived. */
    @Query(
        "UPDATE pending_interactions SET firstSentAt = :firstSentAt, " +
            "keyWindowHours = :keyWindowHours WHERE id = :id"
    )
    suspend fun setFirstSent(id: Long, firstSentAt: Long?, keyWindowHours: Int?)

    /** Issue #4329: the unsynced rows past the newest [keep], oldest first. */
    @Query(
        "SELECT * FROM (SELECT * FROM pending_interactions WHERE synced = 0 " +
            "ORDER BY timestampMillis DESC, id DESC LIMIT -1 OFFSET :keep) " +
            "ORDER BY timestampMillis ASC, id ASC"
    )
    suspend fun pastCap(keep: Int): List<PendingInteraction>

    /**
     * ANDROID-02 (issue #479) recommended action 7: evicts the oldest unsynced
     * rows without recording them, so the queue stays bounded at [keep] even when
     * Possible losses cannot be written (issue #4329).
     */
    @Query(
        "DELETE FROM pending_interactions WHERE synced = 0 AND id NOT IN " +
            "(SELECT id FROM pending_interactions WHERE synced = 0 " +
            "ORDER BY timestampMillis DESC, id DESC LIMIT :keep)"
    )
    suspend fun trimUnsynced(keep: Int)

    /** Issue #4329: deletes rows that have been recorded as losses. */
    @Query("DELETE FROM pending_interactions WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    /**
     * Issue #721: exact-match dedupe for [PendingInteractionRepository.recordIfNew]
     * — an already-staged interaction with the same kind / phone / timestamp
     * (the signature a provider-backed reader yields for the same underlying
     * call or message) must not be staged twice by an overlapping run.
     */
    @Query(
        "SELECT COUNT(*) FROM pending_interactions WHERE kind = :kind " +
            "AND phoneNumber = :phoneNumber AND timestampMillis = :timestampMillis"
    )
    suspend fun countExact(kind: String, phoneNumber: String, timestampMillis: Long): Int

    @Query(
        "SELECT * FROM pending_interactions WHERE kind = :kind AND phoneNumber = :phoneNumber AND timestampMillis > :sinceMillis ORDER BY timestampMillis DESC LIMIT 1"
    )
    suspend fun findRecent(
        kind: String,
        phoneNumber: String,
        sinceMillis: Long
    ): PendingInteraction?
}
