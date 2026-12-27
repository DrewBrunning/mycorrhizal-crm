package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedCircle
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.CirclesPage
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Issue #3899, TC8: every page of circles. `list()` returns one page without its cursor, so a
 * caller cannot ask for the next one; `listAll()` follows the cursors. The server marks the last
 * page with an empty `next_cursor`, not a missing one (ListCircles in backend/controllers).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CircleRepositoryListAllTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: CircleRepository
    private val apiClient = mockk<ApiClient>()

    /** The cursor of every request, in order. */
    private val requested = mutableListOf<String?>()

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repository =
            CircleRepositoryImpl(
                apiClient,
                db.cachedCircleDao(),
                db.cachedCircleMemberDao(),
                CacheSessionGuard()
            )
    }

    @After
    fun teardown() = db.close()

    private fun circles(numbers: IntRange) =
        numbers.map { Circle(id = "c$it", name = "Circle $it") }

    /** Any other cursor, such as the empty one, fails the test instead of looping. */
    private fun page(cursor: String?, answer: Result<CirclesPage>) {
        coEvery { apiClient.listCircles(cursor = cursor, limit = any(), includeMembers = false) }
            .coAnswers {
                requested += cursor
                answer
            }
    }

    private fun page(cursor: String?, circles: List<Circle>, next: String?) =
        page(cursor, Result.success(CirclesPage(circles = circles, nextCursor = next)))

    @Test
    fun `TC8 listAll requests every page and returns all circles in order`() = runTest {
        page(cursor = null, circles(1..100), next = "page-2")
        page(cursor = "page-2", circles(101..200), next = "page-3")
        page(cursor = "page-3", circles(201..250), next = "")

        assertEquals(circles(1..250), repository.listAll().getOrThrow())
        assertEquals(listOf(null, "page-2", "page-3"), requested)
    }

    @Test
    fun `listAll stops after a single page, with an empty or a missing next cursor`() = runTest {
        listOf("", null).forEach { end ->
            requested.clear()
            page(cursor = null, circles(1..3), next = end)

            assertEquals(circles(1..3), repository.listAll().getOrThrow())
            assertEquals(listOf<String?>(null), requested)
        }
    }

    @Test
    fun `listAll of an account without circles is empty`() = runTest {
        page(cursor = null, emptyList(), next = "")

        assertEquals(emptyList<Circle>(), repository.listAll().getOrThrow())
    }

    @Test
    fun `TC8 a later page that fails fails listAll instead of returning a part`() = runTest {
        listOf(ApiError.Server(500, "boom"), ApiError.Network(IOException("offline")))
            .forEach { error ->
                page(cursor = null, circles(1..100), next = "page-2")
                page(cursor = "page-2", Result.failure(error))

                assertSame(error, repository.listAll().exceptionOrNull())
            }
    }

    @Test
    fun `a refused first page fails listAll even when circles are saved on the phone`() = runTest {
        db.cachedCircleDao().upsert(CachedCircle(id = "c1", name = "Circle 1"))
        val error = ApiError.Client(403, "forbidden")
        page(cursor = null, Result.failure(error))

        assertSame(error, repository.listAll().exceptionOrNull())
    }

    @Test
    fun `listAll saves the circles of every page for offline use`() = runTest {
        page(cursor = null, circles(1..100), next = "page-2")
        page(cursor = "page-2", circles(101..150), next = "")

        assertTrue(repository.listAll().isSuccess)

        assertEquals(
            circles(1..150).map { it.id }.toSet(),
            db.cachedCircleDao().getAll().map { it.id }.toSet()
        )
    }
}
