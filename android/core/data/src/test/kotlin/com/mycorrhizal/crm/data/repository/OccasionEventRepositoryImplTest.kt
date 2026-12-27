package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.compat.DefaultServerCapabilitiesStore
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheScopes
import com.mycorrhizal.crm.data.local.CacheSessionGuard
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
            fixedClock,
            CacheSessionGuard()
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
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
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
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.failure(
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
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.failure(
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
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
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
        val sync = db.cachedOccasionEventDao().getSyncState(
            CacheSurfaces.OCCASION_EVENTS,
            CacheScopes.ALL
        )!!
        assertEquals("success", sync.lastResult)
        assertEquals(syncedAt, sync.lastSyncedAt)
        assertEquals(syncedAt, db.cachedOccasionEventDao().getById("e1")?.rosterSyncedAt)
        assertEquals(1, sync.rowCount)
    }

    @Test
    fun `attendee RSVP update is reflected on refresh`() = runTest {
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            OccasionEventsResponse(
                occasionEvents = listOf(eventWith(attendees = listOf(view(rsvp = "pending"))))
            )
        )
        repository.list()
        assertEquals(
            "pending",
            db.cachedOccasionEventDao().getAttendeesForEvent("e1").single().rsvp
        )

        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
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
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(eventWith(attendees = listOf(view()))))
        )
        repository.list()
        assertEquals(1, db.cachedOccasionEventDao().getAllAttendees().size)

        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            OccasionEventsResponse(occasionEvents = emptyList())
        )
        repository.list()

        assertTrue(db.cachedOccasionEventDao().getAll().isEmpty())
        assertTrue(db.cachedOccasionEventDao().getAllAttendees().isEmpty())
    }

    @Test
    fun `older server without include support caches events without attendees`() = runTest {
        withServerVersion("1.9.0")
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = false,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(event()))
        )
        coEvery { apiClient.getOccasionEvent("e1") } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )

        repository.list()

        assertEquals(1, db.cachedOccasionEventDao().getAll().size)
        assertTrue(db.cachedOccasionEventDao().getAllAttendees().isEmpty())
        assertNull(db.cachedOccasionEventDao().getById("e1")?.rosterSyncedAt)

        val detail = repository.get("e1").getOrThrow()
        assertTrue(detail.servedFromCache)
        assertTrue(detail.attendeesUnavailableOffline)
        assertTrue(detail.attendees.isEmpty())
    }

    @Test
    fun `offline detail serves cached attendees and last synced time`() = runTest {
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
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
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )

        assertTrue(repository.list().isFailure)
    }

    @Test
    fun `retry success replaces cache and clears cached flag`() = runTest {
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(eventWith(title = "Old")))
        )
        repository.list()
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )
        assertTrue(repository.list().getOrThrow().single().servedFromCache)

        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(eventWith(title = "Fresh")))
        )
        val fresh = repository.list().getOrThrow().single()

        assertFalse(fresh.servedFromCache)
        assertEquals("Fresh", db.cachedOccasionEventDao().getAll().single().title)
    }

    @Test
    fun `two-arg constructor fails open and requests attendees`() = runTest {
        val plain = OccasionEventRepositoryImpl(apiClient, db.cachedOccasionEventDao())
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            OccasionEventsResponse(occasionEvents = listOf(eventWith()))
        )

        assertTrue(plain.list().isSuccess)
    }

    // #3361 review: event detail always includes attendees, so they are kept whatever the list
    // endpoint of that server supports.
    @Test
    fun `detail success on an older server caches the attendees it received`() = runTest {
        withServerVersion("1.9.0")
        coEvery { apiClient.getOccasionEvent("e1") } returns Result.success(
            OccasionEventDetail(occasionEvent = eventWith(), attendees = listOf(view()))
        )

        val result = repository.get("e1")

        assertTrue(result.isSuccess)
        assertEquals(1, db.cachedOccasionEventDao().getAll().size)
        assertEquals(1, db.cachedOccasionEventDao().getAllAttendees().size)
        assertEquals(syncedAt, db.cachedOccasionEventDao().getById("e1")?.rosterSyncedAt)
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
        coEvery {
            apiClient.listOccasionEvents(
                includeAttendees = true,
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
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

    // --- #3361 review: parent writes, paging, roster knowledge and attendee edits ---

    private val offline = ApiError.Network(java.io.IOException("offline"))
    private val input = OccasionEventInput(title = "New", startsAt = "2026-07-04T15:00:00Z")

    private fun eventPage(cursor: String?, next: String?, vararg events: OccasionEvent) {
        coEvery {
            apiClient.listOccasionEvents(includeAttendees = any(), cursor = cursor, limit = any())
        } returns Result.success(
            OccasionEventsResponse(occasionEvents = events.toList(), nextCursor = next)
        )
    }

    private fun eventPageFails(cursor: String? = null) {
        coEvery {
            apiClient.listOccasionEvents(includeAttendees = any(), cursor = cursor, limit = any())
        } returns Result.failure(offline)
    }

    private suspend fun offlineDetail(): OccasionEventDetail {
        coEvery { apiClient.getOccasionEvent("e1") } returns Result.failure(offline)
        return repository.get("e1").getOrThrow()
    }

    private suspend fun visitDetail(vararg attendees: OccasionEventAttendeeView) {
        coEvery { apiClient.getOccasionEvent("e1") } returns Result.success(
            OccasionEventDetail(occasionEvent = event(), attendees = attendees.toList())
        )
        repository.get("e1")
    }

    private suspend fun cachedEventIds() =
        db.cachedOccasionEventDao().getAll().map { it.id }.sorted()

    @Test
    fun `editing an event keeps its saved attendees`() = runTest {
        visitDetail(view())
        coEvery { apiClient.updateOccasionEvent("e1", input) } returns
            Result.success(event("e1", "New"))

        repository.update("e1", input)
        val detail = offlineDetail()

        assertEquals("New", detail.occasionEvent?.title)
        assertEquals(listOf("Alice"), detail.attendees.map { it.contactName })
        assertFalse(detail.attendeesUnavailableOffline)
    }

    @Test
    fun `every event page is fetched and cached`() = runTest {
        eventPage(null, "p2", eventWith("e1"))
        eventPage("p2", null, eventWith("e2"))

        val result = repository.list().getOrThrow()

        assertEquals(listOf("e1", "e2"), result.map { it.id })
        assertEquals(listOf("e1", "e2"), cachedEventIds())
    }

    @Test
    fun `a failed later event page removes nothing`() = runTest {
        eventPage(null, null, eventWith("old", attendees = listOf(view())))
        repository.list()
        eventPage(null, "p2", eventWith("e1"))
        eventPageFails("p2")

        val result = repository.list().getOrThrow()

        assertTrue(result.all { it.servedFromCache })
        assertEquals(listOf("e1", "old"), cachedEventIds())
        assertEquals(1, db.cachedOccasionEventDao().getAllAttendees().size)
    }

    @Test
    fun `a repeating event cursor removes nothing`() = runTest {
        eventPage(null, null, eventWith("old"))
        repository.list()
        eventPage(null, "p2", eventWith("e1"))
        eventPage("p2", "p2", eventWith("e2"))

        repository.list()

        assertEquals(listOf("e1", "e2", "old"), cachedEventIds())
    }

    @Test
    fun `opening one event does not refresh the list time`() = runTest {
        visitDetail(view())
        eventPageFails()

        assertNull(repository.list().getOrThrow().single().lastSyncedAt)
    }

    @Test
    fun `an older server's attendees from a visit are shown offline and survive a list load`() =
        runTest {
            withServerVersion("1.9.0")
            visitDetail(view())
            eventPage(null, null, event())
            repository.list()

            val detail = offlineDetail()

            assertFalse(detail.attendeesUnavailableOffline)
            assertEquals(listOf("Alice"), detail.attendees.map { it.contactName })
        }

    @Test
    fun `a server that ignores include does not record an empty roster`() = runTest {
        withServerVersion(null)
        val moshiEvent = com.mycorrhizal.crm.network.NetworkFactory.moshi()
            .adapter(OccasionEvent::class.java)
            .fromJson("""{"id":"e1","title":"BBQ","starts_at":"2026-07-04T15:00:00Z"}""")!!
        eventPage(null, null, moshiEvent)
        repository.list()

        assertTrue(offlineDetail().attendeesUnavailableOffline)
    }

    @Test
    fun `an empty roster the server sent is shown as empty`() = runTest {
        eventPage(null, null, eventWith())
        repository.list()

        val detail = offlineDetail()

        assertFalse(detail.attendeesUnavailableOffline)
        assertTrue(detail.attendees.isEmpty())
    }

    @Test
    fun `an RSVP change is mirrored`() = runTest {
        visitDetail(view(rsvp = "pending"))
        coEvery { apiClient.updateOccasionEventAttendee("e1", "uid-1", "accepted") } returns
            Result.success(OccasionEventAttendee(id = "a1", eventId = "e1", entityId = "uid-1"))

        repository.updateAttendee("e1", "uid-1", "accepted")

        assertEquals("accepted", offlineDetail().attendees.single().rsvp)
    }

    @Test
    fun `a removal is mirrored`() = runTest {
        visitDetail(view())
        coEvery { apiClient.removeOccasionEventAttendee("e1", "uid-1") } returns
            Result.success(Unit)

        repository.removeAttendee("e1", "uid-1")

        val detail = offlineDetail()
        assertTrue(detail.attendees.isEmpty())
        assertFalse(detail.attendeesUnavailableOffline)
    }

    @Test
    fun `an added attendee marks the roster unknown until it is loaded again`() = runTest {
        visitDetail(view())
        val add = OccasionEventAttendeeInput("uid-2")
        coEvery { apiClient.addOccasionEventAttendee("e1", add) } returns
            Result.success(OccasionEventAttendee(id = "a2", eventId = "e1", entityId = "uid-2"))

        repository.addAttendee("e1", add)

        assertTrue(offlineDetail().attendeesUnavailableOffline)
    }

    @Test
    fun `offline events keep the server order of last update then id descending`() = runTest {
        eventPage(
            null,
            null,
            event(
                "b"
            ).copy(updatedAt = "2026-05-01T10:00:00.5Z", startsAt = "2026-01-03T00:00:00Z"),
            event("d").copy(updatedAt = "2026-05-01T10:00:00Z", startsAt = "2026-01-04T00:00:00Z"),
            event("c").copy(updatedAt = "2026-05-01T10:00:00Z", startsAt = "2026-01-01T00:00:00Z"),
            event("a").copy(updatedAt = "2026-04-01T10:00:00Z", startsAt = "2026-01-02T00:00:00Z")
        )
        repository.list()
        eventPageFails()

        assertEquals(listOf("b", "d", "c", "a"), repository.list().getOrThrow().map { it.id })
    }
}
