package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CacheSurfaces
import com.mycorrhizal.crm.data.local.CacheSyncStateDao
import com.mycorrhizal.crm.data.local.CachedGiftDao
import com.mycorrhizal.crm.data.local.CachedNoteDao
import com.mycorrhizal.crm.data.local.CachedOccasionEventDao
import com.mycorrhizal.crm.domain.repository.OfflineCacheArea
import com.mycorrhizal.crm.domain.repository.OfflineCacheAreaStats
import com.mycorrhizal.crm.domain.repository.OfflineCacheDiagnosticsRepository
import java.time.Instant
import javax.inject.Inject

/** Row counts from the mirror tables and the newest sync time of each area. */
class OfflineCacheDiagnosticsRepositoryImpl @Inject constructor(
    private val noteDao: CachedNoteDao,
    private val eventDao: CachedOccasionEventDao,
    private val giftDao: CachedGiftDao,
    private val syncStateDao: CacheSyncStateDao
) : OfflineCacheDiagnosticsRepository {

    override suspend fun stats(): List<OfflineCacheAreaStats> {
        val states = syncStateDao.getAll()

        fun newest(surface: String, extra: List<String> = emptyList()): String? =
            (states.filter { it.surface == surface }.mapNotNull { it.lastSyncedAt } + extra)
                .maxByOrNull { instantOrNull(it) ?: Instant.MIN }

        return listOf(
            OfflineCacheAreaStats(
                OfflineCacheArea.NOTES,
                noteDao.count(),
                newest(CacheSurfaces.NOTES)
            ),
            OfflineCacheAreaStats(
                OfflineCacheArea.OCCASIONS,
                eventDao.count(),
                // A visit to one event refreshes its roster without a list sync.
                newest(CacheSurfaces.OCCASION_EVENTS, eventDao.getRosterSyncTimes())
            ),
            OfflineCacheAreaStats(
                OfflineCacheArea.GIFTS,
                giftDao.count(),
                newest(CacheSurfaces.GIFTS)
            )
        )
    }
}
