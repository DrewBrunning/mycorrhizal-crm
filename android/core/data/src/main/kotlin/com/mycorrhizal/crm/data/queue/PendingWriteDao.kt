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

    @Query("SELECT COUNT(*) FROM pending_writes WHERE ownerKey = :ownerKey")
    suspend fun countByOwner(ownerKey: String): Int

    /** Returns 0 when the row is not this owner's or is no longer in state [from]. */
    @Query(
        "UPDATE pending_writes SET state = :to " +
            "WHERE localId = :localId AND ownerKey = :ownerKey AND state = :from"
    )
    suspend fun changeState(ownerKey: String, localId: String, from: String, to: String): Int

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
