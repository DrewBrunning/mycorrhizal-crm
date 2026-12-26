package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedCircle
import com.mycorrhizal.crm.data.local.CachedCircleMember
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.CircleDetailResponse
import com.mycorrhizal.crm.model.network.CircleInput
import com.mycorrhizal.crm.model.network.CircleMember
import com.mycorrhizal.crm.model.network.CircleMemberInput
import com.mycorrhizal.crm.model.network.CircleTimelineItem
import com.mycorrhizal.crm.model.network.CircleTimelinePage
import com.mycorrhizal.crm.model.network.CirclesPage
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import io.mockk.spyk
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
class CircleRepositoryImplTest {

    private lateinit var db: AppDatabase
    private lateinit var apiClient: ApiClient
    private lateinit var repository: CircleRepositoryImpl

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        apiClient = mockk()
        repository = CircleRepositoryImpl(
            apiClient,
            db.cachedCircleDao(),
            db.cachedCircleMemberDao(),
            CacheSessionGuard()
        )
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `list mirrors the page into the cache`() = runTest {
        coEvery { apiClient.listCircles(cursor = null, limit = 20) } returns Result.success(
            CirclesPage(circles = listOf(Circle(id = "c1", name = "Friends")))
        )

        val result = repository.list(cursor = null, limit = 20)

        assertTrue(result.isSuccess)
        assertEquals(listOf("c1"), result.getOrThrow().map { it.id })
        assertEquals("Friends", db.cachedCircleDao().getById("c1")?.name)
    }

    @Test
    fun `list failure propagates without touching the cache`() = runTest {
        coEvery {
            apiClient.listCircles(
                cursor = null,
                limit = 20
            )
        } returns Result.failure(ApiError.Server(500, "boom"))

        val result = repository.list(cursor = null, limit = 20)

        assertTrue(result.isFailure)
        assertNull(db.cachedCircleDao().getById("c1"))
    }

    @Test
    fun `circlesForContact replaces the member mirror wholesale`() = runTest {
        // Seed a stale membership for a different circle that should be wiped by the full resync.
        db.cachedCircleMemberDao().upsertAll(
            listOf(CachedCircleMember(id = 99, circleId = "stale", memberVCardUid = "u1"))
        )
        coEvery {
            apiClient.listCircles(
                includeMembers = true,
                limit = 100
            )
        } returns Result.success(
            CirclesPage(
                circles = listOf(
                    Circle(id = "c1", name = "Friends"),
                    Circle(id = "c2", name = "Family")
                ),
                members = listOf(
                    CircleMember(id = 1, circleId = "c1", memberVCardUid = "u1"),
                    CircleMember(id = 2, circleId = "c2", memberVCardUid = "u2")
                )
            )
        )

        val result = repository.circlesForContact("u1")

        assertTrue(result.isSuccess)
        assertEquals(listOf("c1"), result.getOrThrow().map { it.id })
        assertTrue(db.cachedCircleMemberDao().getByCircleId("stale").isEmpty())
        assertEquals(1, db.cachedCircleMemberDao().getByCircleId("c1").size)
    }

    @Test
    fun `circlesForContact with a blank uid is a no-op`() = runTest {
        val result = repository.circlesForContact(" ")

        assertTrue(result.isSuccess)
        assertEquals(emptyList<Circle>(), result.getOrThrow())
    }

    @Test
    fun `getWithMembers replaces just that circle's members`() = runTest {
        coEvery { apiClient.getCircle("c1") } returns Result.success(
            CircleDetailResponse(
                circle = Circle(id = "c1", name = "Friends"),
                members = listOf(CircleMember(id = 1, circleId = "c1", memberVCardUid = "u1"))
            )
        )

        val result = repository.getWithMembers("c1")

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().members.size)
        assertEquals("Friends", db.cachedCircleDao().getById("c1")?.name)
    }

    // ---- Issue #2629: serve the mirror when the list read fails ----

    @Test
    fun `list failure serves flagged saved circles with colour and description`() = runTest {
        db.cachedCircleDao().upsertAll(
            listOf(
                CachedCircle(id = "c1", name = "Friends", description = "Close", color = "teal"),
                CachedCircle(id = "c2", name = "Family")
            )
        )
        coEvery { apiClient.listCircles(any(), any(), any()) } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))

        val result = repository.list()

        assertTrue(result.isSuccess)
        val circles = result.getOrThrow()
        assertEquals(listOf("Family", "Friends"), circles.map { it.name })
        assertTrue(circles.all { it.servedFromCache })
        val friends = circles.first { it.id == "c1" }
        assertEquals("Close", friends.description)
        assertEquals("teal", friends.color)
    }

    @Test
    fun `list failure with nothing saved still fails`() = runTest {
        coEvery { apiClient.listCircles(any(), any(), any()) } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))

        assertTrue(repository.list().isFailure)
    }

    @Test
    fun `list failure that is not connectivity is not papered over with saved circles`() = runTest {
        db.cachedCircleDao().upsert(CachedCircle(id = "c1", name = "Friends"))
        coEvery { apiClient.listCircles(any(), any(), any()) } returns
            Result.failure(ApiError.Client(403, "forbidden"))

        assertTrue(repository.list().isFailure)
    }

    @Test
    fun `list failure on a later page does not serve the saved first page`() = runTest {
        db.cachedCircleDao().upsert(CachedCircle(id = "c1", name = "Friends"))
        coEvery { apiClient.listCircles(any(), any(), any()) } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))

        assertTrue(repository.list(cursor = "next").isFailure)
    }

    @Test
    fun `list success is not flagged and keeps colour and description in the mirror`() = runTest {
        coEvery { apiClient.listCircles(any(), any(), any()) } returns Result.success(
            CirclesPage(
                circles = listOf(
                    Circle(id = "c1", name = "Friends", description = "Close", color = "teal")
                )
            )
        )

        val circles = repository.list().getOrThrow()

        assertTrue(circles.none { it.servedFromCache })
        val cached = db.cachedCircleDao().getById("c1")
        assertEquals("Close", cached?.description)
        assertEquals("teal", cached?.color)
    }

    @Test
    fun `a complete first page replaces the mirror so deleted circles drop out`() = runTest {
        db.cachedCircleDao().upsert(CachedCircle(id = "gone", name = "Deleted elsewhere"))
        coEvery { apiClient.listCircles(any(), any(), any()) } returns Result.success(
            CirclesPage(circles = listOf(Circle(id = "c1", name = "Friends")))
        )

        repository.list()

        assertNull(db.cachedCircleDao().getById("gone"))
        assertEquals("Friends", db.cachedCircleDao().getById("c1")?.name)
    }

    @Test
    fun `a first page with an empty next_cursor is complete and prunes the mirror`() = runTest {
        // Issue #4034: the backend's ListCircles marks the last page with "", not null.
        db.cachedCircleDao().upsert(CachedCircle(id = "gone", name = "Deleted elsewhere"))
        coEvery { apiClient.listCircles(any(), any(), any()) } returns Result.success(
            CirclesPage(circles = listOf(Circle(id = "c1", name = "Friends")), nextCursor = "")
        )

        repository.list()

        assertNull(db.cachedCircleDao().getById("gone"))
        assertEquals("Friends", db.cachedCircleDao().getById("c1")?.name)
    }

    @Test
    fun `a later last page keeps the circles from earlier pages`() = runTest {
        db.cachedCircleDao().upsert(CachedCircle(id = "c9", name = "On page one"))
        coEvery { apiClient.listCircles(any(), any(), any()) } returns Result.success(
            CirclesPage(circles = listOf(Circle(id = "c1", name = "Friends")), nextCursor = "")
        )

        repository.list(cursor = "page-two")

        assertEquals("On page one", db.cachedCircleDao().getById("c9")?.name)
    }

    @Test
    fun `a partial first page keeps the rest of the mirror`() = runTest {
        db.cachedCircleDao().upsert(CachedCircle(id = "c9", name = "On page two"))
        coEvery { apiClient.listCircles(any(), any(), any()) } returns Result.success(
            CirclesPage(
                circles = listOf(Circle(id = "c1", name = "Friends")),
                nextCursor = "more"
            )
        )

        repository.list()

        assertEquals("On page two", db.cachedCircleDao().getById("c9")?.name)
    }

    @Test
    fun `a failed write of a complete first page does not wipe the saved circles`() = runTest {
        db.cachedCircleDao().upsert(CachedCircle(id = "c1", name = "Friends", color = "teal"))
        val failingDao = spyk(db.cachedCircleDao())
        coEvery { failingDao.upsertAll(any()) } throws IllegalStateException("disk full")
        val repo = CircleRepositoryImpl(
            apiClient,
            failingDao,
            db.cachedCircleMemberDao(),
            CacheSessionGuard()
        )
        coEvery { apiClient.listCircles(any(), any(), any()) } returns Result.success(
            CirclesPage(circles = listOf(Circle(id = "c2", name = "Family")))
        )

        runCatching { repo.list() }

        assertEquals("teal", db.cachedCircleDao().getById("c1")?.color)
    }

    @Test
    fun `a complete empty first page clears the saved circles`() = runTest {
        db.cachedCircleDao().upsert(CachedCircle(id = "c1", name = "Friends"))
        coEvery { apiClient.listCircles(any(), any(), any()) } returns
            Result.success(CirclesPage(circles = emptyList()))

        assertTrue(repository.list().getOrThrow().isEmpty())

        assertTrue(db.cachedCircleDao().getAll().isEmpty())
    }

    @Test
    fun `a complete first page keeps rows it contains and refreshes their fields`() = runTest {
        db.cachedCircleDao().upsert(CachedCircle(id = "c1", name = "Old", color = "red"))
        coEvery { apiClient.listCircles(any(), any(), any()) } returns Result.success(
            CirclesPage(circles = listOf(Circle(id = "c1", name = "New", color = "teal")))
        )

        repository.list()

        assertEquals(
            listOf(CachedCircle(id = "c1", name = "New", color = "teal")),
            db.cachedCircleDao().getAll()
        )
    }

    @Test
    fun `create mirrors the created circle into the cache`() = runTest {
        coEvery { apiClient.createCircle(CircleInput(name = "Friends")) } returns Result.success(
            Circle(id = "c1", name = "Friends")
        )

        val result = repository.create("Friends")

        assertTrue(result.isSuccess)
        assertEquals("Friends", db.cachedCircleDao().getById("c1")?.name)
    }

    @Test
    fun `delete cascades to the cached circle and its members`() = runTest {
        db.cachedCircleDao().upsert(CachedCircle(id = "c1", name = "Friends"))
        db.cachedCircleMemberDao().upsertAll(
            listOf(CachedCircleMember(id = 1, circleId = "c1", memberVCardUid = "u1"))
        )
        coEvery { apiClient.deleteCircle("c1") } returns Result.success(Unit)

        val result = repository.delete("c1")

        assertTrue(result.isSuccess)
        assertNull(db.cachedCircleDao().getById("c1"))
        assertTrue(db.cachedCircleMemberDao().getByCircleId("c1").isEmpty())
    }

    @Test
    fun `delete failure leaves the cache untouched`() = runTest {
        db.cachedCircleDao().upsert(CachedCircle(id = "c1", name = "Friends"))
        coEvery {
            apiClient.deleteCircle(
                "c1"
            )
        } returns Result.failure(ApiError.Server(500, "boom"))

        val result = repository.delete("c1")

        assertTrue(result.isFailure)
        assertEquals("Friends", db.cachedCircleDao().getById("c1")?.name)
    }

    @Test
    fun `addMember upserts the new membership`() = runTest {
        coEvery {
            apiClient.addCircleMember(
                "c1",
                CircleMemberInput(memberVCardUid = "u1")
            )
        } returns Result.success(
            CircleMember(id = 1, circleId = "c1", memberVCardUid = "u1")
        )

        val result = repository.addMember("c1", "u1")

        assertTrue(result.isSuccess)
        assertEquals(1, db.cachedCircleMemberDao().getByCircleId("c1").size)
    }

    @Test
    fun `removeMember deletes the cached membership`() = runTest {
        db.cachedCircleMemberDao().upsertAll(
            listOf(CachedCircleMember(id = 1, circleId = "c1", memberVCardUid = "u1"))
        )
        coEvery { apiClient.removeCircleMember("c1", "u1") } returns Result.success(Unit)

        val result = repository.removeMember("c1", "u1")

        assertTrue(result.isSuccess)
        assertTrue(db.cachedCircleMemberDao().getByCircleId("c1").isEmpty())
    }

    @Test
    fun `update sends all three fields and mirrors the saved circle`() = runTest {
        val slot = slot<CircleInput>()
        coEvery { apiClient.updateCircle("c1", capture(slot)) } returns Result.success(
            Circle(id = "c1", name = "Family", description = "Close", color = "teal")
        )

        val result = repository.update("c1", "Family", "Close", "teal")

        assertEquals(
            CircleInput(name = "Family", description = "Close", color = "teal"),
            slot.captured
        )
        assertEquals("teal", result.getOrThrow().color)
        assertEquals("Family", db.cachedCircleDao().getById("c1")?.name)
    }

    @Test
    fun `update failure propagates and leaves the cache untouched`() = runTest {
        coEvery { apiClient.updateCircle("c1", any()) } returns
            Result.failure(ApiError.Server(500, "boom"))

        val result = repository.update("c1", "Family", "", "")

        assertTrue(result.isFailure)
        assertNull(db.cachedCircleDao().getById("c1"))
    }

    @Test
    fun `getTimeline passes the cursor through and returns the page`() = runTest {
        val page = CircleTimelinePage(
            items = listOf(
                CircleTimelineItem(type = "note", id = "1", date = "2026-09-01T00:00:00Z")
            ),
            nextCursor = "n2",
            memberCount = 4
        )
        coEvery { apiClient.getCircleTimeline("c1", "cur", 25) } returns Result.success(page)

        val result = repository.getTimeline("c1", "cur")

        assertEquals(page, result.getOrThrow())
    }

    @Test
    fun `getTimeline failure propagates`() = runTest {
        coEvery { apiClient.getCircleTimeline("c1", null, 25) } returns
            Result.failure(ApiError.Server(500, "boom"))

        assertTrue(repository.getTimeline("c1", null).isFailure)
    }
}
