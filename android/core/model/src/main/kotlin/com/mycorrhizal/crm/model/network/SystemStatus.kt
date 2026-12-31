package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/*
 * Admin system status (issue #3903), mirroring backend/controllers/system_status_controller.go
 * and web's `frontend/src/api/systemStatus.ts`. The snapshot is admin-only, instance-wide and
 * read-only; feature flags are booleans only and validation entries carry no offending values.
 * Status tokens stay plain strings so values from a newer server are preserved and shown as sent.
 */

/** GET /api/v1/admin/system-status — the composite operational snapshot. */
@JsonClass(generateAdapter = true)
data class SystemStatusResponse(
    val overall: String = "",
    val health: DeepHealth = DeepHealth(),
    val version: BuildInfo = BuildInfo(),
    val uptime: SystemStatusUptime = SystemStatusUptime(),
    val migration: SystemStatusMigration = SystemStatusMigration(),
    val config: SystemStatusConfig = SystemStatusConfig(),
    val database: SystemStatusDatabase = SystemStatusDatabase(),
    val storage: SystemStatusStorage = SystemStatusStorage(),
    val update: SystemStatusUpdate = SystemStatusUpdate(enabled = false)
)

/** One deep-health facet: its status word and an optional sanitized reason. */
@JsonClass(generateAdapter = true)
data class HealthCheckDetail(val status: String = "", val reason: String? = null)

/**
 * One background job's lock/stuck state. [lastRunAt] is when its last successful run ended. Until
 * its first successful run it is when its first run started. The server always sends it.
 */
@JsonClass(generateAdapter = true)
data class BackgroundJobStatus(
    val name: String = "",
    @Json(name = "last_run_at") val lastRunAt: String? = null,
    val locked: Boolean = false,
    val stuck: Boolean = false
)

/** The background-jobs facet plus every known job; the screen lists only locked or stuck ones. */
@JsonClass(generateAdapter = true)
data class BackgroundJobsCheck(
    val status: String = "",
    val reason: String? = null,
    val jobs: List<BackgroundJobStatus> = emptyList()
)

/**
 * Mirrors backend `services.DeepHealth`. [dataIntegrity] is optional: it is the sixth check the
 * server reports (and counts in [status]), absent on servers that predate it.
 */
@JsonClass(generateAdapter = true)
data class DeepHealth(
    val status: String = "",
    val database: HealthCheckDetail = HealthCheckDetail(),
    val migrations: HealthCheckDetail = HealthCheckDetail(),
    @Json(name = "integrity_check") val integrityCheck: HealthCheckDetail = HealthCheckDetail(),
    @Json(name = "data_integrity") val dataIntegrity: HealthCheckDetail? = null,
    @Json(name = "restore_drill") val restoreDrill: HealthCheckDetail = HealthCheckDetail(),
    @Json(name = "background_jobs") val backgroundJobs: BackgroundJobsCheck =
        BackgroundJobsCheck(),
    val integrations: Map<String, HealthCheckDetail> = emptyMap()
)

/** Mirrors backend `buildinfo.Info` — the running binary's identity. */
@JsonClass(generateAdapter = true)
data class BuildInfo(
    val version: String = "",
    val commit: String? = null,
    @Json(name = "build_date") val buildDate: String? = null
)

/** Process start and elapsed wall time since then (the server reports a duration). */
@JsonClass(generateAdapter = true)
data class SystemStatusUptime(
    @Json(name = "started_at") val startedAt: String = "",
    @Json(name = "uptime_seconds") val uptimeSeconds: Long = 0
)

/** The schema-version picture: applied/latest/pending counts and whether the last run was dirty. */
@JsonClass(generateAdapter = true)
data class SystemStatusMigration(
    val applied: Int = 0,
    val latest: Int = 0,
    val pending: Int = 0,
    val dirty: Boolean = false
)

/** One config validation finding: the variable's name plus a remediation message. */
@JsonClass(generateAdapter = true)
data class SystemStatusConfigValidation(val field: String = "", val message: String = "")

/** Live config read-back: validation findings and the enabled optional subsystems. */
@JsonClass(generateAdapter = true)
data class SystemStatusConfig(
    val validation: List<SystemStatusConfigValidation> = emptyList(),
    val features: Map<String, Boolean> = emptyMap()
)

/** SQLite operational facts withheld from the unauthenticated /health body. */
@JsonClass(generateAdapter = true)
data class SystemStatusDatabase(
    @Json(name = "sqlite_version") val sqliteVersion: String = "",
    @Json(name = "journal_mode") val journalMode: String = "",
    @Json(name = "wal_bytes") val walBytes: Long = 0
)

/** Free/total bytes of the filesystem holding the database file. */
@JsonClass(generateAdapter = true)
data class SystemStatusFilesystem(
    @Json(name = "free_bytes") val freeBytes: Long = 0,
    @Json(name = "total_bytes") val totalBytes: Long = 0
)

/** One configured storage directory's measured footprint. */
@JsonClass(generateAdapter = true)
data class DirectoryUsage(
    val path: String = "",
    val bytes: Long = 0,
    @Json(name = "file_count") val fileCount: Int = 0,
    val truncated: Boolean = false
)

/** Row count and on-disk bytes (full plus thumbnail) of one owner kind's images. */
@JsonClass(generateAdapter = true)
data class ImageKindUsage(val count: Long = 0, val bytes: Long = 0)

/** Splits [ImageUsage] by owner kind. */
@JsonClass(generateAdapter = true)
data class ImageByKind(
    val activity: ImageKindUsage = ImageKindUsage(),
    val note: ImageKindUsage = ImageKindUsage(),
    val contact: ImageKindUsage = ImageKindUsage()
)

/** Mirrors backend `services.ImageUsage` (ADR 0040): gallery images in total and by owner kind. */
@JsonClass(generateAdapter = true)
data class ImageUsage(
    val count: Long = 0,
    val bytes: Long = 0,
    @Json(name = "by_kind") val byKind: ImageByKind = ImageByKind()
)

/**
 * On-disk sizing and the storage-growth trend. The growth deltas, [projectedFullAt],
 * [usagePercent] and [threshold] are nullable: absent/null values are left out of the UI
 * rather than rendered as zero.
 */
@JsonClass(generateAdapter = true)
data class SystemStatusStorage(
    @Json(name = "database_bytes") val databaseBytes: Long = 0,
    val filesystem: SystemStatusFilesystem = SystemStatusFilesystem(),
    val directories: List<DirectoryUsage> = emptyList(),
    /** Null on servers older than v1.10. */
    val images: ImageUsage? = null,
    @Json(name = "growth_7d_bytes") val growth7dBytes: Long? = null,
    @Json(name = "growth_30d_bytes") val growth30dBytes: Long? = null,
    @Json(name = "growth_90d_bytes") val growth90dBytes: Long? = null,
    @Json(name = "projected_full_at") val projectedFullAt: String? = null,
    @Json(name = "usage_percent") val usagePercent: Int? = null,
    val threshold: String? = null
)

/**
 * Opt-in update-availability block. Only [enabled] is always sent; when the check is off or
 * no lookup succeeded the remaining fields are null/absent.
 */
@JsonClass(generateAdapter = true)
data class SystemStatusUpdate(
    val enabled: Boolean = false,
    val current: String? = null,
    val latest: String? = null,
    @Json(name = "update_available") val updateAvailable: Boolean? = null,
    @Json(name = "checked_at") val checkedAt: String? = null
)
