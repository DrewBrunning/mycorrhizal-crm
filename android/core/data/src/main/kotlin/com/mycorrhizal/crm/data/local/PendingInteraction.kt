package com.mycorrhizal.crm.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A device interaction staged for optional server sync (Phase 4 §6.1/6.2).
 * Call/SMS tracking writes a row here instead of calling the server directly,
 * so the user can review (and the sync worker can batch) them. Once synced
 * into an Activity, [synced] is set and the row is cleaned up.
 *
 * The SMS body is deliberately NOT stored: only the sender phone + timestamp
 * are captured (§6.2 privacy boundary — the server never sees message content).
 *
 * ANDROID-02 (issue #479): [idempotencyKey] is the row's per-row CON-04 retry
 * key (ADR-0010), generated at record time and backfilled by the v17
 * migration — it makes an ambiguous-failure retry (server committed, response
 * lost) replay instead of duplicating. See the domain type's doc comment.
 */
@Entity(tableName = "pending_interactions")
data class PendingInteraction(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Local device timestamp of the interaction (epoch millis). */
    val timestampMillis: Long,
    /** kind: "call" or "message". */
    val kind: String,
    /** Direction/outcome for calls: incoming|outgoing|missed. */
    val direction: String? = null,
    /** Phone number of the other party, as captured by the device. */
    val phoneNumber: String? = null,
    /** The contact this phone matched to (by id), if any. */
    val matchedContactId: Int? = null,
    /** True once a server Activity has been created from this row. */
    val synced: Boolean = false,
    val syncedAt: String? = null,
    /** CON-04/ADR-0010 retry key (v17); null only pre-backfill. */
    val idempotencyKey: String? = null,
    /**
     * Issue #3453 (v21): null while the row belongs to the live session. Set to
     * `<profileId>:<userId>` when a session EXPIRES with this row unsynced, so
     * it survives the expiry wipe and is flushed only after the SAME user on
     * the SAME server profile signs back in (a different user's login deletes
     * it). Never read by the sync path as data: the flusher ignores tagged rows.
     */
    val ownerKey: String? = null,
    /**
     * Issue #3454 (v22): failed 5xx sync attempts so far. Connectivity failures do not count; a
     * row that reaches [com.mycorrhizal.crm.domain.repository.OUTBOX_MAX_ATTEMPTS] is parked.
     */
    @ColumnInfo(defaultValue = "0") val attempts: Int = 0,
    /**
     * Issue #3454 (v22): the server will never accept this row (a 400/422, or too many 5xx
     * attempts). It stays unsynced but leaves the retry queue, so it cannot be retried forever.
     * Independent of [ownerKey]: a parked row retained across a session expiry stays parked when
     * its owner signs back in.
     */
    @ColumnInfo(defaultValue = "0") val failedPermanently: Boolean = false,
    /**
     * Issue #4316 (v25): the normalized server address a retained row was recorded for, set
     * and cleared together with [ownerKey]. Null on a retained row means an older app kept it.
     */
    val ownerServerUrl: String? = null,
    /**
     * Issue #4330 (v26): when the row was first sent in a way that may have reached the server;
     * null while it certainly never did. Rows from before v26 are null.
     */
    val firstSentAt: Long? = null,
    /** Issue #4330 (v26): the server's idempotency retention, in hours, at that first send. */
    val keyWindowHours: Int? = null
)
