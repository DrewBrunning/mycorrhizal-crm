package com.mycorrhizal.crm.data.queue

import android.database.SQLException
import android.util.Log
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.EditOutcome
import com.mycorrhizal.crm.domain.repository.HeldItems
import com.mycorrhizal.crm.domain.repository.MatchResult
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.SaveOutcome
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class UnsentRepositoryImpl @Inject constructor(
    private val sessionManager: SessionManager,
    private val queue: QueueDatabaseHolder,
    private val launcher: QueueSendLauncher,
    private val actions: UnsentItemActions,
    private val notes: NoteRepository,
    private val activities: ActivityRepository,
    private val network: NetworkStatus,
    private val scheduler: PendingWriteScheduler,
    private val guard: CacheSessionGuard,
    private val codec: QueueRowCodec,
    private val clock: Clock
) : UnsentRepository {

    /** Makes counting against the cap and inserting one step. */
    private val insertMutex = Mutex()

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeItems(): Flow<List<UnsentItem>> =
        sessionManager.observeQueueKey(queue).flatMapLatest { key ->
            if (key == null) {
                flowOf(emptyList())
            } else {
                items(key.ownerKey, key.serverUrl).orOnQueryFailure(emptyList(), TAG)
            }
        }

    private fun items(ownerKey: String, serverUrl: String): Flow<List<UnsentItem>> = flow {
        val opened = queue.use { db ->
            emitAll(
                db.pendingWriteDao().observeByOwner(ownerKey)
                    .onEach { rows -> db.moveUnreadable(rows, codec, clock) }
                    .map { rows ->
                        rows.filter { it.serverUrl == serverUrl && codec.isReadable(it) }
                            .mapNotNull(codec::item)
                    }
            )
        }
        if (opened == null) emit(emptyList())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeHeld(): Flow<HeldItems?> =
        sessionManager.observeQueueKey(queue).flatMapLatest { key ->
            if (key == null) {
                flowOf(null)
            } else {
                held(key.ownerKey, key.serverUrl).orOnQueryFailure(null, TAG)
            }
        }

    /** The oldest held row names the group offered first. */
    private fun held(ownerKey: String, serverUrl: String): Flow<HeldItems?> = flow {
        val opened = queue.use { db ->
            emitAll(
                db.pendingWriteDao().observeByOwner(ownerKey)
                    .onEach { rows -> db.moveUnreadable(rows, codec, clock) }
                    .map { rows ->
                        val others =
                            rows.filter { it.serverUrl != serverUrl && codec.isReadable(it) }
                        others.firstOrNull()?.let { oldest ->
                            HeldItems(
                                oldServerUrl = oldest.serverUrl,
                                newServerUrl = serverUrl,
                                items = others.filter { it.serverUrl == oldest.serverUrl }
                                    .mapNotNull(codec::item)
                            )
                        }
                    }
            )
        }
        if (opened == null) emit(null)
    }

    override suspend fun createNote(
        contact: UnsentContact?,
        input: NoteInput,
        formKey: String
    ): SaveOutcome<Note> = save(
        Draft(
            kind = QueueKind.NOTE,
            path = QueuePaths.note(contact?.id),
            body = codec.body(input),
            contacts = listOfNotNull(contact),
            entryDate = input.date
        ),
        direct = {
            if (contact == null) {
                notes.createUnassigned(input, formKey)
            } else {
                notes.create(contact.id, input, formKey)
            }
        },
        saved = { (it as? SendResult.SavedNote)?.note }
    )

    override suspend fun createActivity(
        contacts: List<UnsentContact>,
        input: ActivityInput,
        formKey: String
    ): SaveOutcome<Activity> = save(
        Draft(
            kind = QueueKind.ACTIVITY,
            path = QueuePaths.ACTIVITIES,
            body = codec.body(input),
            contacts = contacts,
            entryDate = input.date
        ),
        direct = { activities.create(input, formKey) },
        saved = { (it as? SendResult.SavedActivity)?.activity }
    )

    /** What a row is made of, before it has an owner. */
    private class Draft(
        val kind: String,
        val path: String,
        val body: String,
        val contacts: List<UnsentContact>,
        val entryDate: String?
    )

    private sealed interface Insert {
        data class Done(val localId: String, val ownerKey: String) : Insert
        data object Full : Insert
        data object SessionEnded : Insert

        /** No owner, no advertised retention or no working database: save as before the queue. */
        data object NotQueueable : Insert
    }

    /**
     * The row is stored, and its send started, even when the caller is cancelled: leaving the
     * screen never loses a save. Only the wait for the answer is the caller's to cancel.
     */
    private suspend fun <T> save(
        draft: Draft,
        direct: suspend () -> Result<T>,
        saved: (SendResult) -> T?
    ): SaveOutcome<T> {
        val (insert, attempt) = withContext(NonCancellable) {
            val insert = insert(draft)
            insert to (insert as? Insert.Done)?.let { launcher.send(it.localId) }
        }
        return when (insert) {
            // Nothing is kept here, so the request is finished even if the screen is left.
            Insert.NotQueueable -> withContext(NonCancellable) { direct() }.fold(
                onSuccess = { SaveOutcome.Saved(it) },
                onFailure = { SaveOutcome.Refused(it.toApiError()) }
            )

            Insert.SessionEnded -> SaveOutcome.Refused(ApiError.Client(HTTP_UNAUTHORIZED, ""))

            Insert.Full -> saveAtCap(direct)

            is Insert.Done -> awaitAnswer(insert, attempt, saved)
        }
    }

    private suspend fun insert(draft: Draft): Insert {
        // Read before the owner: a session that ends after this drops the write.
        val epoch = guard.epoch()
        val owner = sessionManager.queueOwner()
        if (owner?.retentionHours == null) return Insert.NotQueueable
        val row = PendingWrite(
            localId = UUID.randomUUID().toString(),
            ownerKey = owner.ownerKey,
            serverUrl = owner.serverUrl,
            kind = draft.kind,
            path = draft.path,
            body = draft.body,
            contacts = codec.contacts(draft.contacts),
            entryDate = draft.entryDate,
            idempotencyKey = UUID.randomUUID().toString(),
            createdAt = clock.millis(),
            state = PendingWriteState.PENDING
        )
        return try {
            store(row, epoch)
        } catch (e: SQLException) {
            // Issue #4417: nothing was committed, so the direct save cannot duplicate.
            logFailure(e)
            Insert.NotQueueable
        }
    }

    private suspend fun store(row: PendingWrite, epoch: Long): Insert = queue.use { db ->
        insertMutex.withLock {
            guard.writeIfCurrent(epoch) {
                val dao = db.pendingWriteDao()
                if (dao.countByOwner(row.ownerKey) >= MAX_ROWS) {
                    Insert.Full
                } else {
                    dao.insert(row)
                    Insert.Done(row.localId, row.ownerKey)
                }
            } ?: Insert.SessionEnded
        }
    } ?: Insert.NotQueueable

    /** The type only: the message could carry queued content. */
    private fun logFailure(e: SQLException) {
        Log.e(TAG, "An operation on an unsent item failed: ${e.javaClass.name}")
    }

    private suspend fun <T> saveAtCap(direct: suspend () -> Result<T>): SaveOutcome<T> {
        if (!network.hasNetwork()) return SaveOutcome.QueueFull
        return withContext(NonCancellable) { direct() }.fold(
            onSuccess = { SaveOutcome.Saved(it) },
            onFailure = { failure ->
                when (val error = failure.toApiError()) {
                    is ApiError.Network, is ApiError.Timeout, is ApiError.Server ->
                        SaveOutcome.QueueFull

                    else -> SaveOutcome.Refused(error)
                }
            }
        )
    }

    private suspend fun <T> awaitAnswer(
        row: Insert.Done,
        attempt: Deferred<SendResult>?,
        saved: (SendResult) -> T?
    ): SaveOutcome<T> {
        val result = launcher.await(attempt)
        val entity = result?.let(saved)
        return when {
            entity != null -> SaveOutcome.Saved(entity)

            result is SendResult.Refused -> {
                // The form keeps the text, so the row goes without a recovery entry.
                withContext(NonCancellable) { removeRefused(row) }
                SaveOutcome.Refused(result.error)
            }

            else -> SaveOutcome.Queued(row.localId)
        }
    }

    /** A row that cannot be removed stays listed as refused; the answer is returned anyway. */
    private suspend fun removeRefused(row: Insert.Done) {
        try {
            queue.use {
                it.pendingWriteDao()
                    .deleteInState(row.ownerKey, row.localId, PendingWriteState.FAILED)
            }
        } catch (e: SQLException) {
            logFailure(e)
        }
    }

    override suspend fun beginEdit(localId: String): UnsentItem? = actions.beginEdit(localId)

    override fun endEdit(localId: String) = actions.endEdit(localId)

    override suspend fun saveEdit(
        localId: String,
        contacts: List<UnsentContact>,
        note: NoteInput?,
        activity: ActivityInput?
    ): EditOutcome = actions.saveEdit(localId, contacts, note, activity)

    override suspend fun tryAgain(localId: String): Boolean = actions.tryAgain(localId)

    override suspend fun sendAgain(localId: String): Boolean = actions.sendAgain(localId)

    override suspend fun discard(localId: String): Boolean = actions.discard(localId)

    override suspend fun findMatch(localId: String): MatchResult = actions.findMatch(localId)

    override suspend fun releaseHeld(oldServerUrl: String, newServerUrl: String) =
        actions.releaseHeld(oldServerUrl, newServerUrl)

    override suspend fun discardHeld(localId: String): Boolean = actions.discardHeld(localId)

    private companion object {
        const val MAX_ROWS = 200
        const val HTTP_UNAUTHORIZED = 401
        const val TAG = "UnsentRepositoryImpl"
    }
}
