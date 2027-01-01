package com.mycorrhizal.crm.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
abstract class CachedNoteDao : SyncStateAccess {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertAll(notes: List<CachedNote>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(note: CachedNote)

    @Query("SELECT * FROM cached_notes WHERE deleted = 0 ORDER BY date DESC")
    abstract suspend fun getAll(): List<CachedNote>

    @Query("SELECT * FROM cached_notes WHERE deleted = 0 AND contactId IS NULL ORDER BY date DESC")
    abstract suspend fun getUnassigned(): List<CachedNote>

    @Query(
        "SELECT * FROM cached_notes WHERE deleted = 0 AND contactId = :contactId ORDER BY date DESC"
    )
    abstract suspend fun getForContact(contactId: Int): List<CachedNote>

    @Query("SELECT * FROM cached_notes WHERE id = :id")
    abstract suspend fun getById(id: Int): CachedNote?

    /** M19: drop the local row after a successful server-side soft delete. */
    @Query("DELETE FROM cached_notes WHERE id = :id")
    abstract suspend fun deleteById(id: Int)

    @Query("SELECT id FROM cached_notes")
    abstract suspend fun getAllIds(): List<Int>

    @Query("SELECT id FROM cached_notes WHERE contactId = :contactId")
    abstract suspend fun getIdsForContact(contactId: Int): List<Int>

    @Query("SELECT id FROM cached_notes WHERE contactId IS NULL")
    abstract suspend fun getUnassignedIds(): List<Int>

    @Query("DELETE FROM cached_notes WHERE id IN (:ids)")
    abstract suspend fun deleteByIds(ids: List<Int>)

    @Query("SELECT COUNT(*) FROM cached_notes WHERE deleted = 0")
    abstract suspend fun count(): Int

    @Query(
        "SELECT COALESCE(SUM(COALESCE(LENGTH(content), 0) + COALESCE(LENGTH(date), 0) + " +
            "COALESCE(LENGTH(uuid), 0)), 0) FROM cached_notes WHERE deleted = 0"
    )
    abstract suspend fun approxBytes(): Long

    /**
     * Full-resync pruning (ADR 0048): once every page of a list has been seen, drop the cached
     * rows of that list which the server no longer returned.
     */
    // Each returns the ids it removed.
    @Transaction
    open suspend fun retainAll(ids: Set<Int>): List<Int> = deleteMissing(getAllIds(), ids)

    @Transaction
    open suspend fun retainForContact(contactId: Int, ids: Set<Int>): List<Int> =
        deleteMissing(getIdsForContact(contactId), ids)

    @Transaction
    open suspend fun retainUnassigned(ids: Set<Int>): List<Int> =
        deleteMissing(getUnassignedIds(), ids)

    private suspend fun deleteMissing(cached: List<Int>, keep: Set<Int>): List<Int> {
        val missing = cached.filterNot { it in keep }
        // Chunked to stay under SQLite's bound-parameter limit.
        missing.chunked(DELETE_CHUNK).forEach { deleteByIds(it) }
        return missing
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract override suspend fun upsertSyncState(state: CacheSyncState)

    @Query("SELECT * FROM cache_sync_state WHERE surface = :surface AND scope = :scope")
    abstract override suspend fun getSyncState(surface: String, scope: String): CacheSyncState?

    private companion object {
        const val DELETE_CHUNK = 500
    }
}
