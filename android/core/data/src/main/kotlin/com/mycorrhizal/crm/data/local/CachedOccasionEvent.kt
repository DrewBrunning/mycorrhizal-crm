package com.mycorrhizal.crm.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/**
 * Local cache of one occasion event (docs/adrs/0026-occasions-events.md, issue
 * #1228; completed by ADR 0048). Read-only mirror data (online-first): the
 * event list is a full-resync replacement. Attendees live in
 * [CachedOccasionEventAttendee] as part of the event aggregate.
 */
@Entity(tableName = "cached_occasion_events")
data class CachedOccasionEvent(
    @PrimaryKey val id: String,
    val title: String = "",
    val startsAt: String = "",
    val endsAt: String? = null,
    val location: String? = null,
    val sensitivity: String = "normal",
    val notes: String? = null,
    val updatedAt: String? = null,
    val deleted: Boolean = false
)

/** One cached attendee of an occasion event; cascade-deleted with its event row. */
@Entity(
    tableName = "cached_occasion_event_attendees",
    foreignKeys = [
        ForeignKey(
            entity = CachedOccasionEvent::class,
            parentColumns = ["id"],
            childColumns = ["eventId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["eventId", "entityId"], unique = true)]
)
data class CachedOccasionEventAttendee(
    @PrimaryKey val id: String,
    val eventId: String,
    val entityId: String,
    val contactId: Int? = null,
    val contactName: String = "",
    val rsvp: String = "pending"
)

@Dao
abstract class CachedOccasionEventDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertAll(items: List<CachedOccasionEvent>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(item: CachedOccasionEvent)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertAttendees(items: List<CachedOccasionEventAttendee>)

    @Query("SELECT * FROM cached_occasion_events ORDER BY startsAt ASC")
    abstract suspend fun getAll(): List<CachedOccasionEvent>

    @Query("SELECT * FROM cached_occasion_events WHERE id = :id")
    abstract suspend fun getById(id: String): CachedOccasionEvent?

    @Query(
        "SELECT * FROM cached_occasion_event_attendees WHERE eventId = :eventId " +
            "ORDER BY contactName ASC, entityId ASC"
    )
    abstract suspend fun getAttendeesForEvent(eventId: String): List<CachedOccasionEventAttendee>

    @Query("SELECT * FROM cached_occasion_event_attendees")
    abstract suspend fun getAllAttendees(): List<CachedOccasionEventAttendee>

    @Query("DELETE FROM cached_occasion_event_attendees WHERE eventId = :eventId")
    abstract suspend fun deleteAttendeesForEvent(eventId: String)

    @Query("DELETE FROM cached_occasion_events WHERE id = :id")
    abstract suspend fun deleteById(id: String)

    @Query("DELETE FROM cached_occasion_events")
    abstract suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM cached_occasion_events")
    abstract suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM cached_occasion_event_attendees")
    abstract suspend fun countAttendees(): Int

    @Query(
        "SELECT COALESCE(SUM(COALESCE(LENGTH(title), 0) + COALESCE(LENGTH(location), 0) + " +
            "COALESCE(LENGTH(notes), 0)), 0) FROM cached_occasion_events"
    )
    abstract suspend fun approxBytes(): Long

    /** List full-resync in one transaction; deleting events cascades their attendees. */
    @Transaction
    open suspend fun replaceAll(
        items: List<CachedOccasionEvent>,
        attendees: List<CachedOccasionEventAttendee>
    ) {
        deleteAll()
        upsertAll(items)
        if (attendees.isNotEmpty()) upsertAttendees(attendees)
    }

    /** Detail refresh: per-event upsert plus attendee replacement (ADR 0048). */
    @Transaction
    open suspend fun replaceEventWithAttendees(
        item: CachedOccasionEvent,
        attendees: List<CachedOccasionEventAttendee>
    ) {
        upsert(item)
        deleteAttendeesForEvent(item.id)
        if (attendees.isNotEmpty()) upsertAttendees(attendees)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertSyncState(state: CacheSyncState)

    @Query("SELECT * FROM cache_sync_state WHERE surface = :surface")
    abstract suspend fun getSyncState(surface: String): CacheSyncState?
}
