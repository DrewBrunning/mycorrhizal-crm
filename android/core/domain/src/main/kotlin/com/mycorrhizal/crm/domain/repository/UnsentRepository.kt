package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.network.ApiError
import java.time.Instant
import kotlinx.coroutines.flow.Flow

enum class UnsentKind { NOTE, ACTIVITY }

/** A queued item's state. One being sent right now is shown as [PENDING]. */
enum class UnsentState { PENDING, FAILED, NEEDS_REVIEW }

/** A contact an item was written for, with its name as last known. */
data class UnsentContact(val id: Int, val name: String?)

/**
 * ADR 0052: a note or activity that exists only on this phone. `toString()` includes what the
 * user typed: never log one.
 */
data class UnsentItem(
    val localId: String,
    val kind: UnsentKind,
    val contacts: List<UnsentContact>,
    val note: NoteInput?,
    val activity: ActivityInput?,
    val entryDate: String?,
    val createdAt: Instant,
    val state: UnsentState,
    /** The server certainly never received it. */
    val neverSent: Boolean,
    val serverKeepsFailing: Boolean,
    /** Why the server refused it, when [state] is [UnsentState.FAILED]. */
    val failure: ApiError?,
    val canRetryFailure: Boolean
)

/** What happened to a save. */
sealed interface SaveOutcome<out T> {
    data class Saved<T>(val entity: T) : SaveOutcome<T>

    /** Kept on the phone; it is sent later. */
    data class Queued(val localId: String) : SaveOutcome<Nothing>

    /** Not saved and not kept: the form holds the text. */
    data class Refused(val error: ApiError) : SaveOutcome<Nothing>

    /** Not saved and not kept: too many items are waiting. */
    data object QueueFull : SaveOutcome<Nothing>
}

/** What happened to an edit of an unsent item. */
enum class EditOutcome {
    SAVED,

    /** The item changed or left the queue meanwhile: nothing was written. */
    CHANGED,

    /** The phone's database failed: nothing was written, and the item is as it was. */
    FAILED
}

/** Whether the server already holds an entry like a queued one. */
enum class MatchResult { MATCH, NONE, UNKNOWN }

/** Creating notes and activities that survive a missing connection (ADR 0052). */
interface UnsentRepository {
    /** The signed-in user's unsent items for the current server, oldest first. */
    fun observeItems(): Flow<List<UnsentItem>>

    /**
     * The signed-in user's items held for another address, one old address at a time (oldest
     * first); null when none are.
     */
    fun observeHeld(): Flow<HeldItems?>

    /**
     * Moves the items held for [oldServerUrl] to [newServerUrl], which must still be the live
     * address, and sends them.
     */
    suspend fun releaseHeld(oldServerUrl: String, newServerUrl: String)

    /** [discard] for a held item. */
    suspend fun discardHeld(localId: String): Boolean

    /**
     * Saves a note, on [contact] or unassigned. [formKey] identifies this form's content; it is
     * the `Idempotency-Key` when the item cannot be queued.
     */
    suspend fun createNote(
        contact: UnsentContact?,
        input: NoteInput,
        formKey: String
    ): SaveOutcome<Note>

    /** Saves an activity; [contacts] only label the queued item. See [createNote]. */
    suspend fun createActivity(
        contacts: List<UnsentContact>,
        input: ActivityInput,
        formKey: String
    ): SaveOutcome<Activity>

    /**
     * Holds the item back from sending while an editor is open. Null when it is gone or can no
     * longer be edited. Released by [endEdit], or by the process ending.
     */
    suspend fun beginEdit(localId: String): UnsentItem?

    fun endEdit(localId: String)

    /**
     * Replaces a never-sent or refused item with what the editor holds, under a new key, and
     * tries to send it. One of [note] and [activity] is set, matching the item's kind.
     */
    suspend fun saveEdit(
        localId: String,
        contacts: List<UnsentContact>,
        note: NoteInput?,
        activity: ActivityInput?
    ): EditOutcome

    /** Sends a refused or maybe-sent item again, same key and bytes. False: it changed. */
    suspend fun tryAgain(localId: String): Boolean

    /** Sends an item that needs review under a new key, which may duplicate it. */
    suspend fun sendAgain(localId: String): Boolean

    /** Moves the item to Possible losses. False: it had already left the queue. */
    suspend fun discard(localId: String): Boolean

    /** Looks on the server for an entry like this item. Never changes the item. */
    suspend fun findMatch(localId: String): MatchResult
}
