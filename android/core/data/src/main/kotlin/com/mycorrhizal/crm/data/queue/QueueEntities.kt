package com.mycorrhizal.crm.data.queue

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// The stored values are plain strings, not enums: a row an older or newer build wrote must stay
// readable so it can be recorded as a loss, not make every query over the table throw.

/** [PendingWrite.kind] and [RecoveryEntry.kind]. A pending write is only a note or an activity. */
object QueueKind {
    const val NOTE = "note"
    const val ACTIVITY = "activity"
    const val CALL = "call"
    const val MESSAGE = "message"
}

/** [PendingWrite.state]. */
object PendingWriteState {
    const val PENDING = "pending"
    const val SENDING = "sending"
    const val FAILED = "failed"
    const val NEEDS_REVIEW = "needs_review"
}

/** [RecoveryEntry.source]. */
object RecoverySource {
    const val QUEUE = "queue"
    const val INTERACTION = "interaction"
}

/** [RecoveryEntry.reason]. */
object RecoveryReason {
    const val DISCARDED = "discarded"
    const val UNREADABLE = "unreadable"
    const val EVICTED = "evicted"
}

/**
 * ADR 0052: a note or activity create that the server has not confirmed. Times are epoch
 * milliseconds. `toString()` includes what the user typed: never log a row.
 */
@Entity(tableName = "pending_writes", indices = [Index("ownerKey", "state")])
data class PendingWrite(
    @PrimaryKey val localId: String,
    /** `<profileId>:<userId>`. */
    val ownerKey: String,
    val serverUrl: String,
    val kind: String,
    val path: String,
    /** The exact JSON to send: the server fingerprints it against [idempotencyKey]. */
    val body: String,
    /** JSON array of `{"id":…,"name":…}`; `[]` when unassigned. */
    val contacts: String,
    /** The entry's own date, for sorting. */
    val entryDate: String?,
    val idempotencyKey: String,
    val createdAt: Long,
    /** Null means the request certainly never reached the server. */
    val firstSentAt: Long? = null,
    /** The key retention the server advertised at the first send. */
    val keyWindowHours: Int? = null,
    /** How many 5xx answers it has had. */
    @ColumnInfo(defaultValue = "0") val serverErrors: Int = 0,
    val nextAttemptAt: Long? = null,
    val state: String,
    /** JSON: `status`, `errorCode`, `reason`, `params`, `fieldReasons`. */
    val failure: String? = null,
)

/**
 * ADR 0052: a copy of something captured on this phone that left a queue without the server
 * being known to have it. `toString()` includes the content: never log a row.
 */
@Entity(tableName = "recovery_entries", indices = [Index("source", "sourceId", unique = true)])
data class RecoveryEntry(
    @PrimaryKey val id: String,
    val ownerKey: String,
    val serverUrl: String,
    val source: String,
    /** The pending write's `localId`, or the interaction's idempotency key. */
    val sourceId: String,
    val reason: String,
    val kind: String,
    val contacts: String,
    /** The request JSON, or the interaction's metadata as JSON. */
    val content: String,
    val lostAt: Long,
    val mayHaveBeenSent: Boolean,
    /** False for entries the app added without the user acting. */
    val seen: Boolean,
)

/** How many old interaction entries were dropped past the recovery list's cap. */
@Entity(tableName = "recovery_dropped")
data class RecoveryDropped(
    @PrimaryKey val ownerKey: String,
    val count: Int,
)

/** A row count per owner, for wipes and confirmations. */
data class OwnerCount(val ownerKey: String, val count: Int)
