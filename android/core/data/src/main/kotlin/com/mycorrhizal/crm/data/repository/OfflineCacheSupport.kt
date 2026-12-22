package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CacheSyncState
import com.mycorrhizal.crm.data.local.SyncStateAccess
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

/** Page size for the list crawls that reconcile a mirror (the server's maximum). */
internal const val CRAWL_PAGE_SIZE = 100

/**
 * A server timestamp as an instant, or null. Server strings differ in fraction length and offset,
 * so they cannot be ordered as text.
 */
internal fun instantOrNull(value: String?): Instant? = value?.let {
    try {
        OffsetDateTime.parse(it).toInstant()
    } catch (_: DateTimeParseException) {
        try {
            LocalDate.parse(it).atStartOfDay(ZoneOffset.UTC).toInstant()
        } catch (_: DateTimeParseException) {
            null
        }
    }
}

/** Stamp one scope as fully synced now. */
internal suspend fun SyncStateAccess.recordSuccess(
    surface: String,
    scope: String,
    now: Instant,
    rowCount: Int,
    approxBytes: Long
) {
    val stamp = now.toString()
    upsertSyncState(
        CacheSyncState(
            surface = surface,
            scope = scope,
            lastSyncedAt = stamp,
            lastAttemptAt = stamp,
            lastResult = "success",
            rowCount = rowCount,
            approxBytes = approxBytes
        )
    )
}

/** Note an attempt that did not sync, leaving the scope's last-synced time alone. */
internal suspend fun SyncStateAccess.recordAttempt(
    surface: String,
    scope: String,
    result: String,
    now: Instant,
    rowCount: Int,
    approxBytes: Long
) {
    val existing = getSyncState(surface, scope) ?: CacheSyncState(surface = surface, scope = scope)
    upsertSyncState(
        existing.copy(
            lastAttemptAt = now.toString(),
            lastResult = result,
            rowCount = rowCount,
            approxBytes = approxBytes
        )
    )
}

/** The newest sync among [scopes]: each scope listed must cover the data being shown. */
internal suspend fun SyncStateAccess.lastSyncedAt(surface: String, vararg scopes: String): String? =
    scopes.mapNotNull { getSyncState(surface, it)?.lastSyncedAt }
        .maxByOrNull { instantOrNull(it) ?: Instant.MIN }
