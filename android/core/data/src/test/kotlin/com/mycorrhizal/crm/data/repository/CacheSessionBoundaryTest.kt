package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedActivity
import com.mycorrhizal.crm.data.local.CachedCadencePolicy
import com.mycorrhizal.crm.data.local.CachedCircle
import com.mycorrhizal.crm.data.local.CachedCircleMember
import com.mycorrhizal.crm.data.local.CachedContactTag
import com.mycorrhizal.crm.data.local.CachedConversationAgenda
import com.mycorrhizal.crm.data.local.CachedGift
import com.mycorrhizal.crm.data.local.CachedHousehold
import com.mycorrhizal.crm.data.local.CachedHouseholdMember
import com.mycorrhizal.crm.data.local.CachedLifeEvent
import com.mycorrhizal.crm.data.local.CachedLinkFieldType
import com.mycorrhizal.crm.data.local.CachedNote
import com.mycorrhizal.crm.data.local.CachedOccasionEvent
import com.mycorrhizal.crm.data.local.CachedOccasionEventAttendee
import com.mycorrhizal.crm.data.local.CachedPreference
import com.mycorrhizal.crm.data.local.CachedRelationshipEdge
import com.mycorrhizal.crm.data.local.CachedReminder
import com.mycorrhizal.crm.data.local.CachedTag
import com.mycorrhizal.crm.domain.repository.NotesScope
import com.mycorrhizal.crm.model.network.AcceptHouseholdSuggestionInput
import com.mycorrhizal.crm.model.network.ActivitiesPage
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.AddContactToActivitiesResponse
import com.mycorrhizal.crm.model.network.AddToActivityResult
import com.mycorrhizal.crm.model.network.CadencePoliciesResponse
import com.mycorrhizal.crm.model.network.CadencePolicy
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.CircleDetailResponse
import com.mycorrhizal.crm.model.network.CircleMember
import com.mycorrhizal.crm.model.network.CirclesPage
import com.mycorrhizal.crm.model.network.ContactActivitiesResponse
import com.mycorrhizal.crm.model.network.ContactNotesResponse
import com.mycorrhizal.crm.model.network.ContactRemindersResponse
import com.mycorrhizal.crm.model.network.ContactTag
import com.mycorrhizal.crm.model.network.ConversationAgenda
import com.mycorrhizal.crm.model.network.ConversationAgendaPage
import com.mycorrhizal.crm.model.network.Gift
import com.mycorrhizal.crm.model.network.GiftsPage
import com.mycorrhizal.crm.model.network.Household
import com.mycorrhizal.crm.model.network.HouseholdDetailResponse
import com.mycorrhizal.crm.model.network.HouseholdMember
import com.mycorrhizal.crm.model.network.HouseholdsPage
import com.mycorrhizal.crm.model.network.LifeEvent
import com.mycorrhizal.crm.model.network.LifeEventsPage
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.LinkFieldTypesResponse
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NotesPage
import com.mycorrhizal.crm.model.network.OccasionEvent
import com.mycorrhizal.crm.model.network.OccasionEventAttendee
import com.mycorrhizal.crm.model.network.OccasionEventAttendeeView
import com.mycorrhizal.crm.model.network.OccasionEventDetail
import com.mycorrhizal.crm.model.network.OccasionEventsResponse
import com.mycorrhizal.crm.model.network.Preference
import com.mycorrhizal.crm.model.network.PreferencesPage
import com.mycorrhizal.crm.model.network.RelationshipEdge
import com.mycorrhizal.crm.model.network.RelationshipEdgesPage
import com.mycorrhizal.crm.model.network.Reminder
import com.mycorrhizal.crm.model.network.ReminderCompleteResponse
import com.mycorrhizal.crm.model.network.Tag
import com.mycorrhizal.crm.model.network.TagDetailResponse
import com.mycorrhizal.crm.model.network.TagsPage
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import java.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #4174: a response (or a connectivity failure) that arrives after the session changed
 * must not touch, or be answered from, the new profile's Room mirror. Every case starts a call
 * for profile A, wipes the mirror while the request is in flight, seeds profile B's rows under
 * the same keys, and then lets A's answer arrive.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("LargeClass")
class CacheSessionBoundaryTest {

    private lateinit var db: AppDatabase
    private val api: ApiClient = mockk()
    private val guard = CacheSessionGuard()

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    }

    @After
    fun teardown() {
        db.close()
    }

    private val fixedClock: Clock = Clock.fixed(
        java.time.Instant.parse("2026-12-20T12:00:00Z"),
        java.time.ZoneOffset.UTC
    )

    private val notes by lazy {
        NoteRepositoryImpl(api, db.cachedNoteDao(), fixedClock, guard)
    }
    private val events by lazy {
        OccasionEventRepositoryImpl(
            api,
            db.cachedOccasionEventDao(),
            com.mycorrhizal.crm.data.compat.DefaultServerCapabilitiesStore(),
            fixedClock,
            guard
        )
    }
    private val gifts by lazy {
        GiftRepositoryImpl(api, db.cachedGiftDao(), fixedClock, guard)
    }
    private val lifeEvents by lazy { LifeEventRepositoryImpl(api, db.cachedLifeEventDao(), guard) }
    private val preferences by lazy {
        PreferenceRepositoryImpl(api, db.cachedPreferenceDao(), guard)
    }
    private val agenda by lazy {
        ConversationAgendaRepositoryImpl(api, db.cachedConversationAgendaDao(), guard)
    }
    private val activities by lazy { ActivityRepositoryImpl(api, db.cachedActivityDao(), guard) }
    private val circles by lazy {
        CircleRepositoryImpl(api, db.cachedCircleDao(), db.cachedCircleMemberDao(), guard)
    }
    private val households by lazy {
        HouseholdRepositoryImpl(api, db.cachedHouseholdDao(), db.cachedHouseholdMemberDao(), guard)
    }
    private val tags by lazy {
        TagRepositoryImpl(api, db.cachedTagDao(), db.cachedContactTagDao(), guard)
    }
    private val reminders by lazy { ReminderRepositoryImpl(api, db.cachedReminderDao(), guard) }
    private val cadences by lazy {
        CadencePolicyRepositoryImpl(api, db.cachedCadencePolicyDao(), guard)
    }
    private val linkTypes by lazy {
        LinkFieldTypeRepositoryImpl(api, db.cachedLinkFieldTypeDao(), guard)
    }
    private val edges by lazy {
        RelationshipEdgeRepositoryImpl(api, db.cachedRelationshipEdgeDao(), guard)
    }

    /** The session ends and another profile fills the mirror, while a request is in flight. */
    private suspend fun switchSession(seedProfileB: suspend () -> Unit) {
        withContext(Dispatchers.IO) { guard.wipe { db.clearAllTables() } }
        seedProfileB()
    }

    private suspend fun syncStates() = db.cacheSyncStateDao().getAll()

    private val offline = ApiError.Network(java.io.IOException("offline"))

    // Notes

    private suspend fun seedNote() {
        db.cachedNoteDao().upsert(CachedNote(id = 1, content = "B", contactId = 5))
    }

    private suspend fun assertOnlyProfileBNote() {
        assertEquals(listOf("B"), db.cachedNoteDao().getAll().map { it.content })
        assertTrue(syncStates().isEmpty())
    }

    @Test
    fun `late note list responses do not change the mirror`() = runTest {
        coEvery { api.listContactNotes(any(), any(), any(), any(), any(), any(), any()) } coAnswers
            {
                switchSession { seedNote() }
                Result.success(ContactNotesResponse(notes = listOf(Note(id = 2, content = "A"))))
            }
        coEvery { api.listNotes(any(), any(), any(), any(), any()) } coAnswers {
            switchSession { seedNote() }
            Result.success(NotesPage(notesRaw = listOf(Note(id = 2, content = "A"))))
        }

        assertEquals(1, notes.listForContact(5).getOrThrow().notes.size)
        assertOnlyProfileBNote()
        assertEquals(1, notes.listNotes(NotesScope.ALL, null, null).getOrThrow().notes.size)
        assertOnlyProfileBNote()
        assertTrue(notes.listNotes(NotesScope.UNFILED, null, null).isSuccess)
        assertOnlyProfileBNote()
    }

    @Test
    fun `late note record responses do not change the mirror`() = runTest {
        val late: suspend () -> Result<Note> = {
            switchSession { seedNote() }
            Result.success(Note(id = 1, content = "A"))
        }
        coEvery { api.getNote(any()) } coAnswers { late() }
        coEvery { api.createNote(any(), any()) } coAnswers { late() }
        coEvery { api.createUnassignedNote(any()) } coAnswers { late() }
        coEvery { api.updateNote(any(), any(), any()) } coAnswers { late() }
        coEvery { api.deleteNote(any(), any()) } coAnswers {
            switchSession { seedNote() }
            Result.success(Unit)
        }

        assertEquals("A", notes.get(1).getOrThrow().content)
        assertOnlyProfileBNote()
        assertTrue(notes.create(5, mockk()).isSuccess)
        assertOnlyProfileBNote()
        assertTrue(notes.createUnassigned(mockk()).isSuccess)
        assertOnlyProfileBNote()
        assertTrue(notes.update(1, mockk(), null).isSuccess)
        assertOnlyProfileBNote()
        assertTrue(notes.delete(1, null).isSuccess)
        assertOnlyProfileBNote()
    }

    @Test
    fun `note offline fallbacks never serve the new profile's rows`() = runTest {
        coEvery { api.listContactNotes(any(), any(), any(), any(), any(), any(), any()) } coAnswers
            {
                switchSession { seedNote() }
                Result.failure(offline)
            }
        coEvery { api.listNotes(any(), any(), any(), any(), any()) } coAnswers {
            switchSession { seedNote() }
            Result.failure(offline)
        }
        coEvery { api.getNote(any()) } coAnswers {
            switchSession { seedNote() }
            Result.failure(offline)
        }

        assertEquals(offline, notes.listForContact(5).exceptionOrNull())
        assertOnlyProfileBNote()
        assertEquals(offline, notes.listNotes(NotesScope.ALL, null, null).exceptionOrNull())
        assertOnlyProfileBNote()
        assertEquals(offline, notes.get(1).exceptionOrNull())
        assertOnlyProfileBNote()
    }

    @Test
    fun `a later page of a pass from before the switch does not prune the new mirror`() = runTest {
        coEvery { api.listNotes(null, any(), any(), any(), any()) } returns Result.success(
            NotesPage(notesRaw = listOf(Note(id = 2, content = "A")), nextCursor = "next")
        )
        coEvery { api.listNotes("next", any(), any(), any(), any()) } returns Result.success(
            NotesPage(notesRaw = listOf(Note(id = 3, content = "A2")))
        )
        notes.listNotes(NotesScope.ALL, null, null)
        switchSession { seedNote() }

        notes.listNotes(NotesScope.ALL, "next", null)

        assertTrue(db.cachedNoteDao().getAll().any { it.id == 1 })
        assertTrue(syncStates().isEmpty())
    }

    // Occasion events

    private suspend fun seedEvent() {
        db.cachedOccasionEventDao().replaceEventWithAttendees(
            CachedOccasionEvent(id = "e1", title = "B"),
            listOf(
                CachedOccasionEventAttendee(
                    id = "a1",
                    eventId = "e1",
                    entityId = "u1",
                    rsvp = "pending"
                )
            ),
            "2026-12-01T00:00:00Z"
        )
    }

    private suspend fun assertOnlyProfileBEvent() {
        val saved = db.cachedOccasionEventDao().getAll()
        assertEquals(listOf("B"), saved.map { it.title })
        assertEquals("2026-12-01T00:00:00Z", saved.single().rosterSyncedAt)
        assertEquals(
            listOf("pending"),
            db.cachedOccasionEventDao().getAttendeesForEvent("e1").map { it.rsvp }
        )
        assertTrue(syncStates().isEmpty())
    }

    @Test
    fun `late occasion event responses do not change the mirror`() = runTest {
        val old = OccasionEvent(id = "e1", title = "A")
        val lateEvent: suspend () -> Result<OccasionEvent> = {
            switchSession { seedEvent() }
            Result.success(old)
        }
        val lateUnit: suspend () -> Result<Unit> = {
            switchSession { seedEvent() }
            Result.success(Unit)
        }
        coEvery { api.listOccasionEvents(any(), any(), any()) } coAnswers {
            switchSession { seedEvent() }
            Result.success(
                OccasionEventsResponse(
                    occasionEvents = listOf(OccasionEvent(id = "e2", title = "A"))
                )
            )
        }
        coEvery { api.getOccasionEvent(any()) } coAnswers {
            switchSession { seedEvent() }
            Result.success(
                OccasionEventDetail(
                    occasionEvent = old,
                    attendees = listOf(OccasionEventAttendeeView(id = "a2", entityId = "u2"))
                )
            )
        }
        coEvery { api.createOccasionEvent(any()) } coAnswers { lateEvent() }
        coEvery { api.updateOccasionEvent(any(), any()) } coAnswers { lateEvent() }
        coEvery { api.deleteOccasionEvent(any()) } coAnswers { lateUnit() }
        coEvery { api.addOccasionEventAttendee(any(), any()) } coAnswers {
            switchSession { seedEvent() }
            Result.success(OccasionEventAttendee(id = "a2"))
        }
        coEvery { api.updateOccasionEventAttendee(any(), any(), any()) } coAnswers {
            switchSession { seedEvent() }
            Result.success(OccasionEventAttendee(id = "a1"))
        }
        coEvery { api.removeOccasionEventAttendee(any(), any()) } coAnswers { lateUnit() }

        assertEquals(1, events.list().getOrThrow().size)
        assertOnlyProfileBEvent()
        assertTrue(events.get("e1").isSuccess)
        assertOnlyProfileBEvent()
        assertTrue(events.create(mockk()).isSuccess)
        assertOnlyProfileBEvent()
        assertTrue(events.update("e1", mockk()).isSuccess)
        assertOnlyProfileBEvent()
        assertTrue(events.delete("e1").isSuccess)
        assertOnlyProfileBEvent()
        assertTrue(events.addAttendee("e1", mockk()).isSuccess)
        assertOnlyProfileBEvent()
        assertTrue(events.updateAttendee("e1", "u1", "yes").isSuccess)
        assertOnlyProfileBEvent()
        assertTrue(events.removeAttendee("e1", "u1").isSuccess)
        assertOnlyProfileBEvent()
    }

    @Test
    fun `occasion event offline fallbacks never serve the new profile's rows`() = runTest {
        coEvery { api.listOccasionEvents(any(), any(), any()) } coAnswers {
            switchSession { seedEvent() }
            Result.failure(offline)
        }
        coEvery { api.getOccasionEvent(any()) } coAnswers {
            switchSession { seedEvent() }
            Result.failure(offline)
        }

        assertEquals(offline, events.list().exceptionOrNull())
        assertOnlyProfileBEvent()
        assertEquals(offline, events.get("e1").exceptionOrNull())
        assertOnlyProfileBEvent()
    }

    // Gifts

    private suspend fun seedGift() {
        db.cachedGiftDao().upsert(
            CachedGift(id = "g1", entityId = "u1", status = "idea", description = "B")
        )
    }

    private suspend fun assertOnlyProfileBGift() {
        assertEquals(listOf("B"), db.cachedGiftDao().getForContact("u1").map { it.description })
        assertTrue(syncStates().isEmpty())
    }

    @Test
    fun `late gift responses do not change the mirror`() = runTest {
        val late: suspend () -> Result<Gift> = {
            switchSession { seedGift() }
            Result.success(Gift(id = "g1", entityId = "u1", description = "A"))
        }
        coEvery { api.listGifts(any(), any(), any()) } coAnswers {
            switchSession { seedGift() }
            Result.success(
                GiftsPage(gifts = listOf(Gift(id = "g2", entityId = "u1", description = "A")))
            )
        }
        coEvery { api.createGift(any()) } coAnswers { late() }
        coEvery { api.updateGift(any(), any()) } coAnswers { late() }
        coEvery { api.deleteGift(any()) } coAnswers {
            switchSession { seedGift() }
            Result.success(Unit)
        }

        assertEquals(1, gifts.listForContact("u1").getOrThrow().size)
        assertOnlyProfileBGift()
        assertTrue(gifts.create(mockk(relaxed = true)).isSuccess)
        assertOnlyProfileBGift()
        assertTrue(gifts.update("g1", mockk(relaxed = true)).isSuccess)
        assertOnlyProfileBGift()
        assertTrue(gifts.delete("g1").isSuccess)
        assertOnlyProfileBGift()
    }

    @Test
    fun `a partial gift crawl and its fallback stay out of the new profile`() = runTest {
        coEvery { api.listGifts(any(), null, any()) } returns Result.success(
            GiftsPage(
                gifts = listOf(Gift(id = "g2", entityId = "u1", description = "A")),
                nextCursor = "next"
            )
        )
        coEvery { api.listGifts(any(), "next", any()) } coAnswers {
            switchSession { seedGift() }
            Result.failure(offline)
        }

        assertEquals(offline, gifts.listForContact("u1").exceptionOrNull())
        assertOnlyProfileBGift()
    }

    // Life events, preferences, conversation agenda

    private suspend fun seedLifeEvent() {
        db.cachedLifeEventDao().upsert(
            CachedLifeEvent(id = "l1", entityId = "u1", description = "B")
        )
    }

    @Test
    fun `late life event responses do not change the mirror`() = runTest {
        val old = LifeEvent(id = "l1", entityId = "u1", description = "A")
        val late: suspend () -> Result<LifeEvent> = {
            switchSession { seedLifeEvent() }
            Result.success(old)
        }
        coEvery { api.listLifeEvents(any(), any(), any()) } coAnswers {
            switchSession { seedLifeEvent() }
            Result.success(LifeEventsPage(lifeEvents = listOf(old.copy(id = "l2"))))
        }
        coEvery { api.createLifeEvent(any()) } coAnswers { late() }
        coEvery { api.updateLifeEvent(any(), any(), any()) } coAnswers { late() }
        coEvery { api.deleteLifeEvent(any(), any()) } coAnswers {
            switchSession { seedLifeEvent() }
            Result.success(Unit)
        }
        suspend fun check() = assertEquals(
            listOf("B"),
            db.cachedLifeEventDao().getForContact("u1").map { it.description }
        )

        assertTrue(lifeEvents.listForContact("u1").isSuccess)
        check()
        assertTrue(lifeEvents.create(mockk(relaxed = true)).isSuccess)
        check()
        assertTrue(lifeEvents.update("l1", mockk(relaxed = true), null).isSuccess)
        check()
        assertTrue(lifeEvents.delete("l1", null).isSuccess)
        check()
    }

    private suspend fun seedPreference() {
        db.cachedPreferenceDao().upsert(
            CachedPreference(id = "p1", entityId = "u1", category = "c", value = "B")
        )
    }

    @Test
    fun `late preference responses do not change the mirror`() = runTest {
        val old = Preference(id = "p1", entityId = "u1", category = "c", value = "A")
        val late: suspend () -> Result<Preference> = {
            switchSession { seedPreference() }
            Result.success(old)
        }
        coEvery { api.listPreferences(any(), any(), any()) } coAnswers {
            switchSession { seedPreference() }
            Result.success(PreferencesPage(preferences = listOf(old.copy(id = "p2"))))
        }
        coEvery { api.createPreference(any()) } coAnswers { late() }
        coEvery { api.updatePreference(any(), any()) } coAnswers { late() }
        coEvery { api.deletePreference(any()) } coAnswers {
            switchSession { seedPreference() }
            Result.success(Unit)
        }
        suspend fun check() = assertEquals(
            listOf("B"),
            db.cachedPreferenceDao().getForContact("u1").map { it.value }
        )

        assertTrue(preferences.listForContact("u1").isSuccess)
        check()
        assertTrue(preferences.create(mockk(relaxed = true)).isSuccess)
        check()
        assertTrue(preferences.update("p1", mockk(relaxed = true)).isSuccess)
        check()
        assertTrue(preferences.delete("p1").isSuccess)
        check()
    }

    private suspend fun seedAgenda() {
        db.cachedConversationAgendaDao().upsert(
            CachedConversationAgenda(id = "c1", entityId = "u1", content = "B")
        )
    }

    @Test
    fun `late conversation agenda responses do not change the mirror`() = runTest {
        val old = ConversationAgenda(id = "c1", entityId = "u1", content = "A")
        val late: suspend () -> Result<ConversationAgenda> = {
            switchSession { seedAgenda() }
            Result.success(old)
        }
        coEvery { api.listConversationAgenda(any(), any(), any()) } coAnswers {
            switchSession { seedAgenda() }
            Result.success(ConversationAgendaPage(conversationAgenda = listOf(old.copy(id = "c2"))))
        }
        coEvery { api.createConversationAgenda(any()) } coAnswers { late() }
        coEvery { api.updateConversationAgenda(any(), any()) } coAnswers { late() }
        coEvery { api.discussConversationAgenda(any(), any()) } coAnswers { late() }
        coEvery { api.deleteConversationAgenda(any()) } coAnswers {
            switchSession { seedAgenda() }
            Result.success(Unit)
        }
        suspend fun check() = assertEquals(
            listOf("B"),
            db.cachedConversationAgendaDao().getForContact("u1").map { it.content }
        )

        assertTrue(agenda.listForContact("u1").isSuccess)
        check()
        assertTrue(agenda.create(mockk(relaxed = true)).isSuccess)
        check()
        assertTrue(agenda.update("c1", mockk(relaxed = true)).isSuccess)
        check()
        assertTrue(agenda.discuss("c1", null).isSuccess)
        check()
        assertTrue(agenda.delete("c1").isSuccess)
        check()
    }

    // Activities

    private suspend fun seedActivity() {
        db.cachedActivityDao().upsert(CachedActivity(id = 1, title = "B"))
    }

    private suspend fun assertOnlyProfileBActivity() =
        assertEquals(listOf("B"), db.cachedActivityDao().getAll().map { it.title })

    @Test
    fun `late activity responses do not change the mirror`() = runTest {
        val old = Activity(id = 2, title = "A")
        val late: suspend () -> Result<Activity> = {
            switchSession { seedActivity() }
            Result.success(old)
        }
        coEvery {
            api.listContactActivities(any(), any(), any(), any(), any(), any())
        } coAnswers {
            switchSession { seedActivity() }
            Result.success(ContactActivitiesResponse(activities = listOf(old)))
        }
        coEvery { api.listActivities(any(), any(), any(), any(), any()) } coAnswers {
            switchSession { seedActivity() }
            Result.success(ActivitiesPage(activitiesRaw = listOf(old)))
        }
        coEvery { api.createActivity(any(), any()) } coAnswers { late() }
        coEvery { api.updateActivity(any(), any(), any()) } coAnswers { late() }
        coEvery { api.deleteActivity(any(), any()) } coAnswers {
            switchSession { seedActivity() }
            Result.success(Unit)
        }
        coEvery { api.addContactToActivities(any(), any()) } coAnswers {
            switchSession { seedActivity() }
            Result.success(
                AddContactToActivitiesResponse(
                    results = listOf(AddToActivityResult(activityId = 1, status = "added"))
                )
            )
        }
        val input: ActivityInput = mockk()

        assertTrue(activities.listForContact(5).isSuccess)
        assertOnlyProfileBActivity()
        assertTrue(activities.listAll().isSuccess)
        assertOnlyProfileBActivity()
        assertTrue(activities.create(input).isSuccess)
        assertOnlyProfileBActivity()
        assertTrue(activities.update(1, input, null).isSuccess)
        assertOnlyProfileBActivity()
        assertTrue(activities.delete(1, null).isSuccess)
        assertOnlyProfileBActivity()
        assertTrue(activities.addContactToActivities(5, listOf(1)).isSuccess)
        assertOnlyProfileBActivity()
    }

    // Circles

    private suspend fun seedCircle() {
        db.cachedCircleDao().upsert(CachedCircle(id = "c1", name = "B"))
        db.cachedCircleMemberDao()
            .upsertAll(listOf(CachedCircleMember(id = 1, circleId = "c1", memberVCardUid = "u1")))
    }

    private suspend fun assertOnlyProfileBCircle() {
        assertEquals(listOf("B"), db.cachedCircleDao().getAll().map { it.name })
        assertEquals(
            listOf("u1"),
            db.cachedCircleMemberDao().getByCircleId("c1").map { it.memberVCardUid }
        )
    }

    @Test
    fun `late circle responses do not change the mirror`() = runTest {
        val old = Circle(id = "c2", name = "A")
        val member = CircleMember(id = 2, circleId = "c1", memberVCardUid = "u2")
        val late: suspend () -> Result<Circle> = {
            switchSession { seedCircle() }
            Result.success(old)
        }
        val lateUnit: suspend () -> Result<Unit> = {
            switchSession { seedCircle() }
            Result.success(Unit)
        }
        coEvery { api.listCircles(any(), any(), any()) } coAnswers {
            switchSession { seedCircle() }
            Result.success(CirclesPage(circles = listOf(old), members = listOf(member)))
        }
        coEvery { api.getCircle(any()) } coAnswers {
            switchSession { seedCircle() }
            Result.success(
                CircleDetailResponse(circle = old.copy(id = "c1"), members = listOf(member))
            )
        }
        coEvery { api.createCircle(any()) } coAnswers { late() }
        coEvery { api.updateCircle(any(), any()) } coAnswers { late() }
        coEvery { api.deleteCircle(any()) } coAnswers { lateUnit() }
        coEvery { api.addCircleMember(any(), any()) } coAnswers {
            switchSession { seedCircle() }
            Result.success(member)
        }
        coEvery { api.removeCircleMember(any(), any()) } coAnswers { lateUnit() }

        assertTrue(circles.list(null, 25).isSuccess)
        assertOnlyProfileBCircle()
        assertTrue(circles.listAll().isSuccess)
        assertOnlyProfileBCircle()
        assertTrue(circles.circlesForContact("u2").isSuccess)
        assertOnlyProfileBCircle()
        assertTrue(circles.getWithMembers("c1").isSuccess)
        assertOnlyProfileBCircle()
        assertTrue(circles.create("A").isSuccess)
        assertOnlyProfileBCircle()
        assertTrue(circles.rename("c1", "A").isSuccess)
        assertOnlyProfileBCircle()
        assertTrue(circles.update("c1", "A", "", "").isSuccess)
        assertOnlyProfileBCircle()
        assertTrue(circles.delete("c1").isSuccess)
        assertOnlyProfileBCircle()
        assertTrue(circles.addMember("c1", "u2").isSuccess)
        assertOnlyProfileBCircle()
        assertTrue(circles.removeMember("c1", "u1").isSuccess)
        assertOnlyProfileBCircle()
    }

    @Test
    fun `circle offline fallback never serves the new profile's rows`() = runTest {
        coEvery { api.listCircles(any(), any(), any()) } coAnswers {
            switchSession { seedCircle() }
            Result.failure(offline)
        }

        assertEquals(offline, circles.list(null, 25).exceptionOrNull())
    }

    // Households

    private suspend fun seedHousehold() {
        db.cachedHouseholdDao().upsert(CachedHousehold(id = "h1", name = "B"))
        db.cachedHouseholdMemberDao().upsertAll(
            listOf(CachedHouseholdMember(id = 1, householdId = "h1", memberVCardUid = "u1"))
        )
    }

    private suspend fun assertOnlyProfileBHousehold() {
        assertEquals(listOf("B"), db.cachedHouseholdDao().getAll().map { it.name })
        assertEquals(
            listOf("u1"),
            db.cachedHouseholdMemberDao().getByHouseholdId("h1").map { it.memberVCardUid }
        )
    }

    @Test
    fun `late household responses do not change the mirror`() = runTest {
        val old = Household(id = "h2", name = "A")
        val member = HouseholdMember(id = 2, householdId = "h1", memberVCardUid = "u2")
        val late: suspend () -> Result<Household> = {
            switchSession { seedHousehold() }
            Result.success(old)
        }
        val lateUnit: suspend () -> Result<Unit> = {
            switchSession { seedHousehold() }
            Result.success(Unit)
        }
        coEvery { api.listHouseholds(any(), any(), any(), any()) } coAnswers {
            switchSession { seedHousehold() }
            Result.success(HouseholdsPage(households = listOf(old)))
        }
        coEvery { api.getHousehold(any()) } coAnswers {
            switchSession { seedHousehold() }
            Result.success(
                HouseholdDetailResponse(household = old.copy(id = "h1"), members = listOf(member))
            )
        }
        coEvery { api.createHousehold(any()) } coAnswers { late() }
        coEvery { api.updateHousehold(any(), any()) } coAnswers { late() }
        coEvery { api.acceptHouseholdSuggestion(any()) } coAnswers { late() }
        coEvery { api.deleteHousehold(any()) } coAnswers { lateUnit() }
        coEvery { api.addHouseholdMember(any(), any()) } coAnswers {
            switchSession { seedHousehold() }
            Result.success(member)
        }
        coEvery { api.removeHouseholdMember(any(), any()) } coAnswers { lateUnit() }
        coEvery { api.updateHouseholdMember(any(), any(), any()) } coAnswers { lateUnit() }
        val suggestion: AcceptHouseholdSuggestionInput = mockk()

        assertTrue(households.list(null, 25).isSuccess)
        assertOnlyProfileBHousehold()
        assertTrue(households.getWithMembers("h1").isSuccess)
        assertOnlyProfileBHousehold()
        assertTrue(households.create("A", "family_unit", null).isSuccess)
        assertOnlyProfileBHousehold()
        assertTrue(households.update("h1", "A", "family_unit", null).isSuccess)
        assertOnlyProfileBHousehold()
        assertTrue(households.acceptAddressSuggestion(suggestion).isSuccess)
        assertOnlyProfileBHousehold()
        assertTrue(households.delete("h1").isSuccess)
        assertOnlyProfileBHousehold()
        assertTrue(households.addMember("h1", "u2", null).isSuccess)
        assertOnlyProfileBHousehold()
        assertTrue(households.removeMember("h1", "u1").isSuccess)
        assertOnlyProfileBHousehold()
        assertTrue(households.updateMember("h1", "u1", "head").isSuccess)
        assertOnlyProfileBHousehold()
    }

    @Test
    fun `a household member refresh that lands after the switch is not written`() = runTest {
        coEvery { api.updateHouseholdMember(any(), any(), any()) } returns Result.success(Unit)
        coEvery { api.getHousehold(any()) } coAnswers {
            switchSession { seedHousehold() }
            Result.success(
                HouseholdDetailResponse(
                    members = listOf(
                        HouseholdMember(id = 2, householdId = "h1", memberVCardUid = "u2")
                    )
                )
            )
        }

        assertTrue(households.updateMember("h1", "u1", "head").isSuccess)

        assertOnlyProfileBHousehold()
    }

    // Tags

    private suspend fun seedTag() {
        db.cachedTagDao().upsert(CachedTag(id = "t1", name = "B"))
        db.cachedContactTagDao()
            .upsertAll(listOf(CachedContactTag(id = 1, tagId = "t1", contactVCardUid = "u1")))
    }

    private suspend fun assertOnlyProfileBTag() {
        assertEquals(listOf("B"), db.cachedTagDao().getAll().map { it.name })
        assertEquals(
            listOf("u1"),
            db.cachedContactTagDao().getByTagId("t1").map { it.contactVCardUid }
        )
    }

    @Test
    fun `late tag responses do not change the mirror`() = runTest {
        val old = Tag(id = "t2", name = "A")
        val tagging = ContactTag(id = 2, tagId = "t1", contactVCardUid = "u2")
        val late: suspend () -> Result<Tag> = {
            switchSession { seedTag() }
            Result.success(old)
        }
        val lateUnit: suspend () -> Result<Unit> = {
            switchSession { seedTag() }
            Result.success(Unit)
        }
        coEvery { api.listTags(any(), any(), any()) } coAnswers {
            switchSession { seedTag() }
            Result.success(TagsPage(tags = listOf(old), contacts = listOf(tagging)))
        }
        coEvery { api.getTag(any()) } coAnswers {
            switchSession { seedTag() }
            Result.success(TagDetailResponse(tag = old.copy(id = "t1"), contacts = listOf(tagging)))
        }
        coEvery { api.createTag(any()) } coAnswers { late() }
        coEvery { api.updateTag(any(), any()) } coAnswers { late() }
        coEvery { api.deleteTag(any()) } coAnswers { lateUnit() }
        coEvery { api.addContactTag(any(), any()) } coAnswers {
            switchSession { seedTag() }
            Result.success(tagging)
        }
        coEvery { api.removeContactTag(any(), any()) } coAnswers { lateUnit() }

        assertTrue(tags.list(null, 25).isSuccess)
        assertOnlyProfileBTag()
        assertTrue(tags.tagsForContact("u2").isSuccess)
        assertOnlyProfileBTag()
        assertTrue(tags.getWithContacts("t1").isSuccess)
        assertOnlyProfileBTag()
        assertTrue(tags.create("A").isSuccess)
        assertOnlyProfileBTag()
        assertTrue(tags.rename("t1", "A").isSuccess)
        assertOnlyProfileBTag()
        assertTrue(tags.delete("t1").isSuccess)
        assertOnlyProfileBTag()
        assertTrue(tags.addContact("t1", "u2").isSuccess)
        assertOnlyProfileBTag()
        assertTrue(tags.removeContact("t1", "u1").isSuccess)
        assertOnlyProfileBTag()
    }

    // Reminders

    private suspend fun seedReminder() {
        db.cachedReminderDao().upsert(CachedReminder(id = 1, message = "B"))
    }

    private suspend fun assertOnlyProfileBReminder() =
        assertEquals(listOf("B"), db.cachedReminderDao().getAll().map { it.message })

    @Test
    fun `late reminder responses do not change the mirror`() = runTest {
        val old = Reminder(id = 2, message = "A")
        val late: suspend () -> Result<Reminder> = {
            switchSession { seedReminder() }
            Result.success(old)
        }
        val lateUnit: suspend () -> Result<Unit> = {
            switchSession { seedReminder() }
            Result.success(Unit)
        }
        coEvery { api.listContactReminders(any()) } coAnswers {
            switchSession { seedReminder() }
            Result.success(ContactRemindersResponse(reminders = listOf(old)))
        }
        coEvery { api.createReminder(any(), any()) } coAnswers { late() }
        coEvery { api.updateReminder(any(), any(), any()) } coAnswers { late() }
        coEvery { api.completeReminder(1, any()) } coAnswers {
            switchSession { seedReminder() }
            Result.success(ReminderCompleteResponse(reminder = old))
        }
        coEvery { api.completeReminder(2, any()) } coAnswers {
            switchSession { seedReminder() }
            Result.success(ReminderCompleteResponse())
        }
        coEvery { api.deleteReminder(any(), any()) } coAnswers { lateUnit() }

        assertTrue(reminders.listForContact(5).isSuccess)
        assertOnlyProfileBReminder()
        assertTrue(reminders.create(5, old).isSuccess)
        assertOnlyProfileBReminder()
        assertTrue(reminders.update(1, old, null).isSuccess)
        assertOnlyProfileBReminder()
        assertTrue(reminders.complete(1).isSuccess)
        assertOnlyProfileBReminder()
        // A once-only completion deletes by the requested id.
        coEvery { api.completeReminder(1, any()) } coAnswers {
            switchSession { seedReminder() }
            Result.success(ReminderCompleteResponse())
        }
        assertTrue(reminders.complete(1).isSuccess)
        assertOnlyProfileBReminder()
        assertTrue(reminders.delete(1, null).isSuccess)
        assertOnlyProfileBReminder()
    }

    // Cadence policies

    private suspend fun seedCadence() {
        db.cachedCadencePolicyDao()
            .upsert(CachedCadencePolicy(id = "p1", entityId = "u1", targetIntervalDays = 7))
    }

    private suspend fun assertOnlyProfileBCadence() = assertEquals(
        listOf(7),
        db.cachedCadencePolicyDao().getForContact("u1").map { it.targetIntervalDays }
    )

    @Test
    fun `late cadence policy responses do not change the mirror`() = runTest {
        val old = CadencePolicy(id = "p1", entityId = "u1", targetIntervalDays = 30)
        val late: suspend () -> Result<CadencePolicy> = {
            switchSession { seedCadence() }
            Result.success(old)
        }
        coEvery { api.listCadencePolicies(any()) } coAnswers {
            switchSession { seedCadence() }
            Result.success(CadencePoliciesResponse(cadencePolicies = listOf(old.copy(id = "p2"))))
        }
        coEvery { api.createCadencePolicy(any()) } coAnswers { late() }
        coEvery { api.updateCadencePolicy(any(), any()) } coAnswers { late() }
        coEvery { api.deleteCadencePolicy(any()) } coAnswers {
            switchSession { seedCadence() }
            Result.success(Unit)
        }

        assertTrue(cadences.listForContact("u1").isSuccess)
        assertOnlyProfileBCadence()
        assertTrue(cadences.create(mockk(relaxed = true)).isSuccess)
        assertOnlyProfileBCadence()
        assertTrue(cadences.update("p1", mockk(relaxed = true)).isSuccess)
        assertOnlyProfileBCadence()
        assertTrue(cadences.delete("p1").isSuccess)
        assertOnlyProfileBCadence()
    }

    // Link field types

    private suspend fun seedLinkType() {
        db.cachedLinkFieldTypeDao().upsert(
            CachedLinkFieldType(id = "x1", name = "B", protocol = "https", category = "social")
        )
    }

    private suspend fun assertOnlyProfileBLinkType() =
        assertEquals(listOf("B"), db.cachedLinkFieldTypeDao().getAll().map { it.name })

    @Test
    fun `late link field type responses do not change the mirror`() = runTest {
        val old = LinkFieldType(id = "x1", name = "A", protocol = "https", category = "social")
        val lateList: suspend () -> Result<LinkFieldTypesResponse> = {
            switchSession { seedLinkType() }
            Result.success(LinkFieldTypesResponse(linkFieldTypes = listOf(old.copy(id = "x2"))))
        }
        val late: suspend () -> Result<LinkFieldType> = {
            switchSession { seedLinkType() }
            Result.success(old)
        }
        coEvery { api.listLinkFieldTypes() } coAnswers { lateList() }
        coEvery { api.reorderLinkFieldTypes(any()) } coAnswers { lateList() }
        coEvery { api.createLinkFieldType(any()) } coAnswers { late() }
        coEvery { api.updateLinkFieldType(any(), any()) } coAnswers { late() }
        coEvery { api.deleteLinkFieldType(any()) } coAnswers {
            switchSession { seedLinkType() }
            Result.success(Unit)
        }

        assertTrue(linkTypes.list().isSuccess)
        assertOnlyProfileBLinkType()
        assertTrue(linkTypes.reorder(listOf("x2")).isSuccess)
        assertOnlyProfileBLinkType()
        assertTrue(linkTypes.create(mockk()).isSuccess)
        assertOnlyProfileBLinkType()
        assertTrue(linkTypes.update("x1", mockk()).isSuccess)
        assertOnlyProfileBLinkType()
        assertTrue(linkTypes.delete("x1").isSuccess)
        assertOnlyProfileBLinkType()
    }

    @Test
    fun `link field type offline fallback never serves the new profile's rows`() = runTest {
        coEvery { api.listLinkFieldTypes() } coAnswers {
            switchSession { seedLinkType() }
            Result.failure(offline)
        }

        assertEquals(offline, linkTypes.list().exceptionOrNull())
    }

    // Relationship edges

    private suspend fun seedEdge() {
        db.cachedRelationshipEdgeDao().upsert(
            CachedRelationshipEdge(id = "r1", sourceId = "u1", targetId = "u2", type = "friend_of")
        )
    }

    private suspend fun assertOnlyProfileBEdge() = assertEquals(
        listOf("r1" to "friend_of"),
        db.cachedRelationshipEdgeDao().getForContact("u1").map { it.id to it.type }
    )

    @Test
    fun `late relationship edge responses do not change the mirror`() = runTest {
        val old = RelationshipEdge(
            id = "r1",
            sourceId = "u1",
            targetId = "u2",
            type = "colleague_of"
        )
        val late: suspend () -> Result<RelationshipEdge> = {
            switchSession { seedEdge() }
            Result.success(old)
        }
        coEvery { api.listRelationshipEdges(any(), any(), any(), any()) } coAnswers {
            switchSession { seedEdge() }
            Result.success(RelationshipEdgesPage(relationshipEdges = listOf(old.copy(id = "r2"))))
        }
        coEvery { api.createRelationshipEdge(any()) } coAnswers { late() }
        coEvery { api.updateRelationshipEdge(any(), any()) } coAnswers { late() }
        coEvery { api.acceptRelationshipEdge(any()) } coAnswers { late() }
        coEvery { api.deleteRelationshipEdge(any()) } coAnswers {
            switchSession { seedEdge() }
            Result.success(Unit)
        }

        assertTrue(edges.listForContact("u1").isSuccess)
        assertOnlyProfileBEdge()
        assertTrue(edges.create(mockk()).isSuccess)
        assertOnlyProfileBEdge()
        assertTrue(edges.update("r1", mockk()).isSuccess)
        assertOnlyProfileBEdge()
        assertTrue(edges.accept("r1").isSuccess)
        assertOnlyProfileBEdge()
        assertTrue(edges.delete("r1").isSuccess)
        assertOnlyProfileBEdge()
    }
}
