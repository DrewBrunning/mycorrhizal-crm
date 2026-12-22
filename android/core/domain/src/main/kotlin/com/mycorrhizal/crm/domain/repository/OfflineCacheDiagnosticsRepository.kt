package com.mycorrhizal.crm.domain.repository

/** A surface with saved data for offline reads (ADR 0048). */
enum class OfflineCacheArea { NOTES, OCCASIONS, GIFTS }

/** How much of one area is saved on this device and when it was last updated. Never content. */
data class OfflineCacheAreaStats(
    val area: OfflineCacheArea,
    val rowCount: Int,
    /** ISO-8601 instant of the area's newest sync; null when nothing has been fully loaded. */
    val lastSyncedAt: String? = null
)

/** Counts and times of the offline mirror, for diagnostics. */
interface OfflineCacheDiagnosticsRepository {
    suspend fun stats(): List<OfflineCacheAreaStats>
}
