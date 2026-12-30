package com.mycorrhizal.crm.data.queue

import android.database.SQLException
import android.util.Log
import androidx.room.withTransaction
import com.mycorrhizal.crm.data.session.QueueOwner
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.data.session.SessionTransitionGate
import com.mycorrhizal.crm.domain.repository.EditOutcome
import com.mycorrhizal.crm.domain.repository.MatchResult
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.NoteInput
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * ADR 0052: what the user can do with one queued item. Every change runs under the session gate
 * and only applies to a row still in the state it was read in.
 */
@Singleton
class UnsentItemActions @Inject constructor(
    private val sessionManager: SessionManager,
    private val queue: QueueDatabaseHolder,
    private val gate: SessionTransitionGate,
    private val holds: QueueHolds,
    private val launcher: QueueSendLauncher,
    private val scheduler: PendingWriteScheduler,
    private val matches: QueueMatchFinder,
    private val codec: QueueRowCodec,
    private val clock: Clock
) {
    suspend fun beginEdit(localId: String): UnsentItem? =
        withRow<UnsentItem?>(localId, null) { _, _, row ->
            codec.item(row)?.takeIf { isEditable(row) }?.also { holds.hold(localId) }
        }

    fun endEdit(localId: String) {
        holds.release(localId)
        // A pass may have skipped it while the editor was open.
        scheduler.scheduleSend()
    }

    suspend fun saveEdit(
        localId: String,
        contacts: List<UnsentContact>,
        note: NoteInput?,
        activity: ActivityInput?
    ): EditOutcome {
        // Null: the database failed.
        val saved = withRow<Boolean?>(localId, false, onFailure = null) { db, owner, row ->
            val content = content(row.kind, contacts, note, activity)
            content != null && db.pendingWriteDao().replaceContent(
                ownerKey = owner.ownerKey,
                localId = localId,
                path = content.path,
                body = content.body,
                contacts = codec.contacts(contacts),
                entryDate = content.entryDate,
                idempotencyKey = newKey()
            ) > 0
        }
        return when (saved) {
            true -> {
                holds.release(localId)
                launcher.sendAndWait(localId)
                EditOutcome.SAVED
            }

            false -> EditOutcome.CHANGED

            null -> EditOutcome.FAILED
        }
    }

    suspend fun tryAgain(localId: String): Boolean = changeThenSend(localId) { dao, owner, row ->
        val item = codec.item(row)
        val offered = item?.canRetryFailure == true ||
            (row.state == PendingWriteState.PENDING && row.firstSentAt != null)
        offered && dao.retry(owner.ownerKey, localId, row.state) > 0
    }

    suspend fun sendAgain(localId: String): Boolean = changeThenSend(localId) { dao, owner, _ ->
        dao.restart(owner.ownerKey, localId, newKey()) > 0
    }

    /**
     * Issue #4327: moves the rows held for [oldServerUrl] to [newServerUrl], only while that is
     * still the live address, and asks for a send. Keys and send history are kept, so a row past
     * its retry window needs review.
     */
    suspend fun releaseHeld(oldServerUrl: String, newServerUrl: String) {
        // The answer holds even when the screen that gave it is left.
        withContext(NonCancellable) {
            val released = gate.mutex.withLock {
                val owner = sessionManager.queueOwner()
                    ?.takeIf { it.serverUrl == newServerUrl }
                    ?: return@withLock null
                orOnFailure(null) {
                    queue.use { db ->
                        db.pendingWriteDao()
                            .changeServerUrl(owner.ownerKey, oldServerUrl, newServerUrl)
                    }
                }
            }
            if (released != null && released > 0) scheduler.scheduleSend()
        }
    }

    suspend fun discard(localId: String): Boolean = discard(localId, held = false)

    suspend fun discardHeld(localId: String): Boolean = discard(localId, held = true)

    /** The recovery entry and the removal are one transaction: never neither. */
    private suspend fun discard(localId: String, held: Boolean): Boolean = withRow(
        localId,
        false,
        held
    ) { db, owner, row ->
        db.withTransaction {
            db.recoveryDao().insert(
                RecoveryEntry(
                    id = UUID.randomUUID().toString(),
                    ownerKey = owner.ownerKey,
                    serverUrl = row.serverUrl,
                    source = RecoverySource.QUEUE,
                    sourceId = row.localId,
                    reason = RecoveryReason.DISCARDED,
                    kind = row.kind,
                    contacts = row.contacts,
                    content = row.body,
                    lostAt = clock.millis(),
                    mayHaveBeenSent = row.firstSentAt != null,
                    seen = true
                )
            )
            db.pendingWriteDao().deleteInState(owner.ownerKey, localId, row.state) > 0
        }
    }

    /** The lookup runs outside the gate, so a slow server never holds up a sign-out. */
    suspend fun findMatch(localId: String): MatchResult {
        val read = withRow<Pair<String, UnsentItem>?>(localId, null) { _, owner, row ->
            codec.item(row)?.let { owner.ownerKey to it }
        } ?: return MatchResult.UNKNOWN
        val (ownerKey, item) = read
        val result = matches.find(item)
        // An answer from another session says nothing about this item.
        return result.takeIf { sessionManager.queueOwner()?.ownerKey == ownerKey }
            ?: MatchResult.UNKNOWN
    }

    private fun isEditable(row: PendingWrite): Boolean = row.state == PendingWriteState.FAILED ||
        (row.state == PendingWriteState.PENDING && row.firstSentAt == null)

    private class Content(val path: String, val body: String, val entryDate: String?)

    private fun content(
        kind: String,
        contacts: List<UnsentContact>,
        note: NoteInput?,
        activity: ActivityInput?
    ): Content? = when {
        kind == QueueKind.NOTE && note != null ->
            Content(QueuePaths.note(contacts.firstOrNull()?.id), codec.body(note), note.date)

        kind == QueueKind.ACTIVITY && activity != null ->
            Content(QueuePaths.ACTIVITIES, codec.body(activity), activity.date)

        else -> null
    }

    private fun newKey(): String = UUID.randomUUID().toString()

    private suspend fun changeThenSend(
        localId: String,
        change: suspend (PendingWriteDao, QueueOwner, PendingWrite) -> Boolean
    ): Boolean {
        val changed = withRow(localId, false) { db, owner, row ->
            change(db.pendingWriteDao(), owner, row)
        }
        if (changed) launcher.send(localId)
        return changed
    }

    /**
     * Runs [block] on the live user's row, or returns [absent] when there is none. A row written
     * for another address is only reached with [held] set, and then no other. A database
     * failure returns [onFailure].
     */
    private suspend fun <T> withRow(
        localId: String,
        absent: T,
        held: Boolean = false,
        onFailure: T = absent,
        block: suspend (QueueDatabase, QueueOwner, PendingWrite) -> T
    ): T = gate.mutex.withLock {
        val owner = sessionManager.queueOwner() ?: return@withLock absent
        orOnFailure(onFailure) {
            queue.use { db ->
                val dao = db.pendingWriteDao()
                // Under the gate no send is running, so a `sending` row is a dead process's.
                dao.resetSending(owner.ownerKey)
                val row = dao.getById(owner.ownerKey, localId)
                    ?.takeIf { (it.serverUrl != owner.serverUrl) == held }
                if (row == null) absent else block(db, owner, row)
            } ?: absent
        }
    }

    /** Issue #4417: a failed operation on an open queue must not reach the screen's coroutine. */
    private suspend fun <T> orOnFailure(fallback: T, run: suspend () -> T): T = try {
        run()
    } catch (e: SQLException) {
        // The type only: the message could carry queued content.
        Log.e(TAG, "An operation on an unsent item failed: ${e.javaClass.name}")
        fallback
    }

    private companion object {
        const val TAG = "UnsentItemActions"
    }
}
