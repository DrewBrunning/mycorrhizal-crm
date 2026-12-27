package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedRelationshipEdge
import com.mycorrhizal.crm.model.network.RelationshipEdge
import com.mycorrhizal.crm.model.network.RelationshipEdgeInput
import com.mycorrhizal.crm.model.network.RelationshipEdgeStatuses
import com.mycorrhizal.crm.model.network.RelationshipEdgeTypes
import com.mycorrhizal.crm.model.network.RelationshipEdgesPage
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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
class RelationshipEdgeRepositoryImplTest {

    private lateinit var db: AppDatabase
    private lateinit var apiClient: ApiClient
    private lateinit var repository: RelationshipEdgeRepositoryImpl

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        apiClient = mockk()
        repository = RelationshipEdgeRepositoryImpl(
            apiClient,
            db.cachedRelationshipEdgeDao(),
            CacheSessionGuard()
        )
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `update caches the updated edge`() = runTest {
        val updated = RelationshipEdge(
            id = "e1",
            sourceId = "u1",
            targetId = "u2",
            type = RelationshipEdgeTypes.SPOUSE_OF,
            sensitivity = "private"
        )
        coEvery { apiClient.updateRelationshipEdge("e1", any()) } returns Result.success(updated)

        val result = repository.update(
            "e1",
            RelationshipEdgeInput(
                sourceId = "u1",
                targetId = "u2",
                type = RelationshipEdgeTypes.SPOUSE_OF,
                sensitivity = "private"
            )
        )

        assertTrue(result.isSuccess)
        val cached = db.cachedRelationshipEdgeDao().getById("e1")
        assertEquals(RelationshipEdgeTypes.SPOUSE_OF, cached?.type)
        assertEquals("private", cached?.sensitivity)
    }

    @Test
    fun `update failure leaves the cache untouched`() = runTest {
        coEvery { apiClient.updateRelationshipEdge("e1", any()) } returns Result.failure(
            ApiError.Client(404, "Relationship edge not found")
        )

        val result = repository.update(
            "e1",
            RelationshipEdgeInput(
                sourceId = "u1",
                targetId = "u2",
                type = RelationshipEdgeTypes.SPOUSE_OF
            )
        )

        assertTrue(result.isFailure)
        assertNull(db.cachedRelationshipEdgeDao().getById("e1"))
    }

    // --- T104 ---

    @Test
    fun `suggest maps the response to its suggested edges`() = runTest {
        val edges = listOf(
            RelationshipEdge(
                id = "e1",
                sourceId = "u1",
                targetId = "u2",
                type = RelationshipEdgeTypes.PARENT_OF,
                status = "suggested",
                source = "graph-inferred"
            )
        )
        coEvery { apiClient.suggestRelationshipEdges() } returns
            Result.success(
                com.mycorrhizal.crm.model.network.RelationshipSuggestionsResponse(
                    suggestedEdges = edges,
                    total = 1
                )
            )

        val result = repository.suggest()

        assertTrue(result.isSuccess)
        assertEquals(edges, result.getOrThrow())
    }

    @Test
    fun `suggest failure propagates`() = runTest {
        coEvery { apiClient.suggestRelationshipEdges() } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        val result = repository.suggest()

        assertTrue(result.isFailure)
    }

    // --- Coverage follow-up: full-resync, cache eviction and accept ---

    private fun cached(id: String, sourceId: String, targetId: String, status: String) =
        CachedRelationshipEdge(
            id = id,
            sourceId = sourceId,
            targetId = targetId,
            type = RelationshipEdgeTypes.RELATED_TO,
            status = status
        )

    @Test
    fun `listForContact replaces only the refreshed contact's cached edges`() = runTest {
        val dao = db.cachedRelationshipEdgeDao()
        dao.upsert(cached("e1", "c1", "c2", RelationshipEdgeStatuses.CONFIRMED))
        dao.upsert(cached("e2", "c2", "c3", RelationshipEdgeStatuses.CONFIRMED))
        dao.upsert(cached("e3", "c1", "c4", RelationshipEdgeStatuses.CONFIRMED))

        coEvery {
            apiClient.listRelationshipEdges("c1", null, null)
        } returns Result.success(
            RelationshipEdgesPage(
                relationshipEdges = listOf(
                    RelationshipEdge(
                        id = "e1",
                        sourceId = "c1",
                        targetId = "c9",
                        type = RelationshipEdgeTypes.FRIEND_OF
                    )
                )
            )
        )

        val result = repository.listForContact("c1", null, null)

        assertTrue(result.isSuccess)
        // The contact's stale edge is replaced by the refreshed row.
        assertEquals("c9", dao.getById("e1")?.targetId)
        // An edge that no longer touches c1 is wiped by the resync.
        assertNull(dao.getById("e3"))
        // Contact 2's edge (e2) survives a refresh of contact 1.
        assertEquals("c3", dao.getById("e2")?.targetId)
    }

    @Test
    fun `a failed listForContact refresh keeps the cache`() = runTest {
        val dao = db.cachedRelationshipEdgeDao()
        dao.upsert(cached("e1", "c1", "c2", RelationshipEdgeStatuses.CONFIRMED))
        coEvery {
            apiClient.listRelationshipEdges("c1", null, null)
        } returns Result.failure(ApiError.Client(500, "boom"))

        val result = repository.listForContact("c1", null, null)

        assertTrue(result.isFailure)
        assertEquals("c2", dao.getById("e1")?.targetId)
    }

    @Test
    fun `delete evicts the cached edge on success`() = runTest {
        val dao = db.cachedRelationshipEdgeDao()
        dao.upsert(cached("e1", "c1", "c2", RelationshipEdgeStatuses.CONFIRMED))
        coEvery { apiClient.deleteRelationshipEdge("e1") } returns Result.success(Unit)

        val result = repository.delete("e1")

        assertTrue(result.isSuccess)
        assertNull(dao.getById("e1"))
    }

    @Test
    fun `delete keeps the cached edge on failure`() = runTest {
        val dao = db.cachedRelationshipEdgeDao()
        dao.upsert(cached("e1", "c1", "c2", RelationshipEdgeStatuses.CONFIRMED))
        coEvery { apiClient.deleteRelationshipEdge("e1") } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        val result = repository.delete("e1")

        assertTrue(result.isFailure)
        assertEquals("c2", dao.getById("e1")?.targetId)
    }

    @Test
    fun `accept caches the confirmed status`() = runTest {
        val dao = db.cachedRelationshipEdgeDao()
        dao.upsert(cached("e1", "c1", "c2", RelationshipEdgeStatuses.SUGGESTED))
        coEvery { apiClient.acceptRelationshipEdge("e1") } returns Result.success(
            RelationshipEdge(
                id = "e1",
                sourceId = "c1",
                targetId = "c2",
                type = RelationshipEdgeTypes.RELATED_TO,
                status = RelationshipEdgeStatuses.CONFIRMED
            )
        )

        val result = repository.accept("e1")

        assertTrue(result.isSuccess)
        assertEquals(RelationshipEdgeStatuses.CONFIRMED, dao.getById("e1")?.status)
    }
}
