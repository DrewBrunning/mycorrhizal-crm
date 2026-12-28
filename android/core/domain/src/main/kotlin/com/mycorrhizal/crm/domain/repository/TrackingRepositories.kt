package com.mycorrhizal.crm.domain.repository

/** A device-detected interaction staged for optional server sync (§6.1/6.2). */
data class PendingInteraction(
    val id: Long = 0,
    val timestampMillis: Long,
    val kind: String,
    val direction: String? = null,
    val phoneNumber: String? = null,
    val matchedContactId: Int? = null,
    val synced: Boolean = false,
    val syncedAt: String? = null,
    /**
     * ANDROID-02 (issue #479): the CON-04/ADR-0010 idempotency key for this
     * row's server sync — an opaque per-row UUID, generated once when the row
     * is recorded (and backfilled for pre-existing rows by the v17 migration).
     *
     * The outbox is a retry queue: an attempt whose response was lost after
     * the server committed is retried, and without a key the retry creates a
     * duplicate server Activity. Sending this key on every attempt makes the
     * server replay its stored response instead (exactly-once). Null only for
     * rows written before the key column existed and not yet backfilled.
     */
    val idempotencyKey: String? = null,
    /** Issue #3454: failed 5xx sync attempts so far (connectivity failures do not count). */
    val attempts: Int = 0,
    /** Issue #3454: the server will never accept this row; it no longer retries. */
    val failedPermanently: Boolean = false,
    /** Issue #4330: the first send that may have reached the server; null if none did. */
    val firstSentAt: Long? = null,
    /** Issue #4330: the server's key retention in hours at [firstSentAt]. */
    val keyWindowHours: Int? = null
)

/**
 * Issue #3454: a row whose sync keeps failing with a 5xx is parked after this many attempts,
 * so one bad row cannot be retried forever.
 */
const val OUTBOX_MAX_ATTEMPTS: Int = 20

/**
 * ANDROID-02 (issue #479) recommended action 7: the unsynced outbox is
 * bounded. A device offline long enough that its call/SMS captures would grow
 * without limit is a storage problem and eventually a crash, so `record()`
 * evicts the *oldest* unsynced rows past this cap (keeping the newest — the
 * interactions a user is likeliest to care about). See the repository
 * implementation's doc comment for the full decision.
 */
const val OUTBOX_UNSYNCED_CAP: Int = 500

/**
 * Staging of device-detected interactions (Phase 4 §6.1/6.2). Call/SMS
 * tracking writes a PendingInteraction locally instead of hitting the server
 * directly; the sync worker converts unsynced rows into server Activities.
 */
interface PendingInteractionRepository {
    suspend fun record(interaction: PendingInteraction)
    suspend fun unsynced(): List<PendingInteraction>
    suspend fun markSynced(id: Long, syncedAt: String)
    suspend fun deleteSynced()

    /**
     * Records [interaction] unless an identical row already exists — same
     * kind, phone number and timestamp — returning true only when a new row
     * was staged.
     *
     * Issue #721: the provider-backed readers (call-log catch-up, SMS backfill)
     * can be triggered by two independent WorkManager chains at once (a
     * phone-state one-shot next to the periodic catch-up, or the grant-time
     * backfill next to the periodic one), and both advance the watermark only
     * *after* staging. Without a dedupe the overlapping runs would stage the
     * same interaction twice — and since rows are deleted once synced, the
     * duplicate would only surface on the server. The identical-row check is
     * exact (provider DATE is a single, shared timestamp source per reader), so
     * it is safe; a missed watermark advance can only ever *under*-report, never
     * double-report.
     */
    suspend fun recordIfNew(interaction: PendingInteraction): Boolean

    /**
     * Persists [key] as the row's idempotency key. Used to backfill a row that
     * somehow still has none (an upgrade edge that the migration should have
     * covered) so the worker never syncs a keyless row.
     */
    suspend fun setIdempotencyKey(id: Long, key: String)

    /**
     * Drops the row's [PendingInteraction.matchedContactId] link.
     *
     * ANDROID-02 (issue #479) recommended action 4: on reconnect a queued
     * interaction can reference a contact the server deleted meanwhile (its
     * soft delete hides it from `CreateActivity`'s contact lookup, so the
     * create 404s "One or more contacts not found"). Per ADR-0009 each queued
     * write resolves on its own; for an outbox row the interaction itself is
     * the value and the contact link is best-effort (the capture path already
     * syncs unmatched numbers as unassociated Activities), so the resolution
     * is to drop the stale link and sync unassociated rather than leave the
     * row stuck in the queue forever.
     *
     * The request body changes with it, so the row also takes [newKey] and counts as never sent
     * (issue #4330).
     */
    suspend fun clearMatchedContact(id: Long, newKey: String)

    /**
     * Issue #4330: the row is about to be sent for the first time, at [firstSentAt], to a server
     * that keeps idempotency keys for [keyWindowHours] (0 = for ever).
     */
    suspend fun markFirstSent(id: Long, firstSentAt: Long, keyWindowHours: Int)

    /** Issue #4330: the attempt certainly saved nothing, so the row counts as never sent. */
    suspend fun clearFirstSent(id: Long)

    /** Issue #3454: counts one more failed 5xx attempt and returns the row's new total. */
    suspend fun recordFailedAttempt(id: Long): Int

    /**
     * Issue #3454: parks the row — the server rejected it for good (400/422) or it reached
     * [OUTBOX_MAX_ATTEMPTS]. It stays stored, but [unsynced] no longer returns it.
     */
    suspend fun markFailedPermanently(id: Long)

    /** Issue #3454: rows parked by [markFailedPermanently], shown in Settings > Tracking. */
    suspend fun failedPermanentlyCount(): Int
}

/**
 * Issue #3453: the outbox's ownership tagging, kept apart from
 * [PendingInteractionRepository] so capture/sync code never sees it: only the
 * session manager tags rows around an expiry and settles them at the next login.
 */
interface OutboxOwnership {
    /**
     * Issue #3453: a session is expiring with unsynced rows. Tags every live
     * unsynced row with [ownerKey] (`<profileId>:<userId>`) so it survives the
     * expiry wipe, and hides it from [PendingInteractionRepository.unsynced] (the sync path) until that
     * owner signs back in.
     */
    suspend fun assignOwner(ownerKey: String, serverUrl: String)

    /**
     * Issue #3453: [ownerKey] just signed in. Rows retained for any OTHER
     * owner are deleted (a different user must never receive, or sync, a
     * predecessor's call/SMS metadata); rows retained for [ownerKey] become
     * live again and flush on the next sync run.
     */
    suspend fun adoptOwner(ownerKey: String, serverUrl: String)

    /** Issue #4316: every unsynced row kept for some owner and hidden from the sync path. */
    suspend fun retainedCount(): Int

    /**
     * Issue #4316: the next group of rows kept for [ownerKey] that [adoptOwner] did not
     * release because they were recorded for another address; null when there is none.
     */
    suspend fun held(ownerKey: String): HeldRows?

    /** Issue #4316: the user confirmed the address; the group becomes live again. */
    suspend fun releaseHeld(ownerKey: String, serverUrl: String?)

    /** Issue #4316: the user discarded the group. */
    suspend fun deleteHeld(ownerKey: String, serverUrl: String?)
}

/** Issue #4316: kept rows that share one recorded address (null = not recorded). */
data class HeldRows(val serverUrl: String?, val count: Int)

/** User prefs controlling which device features are enabled (§8.3 opt-in toggles). */
interface TrackingSettingsRepository {
    suspend fun callTrackingEnabled(): Boolean
    suspend fun setCallTrackingEnabled(enabled: Boolean)
    suspend fun smsTrackingEnabled(): Boolean
    suspend fun setSmsTrackingEnabled(enabled: Boolean)
    suspend fun notificationsEnabled(): Boolean
    suspend fun setNotificationsEnabled(enabled: Boolean)

    /** Last timestamp processed by the call-log reader (dedupe). */
    suspend fun lastCallLogTimestamp(): Long
    suspend fun setLastCallLogTimestamp(ts: Long)

    /** Last timestamp processed by the SMS-history reader (dedupe). */
    suspend fun lastSmsTimestamp(): Long
    suspend fun setLastSmsTimestamp(ts: Long)

    /** When the periodic interaction sync last ran. */
    suspend fun lastInteractionSyncAt(): Long?

    /**
     * ADR 0019 / issue #1127: the highest `Telephony.Sms.Inbox._ID` the SMS
     * reconciliation worker (or the broadcast receiver, after each capture)
     * has processed. Null means neither has ever run — distinct from `_id` 0,
     * which would otherwise be indistinguishable from "unset" on a Long.
     * Cursor-based (not timestamp-based) by design: it needs no dedupe target
     * to survive in the outbox, because the cursor itself is the record of
     * what has already been handled.
     */
    suspend fun lastSmsInboxId(): Long?
    suspend fun setLastSmsInboxId(id: Long)

    /**
     * Atomically raises the cursor to [id] if it is higher than the stored
     * value; never lowers it (issue #2066). Concurrent callers (overlapping
     * SMS broadcasts, the reconciliation worker) must use this, not a
     * [lastSmsInboxId]/[setLastSmsInboxId] read-then-write.
     */
    suspend fun advanceLastSmsInboxId(id: Long)

    /**
     * Issue #1029: the capture-policy escape hatch. When false (the default),
     * the automatic capture paths (incoming SMS, sent-SMS backfill, call log)
     * stage an interaction only when its number resolves to a cached contact;
     * unmappable numbers (2FA short codes, service senders, robocalls, withheld
     * numbers) are dropped. When true, the pre-#1029 "firehose" is restored:
     * unknown numbers are staged as unassociated Activities too, and the
     * quick-capture overlay is shown for unknown callers again.
     */
    suspend fun includeUnknownNumbers(): Boolean
    suspend fun setIncludeUnknownNumbers(enabled: Boolean)

    /**
     * Issue #1029: a bounded, local-only count of interactions the capture
     * policy dropped because the number matched no contact. Never synced or
     * sent anywhere — diagnostics only ("we filtered N"), so a spike in
     * suppressed noise is visible without storing any of it.
     */
    suspend fun filteredUnknownCount(): Int
    suspend fun incrementFilteredUnknownCount()
}
