package com.mycorrhizal.crm.data.queue

import android.util.Log
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.session.QueueDrainer
import com.mycorrhizal.crm.data.session.QueueOwner
import com.mycorrhizal.crm.data.session.QueueSession
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.data.session.SessionTransitionGate
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.QueuedCreateKind
import com.mycorrhizal.crm.network.QueuedCreateOutcome
import java.time.Clock
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What one look at one row came to. */
sealed interface SendResult {
    data class SavedNote(val note: Note) : SendResult
    data class SavedActivity(val activity: Activity) : SendResult
    data class Refused(val error: ApiError) : SendResult

    /** Still queued, or not this caller's to send. [endsPass]: no other row would fare better. */
    data class Kept(val endsPass: Boolean = false) : SendResult
}

@Singleton
class PendingWriteSender @Inject constructor(
    private val apiClient: ApiClient,
    private val sessionManager: SessionManager,
    private val queue: QueueDatabaseHolder,
    private val notes: NoteRepository,
    private val activities: ActivityRepository,
    private val guard: CacheSessionGuard,
    private val gate: SessionTransitionGate,
    private val holds: QueueHolds,
    private val codec: QueueRowCodec,
    private val clock: Clock
) : QueueDrainer {

    private val passRunning = AtomicBoolean()

    private val liveSession = object : QueueSession {
        override suspend fun owner(): QueueOwner? = sessionManager.queueOwner()

        override suspend fun recordRetention(profileId: String, serverUrl: String, hours: Int?) =
            sessionManager.recordIdempotencyRetention(profileId, serverUrl, hours)
    }

    /**
     * One background pass over the signed-in user's queue. A request made while one is running is
     * dropped. The session gate is taken for each row, so a sign-out never waits for the queue.
     */
    suspend fun drainQueue() {
        sessionManager.awaitHydrated()
        if (!passRunning.compareAndSet(false, true)) return
        try {
            pass(liveSession) { row -> gate.mutex.withLock { row() } }
        } finally {
            passRunning.set(false)
        }
    }

    /**
     * [QueueDrainer]: the pass a profile switch makes while it holds the gate. It ignores the
     * one-pass rule, since a background pass may be waiting for that same gate.
     */
    override suspend fun drain(session: QueueSession) = pass(session) { row -> row() }

    /**
     * Sends one row for a caller who asked for it. A repeat obeys the retention advertised now,
     * asked for outside the session gate so a slow server never holds up a sign-out.
     */
    suspend fun sendNow(localId: String): SendResult {
        if (mayHaveBeenSent(localId) && !refreshRetention(liveSession)) return SendResult.Kept()
        return gate.mutex.withLock { attempt(liveSession, localId, inPass = false) }
    }

    private suspend fun mayHaveBeenSent(localId: String): Boolean {
        val owner = liveSession.owner() ?: return false
        return queue.use {
            it.pendingWriteDao().getById(owner.ownerKey, localId)?.firstSentAt != null
        } ?: false
    }

    private suspend fun pass(
        session: QueueSession,
        underGate: suspend (suspend () -> SendResult) -> SendResult
    ) {
        val owner = session.owner() ?: return
        val ids = queue.use { it.pendingWriteDao().sendableIds(owner.ownerKey, owner.serverUrl) }
        if (ids.isNullOrEmpty() || !refreshRetention(session)) return
        for (localId in ids) {
            val result = runCatching { underGate { attempt(session, localId, inPass = true) } }
                .getOrElse { failed ->
                    if (failed is CancellationException) throw failed
                    Log.w(TAG, "$localId: ${failed.javaClass.name}")
                    SendResult.Kept()
                }
            if (result is SendResult.Kept && result.endsPass) break
        }
    }

    /** False when the server did not answer: then nothing is changed. */
    private suspend fun refreshRetention(session: QueueSession): Boolean {
        val profileId = sessionManager.activeProfileId()
        val serverUrl = sessionManager.serverUrl()
        if (profileId == null || serverUrl == null) return false
        val health = apiClient.getHealth().getOrNull() ?: return false
        session.recordRetention(profileId, serverUrl, health.idempotencyRetentionHours)
        return true
    }

    /** Caller holds the session gate. */
    private suspend fun attempt(
        session: QueueSession,
        localId: String,
        inPass: Boolean
    ): SendResult {
        val owner = session.owner() ?: return SendResult.Kept(endsPass = true)
        return queue.use { db -> attempt(db, owner, localId, inPass) }
            ?: SendResult.Kept(endsPass = true)
    }

    private suspend fun attempt(
        db: QueueDatabase,
        owner: QueueOwner,
        localId: String,
        inPass: Boolean
    ): SendResult {
        val dao = db.pendingWriteDao()
        // Every send holds the gate, so a row still being sent belongs to a dead process.
        dao.resetSending(owner.ownerKey)
        val row = dao.getById(owner.ownerKey, localId)
            ?.takeIf { it.serverUrl == owner.serverUrl && !holds.isHeld(localId) }
            ?: return SendResult.Kept()
        // Never sent: it goes to the possible losses, or stays if that move fails.
        if (!codec.isReadable(row)) {
            db.moveUnreadable(listOf(row), codec, clock)
            return SendResult.Kept()
        }
        // A pass got to it first and was refused: the saving form still wants that answer.
        val refused = codec.failure(row.failure)
            .takeIf { !inPass && row.state == PendingWriteState.FAILED }
        val kind = when (row.kind) {
            QueueKind.NOTE -> QueuedCreateKind.NOTE
            QueueKind.ACTIVITY -> QueuedCreateKind.ACTIVITY
            else -> null
        }
        return when {
            refused != null -> SendResult.Refused(refused)

            row.state != PendingWriteState.PENDING || kind == null -> SendResult.Kept()

            inPass && (row.nextAttemptAt ?: 0) > clock.millis() -> SendResult.Kept()

            isTooOld(row, owner) -> {
                dao.changeState(
                    owner.ownerKey,
                    localId,
                    PendingWriteState.PENDING,
                    PendingWriteState.NEEDS_REVIEW
                )
                log(row, "needs review")
                SendResult.Kept()
            }

            dao.changeState(
                owner.ownerKey,
                localId,
                PendingWriteState.PENDING,
                PendingWriteState.SENDING
            ) == 0 -> SendResult.Kept()

            // Once claimed, the answer is recorded even if the caller is cancelled.
            else -> withContext(NonCancellable) { send(dao, owner, row, kind) }
        }
    }

    private fun isTooOld(row: PendingWrite, owner: QueueOwner): Boolean {
        val firstSentAt = row.firstSentAt ?: return false
        return RetryWindow.isPast(
            firstSentAt,
            row.keyWindowHours,
            owner.retentionHours,
            clock.millis()
        )
    }

    /** Sends a claimed row and applies the outcome table. */
    private suspend fun send(
        dao: PendingWriteDao,
        owner: QueueOwner,
        row: PendingWrite,
        kind: QueuedCreateKind
    ): SendResult {
        val claimed = if (row.firstSentAt == null) {
            // Stored before the request leaves, so a crash mid-send cannot lose the doubt.
            val now = clock.millis()
            dao.markFirstSent(owner.ownerKey, row.localId, now, owner.retentionHours)
            row.copy(firstSentAt = now, keyWindowHours = owner.retentionHours)
        } else {
            row
        }
        val epoch = guard.epoch()
        val outcome =
            apiClient.sendQueuedCreate(kind, row.path, row.body, row.idempotencyKey)
        log(row, outcome.javaClass.simpleName)

        // What is left of the row when nothing was certainly saved by this attempt.
        val clean = claimed.copy(
            state = PendingWriteState.PENDING,
            firstSentAt = row.firstSentAt,
            keyWindowHours = row.keyWindowHours,
            nextAttemptAt = null,
            failure = null
        )
        val doubtful = clean.copy(
            firstSentAt = claimed.firstSentAt,
            keyWindowHours = claimed.keyWindowHours
        )
        return when (outcome) {
            is QueuedCreateOutcome.SavedNote -> {
                // Mirror first: a crash in between replays the send, never loses the entry.
                val contactId = codec.contacts(row.contacts).firstOrNull()?.id
                notes.mirrorCreated(outcome.note, contactId, epoch)
                dao.deleteById(owner.ownerKey, row.localId)
                SendResult.SavedNote(outcome.note)
            }

            is QueuedCreateOutcome.SavedActivity -> {
                activities.mirrorCreated(outcome.activity, epoch)
                dao.deleteById(owner.ownerKey, row.localId)
                SendResult.SavedActivity(outcome.activity)
            }

            QueuedCreateOutcome.NotTransmitted,
            QueuedCreateOutcome.RetryLater,
            QueuedCreateOutcome.Unauthorized ->
                finish(dao, clean, SendResult.Kept(endsPass = true))

            is QueuedCreateOutcome.Uncertain -> finish(
                dao,
                if (outcome.serverError) backedOff(doubtful) else doubtful,
                SendResult.Kept()
            )

            QueuedCreateOutcome.InProgress -> finish(dao, doubtful, SendResult.Kept())

            QueuedCreateOutcome.ResultUnavailable -> finish(
                dao,
                doubtful.copy(state = PendingWriteState.NEEDS_REVIEW),
                SendResult.Kept()
            )

            is QueuedCreateOutcome.Refused -> finish(
                dao,
                (if (outcome.keyReused) doubtful else clean).copy(
                    state = PendingWriteState.FAILED,
                    failure = codec.failure(outcome.error)
                ),
                SendResult.Refused(outcome.error)
            )
        }
    }

    private fun backedOff(row: PendingWrite): PendingWrite {
        val errors = row.serverErrors + 1
        val delay = minOf(
            FIRST_BACKOFF_MILLIS shl minOf(errors - 1, MAX_DOUBLINGS),
            MAX_BACKOFF_MILLIS
        )
        return row.copy(serverErrors = errors, nextAttemptAt = clock.millis() + delay)
    }

    private suspend fun finish(
        dao: PendingWriteDao,
        row: PendingWrite,
        result: SendResult
    ): SendResult {
        dao.finishAttempt(
            row.ownerKey,
            row.localId,
            row.state,
            row.firstSentAt,
            row.keyWindowHours,
            row.serverErrors,
            row.nextAttemptAt,
            row.failure
        )
        return result
    }

    /** The id, kind and outcome only: never a body, contact, path or failure text. */
    private fun log(row: PendingWrite, outcome: String) {
        Log.i(TAG, "${row.localId} ${row.kind}: $outcome")
    }

    private companion object {
        const val TAG = "PendingWriteSender"
        const val FIRST_BACKOFF_MILLIS = 15 * 60_000L
        const val MAX_BACKOFF_MILLIS = 4 * 3_600_000L
        const val MAX_DOUBLINGS = 4
    }
}
