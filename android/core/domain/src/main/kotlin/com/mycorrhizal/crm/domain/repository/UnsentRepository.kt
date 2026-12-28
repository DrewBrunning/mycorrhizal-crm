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

/** Creating notes and activities that survive a missing connection (ADR 0052). */
interface UnsentRepository {
    /** The signed-in user's unsent items for the current server, oldest first. */
    fun observeItems(): Flow<List<UnsentItem>>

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
}
