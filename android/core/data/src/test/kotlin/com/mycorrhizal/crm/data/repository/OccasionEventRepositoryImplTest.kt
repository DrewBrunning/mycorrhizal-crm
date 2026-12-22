package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.compat.DefaultServerCapabilitiesStore
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheSurfaces
import com.mycorrhizal.crm.data.local.CachedOccasionEvent
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.InviteeSuggestion
import com.mycorrhizal.crm.model.network.InviteeSuggestionsResponse
import com.mycorrhizal.crm.model.network.OccasionEvent
import com.mycorrhizal.crm.model.network.OccasionEventAttendee
import com.mycorrhizal.crm.model.network.OccasionEventAttendeeInput
import com.mycorrhizal.crm.model.network.OccasionEventAttendeeView
import com.mycorrhizal.crm.model.network.OccasionEventDetail
import com.mycorrhizal.crm.model.network.OccasionEventInput
import com.mycorrhizal.crm.model.network.OccasionEventsResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OccasionEventRepositoryImplTest {

    private lateinit var db: AppDatabase
    private lateinit var apiClient: ApiClient
    private lateinit var repository: OccasionEventRepositoryImpl
    private lateinit var capabilitiesStore: DefaultServerCapabilitiesStore

    private val fixedClock: Clock =
        Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC)
    private val syncedAt = "2026-12-20T12:00:00Z"

    private fun withServerVersion(version: String?) {
        capabilitiesStore.record(
            ServerCapabilitiesInfo(serverVersion = version?.let { AppVersion.parse(it) })
        )
    }

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        apiClient = mockk()
        capabilitiesStore = DefaultServerCapabilitiesStore()
        withServerVersion("1.10.0")
        repository = OccasionEventRepositoryImpl(
            apiClient,
            db.cachedOccasionEventDao(),
            capabilitiesStore,
            fixedClock
        )
    }

    @After
    fun teardown() {
        db.close()
    }

    private fun event(id: String = "e1", title: String = "Summer BBQ", deleted: Boolean = false) =
        OccasionEvent(id = id, title = title, startsAt = "2026-07-04T15:00:00Z", deleted = deleted)

    @Test
    fun `list replaces the cache and drops tombstones`() = runTest {
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.success(
            OccasionEventsResponse(
                occasionEvents = listOf(event("e1"), event("e2"), event("e3", deleted = true))
            )
        )

        val result = repository.list()

        assertTrue(result.isSuccess)
        // The list response is returned verbatim; only the offline cache drops tombstones.
        assertEquals(3, result.getOrNull()?.size)
        val cached = db.cachedOccasionEventDao().getAll()
        assertEquals(2, cached.size)
        assertTrue(cached.none { it.deleted })
    }

    @Test
    fun `list connectivity failure serves cached events flagged with last synced time`() = runTest {
        db.cachedOccasionEventDao().upsert(CachedOccasionEvent(id = "e1", title = "old"))
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )

        val result = repository.list()

        assertTrue(result.isSuccess)
        val saved = result.getOrThrow().single()
        assertEquals("old", saved.title)
        assertTrue(saved.servedFromCache)
    }

    @Test
    fun `list 404 leaves the cache untouched and does not fall back`() = runTest {
        db.cachedOccasionEventDao().upsert(CachedOccasionEvent(id = "e1", title = "old"))
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.failure(
            ApiError.Client(404, "nope")
        )

        val result = repository.list()

        assertTrue(result.isFailure)
        assertEquals(1, db.cachedOccasionEventDao().getAll().size)
    }

    @Test
    fun `get passes through the detail`() = runTest {
        val detail = OccasionEventDetail(occasionEvent = event(), attendees = emptyList())
        coEvery { apiClient.getOccasionEvent("e1") } returns Result.success(detail)

        val result = repository.get("e1")

        assertEquals(detail, result.getOrNull())
    }

    @Test
    fun `create and update mirror the returned event`() = runTest {
        val input = OccasionEventInput(title = "Party", startsAt = "2026-07-04T15:00:00Z")
        coEvery {
            apiClient.createOccasionEvent(
                input
            )
        } returns Result.success(event("e1", "Party"))

        repository.create(input)
        assertEquals(1, db.cachedOccasionEventDao().getAll().size)

        coEvery {
            apiClient.updateOccasionEvent(
                "e1",
                input
            )
        } returns Result.success(event("e1", "Renamed"))
        repository.update("e1", input)
        assertEquals("Renamed", db.cachedOccasionEventDao().getAll().first().title)
    }

    @Test
    fun `delete removes the cached row`() = runTest {
        db.cachedOccasionEventDao().upsert(
            com.mycorrhizal.crm.data.local.CachedOccasionEvent(id = "e1", title = "x")
        )
        coEvery { apiClient.deleteOccasionEvent("e1") } returns Result.success(Unit)

        repository.delete("e1")

        assertEquals(0, db.cachedOccasionEventDao().getAll().size)
    }

    @Test
    fun `failed delete keeps the cached row`() = runTest {
        db.cachedOccasionEventDao().upsert(
            com.mycorrhizal.crm.data.local.CachedOccasionEvent(id = "e1", title = "x")
        )
        coEvery {
            apiClient.deleteOccasionEvent(
                "e1"
            )
        } returns Result.failure(RuntimeException("boom"))

        repository.delete("e1")

        assertEquals(1, db.cachedOccasionEventDao().getAll().size)
    }

    @Test
    fun `attendee operations pass straight through`() = runTest {
        val attendee = OccasionEventAttendee(id = "a1", eventId = "e1", entityId = "uid-1")
        coEvery {
            apiClient.addOccasionEventAttendee(
                "e1",
                OccasionEventAttendeeInput("uid-1")
            )
        } returns Result.success(attendee)
        coEvery {
            apiClient.updateOccasionEventAttendee(
                "e1",
                "uid-1",
                "accepted"
            )
        } returns Result.success(attendee)
        coEvery {
            apiClient.removeOccasionEventAttendee(
                "e1",
                "uid-1"
            )
        } returns Result.success(Unit)

        assertEquals(
            attendee,
            repository.addAttendee("e1", OccasionEventAttendeeInput("uid-1")).getOrNull()
        )
        assertEquals(attendee, repository.updateAttendee("e1", "uid-1", "accepted").getOrNull())
        assertTrue(repository.removeAttendee("e1", "uid-1").isSuccess)
        coVerify { apiClient.removeOccasionEventAttendee("e1", "uid-1") }
    }

    @Test
    fun `suggestInvitees unwraps the suggestions`() = runTest {
        val suggestions = listOf(
            InviteeSuggestion(contactId = 1, contactName = "Alice", entityId = "uid-1")
        )
        coEvery { apiClient.suggestInvitees(listOf("c1"), "e1") } returns Result.success(
            InviteeSuggestionsResponse(suggestions = suggestions)
        )

        assertEquals(suggestions, repository.suggestInvitees(listOf("c1"), "e1").getOrNull())
    }

    // --- ADR 0048 offline reads ------------------------------------------------

    private fun view(name: String = "Alice", rsvp: String = "pending") = OccasionEventAttendeeView(
        id = "a1",
        eventId = "e1",
        entityId = "uid-1",
        contactId = 3,
        contactName = name,
        rsvp = rsvp
    )

    private fun eventWith(
        id: String = "e1",
        title: String = "BBQ",
        attendees: List<OccasionEventAttendeeView> = emptyList()
    ) = event(id = id, title = title).copy(attendees = attendees)

    @Test
    fun `list caches events and attendees together`() = runTest {
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(eventWith(attendees = listOf(view()))))
        )

        repository.list()

        val cached = db.cachedOccasionEventDao().getAll().single()
        assertEquals("BBQ", cached.title)
        val attendees = db.cachedOccasionEventDao().getAttendeesForEvent("e1")
        assertEquals(1, attendees.size)
        assertEquals("Alice", attendees[0].contactName)
        assertEquals(3, attendees[0].contactId)
        assertEquals("pending", attendees[0].rsvp)
        val sync = db.cachedOccasionEventDao().getSyncState(CacheSurfaces.OCCASION_EVENTS)!!
        assertEquals("success", sync.lastResult)
        assertEquals(syncedAt, sync.lastSyncedAt)
        assertEquals(true, sync.attendeesSupported)
        assertEquals(1, sync.rowCount)
    }

    @Test
    fun `attendee RSVP update is reflected on refresh`() = runTest {
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.success(
            OccasionEventsResponse(
                occasionEvents = listOf(eventWith(attendees = listOf(view(rsvp = "pending"))))
            )
        )
        repository.list()
        assertEquals(
            "pending",
            db.cachedOccasionEventDao().getAttendeesForEvent("e1").single().rsvp
        )

        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.success(
            OccasionEventsResponse(
                occasionEvents = listOf(eventWith(attendees = listOf(view(rsvp = "accepted"))))
            )
        )
        repository.list()
        assertEquals(
            "accepted",
            db.cachedOccasionEventDao().getAttendeesForEvent("e1").single().rsvp
        )
    }

    @Test
    fun `deleted event removes its cached attendees`() = runTest {
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(eventWith(attendees = listOf(view()))))
        )
        repository.list()
        assertEquals(1, db.cachedOccasionEventDao().getAllAttendees().size)

        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.success(
            OccasionEventsResponse(occasionEvents = emptyList())
        )
        repository.list()

        assertTrue(db.cachedOccasionEventDao().getAll().isEmpty())
        assertTrue(db.cachedOccasionEventDao().getAllAttendees().isEmpty())
    }

    @Test
    fun `older server without include support caches events without attendees`() = runTest {
        withServerVersion("1.9.0")
        coEvery { apiClient.listOccasionEvents(includeAttendees = false) } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(eventWith()))
        )
        coEvery { apiClient.getOccasionEvent("e1") } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )

        repository.list()

        assertEquals(1, db.cachedOccasionEventDao().getAll().size)
        assertTrue(db.cachedOccasionEventDao().getAllAttendees().isEmpty())
        val sync = db.cachedOccasionEventDao().getSyncState(CacheSurfaces.OCCASION_EVENTS)!!
        assertEquals(false, sync.attendeesSupported)

        val detail = repository.get("e1").getOrThrow()
        assertTrue(detail.servedFromCache)
        assertTrue(detail.attendeesUnavailableOffline)
        assertTrue(detail.attendees.isEmpty())
    }

    @Test
    fun `offline detail serves cached attendees and last synced time`() = runTest {
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(eventWith(attendees = listOf(view()))))
        )
        repository.list()

        coEvery { apiClient.getOccasionEvent("e1") } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )
        val detail = repository.get("e1").getOrThrow()

        assertTrue(detail.servedFromCache)
        assertFalse(detail.attendeesUnavailableOffline)
        assertEquals(syncedAt, detail.lastSyncedAt)
        assertEquals("BBQ", detail.occasionEvent?.title)
        assertEquals(1, detail.attendees.size)
        assertEquals("Alice", detail.attendees.single().contactName)
    }

    @Test
    fun `detail success caches the event and attendee roster`() = runTest {
        val detail = OccasionEventDetail(
            occasionEvent = eventWith(),
            attendees = listOf(view(rsvp = "accepted"))
        )
        coEvery { apiClient.getOccasionEvent("e1") } returns Result.success(detail)

        val result = repository.get("e1")

        assertEquals(detail, result.getOrNull())
        assertEquals(1, db.cachedOccasionEventDao().getAll().size)
        val cached = db.cachedOccasionEventDao().getAttendeesForEvent("e1").single()
        assertEquals("accepted", cached.rsvp)
        assertEquals("Alice", cached.contactName)
    }

    @Test
    fun `detail 404 never falls back to the cached event`() = runTest {
        db.cachedOccasionEventDao().upsert(CachedOccasionEvent(id = "e1", title = "Saved"))
        coEvery { apiClient.getOccasionEvent("e1") } returns Result.failure(
            ApiError.Client(404, "gone")
        )

        val result = repository.get("e1")

        assertTrue(result.isFailure)
    }

    @Test
    fun `empty cache plus connectivity failure is the normal error`() = runTest {
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )

        assertTrue(repository.list().isFailure)
    }

    @Test
    fun `retry success replaces cache and clears cached flag`() = runTest {
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(eventWith(title = "Old")))
        )
        repository.list()
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )
        assertTrue(repository.list().getOrThrow().single().servedFromCache)

        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(eventWith(title = "Fresh")))
        )
        val fresh = repository.list().getOrThrow().single()

        assertFalse(fresh.servedFromCache)
        assertEquals("Fresh", db.cachedOccasionEventDao().getAll().single().title)
    }

    @Test
    fun `two-arg constructor fails open and requests attendees`() = runTest {
        val plain = OccasionEventRepositoryImpl(apiClient, db.cachedOccasionEventDao())
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(eventWith()))
        )

        assertTrue(plain.list().isSuccess)
    }

    @Test
    fun `detail success on an older server caches the event without attendees`() = runTest {
        withServerVersion("1.9.0")
        coEvery { apiClient.getOccasionEvent("e1") } returns Result.success(
            OccasionEventDetail(occasionEvent = eventWith(), attendees = listOf(view()))
        )

        val result = repository.get("e1")

        assertTrue(result.isSuccess)
        assertEquals(1, db.cachedOccasionEventDao().getAll().size)
        assertTrue(db.cachedOccasionEventDao().getAllAttendees().isEmpty())
        assertEquals(
            false,
            db.cachedOccasionEventDao().getSyncState(CacheSurfaces.OCCASION_EVENTS)
                ?.attendeesSupported
        )
    }

    @Test
    fun `offline detail with no sync state does not claim attendees are available`() = runTest {
        db.cachedOccasionEventDao().upsert(CachedOccasionEvent(id = "e1", title = "Migrated"))
        coEvery { apiClient.getOccasionEvent("e1") } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )

        val detail = repository.get("e1").getOrThrow()

        assertTrue(detail.servedFromCache)
        assertTrue(detail.attendeesUnavailableOffline)
    }

    @Test
    fun `attendee with blank id gets a stable fallback cache key`() = runTest {
        coEvery { apiClient.listOccasionEvents(includeAttendees = true) } returns Result.success(
            OccasionEventsResponse(
                occasionEvents = listOf(
                    eventWith(attendees = listOf(view().copy(id = "", contactId = 0)))
                )
            )
        )

        repository.list()

        val cached = db.cachedOccasionEventDao().getAttendeesForEvent("e1").single()
        assertEquals("e1:uid-1", cached.id)
        assertNull(cached.contactId)
    }
}
