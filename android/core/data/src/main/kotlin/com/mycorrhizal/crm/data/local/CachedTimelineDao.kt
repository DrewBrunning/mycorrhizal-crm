package com.mycorrhizal.crm.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface CachedLifeEventDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedLifeEvent>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: CachedLifeEvent)

    @Query("SELECT * FROM cached_life_events WHERE entityId = :entityId ORDER BY updatedAt DESC")
    suspend fun getForContact(entityId: String): List<CachedLifeEvent>

    @Query("DELETE FROM cached_life_events WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM cached_life_events WHERE entityId = :entityId")
    suspend fun deleteForContact(entityId: String)

    @Query("DELETE FROM cached_life_events")
    suspend fun deleteAll()
}

@Dao
abstract class CachedGiftDao : SyncStateAccess {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertAll(items: List<CachedGift>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(item: CachedGift)

    @Query("SELECT * FROM cached_gifts WHERE entityId = :entityId ORDER BY updatedAt DESC")
    abstract suspend fun getForContact(entityId: String): List<CachedGift>

    @Query("DELETE FROM cached_gifts WHERE id = :id")
    abstract suspend fun deleteById(id: String)

    @Query("DELETE FROM cached_gifts WHERE entityId = :entityId")
    abstract suspend fun deleteForContact(entityId: String)

    @Query("DELETE FROM cached_gifts")
    abstract suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM cached_gifts WHERE deleted = 0")
    abstract suspend fun count(): Int

    @Query(
        "SELECT COALESCE(SUM(COALESCE(LENGTH(occasion), 0) + COALESCE(LENGTH(description), 0) + " +
            "COALESCE(LENGTH(notes), 0) + COALESCE(LENGTH(url), 0)), 0) " +
            "FROM cached_gifts WHERE deleted = 0"
    )
    abstract suspend fun approxBytes(): Long

    /**
     * Full-resync replacement for one contact's gift list in one transaction (ADR 0048). [keep]
     * holds gifts written after the list was requested, which stay as they are.
     */
    @Transaction
    open suspend fun replaceForContact(
        entityId: String,
        items: List<CachedGift>,
        keep: Set<String> = emptySet()
    ) {
        getForContact(entityId).filterNot { it.id in keep }.forEach { deleteById(it.id) }
        upsertAll(items.filterNot { it.id in keep })
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract override suspend fun upsertSyncState(state: CacheSyncState)

    @Query("SELECT * FROM cache_sync_state WHERE surface = :surface AND scope = :scope")
    abstract override suspend fun getSyncState(surface: String, scope: String): CacheSyncState?
}

@Dao
interface CachedPreferenceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedPreference>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: CachedPreference)

    @Query("SELECT * FROM cached_preferences WHERE entityId = :entityId ORDER BY updatedAt DESC")
    suspend fun getForContact(entityId: String): List<CachedPreference>

    @Query("DELETE FROM cached_preferences WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM cached_preferences WHERE entityId = :entityId")
    suspend fun deleteForContact(entityId: String)

    @Query("DELETE FROM cached_preferences")
    suspend fun deleteAll()
}

@Dao
interface CachedConversationAgendaDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedConversationAgenda>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: CachedConversationAgenda)

    @Query(
        "SELECT * FROM cached_conversation_agenda WHERE entityId = :entityId ORDER BY updatedAt DESC"
    )
    suspend fun getForContact(entityId: String): List<CachedConversationAgenda>

    @Query("DELETE FROM cached_conversation_agenda WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM cached_conversation_agenda WHERE entityId = :entityId")
    suspend fun deleteForContact(entityId: String)

    @Query("DELETE FROM cached_conversation_agenda")
    suspend fun deleteAll()
}

@Dao
interface CachedCadencePolicyDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedCadencePolicy>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: CachedCadencePolicy)

    @Query(
        "SELECT * FROM cached_cadence_policies WHERE entityId = :entityId ORDER BY updatedAt DESC"
    )
    suspend fun getForContact(entityId: String): List<CachedCadencePolicy>

    @Query("DELETE FROM cached_cadence_policies WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM cached_cadence_policies WHERE entityId = :entityId")
    suspend fun deleteForContact(entityId: String)

    @Query("DELETE FROM cached_cadence_policies")
    suspend fun deleteAll()
}

@Dao
abstract class CachedLinkFieldTypeDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertAll(items: List<CachedLinkFieldType>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(item: CachedLinkFieldType)

    @Query("SELECT * FROM cached_link_field_types ORDER BY position ASC, name ASC")
    abstract suspend fun getAll(): List<CachedLinkFieldType>

    @Query("SELECT * FROM cached_link_field_types ORDER BY position ASC, name ASC")
    abstract fun observeAll(): Flow<List<CachedLinkFieldType>>

    @Query("DELETE FROM cached_link_field_types WHERE id = :id")
    abstract suspend fun deleteById(id: String)

    @Query("DELETE FROM cached_link_field_types")
    abstract suspend fun deleteAll()

    /** Full-resync replacement in one transaction so observers never see an empty cache. */
    @Transaction
    open suspend fun replaceAll(items: List<CachedLinkFieldType>) {
        deleteAll()
        upsertAll(items)
    }
}
