package com.mycorrhizal.crm.feature.timeline

import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.EditOutcome
import com.mycorrhizal.crm.domain.repository.HeldItems
import com.mycorrhizal.crm.domain.repository.MatchResult
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.SaveOutcome
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * With [notes] or [activities] a create goes straight to that repository under the form key, as
 * the real one does when nothing can be queued; otherwise [noteOutcome]/[activityOutcome] answer.
 */
class FakeUnsentRepository(
    vararg initial: UnsentItem,
    private val notes: NoteRepository? = null,
    private val activities: ActivityRepository? = null
) : UnsentRepository {
    val items = MutableStateFlow(initial.toList())

    /** Every action called, as `name:localId`. */
    val calls = mutableListOf<String>()

    /** What the actions answer; false is "the item changed meanwhile". */
    var accepts = true

    /** Issue #4417: an edit fails in the database. */
    var editFails = false
    var match = MatchResult.NONE
    var lastSaved: SavedEdit? = null

    /** What an accepted edit leaves the item as; by default it was sent. */
    var afterSave: (UnsentItem) -> UnsentItem? = { null }

    override fun observeItems(): Flow<List<UnsentItem>> = items

    override fun observeHeld(): Flow<HeldItems?> = MutableStateFlow(null)

    override suspend fun releaseHeld(oldServerUrl: String, newServerUrl: String) {
        calls += "releaseHeld:$oldServerUrl"
    }

    override suspend fun discardHeld(localId: String) = record("discardHeld:$localId")

    private fun record(call: String): Boolean {
        calls += call
        return accepts
    }

    override suspend fun beginEdit(localId: String): UnsentItem? {
        if (!record("beginEdit:$localId")) return null
        return items.value.firstOrNull { it.localId == localId }
    }

    override fun endEdit(localId: String) {
        calls += "endEdit:$localId"
    }

    override suspend fun saveEdit(
        localId: String,
        contacts: List<UnsentContact>,
        note: NoteInput?,
        activity: ActivityInput?
    ): EditOutcome {
        if (!record("saveEdit:$localId")) return EditOutcome.CHANGED
        if (editFails) return EditOutcome.FAILED
        lastSaved = SavedEdit(contacts, note, activity)
        items.value = items.value.mapNotNull { if (it.localId == localId) afterSave(it) else it }
        return EditOutcome.SAVED
    }

    override suspend fun tryAgain(localId: String) = record("tryAgain:$localId")

    override suspend fun sendAgain(localId: String) = record("sendAgain:$localId")

    override suspend fun discard(localId: String) = record("discard:$localId")

    override suspend fun findMatch(localId: String): MatchResult {
        calls += "findMatch:$localId"
        return match
    }

    /** Every create, in order. */
    val noteCreates = mutableListOf<NoteCreate>()
    val activityCreates = mutableListOf<ActivityCreate>()

    var noteOutcome: suspend () -> SaveOutcome<Note> = { error("not used") }
    var activityOutcome: suspend () -> SaveOutcome<Activity> = { error("not used") }

    override suspend fun createNote(
        contact: UnsentContact?,
        input: NoteInput,
        formKey: String
    ): SaveOutcome<Note> {
        noteCreates += NoteCreate(contact, input, formKey)
        val direct = notes ?: return noteOutcome()
        return if (contact == null) {
            direct.createUnassigned(input, formKey)
        } else {
            direct.create(contact.id, input, formKey)
        }.outcome()
    }

    override suspend fun createActivity(
        contacts: List<UnsentContact>,
        input: ActivityInput,
        formKey: String
    ): SaveOutcome<Activity> {
        activityCreates += ActivityCreate(contacts, input, formKey)
        val direct = activities ?: return activityOutcome()
        return direct.create(input, formKey).outcome()
    }

    private fun <T> Result<T>.outcome(): SaveOutcome<T> = fold(
        onSuccess = { SaveOutcome.Saved(it) },
        onFailure = { SaveOutcome.Refused(it.toApiError()) }
    )
}

data class NoteCreate(val contact: UnsentContact?, val input: NoteInput, val formKey: String)

data class ActivityCreate(
    val contacts: List<UnsentContact>,
    val input: ActivityInput,
    val formKey: String
)

data class SavedEdit(
    val contacts: List<UnsentContact>,
    val note: NoteInput?,
    val activity: ActivityInput?
)

val ann = UnsentContact(5, "Ann")
val ben = UnsentContact(6, "Ben")

fun unsentNote(
    id: String,
    vararg contacts: UnsentContact,
    text: String = "queued $id",
    date: String? = "2026-11-05T00:00:00Z",
    createdAt: Long = 0,
    state: UnsentState = UnsentState.PENDING,
    serverKeepsFailing: Boolean = false,
    failure: ApiError? = null
) = UnsentItem(
    localId = id,
    kind = UnsentKind.NOTE,
    contacts = contacts.toList(),
    note = NoteInput(content = text, date = date),
    activity = null,
    entryDate = date,
    createdAt = Instant.ofEpochMilli(createdAt),
    state = state,
    neverSent = true,
    serverKeepsFailing = serverKeepsFailing,
    failure = failure,
    canRetryFailure = false
)

fun unsentActivity(
    id: String,
    vararg contacts: UnsentContact,
    title: String = "queued $id",
    date: String? = "2026-11-05T00:00:00Z"
) = unsentNote(id, *contacts, date = date).copy(
    kind = UnsentKind.ACTIVITY,
    note = null,
    activity = ActivityInput(title = title, date = date)
)
