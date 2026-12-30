package com.mycorrhizal.crm.data.queue

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Every read and state change filters on `ownerKey` here, never only in the caller. */
@Dao
interface PendingWriteDao {

    @Insert
    suspend fun insert(write: PendingWrite)

    @Query("SELECT * FROM pending_writes WHERE ownerKey = :ownerKey AND localId = :localId")
    suspend fun getById(ownerKey: String, localId: String): PendingWrite?

    /** Oldest first, the order they are sent in. */
    @Query("SELECT * FROM pending_writes WHERE ownerKey = :ownerKey ORDER BY createdAt, localId")
    fun observeByOwner(ownerKey: String): Flow<List<PendingWrite>>

    /** Issue #4327: the user said [newUrl] is the server the rows of [oldUrl] were written for. */
    @Query(
        "UPDATE pending_writes SET serverUrl = :newUrl " +
            "WHERE ownerKey = :ownerKey AND serverUrl = :oldUrl"
    )
    suspend fun changeServerUrl(ownerKey: String, oldUrl: String, newUrl: String): Int

    @Query("SELECT COUNT(*) FROM pending_writes WHERE ownerKey = :ownerKey")
    suspend fun countByOwner(ownerKey: String): Int

    /** Returns 0 when the row is not this owner's or is no longer in state [from]. */
    @Query(
        "UPDATE pending_writes SET state = :to " +
            "WHERE localId = :localId AND ownerKey = :ownerKey AND state = :from"
    )
    suspend fun changeState(ownerKey: String, localId: String, from: String, to: String): Int

    /** The rows a pass sends, oldest first. A `sending` one was left by a dead process. */
    @Query(
        "SELECT localId FROM pending_writes " +
            "WHERE ownerKey = :ownerKey AND serverUrl = :serverUrl " +
            "AND state IN ('pending', 'sending') ORDER BY createdAt, localId"
    )
    suspend fun sendableIds(ownerKey: String, serverUrl: String): List<String>

    /** [sendableIds] without the rows still waiting for their next attempt at [now]. */
    @Query(
        "SELECT localId FROM pending_writes " +
            "WHERE ownerKey = :ownerKey AND serverUrl = :serverUrl " +
            "AND state IN ('pending', 'sending') " +
            "AND (nextAttemptAt IS NULL OR nextAttemptAt <= :now)"
    )
    suspend fun dueIds(ownerKey: String, serverUrl: String, now: Long): List<String>

    /** Only safe under the session gate, where no send can be running. */
    @Query(
        "UPDATE pending_writes SET state = 'pending' " +
            "WHERE ownerKey = :ownerKey AND state = 'sending'"
    )
    suspend fun resetSending(ownerKey: String)

    @Query(
        "UPDATE pending_writes SET firstSentAt = :firstSentAt, keyWindowHours = :keyWindowHours " +
            "WHERE ownerKey = :ownerKey AND localId = :localId"
    )
    suspend fun markFirstSent(
        ownerKey: String,
        localId: String,
        firstSentAt: Long,
        keyWindowHours: Int?
    )

    /** What one attempt leaves behind. Returns 0 when the row is no longer being sent. */
    @Suppress("LongParameterList") // One column each.
    @Query(
        "UPDATE pending_writes SET state = :state, firstSentAt = :firstSentAt, " +
            "keyWindowHours = :keyWindowHours, serverErrors = :serverErrors, " +
            "nextAttemptAt = :nextAttemptAt, failure = :failure " +
            "WHERE ownerKey = :ownerKey AND localId = :localId AND state = 'sending'"
    )
    suspend fun finishAttempt(
        ownerKey: String,
        localId: String,
        state: String,
        firstSentAt: Long?,
        keyWindowHours: Int?,
        serverErrors: Int,
        nextAttemptAt: Long?,
        failure: String?
    ): Int

    /** An edit: only for a refused row, or one the server certainly never received. */
    @Suppress("LongParameterList") // One column each.
    @Query(
        "UPDATE pending_writes SET path = :path, body = :body, contacts = :contacts, " +
            "entryDate = :entryDate, idempotencyKey = :idempotencyKey, firstSentAt = NULL, " +
            "keyWindowHours = NULL, serverErrors = 0, nextAttemptAt = NULL, failure = NULL, " +
            "state = 'pending' WHERE ownerKey = :ownerKey AND localId = :localId " +
            "AND (state = 'failed' OR (state = 'pending' AND firstSentAt IS NULL))"
    )
    suspend fun replaceContent(
        ownerKey: String,
        localId: String,
        path: String,
        body: String,
        contacts: String,
        entryDate: String?,
        idempotencyKey: String
    ): Int

    /** Makes a row in state [from] due again, keeping its key, bytes and history. */
    @Query(
        "UPDATE pending_writes SET state = 'pending', nextAttemptAt = NULL, failure = NULL " +
            "WHERE ownerKey = :ownerKey AND localId = :localId AND state = :from"
    )
    suspend fun retry(ownerKey: String, localId: String, from: String): Int

    /** Starts a row that needs review over, as a new request. */
    @Query(
        "UPDATE pending_writes SET state = 'pending', idempotencyKey = :idempotencyKey, " +
            "firstSentAt = NULL, keyWindowHours = NULL, serverErrors = 0, nextAttemptAt = NULL, " +
            "failure = NULL " +
            "WHERE ownerKey = :ownerKey AND localId = :localId AND state = 'needs_review'"
    )
    suspend fun restart(ownerKey: String, localId: String, idempotencyKey: String): Int

    /** Removes the row only while it is still in [state]. */
    @Query(
        "DELETE FROM pending_writes " +
            "WHERE ownerKey = :ownerKey AND localId = :localId AND state = :state"
    )
    suspend fun deleteInState(ownerKey: String, localId: String, state: String): Int

    @Query("DELETE FROM pending_writes WHERE ownerKey = :ownerKey AND localId = :localId")
    suspend fun deleteById(ownerKey: String, localId: String): Int

    @Query("DELETE FROM pending_writes WHERE ownerKey != :ownerKey")
    suspend fun deleteOtherOwners(ownerKey: String): Int

    @Query(
        "SELECT ownerKey, COUNT(*) AS count FROM pending_writes " +
            "WHERE ownerKey != :ownerKey GROUP BY ownerKey ORDER BY ownerKey"
    )
    suspend fun otherOwners(ownerKey: String): List<OwnerCount>

    @Query(
        "SELECT ownerKey, COUNT(*) AS count FROM pending_writes GROUP BY ownerKey ORDER BY ownerKey"
    )
    suspend fun countsByOwner(): List<OwnerCount>
}
