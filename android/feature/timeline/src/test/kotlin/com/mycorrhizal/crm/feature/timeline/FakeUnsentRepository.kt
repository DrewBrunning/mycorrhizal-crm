package com.mycorrhizal.crm.feature.timeline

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
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

class FakeUnsentRepository(vararg initial: UnsentItem) : UnsentRepository {
    val items = MutableStateFlow(initial.toList())

    override fun observeItems(): Flow<List<UnsentItem>> = items

    override suspend fun createNote(
        contact: UnsentContact?,
        input: NoteInput,
        formKey: String
    ): SaveOutcome<Note> = error("not used")

    override suspend fun createActivity(
        contacts: List<UnsentContact>,
        input: ActivityInput,
        formKey: String
    ): SaveOutcome<Activity> = error("not used")
}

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
