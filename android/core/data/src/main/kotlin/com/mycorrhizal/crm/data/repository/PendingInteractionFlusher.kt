package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.session.OutboxDrainer
import com.mycorrhizal.crm.data.session.OutboxHold
import com.mycorrhizal.crm.data.session.SessionTransitionGate
import com.mycorrhizal.crm.domain.repository.OUTBOX_MAX_ATTEMPTS
import com.mycorrhizal.crm.domain.repository.PendingInteraction
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.sync.withLock

/**
 * The outbox→server mapping, extracted from `InteractionSyncWorker` so the
 * profile-switch drain (ADR 0028 Decision 1: "drain pending_interactions, or
 * show a confirmation naming the count to discard") can reuse the exact same
 * behavior the periodic worker uses, rather than a second copy.
 *
 * ANDROID-02 (issue #479) semantics are preserved verbatim: every attempt
 * sends the row's idempotency key, a 404 on a matched contact drops the stale
 * link and retries unassociated (ADR-0009), and a connectivity failure leaves the
 * row for the next run, and (issue #3454) a 400/422 or a 20th failed 5xx attempt parks it.
 */
class PendingInteractionFlusher @Inject constructor(
    private val pendingInteractionRepository: PendingInteractionRepository,
    private val apiClient: ApiClient,
    private val transitionGate: SessionTransitionGate,
    private val outboxHold: OutboxHold
) : OutboxDrainer {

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

        for (interaction in pending) {
            // Only the two tracked kinds ever sync; anything else (a legacy or
            // corrupt row) is ignored, matching the worker's pre-ANDROID-02
            // `else -> continue`.
            if (!isSyncableKind(interaction.kind)) continue
            syncInteraction(interaction)
        }

        // deleteSynced() only removes rows already marked synced=1, so it is
        // safe to run every time regardless of whether the batch fully
        // succeeded — gating it on the whole batch left already-synced rows
        // undeleted (unbounded local growth) after any partial failure.
        pendingInteractionRepository.deleteSynced()
        return pendingInteractionRepository.unsynced().size
    }

    /** Syncs a single pending row, resolving a stale-contact link first. */
    private suspend fun syncInteraction(interaction: PendingInteraction): Boolean {
        var current = interaction
        var result = createFor(current)

        if (result.isFailure && shouldDropStaleContactLink(current, result.exceptionOrNull())) {
            pendingInteractionRepository.clearMatchedContact(current.id)
            current = current.copy(matchedContactId = null)
            result = createFor(current)
        }

        return if (result.isSuccess) {
            pendingInteractionRepository.markSynced(interaction.id, Instant.now().toString())
            true
        } else {
            recordFailure(interaction.id, result.exceptionOrNull())
            false
        }
    }

    /**
     * Issue #3454: a 400/422 means the server will never accept this row, so it is parked; a 5xx
     * counts as an attempt and parks the row at [OUTBOX_MAX_ATTEMPTS]. Everything else
     * (connectivity, 401, 429, ...) says nothing about the row and leaves it for the next run.
     */
    private suspend fun recordFailure(id: Long, error: Throwable?) {
        when {
            error is ApiError.Client && error.code in PERMANENT_CLIENT_CODES ->
                pendingInteractionRepository.markFailedPermanently(id)

            error is ApiError.Server -> {
                val attempts = pendingInteractionRepository.recordFailedAttempt(id)
                if (attempts >= OUTBOX_MAX_ATTEMPTS) {
                    pendingInteractionRepository.markFailedPermanently(id)
                }
            }
        }
    }

    private suspend fun createFor(interaction: PendingInteraction): kotlin.Result<Activity> {
        val key = interaction.idempotencyKey ?: generateAndPersistKey(interaction.id)
        return apiClient.createActivity(activityInput(interaction), key)
    }

    /** Backfills a key on the rare row that predates the v17 column/backfill. */
    private suspend fun generateAndPersistKey(id: Long): String {
        val key = UUID.randomUUID().toString()
        pendingInteractionRepository.setIdempotencyKey(id, key)
        return key
    }

    /** A 404 on a create with a contact link means the referenced contact is gone. */
    private fun shouldDropStaleContactLink(
        interaction: PendingInteraction,
        error: Throwable?
    ): Boolean {
        if (interaction.matchedContactId == null) return false
        return error is ApiError.Client && error.code == 404
    }

    private fun isSyncableKind(kind: String): Boolean = kind == KIND_CALL || kind == KIND_MESSAGE

    private fun activityInput(interaction: PendingInteraction): ActivityInput =
        activityFor(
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
