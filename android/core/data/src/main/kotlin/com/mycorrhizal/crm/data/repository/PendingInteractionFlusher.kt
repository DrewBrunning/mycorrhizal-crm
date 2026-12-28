package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.queue.QueuePaths
import com.mycorrhizal.crm.data.queue.RetryWindow
import com.mycorrhizal.crm.data.session.OutboxDrainer
import com.mycorrhizal.crm.data.session.OutboxHold
import com.mycorrhizal.crm.data.session.SessionTransitionGate
import com.mycorrhizal.crm.domain.repository.OUTBOX_MAX_ATTEMPTS
import com.mycorrhizal.crm.domain.repository.PendingInteraction
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.QueuedCreateKind
import com.mycorrhizal.crm.network.QueuedCreateOutcome
import com.squareup.moshi.Moshi
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The outbox→server mapping, extracted from `InteractionSyncWorker` so the
 * profile-switch drain (ADR 0028 Decision 1: "drain pending_interactions, or
 * show a confirmation naming the count to discard") can reuse the exact same
 * behavior the periodic worker uses, rather than a second copy.
 *
 * ANDROID-02 (issue #479): every attempt sends the row's idempotency key, and a 404 on a
 * matched contact drops the stale link and retries unassociated (ADR-0009). Issue #3454: a
 * 400/422 or a 20th server error parks the row. Issue #4330 (ADR 0052): a row that may have
 * reached the server is only repeated while the server still remembers its key; after that it
 * is parked, never deleted, since calls and texts have no review screen.
 */
class PendingInteractionFlusher @Inject constructor(
    private val pendingInteractionRepository: PendingInteractionRepository,
    private val apiClient: ApiClient,
    private val transitionGate: SessionTransitionGate,
    private val outboxHold: OutboxHold,
    moshi: Moshi,
    private val clock: Clock
) : OutboxDrainer {

    private val inputs = moshi.adapter(ActivityInput::class.java)

    /**
     * [OutboxDrainer]: true when the outbox is empty after the attempt. Called
     * by the session manager while it already holds [transitionGate] (issue
     * #2065), so it must not take it again.
     */
    override suspend fun drain(): Boolean = flushLocked() == 0

    /**
     * Syncs every currently-unsynced row and returns the number still unsynced
     * afterwards (0 = fully drained). Waits out any in-progress session
     * switch/logout (issue #2065) so rows are only ever sent as the profile
     * that recorded them.
     */
    suspend fun flush(): Int = transitionGate.mutex.withLock {
        // Issue #4340: read under the gate, so a flush already waiting honours a new hold.
        if (outboxHold.isHeld) pendingInteractionRepository.unsynced().size else flushLocked()
    }

    private suspend fun flushLocked(): Int {
        val pending = pendingInteractionRepository.unsynced()
        if (pending.isEmpty()) return 0

        // Only the two tracked kinds ever sync; anything else (a legacy or corrupt row) is
        // ignored, matching the worker's pre-ANDROID-02 `else -> continue`.
        val syncable = pending.filter { isSyncableKind(it.kind) }
        if (syncable.isNotEmpty()) {
            // Without the server's retention nothing can be judged, so nothing is changed.
            val health = apiClient.getHealth().getOrNull() ?: return pending.size
            val retentionHours = health.idempotencyRetentionHours?.takeIf { it >= 0 }
                ?: DEFAULT_RETENTION_HOURS
            syncable.forEach { syncInteraction(it, retentionHours) }
        }

        // deleteSynced() only removes rows already marked synced=1, so it is
        // safe to run every time regardless of whether the batch fully
        // succeeded — gating it on the whole batch left already-synced rows
        // undeleted (unbounded local growth) after any partial failure.
        pendingInteractionRepository.deleteSynced()
        return pendingInteractionRepository.unsynced().size
    }

    /** Syncs a single pending row, unless a repeat could now save it twice. */
    private suspend fun syncInteraction(row: PendingInteraction, retentionHours: Int) {
        val firstSentAt = row.firstSentAt
        if (firstSentAt != null &&
            RetryWindow.isPast(firstSentAt, row.keyWindowHours, retentionHours, clock.millis())
        ) {
            pendingInteractionRepository.markFailedPermanently(row.id)
            return
        }
        // Once the request may have left, its answer is recorded even if the caller is cancelled.
        withContext(NonCancellable) { send(row, retentionHours) }
    }

    /** Sends one row and applies the outcome table. */
    private suspend fun send(row: PendingInteraction, retentionHours: Int) {
        val key = row.idempotencyKey ?: generateAndPersistKey(row.id)
        // Stored before the request leaves, so a crash mid-send cannot lose the doubt.
        if (row.firstSentAt == null) {
            pendingInteractionRepository.markFirstSent(row.id, clock.millis(), retentionHours)
        }
        val outcome = apiClient.sendQueuedCreate(
            QueuedCreateKind.ACTIVITY,
            QueuePaths.ACTIVITIES,
            inputs.toJson(activityInput(row)),
            key
        )
        when (outcome) {
            is QueuedCreateOutcome.SavedActivity -> pendingInteractionRepository.markSynced(
                row.id,
                Instant.ofEpochMilli(clock.millis()).toString()
            )

            QueuedCreateOutcome.NotTransmitted,
            QueuedCreateOutcome.RetryLater,
            QueuedCreateOutcome.Unauthorized -> forgetThisAttempt(row)

            is QueuedCreateOutcome.Uncertain -> if (outcome.serverError) countServerError(row.id)

            // SavedNote cannot answer an activity; were it to, nothing is known about this row.
            QueuedCreateOutcome.InProgress, is QueuedCreateOutcome.SavedNote -> Unit

            QueuedCreateOutcome.ResultUnavailable ->
                pendingInteractionRepository.markFailedPermanently(row.id)

            is QueuedCreateOutcome.Refused -> refused(row, retentionHours, outcome.error)
        }
    }

    /** The server rejected the request, so it saved nothing. */
    private suspend fun refused(row: PendingInteraction, retentionHours: Int, error: ApiError) {
        val code = (error as? ApiError.Client)?.code
        if (code == NOT_FOUND && row.matchedContactId != null) {
            // The contact is gone: a different body, so a new key.
            val newKey = UUID.randomUUID().toString()
            pendingInteractionRepository.clearMatchedContact(row.id, newKey)
            send(
                row.copy(
                    matchedContactId = null,
                    idempotencyKey = newKey,
                    firstSentAt = null,
                    keyWindowHours = null
                ),
                retentionHours
            )
            return
        }
        forgetThisAttempt(row)
        if (code in PERMANENT_CLIENT_CODES) {
            pendingInteractionRepository.markFailedPermanently(row.id)
        }
    }

    /** This attempt saved nothing; a doubt left by an earlier one stays. */
    private suspend fun forgetThisAttempt(row: PendingInteraction) {
        if (row.firstSentAt == null) pendingInteractionRepository.clearFirstSent(row.id)
    }

    /** Issue #3454: a 5xx counts as an attempt and parks the row at [OUTBOX_MAX_ATTEMPTS]. */
    private suspend fun countServerError(id: Long) {
        if (pendingInteractionRepository.recordFailedAttempt(id) >= OUTBOX_MAX_ATTEMPTS) {
            pendingInteractionRepository.markFailedPermanently(id)
        }
    }

    /** Backfills a key on the rare row that predates the v17 column/backfill. */
    private suspend fun generateAndPersistKey(id: Long): String {
        val key = UUID.randomUUID().toString()
        pendingInteractionRepository.setIdempotencyKey(id, key)
        return key
    }

    private fun isSyncableKind(kind: String): Boolean = kind == KIND_CALL || kind == KIND_MESSAGE

    private fun activityInput(interaction: PendingInteraction): ActivityInput = activityFor(
        kind = interaction.kind,
        direction = interaction.direction,
        timestampMillis = interaction.timestampMillis,
        contactId = interaction.matchedContactId,
        externalRef = "device:${interaction.id}"
    )

    companion object {
        const val KIND_CALL = "call"
        const val KIND_MESSAGE = "message"
        const val DIR_MISSED = "missed"
        private val PERMANENT_CLIENT_CODES = setOf(400, 422)
        private const val NOT_FOUND = 404

        /** The server's own default, for a server that does not advertise its retention. */
        private const val DEFAULT_RETENTION_HOURS = 24

        /** The activity a detected call or text is saved as; "Save again" prefills it too. */
        fun activityFor(
            kind: String,
            direction: String?,
            timestampMillis: Long,
            contactId: Int?,
            externalRef: String?
        ): ActivityInput {
            val type = when (kind) {
                KIND_CALL -> "call"
                KIND_MESSAGE -> "message"
                else -> error("unreachable: only syncable kinds become activities")
            }
            val title = when {
                kind == KIND_MESSAGE -> "Message"
                direction == DIR_MISSED -> "Missed call"
                else -> "Call"
            }
            return ActivityInput(
                title = title,
                date = formatDate(timestampMillis),
                contactIds = contactId?.let { listOf(it) },
                type = type,
                externalRef = externalRef
            )
        }

        fun formatDate(epochMillis: Long): String = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
            Instant.ofEpochMilli(epochMillis).atOffset(ZoneOffset.UTC)
        )
    }
}
