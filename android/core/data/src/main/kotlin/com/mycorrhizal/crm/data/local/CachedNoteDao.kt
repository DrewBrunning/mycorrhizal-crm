package com.mycorrhizal.crm.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
abstract class CachedNoteDao {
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

    @Query("DELETE FROM cached_notes")
    abstract suspend fun deleteAll()

    @Query("DELETE FROM cached_notes WHERE contactId = :contactId")
    abstract suspend fun deleteForContact(contactId: Int)

    @Query("DELETE FROM cached_notes WHERE contactId IS NULL")
    abstract suspend fun deleteUnassigned()

    @Query("SELECT COUNT(*) FROM cached_notes WHERE deleted = 0")
    abstract suspend fun count(): Int

    @Query(
        "SELECT COALESCE(SUM(COALESCE(LENGTH(content), 0) + COALESCE(LENGTH(date), 0) + " +
            "COALESCE(LENGTH(uuid), 0)), 0) FROM cached_notes WHERE deleted = 0"
    )
    abstract suspend fun approxBytes(): Long

    /** Full-resync replacement in one transaction (ADR 0048). */
    @Transaction
    open suspend fun replaceAll(notes: List<CachedNote>) {
        deleteAll()
        upsertAll(notes)
    }

    @Transaction
    open suspend fun replaceForContact(contactId: Int, notes: List<CachedNote>) {
        deleteForContact(contactId)
        upsertAll(notes)
    }

    @Transaction
    open suspend fun replaceUnassigned(notes: List<CachedNote>) {
        deleteUnassigned()
        upsertAll(notes)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertSyncState(state: CacheSyncState)

    @Query("SELECT * FROM cache_sync_state WHERE surface = :surface")
    abstract suspend fun getSyncState(surface: String): CacheSyncState?
}
