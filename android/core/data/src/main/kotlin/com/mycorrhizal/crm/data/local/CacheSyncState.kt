package com.mycorrhizal.crm.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** Cache surfaces tracked by [CacheSyncState] (ADR 0048). */
object CacheSurfaces {
    const val NOTES = "notes"
    const val OCCASION_EVENTS = "occasion_events"
    const val GIFTS = "gifts"
    val ALL: List<String> = listOf(NOTES, OCCASION_EVENTS, GIFTS)
}

/**
 * The part of a surface one [CacheSyncState] row describes. Freshness is per scope so that
 * loading one contact's notes never marks every note as just synced; a wider scope may count for
 * a narrower one, never the reverse.
 */
object CacheScopes {
    const val ALL = "all"
    const val UNFILED = "unfiled"

    fun contact(contactId: Int): String = "contact:$contactId"

    fun entity(entityId: String): String = "entity:$entityId"
}

/** Last sync/attempt outcome for one cached scope. Never carries user content. */
@Entity(tableName = "cache_sync_state", primaryKeys = ["surface", "scope"])
data class CacheSyncState(
    val surface: String,
    val scope: String = CacheScopes.ALL,
    val lastSyncedAt: String? = null,
    val lastAttemptAt: String? = null,
    /** "success", "cached" or "error" — a fixed token, never a server body/message. */
    val lastResult: String? = null,
    val rowCount: Int = 0,
    val approxBytes: Long = 0
)

/** The sync-state queries each cached surface's DAO offers, so the repositories share one recorder. */
interface SyncStateAccess {
    suspend fun upsertSyncState(state: CacheSyncState)

    suspend fun getSyncState(surface: String, scope: String): CacheSyncState?
}

@Dao
interface CacheSyncStateDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: CacheSyncState)

    @Query("SELECT * FROM cache_sync_state WHERE surface = :surface AND scope = :scope")
    suspend fun get(surface: String, scope: String = CacheScopes.ALL): CacheSyncState?

    @Query("SELECT * FROM cache_sync_state")
    suspend fun getAll(): List<CacheSyncState>

    @Query("DELETE FROM cache_sync_state")
    suspend fun deleteAll()
}
