package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheScopes
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CacheSurfaces
import com.mycorrhizal.crm.data.local.CachedLifeEvent
import com.mycorrhizal.crm.model.network.ConversationAgenda
import com.mycorrhizal.crm.model.network.ConversationAgendaInput
import com.mycorrhizal.crm.model.network.ConversationAgendaPage
import com.mycorrhizal.crm.model.network.Gift
import com.mycorrhizal.crm.model.network.GiftInput
import com.mycorrhizal.crm.model.network.GiftsPage
import com.mycorrhizal.crm.model.network.LifeEvent
import com.mycorrhizal.crm.model.network.LifeEventInput
import com.mycorrhizal.crm.model.network.LifeEventsPage
import com.mycorrhizal.crm.model.network.Preference
import com.mycorrhizal.crm.model.network.PreferenceInput
import com.mycorrhizal.crm.model.network.PreferencesPage
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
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

/**
 * All four repositories in TimelineEntityRepositories.kt are structurally
 * identical (listForContact/create/update/delete, full-resync-on-list,
 * filterNot { it.deleted == true }). The full pattern is exercised once
 * against LifeEventRepositoryImpl; the other three get one deleted-row-
 * filtering test and one create/update/delete test each rather than
 * repeating every case four times.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TimelineEntityRepositoriesTest {

    private lateinit var db: AppDatabase
    private lateinit var apiClient: ApiClient
    private val fixedClock: Clock =
        Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC)
    private val syncedAt = "2026-12-20T12:00:00Z"

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        apiClient = mockk()
    }

    @After
    fun teardown() {
        db.close()
    }

    // -- LifeEventRepositoryImpl: full pattern --

    @Test
    fun `lifeEvents listForContact resyncs the cache and drops deleted rows`() = runTest {
        val repository = LifeEventRepositoryImpl(
            apiClient,
            db.cachedLifeEventDao(),
            CacheSessionGuard()
        )
        db.cachedLifeEventDao().upsertAll(
            listOf(CachedLifeEvent(id = "stale", entityId = "c1"))
        )
        coEvery { apiClient.listLifeEvents(entityId = "c1") } returns Result.success(
            LifeEventsPage(
                lifeEvents = listOf(
                    LifeEvent(id = "le1", entityId = "c1", type = "graduation"),
                    LifeEvent(id = "le2", entityId = "c1", type = "wedding", deleted = true)
                )
            )
        )

        val result = repository.listForContact("c1")

        assertTrue(result.isSuccess)
        assertEquals(listOf("le1", "le2"), result.getOrThrow().map { it.id }.sorted())
        val cached = db.cachedLifeEventDao().getForContact("c1")
        assertEquals(listOf("le1"), cached.map { it.id })
    }

    @Test
    fun `lifeEvents listForContact failure propagates without touching the cache`() = runTest {
        val repository = LifeEventRepositoryImpl(
            apiClient,
            db.cachedLifeEventDao(),
            CacheSessionGuard()
        )
        coEvery {
            apiClient.listLifeEvents(
                entityId = "c1"
            )
        } returns Result.failure(ApiError.Server(500, "boom"))

        val result = repository.listForContact("c1")

        assertTrue(result.isFailure)
        assertTrue(db.cachedLifeEventDao().getForContact("c1").isEmpty())
    }

    @Test
    fun `lifeEvents create mirrors into the cache`() = runTest {
        val repository = LifeEventRepositoryImpl(
            apiClient,
            db.cachedLifeEventDao(),
            CacheSessionGuard()
        )
        val input = LifeEventInput(entityId = "c1", type = "graduation")
        coEvery { apiClient.createLifeEvent(input) } returns Result.success(
            LifeEvent(id = "le1", entityId = "c1", type = "graduation")
        )

        val result = repository.create(input)

        assertTrue(result.isSuccess)
        assertEquals("graduation", db.cachedLifeEventDao().getForContact("c1").single().type)
    }

    @Test
    fun `lifeEvents update mirrors into the cache`() = runTest {
        val repository = LifeEventRepositoryImpl(
            apiClient,
            db.cachedLifeEventDao(),
            CacheSessionGuard()
        )
        val input = LifeEventInput(
            entityId = "c1",
            type = "graduation",
            description = "Class of 2026"
        )
        coEvery { apiClient.updateLifeEvent("le1", input) } returns Result.success(
            LifeEvent(
                id = "le1",
                entityId = "c1",
                type = "graduation",
                description = "Class of 2026"
            )
        )

        val result = repository.update("le1", input, null)

        assertTrue(result.isSuccess)
        assertEquals(
            "Class of 2026",
            db.cachedLifeEventDao().getForContact("c1").single().description
        )
    }

    @Test
    fun `lifeEvents delete removes the cached row`() = runTest {
        val repository = LifeEventRepositoryImpl(
            apiClient,
            db.cachedLifeEventDao(),
            CacheSessionGuard()
        )
        db.cachedLifeEventDao().upsert(CachedLifeEvent(id = "le1", entityId = "c1"))
        coEvery { apiClient.deleteLifeEvent("le1") } returns Result.success(Unit)

        val result = repository.delete("le1", null)

        assertTrue(result.isSuccess)
        assertTrue(db.cachedLifeEventDao().getForContact("c1").isEmpty())
    }

    @Test
    fun `lifeEvents delete failure leaves the cache untouched`() = runTest {
        val repository = LifeEventRepositoryImpl(
            apiClient,
            db.cachedLifeEventDao(),
            CacheSessionGuard()
        )
        db.cachedLifeEventDao().upsert(CachedLifeEvent(id = "le1", entityId = "c1"))
        coEvery {
            apiClient.deleteLifeEvent(
                "le1"
            )
        } returns Result.failure(ApiError.Server(500, "boom"))

        val result = repository.delete("le1", null)

        assertTrue(result.isFailure)
        assertEquals(1, db.cachedLifeEventDao().getForContact("c1").size)
    }

    // -- GiftRepositoryImpl --

    @Test
    fun `gifts listForContact resyncs the cache and drops deleted rows`() = runTest {
        val repository = GiftRepositoryImpl(
            apiClient,
            db.cachedGiftDao(),
            fixedClock,
            CacheSessionGuard()
        )
        coEvery {
            apiClient.listGifts(
                entityId = "c1",
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            GiftsPage(
                gifts = listOf(
                    Gift(id = "g1", entityId = "c1", occasion = "birthday"),
                    Gift(id = "g2", entityId = "c1", occasion = "holiday", deleted = true)
                )
            )
        )

        val result = repository.listForContact("c1")

        assertTrue(result.isSuccess)
        assertEquals(listOf("g1"), db.cachedGiftDao().getForContact("c1").map { it.id })
    }

    @Test
    fun `gifts create update delete round-trip through the cache`() = runTest {
        val repository = GiftRepositoryImpl(
            apiClient,
            db.cachedGiftDao(),
            fixedClock,
            CacheSessionGuard()
        )
        val createInput = GiftInput(entityId = "c1", occasion = "birthday")
        coEvery { apiClient.createGift(createInput) } returns Result.success(
            Gift(id = "g1", entityId = "c1", occasion = "birthday")
        )
        val result = repository.create(createInput)
        assertTrue(result.isSuccess)
        assertEquals("birthday", db.cachedGiftDao().getForContact("c1").single().occasion)

        val updateInput = GiftInput(entityId = "c1", occasion = "birthday", description = "Bought")
        coEvery { apiClient.updateGift("g1", updateInput) } returns Result.success(
            Gift(id = "g1", entityId = "c1", occasion = "birthday", description = "Bought")
        )
        assertTrue(repository.update("g1", updateInput).isSuccess)
        assertEquals("Bought", db.cachedGiftDao().getForContact("c1").single().description)

        coEvery { apiClient.deleteGift("g1") } returns Result.success(Unit)
        assertTrue(repository.delete("g1").isSuccess)
        assertTrue(db.cachedGiftDao().getForContact("c1").isEmpty())
    }

    @Test
    fun `gifts cache every server field`() = runTest {
        val repository = GiftRepositoryImpl(
            apiClient,
            db.cachedGiftDao(),
            fixedClock,
            CacheSessionGuard()
        )
        coEvery {
            apiClient.listGifts(
                entityId = "c1",
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            GiftsPage(
                gifts = listOf(
                    Gift(
                        id = "g1",
                        entityId = "c1",
                        status = "purchased",
                        occasion = "secret birthday",
                        description = "secret gift description",
                        url = "https://example.com/gift",
                        notes = "secret gift notes",
                        date = "2026-12-25T00:00:00Z",
                        valueCents = 4599,
                        currency = "EUR",
                        lifeEventId = "le-1",
                        activityId = 42,
                        updatedAt = "2026-12-19T00:00:00Z"
                    )
                )
            )
        )

        repository.listForContact("c1")

        val cached = db.cachedGiftDao().getForContact("c1").single()
        assertEquals("purchased", cached.status)
        assertEquals("secret birthday", cached.occasion)
        assertEquals("secret gift description", cached.description)
        assertEquals("https://example.com/gift", cached.url)
        assertEquals("secret gift notes", cached.notes)
        assertEquals("2026-12-25T00:00:00Z", cached.date)
        assertEquals(4599L, cached.valueCents)
        assertEquals("EUR", cached.currency)
        assertEquals("le-1", cached.lifeEventId)
        assertEquals(42, cached.activityId)
        assertEquals("2026-12-19T00:00:00Z", cached.updatedAt)
    }

    @Test
    fun `gifts connectivity failure serves the full cached rows flagged`() = runTest {
        val repository = GiftRepositoryImpl(
            apiClient,
            db.cachedGiftDao(),
            fixedClock,
            CacheSessionGuard()
        )
        coEvery {
            apiClient.listGifts(
                entityId = "c1",
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            GiftsPage(
                gifts = listOf(
                    Gift(
                        id = "g1",
                        entityId = "c1",
                        occasion = "birthday",
                        description = "Socks",
                        url = "https://example.com/socks",
                        notes = "wool",
                        date = "2026-12-25T00:00:00Z",
                        valueCents = 1200,
                        currency = "GBP",
                        lifeEventId = "le-1",
                        activityId = 9
                    )
                )
            )
        )
        repository.listForContact("c1")
        assertEquals(
            syncedAt,
            db.cachedGiftDao().getSyncState(
                CacheSurfaces.GIFTS,
                CacheScopes.entity("c1")
            )?.lastSyncedAt
        )

        coEvery {
            apiClient.listGifts(
                entityId = "c1",
                cursor = any(),
                limit = any()
            )
        } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )
        val result = repository.listForContact("c1").getOrThrow()

        val gift = result.single()
        assertTrue(gift.servedFromCache)
        assertEquals(syncedAt, gift.lastSyncedAt)
        assertEquals("https://example.com/socks", gift.url)
        assertEquals("wool", gift.notes)
        assertEquals(1200L, gift.valueCents)
        assertEquals("GBP", gift.currency)
        assertEquals("le-1", gift.lifeEventId)
        assertEquals(9, gift.activityId)
    }

    @Test
    fun `gifts 404 never serves cached rows`() = runTest {
        val repository = GiftRepositoryImpl(
            apiClient,
            db.cachedGiftDao(),
            fixedClock,
            CacheSessionGuard()
        )
        db.cachedGiftDao().upsert(
            com.mycorrhizal.crm.data.local.CachedGift(
                id = "g1",
                entityId = "c1",
                description = "Saved"
            )
        )
        coEvery {
            apiClient.listGifts(
                entityId = "c1",
                cursor = any(),
                limit = any()
            )
        } returns Result.failure(
            ApiError.Client(403, "forbidden")
        )

        val result = repository.listForContact("c1")

        assertTrue(result.isFailure)
        assertEquals(1, db.cachedGiftDao().getForContact("c1").size)
    }

    @Test
    fun `gifts empty cache plus failure is the normal error`() = runTest {
        val repository = GiftRepositoryImpl(
            apiClient,
            db.cachedGiftDao(),
            fixedClock,
            CacheSessionGuard()
        )
        coEvery {
            apiClient.listGifts(
                entityId = "c1",
                cursor = any(),
                limit = any()
            )
        } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )

        assertTrue(repository.listForContact("c1").isFailure)
    }

    @Test
    fun `gifts retry success replaces the cache and clears cached flag`() = runTest {
        val repository = GiftRepositoryImpl(
            apiClient,
            db.cachedGiftDao(),
            fixedClock,
            CacheSessionGuard()
        )
        coEvery {
            apiClient.listGifts(
                entityId = "c1",
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            GiftsPage(gifts = listOf(Gift(id = "g1", entityId = "c1", description = "Old")))
        )
        repository.listForContact("c1")
        coEvery {
            apiClient.listGifts(
                entityId = "c1",
                cursor = any(),
                limit = any()
            )
        } returns Result.failure(
            ApiError.Network(java.io.IOException("offline"))
        )
        assertTrue(repository.listForContact("c1").getOrThrow().single().servedFromCache)

        coEvery {
            apiClient.listGifts(
                entityId = "c1",
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            GiftsPage(gifts = listOf(Gift(id = "g1", entityId = "c1", description = "Fresh")))
        )
        val fresh = repository.listForContact("c1").getOrThrow().single()

        assertFalse(fresh.servedFromCache)
        assertEquals("Fresh", db.cachedGiftDao().getForContact("c1").single().description)
    }

    @Test
    fun `gifts empty successful refresh clears the cached list`() = runTest {
        val repository = GiftRepositoryImpl(
            apiClient,
            db.cachedGiftDao(),
            fixedClock,
            CacheSessionGuard()
        )
        coEvery {
            apiClient.listGifts(
                entityId = "c1",
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            GiftsPage(gifts = listOf(Gift(id = "g1", entityId = "c1", description = "Old")))
        )
        repository.listForContact("c1")

        coEvery {
            apiClient.listGifts(
                entityId = "c1",
                cursor = any(),
                limit = any()
            )
        } returns Result.success(
            GiftsPage(gifts = emptyList())
        )
        repository.listForContact("c1")

        assertTrue(db.cachedGiftDao().getForContact("c1").isEmpty())
        assertEquals(
            "success",
            db.cachedGiftDao().getSyncState(
                CacheSurfaces.GIFTS,
                CacheScopes.entity("c1")
            )?.lastResult
        )
        assertEquals(
            0,
            db.cachedGiftDao().getSyncState(CacheSurfaces.GIFTS, CacheScopes.entity("c1"))?.rowCount
        )
    }

    // -- PreferenceRepositoryImpl --

    @Test
    fun `preferences listForContact resyncs the cache and drops deleted rows`() = runTest {
        val repository = PreferenceRepositoryImpl(
            apiClient,
            db.cachedPreferenceDao(),
            CacheSessionGuard()
        )
        coEvery { apiClient.listPreferences(entityId = "c1") } returns Result.success(
            PreferencesPage(
                preferences = listOf(
                    Preference(id = "p1", entityId = "c1", category = "food"),
                    Preference(id = "p2", entityId = "c1", category = "music", deleted = true)
                )
            )
        )

        val result = repository.listForContact("c1")

        assertTrue(result.isSuccess)
        assertEquals(listOf("p1"), db.cachedPreferenceDao().getForContact("c1").map { it.id })
    }

    @Test
    fun `preferences create update delete round-trip through the cache`() = runTest {
        val repository = PreferenceRepositoryImpl(
            apiClient,
            db.cachedPreferenceDao(),
            CacheSessionGuard()
        )
        val createInput = PreferenceInput(entityId = "c1", category = "food", value = "Italian")
        coEvery { apiClient.createPreference(createInput) } returns Result.success(
            Preference(id = "p1", entityId = "c1", category = "food", value = "Italian")
        )
        assertTrue(repository.create(createInput).isSuccess)
        assertEquals("Italian", db.cachedPreferenceDao().getForContact("c1").single().value)

        val updateInput = PreferenceInput(entityId = "c1", category = "food", value = "Thai")
        coEvery { apiClient.updatePreference("p1", updateInput) } returns Result.success(
            Preference(id = "p1", entityId = "c1", category = "food", value = "Thai")
        )
        assertTrue(repository.update("p1", updateInput).isSuccess)
        assertEquals("Thai", db.cachedPreferenceDao().getForContact("c1").single().value)

        coEvery { apiClient.deletePreference("p1") } returns Result.success(Unit)
        assertTrue(repository.delete("p1").isSuccess)
        assertTrue(db.cachedPreferenceDao().getForContact("c1").isEmpty())
    }

    // -- ConversationAgendaRepositoryImpl (also has a `discuss` action the others don't) --

    @Test
    fun `conversationAgenda listForContact resyncs the cache and drops deleted rows`() = runTest {
        val repository = ConversationAgendaRepositoryImpl(
            apiClient,
            db.cachedConversationAgendaDao(),
            CacheSessionGuard()
        )
        coEvery { apiClient.listConversationAgenda(entityId = "c1") } returns Result.success(
            ConversationAgendaPage(
                conversationAgenda = listOf(
                    ConversationAgenda(id = "a1", entityId = "c1", content = "Ask about trip"),
                    ConversationAgenda(
                        id = "a2",
                        entityId = "c1",
                        content = "Old topic",
                        deleted = true
                    )
                )
            )
        )

        val result = repository.listForContact("c1")

        assertTrue(result.isSuccess)
        assertEquals(
            listOf("a1"),
            db.cachedConversationAgendaDao().getForContact("c1").map { it.id }
        )
    }

    @Test
    fun `conversationAgenda create update delete round-trip through the cache`() = runTest {
        val repository = ConversationAgendaRepositoryImpl(
            apiClient,
            db.cachedConversationAgendaDao(),
            CacheSessionGuard()
        )
        val createInput = ConversationAgendaInput(entityId = "c1", content = "Ask about trip")
        coEvery { apiClient.createConversationAgenda(createInput) } returns Result.success(
            ConversationAgenda(id = "a1", entityId = "c1", content = "Ask about trip")
        )
        assertTrue(repository.create(createInput).isSuccess)
        assertEquals(
            "Ask about trip",
            db.cachedConversationAgendaDao().getForContact("c1").single().content
        )

        val updateInput = ConversationAgendaInput(entityId = "c1", content = "Ask about the trip")
        coEvery { apiClient.updateConversationAgenda("a1", updateInput) } returns Result.success(
            ConversationAgenda(id = "a1", entityId = "c1", content = "Ask about the trip")
        )
        assertTrue(repository.update("a1", updateInput).isSuccess)
        assertEquals(
            "Ask about the trip",
            db.cachedConversationAgendaDao().getForContact("c1").single().content
        )

        coEvery { apiClient.deleteConversationAgenda("a1") } returns Result.success(Unit)
        assertTrue(repository.delete("a1").isSuccess)
        assertTrue(db.cachedConversationAgendaDao().getForContact("c1").isEmpty())
    }

    @Test
    fun `conversationAgenda discuss mirrors the linked activity into the cache`() = runTest {
        val repository = ConversationAgendaRepositoryImpl(
            apiClient,
            db.cachedConversationAgendaDao(),
            CacheSessionGuard()
        )
        coEvery { apiClient.discussConversationAgenda("a1", 42) } returns Result.success(
            ConversationAgenda(
                id = "a1",
                entityId = "c1",
                content = "Ask about trip",
                discussedAt = "2026-08-21"
            )
        )

        val result = repository.discuss("a1", 42)

        assertTrue(result.isSuccess)
        assertEquals(
            "2026-08-21",
            db.cachedConversationAgendaDao().getForContact("c1").single().discussedAt
        )
    }

    @Test
    fun `conversationAgenda discuss failure propagates`() = runTest {
        val repository = ConversationAgendaRepositoryImpl(
            apiClient,
            db.cachedConversationAgendaDao(),
            CacheSessionGuard()
        )
        coEvery {
            apiClient.discussConversationAgenda(
                "a1",
                null
            )
        } returns Result.failure(ApiError.Server(500, "boom"))

        val result = repository.discuss("a1", null)

        assertTrue(result.isFailure)
        assertNull(db.cachedConversationAgendaDao().getForContact("c1").firstOrNull())
    }

    // Issue #1665 / ADR 0008: life-event update/delete forward the revision as If-Match.
    @Test
    fun `lifeEvents update and delete forward the revision`() = runTest {
        val repository = LifeEventRepositoryImpl(
            apiClient,
            db.cachedLifeEventDao(),
            CacheSessionGuard()
        )
        val input = LifeEventInput(entityId = "c1", type = "wedding")
        coEvery { apiClient.updateLifeEvent("le1", any(), 5) } returns
            Result.success(LifeEvent(id = "le1", entityId = "c1", type = "wedding"))
        coEvery { apiClient.deleteLifeEvent("le1", 5) } returns Result.success(Unit)

        assertTrue(repository.update("le1", input, 5).isSuccess)
        assertTrue(repository.delete("le1", 5).isSuccess)

        io.mockk.coVerify(exactly = 1) { apiClient.updateLifeEvent("le1", any(), 5) }
        io.mockk.coVerify(exactly = 1) { apiClient.deleteLifeEvent("le1", 5) }
    }

    // -- #3361 review: gift paging, per-contact freshness and order --

    private fun giftRepository(clock: Clock = fixedClock) =
        GiftRepositoryImpl(apiClient, db.cachedGiftDao(), clock, CacheSessionGuard())

    private fun giftPage(entityId: String, cursor: String?, next: String?, vararg gifts: Gift) {
        coEvery { apiClient.listGifts(entityId = entityId, cursor = cursor, limit = any()) } returns
            Result.success(GiftsPage(gifts = gifts.toList(), nextCursor = next))
    }

    private fun giftsFail(entityId: String, cursor: String? = null) {
        coEvery { apiClient.listGifts(entityId = entityId, cursor = cursor, limit = any()) } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))
    }

    private fun gift(id: String, entityId: String = "c1", updatedAt: String? = null) =
        Gift(id = id, entityId = entityId, description = id, updatedAt = updatedAt)

    private suspend fun cachedGiftIds(entityId: String = "c1") =
        db.cachedGiftDao().getForContact(entityId).map { it.id }.sorted()

    @Test
    fun `every gift page is fetched and cached`() = runTest {
        giftPage("c1", null, "p2", gift("g1"))
        giftPage("c1", "p2", null, gift("g2"))

        val result = giftRepository().listForContact("c1").getOrThrow()

        assertEquals(listOf("g1", "g2"), result.map { it.id })
        assertEquals(listOf("g1", "g2"), cachedGiftIds())
    }

    @Test
    fun `a failed later gift page removes nothing`() = runTest {
        giftPage("c1", null, null, gift("old"))
        giftRepository().listForContact("c1")
        giftPage("c1", null, "p2", gift("g1"))
        giftsFail("c1", "p2")

        val result = giftRepository().listForContact("c1").getOrThrow()

        assertTrue(result.all { it.servedFromCache })
        assertEquals(listOf("g1", "old"), cachedGiftIds())
    }

    @Test
    fun `a repeating gift cursor removes nothing`() = runTest {
        giftPage("c1", null, null, gift("old"))
        giftRepository().listForContact("c1")
        giftPage("c1", null, "p2", gift("g1"))
        giftPage("c1", "p2", "p2", gift("g2"))

        giftRepository().listForContact("c1")

        assertEquals(listOf("g1", "g2", "old"), cachedGiftIds())
    }

    @Test
    fun `loading one contact's gifts does not refresh another's time`() = runTest {
        giftPage("c1", null, null, gift("g1"))
        giftPage("c2", null, null, gift("g2", "c2"))
        val earlier = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC)
        giftRepository(earlier).listForContact("c1")
        giftRepository().listForContact("c2")
        giftsFail("c1")

        val saved = giftRepository().listForContact("c1").getOrThrow()

        assertEquals("2026-12-01T00:00:00Z", saved.single().lastSyncedAt)
    }

    @Test
    fun `offline gifts keep the server order of last update then id descending`() = runTest {
        giftPage(
            "c1",
            null,
            null,
            gift("b", updatedAt = "2026-05-01T10:00:00.5Z"),
            gift("d", updatedAt = "2026-05-01T10:00:00Z"),
            gift("c", updatedAt = "2026-05-01T10:00:00Z"),
            gift("a", updatedAt = "2026-04-01T10:00:00Z")
        )
        giftRepository().listForContact("c1")
        giftsFail("c1")

        val saved = giftRepository().listForContact("c1").getOrThrow()

        assertEquals(listOf("b", "d", "c", "a"), saved.map { it.id })
    }
}
