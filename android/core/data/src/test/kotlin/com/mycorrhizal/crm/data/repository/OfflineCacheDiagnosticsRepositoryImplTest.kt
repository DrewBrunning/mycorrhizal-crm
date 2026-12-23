package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheScopes
import com.mycorrhizal.crm.data.local.CacheSurfaces
import com.mycorrhizal.crm.data.local.CacheSyncState
import com.mycorrhizal.crm.data.local.CachedGift
import com.mycorrhizal.crm.data.local.CachedNote
import com.mycorrhizal.crm.data.local.CachedOccasionEvent
import com.mycorrhizal.crm.domain.repository.OfflineCacheArea
import com.mycorrhizal.crm.domain.repository.OfflineCacheAreaStats
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #3361 S7: per-area row counts and last update, never content. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineCacheDiagnosticsRepositoryImplTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: OfflineCacheDiagnosticsRepositoryImpl

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repository = OfflineCacheDiagnosticsRepositoryImpl(
            db.cachedNoteDao(),
            db.cachedOccasionEventDao(),
            db.cachedGiftDao(),
            db.cacheSyncStateDao()
        )
    }

    @After
    fun teardown() {
        db.close()
    }

    private suspend fun synced(surface: String, scope: String, at: String) {
        db.cacheSyncStateDao().upsert(
            CacheSyncState(surface = surface, scope = scope, lastSyncedAt = at)
        )
    }

    @Test
    fun `counts rows and reports each area's newest sync`() = runTest {
        db.cachedNoteDao().upsertAll(listOf(CachedNote(id = 1), CachedNote(id = 2)))
        db.cachedGiftDao().upsert(CachedGift(id = "g1", entityId = "c1"))
        db.cachedOccasionEventDao().upsert(
            CachedOccasionEvent(id = "e1", rosterSyncedAt = "2026-12-19T00:00:00Z")
        )
        synced(CacheSurfaces.NOTES, CacheScopes.ALL, "2026-12-01T00:00:00Z")
        synced(CacheSurfaces.NOTES, CacheScopes.contact(5), "2026-12-02T00:00:00Z")
        synced(CacheSurfaces.OCCASION_EVENTS, CacheScopes.ALL, "2026-12-03T00:00:00Z")

        assertEquals(
            listOf(
                OfflineCacheAreaStats(OfflineCacheArea.NOTES, 2, "2026-12-02T00:00:00Z"),
                OfflineCacheAreaStats(OfflineCacheArea.OCCASIONS, 1, "2026-12-19T00:00:00Z"),
                OfflineCacheAreaStats(OfflineCacheArea.GIFTS, 1, null)
            ),
            repository.stats()
        )
    }
}
