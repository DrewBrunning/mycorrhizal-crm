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
import androidx.room.Upsert

/**
 * Local cache of one occasion event (docs/adrs/0026-occasions-events.md, issue
 * #1228; completed by ADR 0048). Read-only mirror data (online-first): a
 * complete list sync removes events the server no longer returns. Attendees live in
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
    val deleted: Boolean = false,
    /**
     * When this event's attendee roster was last loaded from the server; null while the roster
     * is unknown (never loaded, or an edit could not be mirrored), which is not an empty roster.
     */
    val rosterSyncedAt: String? = null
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
abstract class CachedOccasionEventDao : SyncStateAccess {
    // Never INSERT OR REPLACE an event row: REPLACE deletes the old row first, which cascades
    // and wipes its attendees. @Upsert updates in place.
    @Upsert
    abstract suspend fun upsertRow(item: CachedOccasionEvent)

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

    @Query("SELECT rosterSyncedAt FROM cached_occasion_events WHERE rosterSyncedAt IS NOT NULL")
    abstract suspend fun getRosterSyncTimes(): List<String>

    @Query("SELECT id FROM cached_occasion_events")
    abstract suspend fun getAllIds(): List<String>

    @Query("UPDATE cached_occasion_events SET rosterSyncedAt = NULL WHERE id = :eventId")
    abstract suspend fun markRosterUnknown(eventId: String)

    @Query(
        "UPDATE cached_occasion_event_attendees SET rsvp = :rsvp " +
            "WHERE eventId = :eventId AND entityId = :entityId"
    )
    abstract suspend fun updateRsvp(eventId: String, entityId: String, rsvp: String)

    @Query(
        "DELETE FROM cached_occasion_event_attendees " +
            "WHERE eventId = :eventId AND entityId = :entityId"
    )
    abstract suspend fun deleteAttendee(eventId: String, entityId: String)

    /** Write an event's own fields, keeping what is known about its roster. */
    @Transaction
    open suspend fun upsert(item: CachedOccasionEvent) {
        val known = item.rosterSyncedAt ?: getById(item.id)?.rosterSyncedAt
        upsertRow(item.copy(rosterSyncedAt = known))
    }

    /**
     * List sync in one transaction. [rosters] holds only the events whose roster the server sent;
     * the others keep theirs. [complete] is true when [items] is the whole list (every page), and
     * only then are events the server no longer returns removed (their attendees cascade).
     * [keep] holds events written after this list was requested, which it must not remove.
     */
    @Transaction
    open suspend fun applyList(
        items: List<CachedOccasionEvent>,
        rosters: Map<String, List<CachedOccasionEventAttendee>>,
        syncedAt: String,
        complete: Boolean,
        keep: Set<String> = emptySet()
    ) {
        items.forEach { item ->
            val roster = rosters[item.id]
            if (roster == null) {
                upsert(item)
            } else {
                replaceEventWithAttendees(item, roster, syncedAt)
            }
        }
        if (complete) {
            val listed = items.map { it.id }.toSet()
            getAllIds().filterNot { it in listed || it in keep }.forEach { deleteById(it) }
        }
    }

    /** Detail refresh: event upsert plus attendee replacement (ADR 0048). */
    @Transaction
    open suspend fun replaceEventWithAttendees(
        item: CachedOccasionEvent,
        attendees: List<CachedOccasionEventAttendee>,
        syncedAt: String
    ) {
        upsertRow(item.copy(rosterSyncedAt = syncedAt))
        deleteAttendeesForEvent(item.id)
        if (attendees.isNotEmpty()) upsertAttendees(attendees)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract override suspend fun upsertSyncState(state: CacheSyncState)

    @Query("SELECT * FROM cache_sync_state WHERE surface = :surface AND scope = :scope")
    abstract override suspend fun getSyncState(surface: String, scope: String): CacheSyncState?
}
