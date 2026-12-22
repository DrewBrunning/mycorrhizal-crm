package com.mycorrhizal.crm.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/** Cache surfaces tracked by [CacheSyncState] (ADR 0048). */
object CacheSurfaces {
    const val NOTES = "notes"
    const val OCCASION_EVENTS = "occasion_events"
    const val GIFTS = "gifts"
    val ALL: List<String> = listOf(NOTES, OCCASION_EVENTS, GIFTS)
}

/** Last sync/attempt outcome for one cached surface. Never carries user content. */
@Entity(tableName = "cache_sync_state")
data class CacheSyncState(
    @PrimaryKey val surface: String,
    val lastSyncedAt: String? = null,
    val lastAttemptAt: String? = null,
    /** "success", "cached" or "error" — a fixed token, never a server body/message. */
    val lastResult: String? = null,
    val rowCount: Int = 0,
    val approxBytes: Long = 0,
    /** For occasion_events: whether the last list sync included attendees (ADR 0048). */
    val attendeesSupported: Boolean? = null
)

@Dao
interface CacheSyncStateDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: CacheSyncState)

    @Query("SELECT * FROM cache_sync_state WHERE surface = :surface")
    suspend fun get(surface: String): CacheSyncState?

    @Query("SELECT * FROM cache_sync_state")
    suspend fun getAll(): List<CacheSyncState>

    @Query("DELETE FROM cache_sync_state")
    suspend fun deleteAll()
}
