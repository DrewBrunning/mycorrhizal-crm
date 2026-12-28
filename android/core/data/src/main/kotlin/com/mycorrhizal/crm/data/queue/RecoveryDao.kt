package com.mycorrhizal.crm.data.queue

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** How many losses from the call and text outbox are kept per owner. */
const val MAX_INTERACTION_ENTRIES = 500

/** Every read and state change filters on `ownerKey` here, never only in the caller. */
@Dao
interface RecoveryDao {

    /** Returns -1 when this loss (`source`, `sourceId`) is already recorded. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entry: RecoveryEntry): Long

    @Query("SELECT * FROM recovery_entries WHERE ownerKey = :ownerKey AND id = :id")
    suspend fun getById(ownerKey: String, id: String): RecoveryEntry?

    /** Newest first. */
    @Query("SELECT * FROM recovery_entries WHERE ownerKey = :ownerKey ORDER BY lostAt DESC, id")
    fun observeByOwner(ownerKey: String): Flow<List<RecoveryEntry>>

    @Query("SELECT COUNT(*) FROM recovery_entries WHERE ownerKey = :ownerKey")
    suspend fun countByOwner(ownerKey: String): Int

    @Query(
        "UPDATE recovery_entries SET seen = 1 WHERE id = :id AND ownerKey = :ownerKey AND seen = 0"
    )
    suspend fun markSeen(ownerKey: String, id: String): Int

    @Query("DELETE FROM recovery_entries WHERE ownerKey = :ownerKey AND id = :id")
    suspend fun deleteById(ownerKey: String, id: String): Int

    /** Removes other owners' entries and dropped counts; returns the number of entries removed. */
    @Transaction
    suspend fun deleteOtherOwners(ownerKey: String): Int {
        deleteOtherDroppedCounts(ownerKey)
        return deleteOtherEntries(ownerKey)
    }

    @Query("DELETE FROM recovery_entries WHERE ownerKey != :ownerKey")
    suspend fun deleteOtherEntries(ownerKey: String): Int

    @Query("DELETE FROM recovery_dropped WHERE ownerKey != :ownerKey")
    suspend fun deleteOtherDroppedCounts(ownerKey: String)

    @Query(
        "SELECT ownerKey, COUNT(*) AS count FROM recovery_entries " +
            "WHERE ownerKey != :ownerKey GROUP BY ownerKey ORDER BY ownerKey"
    )
    suspend fun otherOwners(ownerKey: String): List<OwnerCount>

    @Query(
        "SELECT ownerKey, COUNT(*) AS count FROM recovery_entries GROUP BY ownerKey ORDER BY ownerKey"
    )
    suspend fun countsByOwner(): List<OwnerCount>

    @Query("SELECT COALESCE(SUM(count), 0) FROM recovery_dropped WHERE ownerKey = :ownerKey")
    suspend fun droppedCount(ownerKey: String): Int

    @Query("SELECT COALESCE(SUM(count), 0) FROM recovery_dropped WHERE ownerKey = :ownerKey")
    fun observeDroppedCount(ownerKey: String): Flow<Int>

    @Query("UPDATE recovery_entries SET seen = 1 WHERE ownerKey = :ownerKey AND seen = 0")
    suspend fun markAllSeen(ownerKey: String): Int

    @Transaction
    suspend fun deleteAll(ownerKey: String) {
        deleteEntries(ownerKey)
        deleteDroppedCount(ownerKey)
    }

    @Query("DELETE FROM recovery_entries WHERE ownerKey = :ownerKey")
    suspend fun deleteEntries(ownerKey: String)

    @Query("DELETE FROM recovery_dropped WHERE ownerKey = :ownerKey")
    suspend fun deleteDroppedCount(ownerKey: String)

    /**
     * [insert] that keeps at most [cap] entries from the interaction outbox per owner: the oldest
     * are removed and counted as dropped. Entries from the queue are never removed here.
     */
    @Transaction
    suspend fun insertCapped(entry: RecoveryEntry, cap: Int = MAX_INTERACTION_ENTRIES): Long {
        val row = insert(entry)
        if (row != -1L && entry.source == RecoverySource.INTERACTION) {
            val dropped = deleteInteractionsPast(entry.ownerKey, cap)
            if (dropped > 0) addDropped(entry.ownerKey, dropped)
        }
        return row
    }

    @Query(
        "DELETE FROM recovery_entries WHERE ownerKey = :ownerKey AND source = 'interaction' " +
            "AND id NOT IN (SELECT id FROM recovery_entries WHERE ownerKey = :ownerKey " +
            "AND source = 'interaction' ORDER BY lostAt DESC, id DESC LIMIT :cap)"
    )
    suspend fun deleteInteractionsPast(ownerKey: String, cap: Int): Int

    @Transaction
    suspend fun addDropped(ownerKey: String, by: Int) {
        insertDroppedIfAbsent(RecoveryDropped(ownerKey, 0))
        increaseDropped(ownerKey, by)
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDroppedIfAbsent(dropped: RecoveryDropped)

    @Query("UPDATE recovery_dropped SET count = count + :by WHERE ownerKey = :ownerKey")
    suspend fun increaseDropped(ownerKey: String, by: Int)
}
