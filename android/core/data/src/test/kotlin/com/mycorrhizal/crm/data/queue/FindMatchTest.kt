package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.domain.repository.MatchResult
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.model.network.ActivitiesPage
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.ContactActivitiesResponse
import com.mycorrhizal.crm.model.network.ContactFlat
import com.mycorrhizal.crm.model.network.ContactNotesResponse
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.model.network.NotesPage
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class FindMatchTest {

    private val api: ApiClient = mockk()
    private val finder = QueueMatchFinder(api)

    private fun item(
        note: NoteInput? = null,
        activity: ActivityInput? = null,
        contacts: List<UnsentContact> = emptyList()
    ) = UnsentItem(
        localId = "w1",
        kind = if (note != null) UnsentKind.NOTE else UnsentKind.ACTIVITY,
        contacts = contacts,
        note = note,
        activity = activity,
        entryDate = note?.date ?: activity?.date,
        createdAt = Instant.EPOCH,
        state = UnsentState.NEEDS_REVIEW,
        neverSent = false,
        serverKeepsFailing = false,
        failure = null,
        canRetryFailure = false
    )

    private val cafe = "Caf\u00e9 visit"
    private val note = NoteInput(content = " Cafe\u0301 visit ", date = "2026-03-04T23:30:00Z")
    private val onContact = item(note = note, contacts = listOf(UnsentContact(42, "Ann")))

    private fun contactNotes(vararg notes: Note) {
        coEvery {
            api.listContactNotes(any(), any(), any(), any(), any(), any(), any())
        } returns Result.success(ContactNotesResponse(notes.toList()))
    }

    private val saved = Note(content = cafe, date = "2026-03-05T00:30:00+01:00", contactId = 42)

    @Test
    fun `a contact note matches after NFC and trimming, on the same day`() = runTest {
        contactNotes(Note(content = "other"), saved)

        assertEquals(MatchResult.MATCH, finder.find(onContact))

        coVerify {
            api.listContactNotes(
                42,
                limit = 100,
                fromDate = "2026-03-04",
                toDate = "2026-03-04"
            )
        }
    }

    @Test
    fun `other text, day or contact is no match`() = runTest {
        contactNotes(
            saved.copy(content = "Cafe visit"),
            saved.copy(date = "2026-03-06T00:00:00Z"),
            saved.copy(contactId = 43)
        )

        assertEquals(MatchResult.NONE, finder.find(onContact))
    }

    @Test
    fun `a note without a contact looks among the unfiled notes`() = runTest {
        coEvery { api.listNotes(any(), any(), any(), any(), any()) } returns
            Result.success(NotesPage(notesRaw = listOf(saved.copy(contactId = null))))

        assertEquals(MatchResult.MATCH, finder.find(item(note = note)))

        coVerify { api.listNotes(limit = 100, scope = "unfiled") }
    }

    private val activity = ActivityInput(
        title = "Call",
        type = "call",
        date = "2026-03-04T10:00:00Z",
        description = "about the trip",
        contactIds = listOf(42, 7)
    )
    private val savedActivity = Activity(
        title = " Call ",
        type = "call",
        date = "2026-03-04T12:00:00Z",
        description = "about the trip",
        contacts = listOf(ContactFlat(id = 7), ContactFlat(id = 42))
    )

    private fun contactActivities(vararg activities: Activity) {
        coEvery {
            api.listContactActivities(any(), any(), any(), any(), any(), any())
        } returns Result.success(ContactActivitiesResponse(activities.toList()))
    }

    @Test
    fun `an activity matches on title, type, day, description and participants`() = runTest {
        contactActivities(savedActivity)

        assertEquals(MatchResult.MATCH, finder.find(item(activity = activity)))

        coVerify {
            api.listContactActivities(
                42,
                limit = 100,
                fromDate = "2026-03-04",
                toDate = "2026-03-04"
            )
        }
    }

    @Test
    fun `any differing activity field is no match`() = runTest {
        contactActivities(
            savedActivity.copy(title = "Lunch"),
            savedActivity.copy(type = "visit"),
            savedActivity.copy(date = "2026-03-05T10:00:00Z"),
            savedActivity.copy(description = null),
            savedActivity.copy(contacts = listOf(ContactFlat(id = 42)))
        )

        assertEquals(MatchResult.NONE, finder.find(item(activity = activity)))
    }

    @Test
    fun `an activity without participants is searched by title`() = runTest {
        coEvery { api.listActivities(any(), any(), any(), any(), any()) } returns
            Result.success(ActivitiesPage(activitiesRaw = listOf(Activity(title = "Call"))))

        val input = ActivityInput(title = "Call")

        assertEquals(MatchResult.MATCH, finder.find(item(activity = input)))
        coVerify { api.listActivities(limit = 100, includeContacts = true, search = "Call") }
    }

    @Test
    fun `a request error is unknown`() = runTest {
        val error = ApiError.Client(500, "down")
        coEvery {
            api.listContactNotes(any(), any(), any(), any(), any(), any(), any())
        } returns Result.failure(error)
        coEvery {
            api.listContactActivities(any(), any(), any(), any(), any(), any())
        } returns Result.failure(error)

        assertEquals(MatchResult.UNKNOWN, finder.find(onContact))
        assertEquals(MatchResult.UNKNOWN, finder.find(item(activity = activity)))
    }
}
