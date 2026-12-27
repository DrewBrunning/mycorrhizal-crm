package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedLinkFieldType
import com.mycorrhizal.crm.data.local.CachedLinkFieldTypeDao
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.LinkFieldTypeInput
import com.mycorrhizal.crm.model.network.LinkFieldTypesResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #3870: online-first link-type registry with a Room cache fallback. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LinkFieldTypeRepositoryImplTest {

    private lateinit var db: AppDatabase
    private lateinit var apiClient: ApiClient
    private lateinit var repository: LinkFieldTypeRepositoryImpl

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        apiClient = mockk()
        repository = LinkFieldTypeRepositoryImpl(
            apiClient,
            db.cachedLinkFieldTypeDao(),
            CacheSessionGuard()
        )
    }

    @After
    fun teardown() {
        db.close()
    }

    private fun type(
        id: String = "lft-1",
        name: String = "WhatsApp",
        protocol: String = "https://wa.me/{value}",
        category: String = "messaging",
        icon: String? = "mdiWhatsapp",
        isDefault: Boolean = true,
        position: Int = 0
    ) = LinkFieldType(
        id = id,
        name = name,
        protocol = protocol,
        category = category,
        icon = icon,
        isDefault = isDefault,
        position = position
    )

    private fun cached(
        id: String = "lft-1",
        name: String = "WhatsApp",
        protocol: String = "https://wa.me/{value}",
        category: String = "messaging",
        icon: String? = "mdiWhatsapp",
        isDefault: Boolean = true,
        position: Int = 0
    ) = CachedLinkFieldType(
        id = id,
        name = name,
        protocol = protocol,
        category = category,
        icon = icon,
        isDefault = isDefault,
        position = position
    )

    private fun rows(prefix: String, count: Int) = List(count) { index ->
        cached(
            id = "$prefix$index",
            name = "$prefix$index",
            position = index
        )
    }

    @Test
    fun `list mirrors the fetched types into the cache`() = runTest {
        val fetched = listOf(
            type("lft-2", name = "Discord", protocol = "", icon = null, position = 4),
            type("lft-1", name = "WhatsApp", position = 2)
        )
        coEvery { apiClient.listLinkFieldTypes() } returns Result.success(
            LinkFieldTypesResponse(linkFieldTypes = fetched)
        )

        val result = repository.list()

        assertTrue(result.isSuccess)
        assertEquals(fetched, result.getOrThrow())
        val stored = db.cachedLinkFieldTypeDao().getAll()
        assertEquals(listOf("lft-1", "lft-2"), stored.map { it.id })
        assertEquals("mdiWhatsapp", stored[0].icon)
        assertTrue(stored[0].isDefault)
        assertEquals("https://wa.me/{value}", stored[0].protocol)
        assertEquals("messaging", stored[0].category)
        assertEquals(2, stored[0].position)
        assertNull(stored[1].icon)
    }

    @Test
    fun `observe emits cached types ordered by position then name`() = runTest {
        val fetched = listOf(
            type("c", name = "Zebra", position = 2),
            type("b", name = "Beta", position = 0),
            type("a", name = "Alpha", position = 0)
        )
        coEvery { apiClient.listLinkFieldTypes() } returns Result.success(
            LinkFieldTypesResponse(linkFieldTypes = fetched)
        )

        repository.list()

        val observed = repository.observe().first()
        assertEquals(listOf("a", "b", "c"), observed.map { it.id })
        assertEquals(listOf("Alpha", "Beta", "Zebra"), observed.map { it.name })
    }

    @Test
    fun `list full-resyncs stale cached rows`() = runTest {
        db.cachedLinkFieldTypeDao().upsert(cached(id = "stale"))
        coEvery { apiClient.listLinkFieldTypes() } returns Result.success(
            LinkFieldTypesResponse(linkFieldTypes = listOf(type("fresh")))
        )

        val result = repository.list()

        assertTrue(result.isSuccess)
        assertEquals(listOf("fresh"), db.cachedLinkFieldTypeDao().getAll().map { it.id })
        assertEquals(listOf("fresh"), repository.observe().first().map { it.id })
    }

    @Test
    fun `a refresh cancelled between delete and insert leaves the cache non-empty`() = runTest {
        val realDao = db.cachedLinkFieldTypeDao()
        realDao.upsertAll(listOf(cached("old", name = "Old")))
        coEvery { apiClient.listLinkFieldTypes() } returns Result.success(
            LinkFieldTypesResponse(linkFieldTypes = listOf(type("new", name = "New")))
        )
        val cancelledRepository = LinkFieldTypeRepositoryImpl(
            apiClient,
            CancelledAfterDeleteDao(realDao),
            CacheSessionGuard()
        )

        runCatching { cancelledRepository.list() }

        assertEquals(listOf("new"), realDao.getAll().map { it.id })
    }

    @Test
    fun `replaceAll rolls back the delete when an insert fails`() = runTest {
        val dao = db.cachedLinkFieldTypeDao()
        dao.upsertAll(rows("old", 1))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TEMP TRIGGER fail_insert BEFORE INSERT ON cached_link_field_types " +
                "BEGIN SELECT RAISE(ABORT, 'insert failed'); END"
        )

        assertTrue(runCatching { dao.replaceAll(rows("new", 1)) }.isFailure)
        assertEquals(listOf("old0"), dao.getAll().map { it.id })
    }

    @Test
    fun `list failure returns cached rows when the cache is non-empty`() = runTest {
        db.cachedLinkFieldTypeDao().upsertAll(
            listOf(
                cached("lft-2", name = "Discord", protocol = "", icon = null, position = 4),
                cached("lft-1", name = "WhatsApp", position = 2)
            )
        )
        coEvery { apiClient.listLinkFieldTypes() } returns Result.failure(
            ApiError.Network(IOException("offline"))
        )

        val result = repository.list()

        assertTrue(result.isSuccess)
        assertEquals(listOf("lft-1", "lft-2"), result.getOrThrow().map { it.id })
        assertEquals("Discord", result.getOrThrow()[1].name)
        assertNull(result.getOrThrow()[1].icon)
    }

    /** Issue #3876: auth and missing-resource failures are never papered over with saved rows. */
    @Test
    fun `list does not serve cached rows for 401, 403 or 404`() = runTest {
        db.cachedLinkFieldTypeDao().upsert(cached("lft-1"))
        val failures = listOf(
            ApiError.Client(401, "Unauthorized"),
            ApiError.Client(403, "Forbidden"),
            ApiError.Client(404, "Not found")
        )
        for (failure in failures) {
            coEvery { apiClient.listLinkFieldTypes() } returns Result.failure(failure)

            val result = repository.list()

            assertTrue("401/403/404 must fail instead of serving the cache", result.isFailure)
            assertSame(failure, result.exceptionOrNull())
        }
        assertEquals(listOf("lft-1"), db.cachedLinkFieldTypeDao().getAll().map { it.id })
    }

    /** Issue #3876: the Link types screen is read-only while its rows come from the cache. */
    @Test
    fun `list marks rows as served from the cache only when the fetch failed`() = runTest {
        coEvery { apiClient.listLinkFieldTypes() } returns Result.success(
            LinkFieldTypesResponse(linkFieldTypes = listOf(type("lft-1"), type("lft-2")))
        )
        assertEquals(
            listOf(false, false),
            repository.list().getOrThrow().map { it.servedFromCache }
        )

        coEvery { apiClient.listLinkFieldTypes() } returns Result.failure(
            ApiError.Network(IOException("offline"))
        )
        assertEquals(
            listOf(true, true),
            repository.list().getOrThrow().map { it.servedFromCache }
        )

        coEvery { apiClient.listLinkFieldTypes() } returns Result.success(
            LinkFieldTypesResponse(linkFieldTypes = listOf(type("lft-1")))
        )
        assertEquals(listOf(false), repository.list().getOrThrow().map { it.servedFromCache })
    }

    @Test
    fun `observe still emits the last cached list after the API fails`() = runTest {
        db.cachedLinkFieldTypeDao().upsertAll(
            listOf(
                cached("lft-2", name = "Discord", protocol = "", icon = null, position = 4),
                cached("lft-1", name = "WhatsApp", position = 2)
            )
        )
        coEvery { apiClient.listLinkFieldTypes() } returns Result.failure(
            ApiError.Network(IOException("offline"))
        )

        repository.list()

        val observed = repository.observe().first()
        assertEquals(listOf("lft-1", "lft-2"), observed.map { it.id })
        assertEquals(listOf("WhatsApp", "Discord"), observed.map { it.name })
    }

    @Test
    fun `list failure with an empty cache surfaces the failure`() = runTest {
        coEvery { apiClient.listLinkFieldTypes() } returns Result.failure(
            ApiError.Network(IOException("offline"))
        )

        val result = repository.list()

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is ApiError.Network)
        assertTrue(db.cachedLinkFieldTypeDao().getAll().isEmpty())
    }

    @Test
    fun `list success with an empty registry clears the cache and succeeds`() = runTest {
        db.cachedLinkFieldTypeDao().upsert(cached(id = "stale"))
        coEvery { apiClient.listLinkFieldTypes() } returns Result.success(
            LinkFieldTypesResponse(linkFieldTypes = emptyList())
        )

        val result = repository.list()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().isEmpty())
        assertTrue(db.cachedLinkFieldTypeDao().getAll().isEmpty())
    }

    @Test
    fun `create caches and returns the created type`() = runTest {
        val input = LinkFieldTypeInput(
            name = "Custom",
            protocol = "https://example.com/{value}",
            category = "other",
            icon = "mdiChat",
            position = 5
        )
        val created = type(
            id = "lft-9",
            name = "Custom",
            protocol = "https://example.com/{value}",
            category = "other",
            icon = "mdiChat",
            isDefault = false,
            position = 5
        )
        coEvery { apiClient.createLinkFieldType(input) } returns Result.success(created)

        val result = repository.create(input)

        assertTrue(result.isSuccess)
        assertEquals(created, result.getOrThrow())
        val stored = db.cachedLinkFieldTypeDao().getAll().single()
        assertEquals("lft-9", stored.id)
        assertEquals("Custom", stored.name)
        assertEquals("mdiChat", stored.icon)
        assertEquals(5, stored.position)
        coVerify { apiClient.createLinkFieldType(input) }
    }

    @Test
    fun `create failure returns the failure and caches nothing`() = runTest {
        val input = LinkFieldTypeInput(name = "Custom", protocol = "", category = "other")
        coEvery { apiClient.createLinkFieldType(input) } returns Result.failure(
            ApiError.Client(409, "Link field type already exists")
        )

        val result = repository.create(input)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is ApiError.Client)
        assertTrue(db.cachedLinkFieldTypeDao().getAll().isEmpty())
    }

    @Test
    fun `update replaces the cached row`() = runTest {
        db.cachedLinkFieldTypeDao().upsert(
            cached(id = "lft-1", name = "Discord", protocol = "", icon = null, position = 4)
        )
        val input = LinkFieldTypeInput(
            name = "X/Twitter",
            protocol = "https://x.com/{value}",
            category = "social",
            icon = "mdiTwitter",
            position = 11
        )
        val updated = type(
            id = "lft-1",
            name = "X/Twitter",
            protocol = "https://x.com/{value}",
            category = "social",
            icon = "mdiTwitter",
            isDefault = false,
            position = 11
        )
        coEvery { apiClient.updateLinkFieldType("lft-1", input) } returns Result.success(updated)

        val result = repository.update("lft-1", input)

        assertTrue(result.isSuccess)
        assertEquals(updated, result.getOrThrow())
        val stored = db.cachedLinkFieldTypeDao().getAll().single()
        assertEquals("X/Twitter", stored.name)
        assertEquals("https://x.com/{value}", stored.protocol)
        assertEquals("social", stored.category)
        assertEquals("mdiTwitter", stored.icon)
        assertEquals(false, stored.isDefault)
        assertEquals(11, stored.position)
        coVerify { apiClient.updateLinkFieldType("lft-1", input) }
    }

    @Test
    fun `failed update leaves the cached row untouched`() = runTest {
        db.cachedLinkFieldTypeDao().upsert(cached(id = "lft-1", name = "WhatsApp"))
        val input = LinkFieldTypeInput(name = "Renamed", protocol = "", category = "other")
        coEvery { apiClient.updateLinkFieldType("lft-1", input) } returns Result.failure(
            ApiError.Client(409, "Link field type already exists")
        )

        val result = repository.update("lft-1", input)

        assertTrue(result.isFailure)
        assertEquals("WhatsApp", db.cachedLinkFieldTypeDao().getAll().single().name)
    }

    @Test
    fun `delete removes the cached row`() = runTest {
        db.cachedLinkFieldTypeDao().upsert(cached(id = "lft-1"))
        coEvery { apiClient.deleteLinkFieldType("lft-1") } returns Result.success(Unit)

        val result = repository.delete("lft-1")

        assertTrue(result.isSuccess)
        assertTrue(db.cachedLinkFieldTypeDao().getAll().isEmpty())
    }

    @Test
    fun `failed delete keeps the cached row`() = runTest {
        db.cachedLinkFieldTypeDao().upsert(cached(id = "lft-1"))
        coEvery { apiClient.deleteLinkFieldType("lft-1") } returns Result.failure(
            ApiError.Client(404, "Not found")
        )

        val result = repository.delete("lft-1")

        assertTrue(result.isFailure)
        assertEquals(listOf("lft-1"), db.cachedLinkFieldTypeDao().getAll().map { it.id })
    }

    @Test
    fun `reorder replaces the cache from the response`() = runTest {
        db.cachedLinkFieldTypeDao().upsertAll(
            listOf(
                cached("lft-1", name = "WhatsApp", position = 1),
                cached("lft-2", name = "Discord", protocol = "", icon = null, position = 2),
                cached("stale", name = "Stale", position = 9)
            )
        )
        val reordered = listOf(
            type("lft-2", name = "Discord", protocol = "", icon = null, position = 0),
            type("lft-1", name = "WhatsApp", position = 1)
        )
        coEvery { apiClient.reorderLinkFieldTypes(listOf("lft-2", "lft-1")) } returns
            Result.success(LinkFieldTypesResponse(linkFieldTypes = reordered))

        val result = repository.reorder(listOf("lft-2", "lft-1"))

        assertTrue(result.isSuccess)
        assertEquals(reordered, result.getOrThrow())
        val stored = db.cachedLinkFieldTypeDao().getAll()
        assertEquals(listOf("lft-2", "lft-1"), stored.map { it.id })
        assertEquals(listOf(0, 1), stored.map { it.position })
        assertEquals(listOf("lft-2", "lft-1"), repository.observe().first().map { it.id })
        coVerify { apiClient.reorderLinkFieldTypes(listOf("lft-2", "lft-1")) }
    }

    @Test
    fun `failed reorder leaves the cache untouched`() = runTest {
        db.cachedLinkFieldTypeDao().upsertAll(
            listOf(
                cached("lft-1", name = "WhatsApp", position = 1),
                cached("lft-2", name = "Discord", protocol = "", icon = null, position = 2)
            )
        )
        coEvery { apiClient.reorderLinkFieldTypes(listOf("lft-2", "lft-1")) } returns
            Result.failure(ApiError.Client(400, "order must include every link field type"))

        val result = repository.reorder(listOf("lft-2", "lft-1"))

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is ApiError.Client)
        val stored = db.cachedLinkFieldTypeDao().getAll()
        assertEquals(listOf("lft-1", "lft-2"), stored.map { it.id })
        assertEquals(listOf(1, 2), stored.map { it.position })
    }
}

/**
 * Issue #3875: simulates the page closing right after the old two-step replacement's
 * delete. A single atomic replace bypasses [deleteAll] and commits the full list.
 */
private class CancelledAfterDeleteDao(private val delegate: CachedLinkFieldTypeDao) :
    CachedLinkFieldTypeDao() {
    override suspend fun upsertAll(items: List<CachedLinkFieldType>) = delegate.upsertAll(items)

    override suspend fun upsert(item: CachedLinkFieldType) = delegate.upsert(item)

    override suspend fun getAll(): List<CachedLinkFieldType> = delegate.getAll()

    override fun observeAll(): Flow<List<CachedLinkFieldType>> = delegate.observeAll()

    override suspend fun deleteById(id: String) = delegate.deleteById(id)

    override suspend fun deleteAll() {
        delegate.deleteAll()
        throw CancellationException("the contact page closed")
    }

    override suspend fun replaceAll(items: List<CachedLinkFieldType>) = delegate.replaceAll(items)
}
