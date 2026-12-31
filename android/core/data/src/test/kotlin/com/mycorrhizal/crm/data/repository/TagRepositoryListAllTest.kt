package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedTag
import com.mycorrhizal.crm.domain.repository.TagRepository
import com.mycorrhizal.crm.model.network.Tag
import com.mycorrhizal.crm.model.network.TagsPage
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
 * Issue #4438: every page of tags, the tag equivalent of [CircleRepositoryListAllTest]. `list()`
 * returns one page without its cursor, so a caller cannot ask for the next one. The server marks
 * the last page with an empty `next_cursor`, not a missing one (ListTags in backend/controllers).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TagRepositoryListAllTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: TagRepository
    private val apiClient = mockk<ApiClient>()

    /** The cursor of every request, in order. */
    private val requested = mutableListOf<String?>()

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repository =
            TagRepositoryImpl(
                apiClient,
                db.cachedTagDao(),
                db.cachedContactTagDao(),
                CacheSessionGuard()
            )
    }

    @After
    fun teardown() = db.close()

    private fun tags(numbers: IntRange) = numbers.map { Tag(id = "t$it", name = "Tag $it") }

    /** Any other cursor, such as the empty one, fails the test instead of looping. */
    private fun page(cursor: String?, answer: Result<TagsPage>) {
        coEvery { apiClient.listTags(cursor = cursor, limit = any(), includeContacts = false) }
            .coAnswers {
                requested += cursor
                answer
            }
    }

    private fun page(cursor: String?, tags: List<Tag>, next: String?) =
        page(cursor, Result.success(TagsPage(tags = tags, nextCursor = next)))

    @Test
    fun `listAll requests every page and returns all tags in order`() = runTest {
        page(cursor = null, tags(1..100), next = "page-2")
        page(cursor = "page-2", tags(101..200), next = "page-3")
        page(cursor = "page-3", tags(201..250), next = "")

        assertEquals(tags(1..250), repository.listAll().getOrThrow())
        assertEquals(listOf(null, "page-2", "page-3"), requested)
    }

    @Test
    fun `listAll stops after a single page, with an empty or a missing next cursor`() = runTest {
        listOf("", null).forEach { end ->
            requested.clear()
            page(cursor = null, tags(1..3), next = end)

            assertEquals(tags(1..3), repository.listAll().getOrThrow())
            assertEquals(listOf<String?>(null), requested)
        }
    }

    @Test
    fun `listAll of an account without tags is empty`() = runTest {
        page(cursor = null, emptyList(), next = "")

        assertEquals(emptyList<Tag>(), repository.listAll().getOrThrow())
    }

    @Test
    fun `a later page that fails fails listAll instead of returning a part`() = runTest {
        listOf(ApiError.Server(500, "boom"), ApiError.Network(IOException("offline")))
            .forEach { error ->
                page(cursor = null, tags(1..100), next = "page-2")
                page(cursor = "page-2", Result.failure(error))

                assertSame(error, repository.listAll().exceptionOrNull())
            }
    }

    @Test
    fun `a refused first page fails listAll even when tags are saved on the phone`() = runTest {
        db.cachedTagDao().upsert(CachedTag(id = "t1", name = "Tag 1"))
        val error = ApiError.Client(403, "forbidden")
        page(cursor = null, Result.failure(error))

        assertSame(error, repository.listAll().exceptionOrNull())
    }

    @Test
    fun `a complete walk drops cached tags the server no longer has`() = runTest {
        db.cachedTagDao().upsert(CachedTag(id = "gone", name = "Deleted"))
        page(cursor = null, tags(1..2), next = "")

        assertTrue(repository.listAll().isSuccess)

        assertEquals(setOf("t1", "t2"), db.cachedTagDao().getAll().map { it.id }.toSet())
    }

    @Test
    fun `a repeated cursor fails listAll instead of looping`() = runTest {
        page(cursor = null, tags(1..100), next = "page-2")
        page(cursor = "page-2", tags(101..200), next = "page-2")

        assertTrue(repository.listAll().exceptionOrNull() is ApiError.Parse)
    }

    @Test
    fun `listAll saves the tags of every page for offline use`() = runTest {
        page(cursor = null, tags(1..100), next = "page-2")
        page(cursor = "page-2", tags(101..150), next = "")

        assertTrue(repository.listAll().isSuccess)

        assertEquals(
            tags(1..150).map { it.id }.toSet(),
            db.cachedTagDao().getAll().map { it.id }.toSet()
        )
    }
}
