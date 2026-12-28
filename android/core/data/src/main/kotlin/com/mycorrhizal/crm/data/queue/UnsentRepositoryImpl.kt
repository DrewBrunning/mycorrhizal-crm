package com.mycorrhizal.crm.data.queue

import android.util.Log
import androidx.annotation.VisibleForTesting
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.ActivityRepository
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
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Singleton
class UnsentRepositoryImpl @VisibleForTesting constructor(
    private val sessionManager: SessionManager,
    private val queue: QueueDatabaseHolder,
    private val sender: PendingWriteSender,
    private val notes: NoteRepository,
    private val activities: ActivityRepository,
    private val network: NetworkStatus,
    private val scheduler: PendingWriteScheduler,
    private val guard: CacheSessionGuard,
    private val codec: QueueRowCodec,
    private val clock: Clock,
    /** Outlives the caller, so leaving a form never cancels its send. */
    private val scope: CoroutineScope
) : UnsentRepository {

    @Inject
    constructor(
        sessionManager: SessionManager,
        queue: QueueDatabaseHolder,
        sender: PendingWriteSender,
        notes: NoteRepository,
        activities: ActivityRepository,
        network: NetworkStatus,
        scheduler: PendingWriteScheduler,
        guard: CacheSessionGuard,
        codec: QueueRowCodec,
        clock: Clock
    ) : this(
        sessionManager,
        queue,
        sender,
        notes,
        activities,
        network,
        scheduler,
        guard,
        codec,
        clock,
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    /** Makes counting against the cap and inserting one step. */
    private val insertMutex = Mutex()

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeItems(): Flow<List<UnsentItem>> = combine(
        sessionManager.observeSession(),
        sessionManager.observeActiveProfile(),
        queue.availability
    ) { _, _, availability -> availability }
        .map { availability ->
            sessionManager.queueOwner()?.let { Triple(it.ownerKey, it.serverUrl, availability) }
        }
        .distinctUntilChanged()
        .flatMapLatest { key ->
            if (key == null) {
                flowOf(emptyList())
            } else {
                items(
                    key.first,
                    key.second
                )
            }
        }

    private fun items(ownerKey: String, serverUrl: String): Flow<List<UnsentItem>> = flow {
        val opened = queue.use { db ->
            emitAll(
                db.pendingWriteDao().observeByOwner(ownerKey).map { rows ->
                    rows.filter { it.serverUrl == serverUrl }.mapNotNull(codec::item)
                }
            )
        }
        if (opened == null) emit(emptyList())
    }

    override suspend fun createNote(
        contact: UnsentContact?,
        input: NoteInput,
        formKey: String
    ): SaveOutcome<Note> = save(
        Draft(
            kind = QueueKind.NOTE,
            path = if (contact == null) NOTES_PATH else "$CONTACTS_PATH/${contact.id}/notes",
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
            path = ACTIVITIES_PATH,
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

        /** No owner, no advertised retention or no database: save as before the queue. */
        data object NotQueueable : Insert
    }

    private suspend fun <T> save(
        draft: Draft,
        direct: suspend () -> Result<T>,
        saved: (SendResult) -> T?
    ): SaveOutcome<T> = when (val insert = insert(draft)) {
        Insert.NotQueueable -> direct().fold(
            onSuccess = { SaveOutcome.Saved(it) },
            onFailure = { SaveOutcome.Refused(it.toApiError()) }
        )

        Insert.SessionEnded -> SaveOutcome.Refused(ApiError.Client(HTTP_UNAUTHORIZED, ""))

        Insert.Full -> saveAtCap(direct)

        is Insert.Done -> if (network.hasNetwork()) {
            sendAndWait(insert, saved)
        } else {
            scheduler.scheduleSend()
            SaveOutcome.Queued(insert.localId)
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
        return queue.use { db ->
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
    }

    private suspend fun <T> saveAtCap(direct: suspend () -> Result<T>): SaveOutcome<T> {
        if (!network.hasNetwork()) return SaveOutcome.QueueFull
        return direct().fold(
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

    private suspend fun <T> sendAndWait(
        row: Insert.Done,
        saved: (SendResult) -> T?
    ): SaveOutcome<T> {
        // In [scope], not the caller's: giving up the wait never gives up the send.
        val attempt = scope.async {
            val result = runCatching { sender.sendNow(row.localId) }
                .getOrElse { failed ->
                    if (failed is CancellationException) throw failed
                    Log.w(TAG, "${row.localId}: ${failed.javaClass.name}")
                    SendResult.Kept()
                }
            if (result is SendResult.Kept) scheduler.scheduleSend()
            result
        }
        val result = withTimeoutOrNull(SEND_WAIT_MILLIS) { attempt.await() }
        // Still running: ask now, in case the process does not live to see it end.
        if (result == null) scheduler.scheduleSend()
        val entity = result?.let(saved)
        return when {
            entity != null -> SaveOutcome.Saved(entity)

            result is SendResult.Refused -> {
                // The form keeps the text, so the row goes without a recovery entry.
                withContext(NonCancellable) {
                    queue.use {
                        it.pendingWriteDao()
                            .deleteInState(row.ownerKey, row.localId, PendingWriteState.FAILED)
                    }
                }
                SaveOutcome.Refused(result.error)
            }

            else -> SaveOutcome.Queued(row.localId)
        }
    }

    private companion object {
        const val TAG = "UnsentRepository"
        const val MAX_ROWS = 200
        const val SEND_WAIT_MILLIS = 5_000L
        const val HTTP_UNAUTHORIZED = 401
        const val CONTACTS_PATH = "/api/v1/contacts"
        const val NOTES_PATH = "/api/v1/notes"
        const val ACTIVITIES_PATH = "/api/v1/activities"
    }
}
