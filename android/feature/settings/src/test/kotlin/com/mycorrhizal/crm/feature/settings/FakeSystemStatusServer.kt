package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.SystemStatusRepository
import com.mycorrhizal.crm.model.network.BackgroundJobStatus
import com.mycorrhizal.crm.model.network.BackgroundJobsCheck
import com.mycorrhizal.crm.model.network.BuildInfo
import com.mycorrhizal.crm.model.network.DeepHealth
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.HealthCheckDetail
import com.mycorrhizal.crm.model.network.ImageByKind
import com.mycorrhizal.crm.model.network.ImageKindUsage
import com.mycorrhizal.crm.model.network.ImageUsage
import com.mycorrhizal.crm.model.network.SystemStatusConfig
import com.mycorrhizal.crm.model.network.SystemStatusDatabase
import com.mycorrhizal.crm.model.network.SystemStatusFilesystem
import com.mycorrhizal.crm.model.network.SystemStatusMigration
import com.mycorrhizal.crm.model.network.SystemStatusResponse
import com.mycorrhizal.crm.model.network.SystemStatusStorage
import com.mycorrhizal.crm.model.network.SystemStatusUpdate
import com.mycorrhizal.crm.model.network.SystemStatusUptime
import com.mycorrhizal.crm.network.ApiError
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred

/**
 * Issue #3903: a server's operational snapshot, answering like GetSystemStatus in
 * backend/controllers/system_status_controller.go.
 */
internal class FakeSystemStatusServer(var status: SystemStatusResponse = healthy) :
    SystemStatusRepository {

    var error: ApiError? = null

    /** What each request was going to be answered with, in the order they were sent. */
    val snapshots = mutableListOf<SystemStatusResponse>()

    val requests get() = snapshots.size

    /** One per coming request, in order; that request waits for it. */
    val gates = ArrayDeque<CompletableDeferred<Unit>>()

    fun viewModel() = SystemStatusViewModel(this)

    /** The answer is that of the moment of asking, however late it arrives. */
    override suspend fun get(): Result<SystemStatusResponse> {
        val answer = status
        val failure = error
        snapshots += answer
        gates.removeFirstOrNull()?.await()
        return if (failure != null) Result.failure(failure) else Result.success(answer)
    }

    companion object {
        /** English developer text that must never reach the screen. */
        const val RAW_SERVER_TEXT = "raw server text"

        private val ok = HealthCheckDetail(status = "ok", reason = null)

        /** A server with nothing to report and a storage history of 90 days. */
        val healthy = SystemStatusResponse(
            overall = "healthy",
            health = DeepHealth(
                status = "healthy",
                database = ok,
                migrations = ok,
                integrityCheck = ok,
                restoreDrill = HealthCheckDetail(status = "not_configured", reason = null),
                backgroundJobs = BackgroundJobsCheck(
                    status = "ok",
                    reason = null,
                    jobs = listOf(job("reminders", lastRunAt = "2026-12-21T19:00:00Z"))
                ),
                integrations = emptyMap()
            ),
            version = BuildInfo(
                version = "v1.10.0",
                commit = "abc123",
                buildDate = "2026-12-20T02:03:04Z"
            ),
            uptime = SystemStatusUptime(
                startedAt = "2026-12-21T19:05:42Z",
                uptimeSeconds = 90_061
            ),
            migration = SystemStatusMigration(
                applied = 57,
                latest = 57,
                pending = 0,
                dirty = false
            ),
            config = SystemStatusConfig(
                validation = emptyList(),
                features = mapOf("carddav" to true, "oidc" to false)
            ),
            database = SystemStatusDatabase(
                sqliteVersion = "3.45.1",
                journalMode = "wal",
                walBytes = 4096
            ),
            storage = SystemStatusStorage(
                databaseBytes = 1_610_612_736,
                filesystem = SystemStatusFilesystem(
                    freeBytes = 68_719_476_736,
                    totalBytes = 107_374_182_400
                ),
                directories = emptyList(),
                growth7dBytes = 7_340_032,
                growth30dBytes = 31_457_280,
                growth90dBytes = 94_371_840,
                projectedFullAt = "2027-03-15T02:30:00Z",
                usagePercent = 36,
                threshold = "ok"
            ),
            update = SystemStatusUpdate(
                enabled = false,
                current = null,
                latest = null,
                updateAvailable = null,
                checkedAt = null
            )
        )

        /** The update check found version 1.11.0. */
        val outdated = healthy.copy(
            update = SystemStatusUpdate(
                enabled = true,
                current = "1.10.0",
                latest = "1.11.0",
                updateAvailable = true,
                checkedAt = "2026-12-22T18:00:00Z"
            )
        )

        /** Images of every owner kind (issue #4456); [healthy] is a server without the field. */
        val images = ImageUsage(
            count = 12,
            bytes = 4_194_304,
            byKind = ImageByKind(
                activity = ImageKindUsage(count = 3, bytes = 1_048_576),
                note = ImageKindUsage(count = 2, bytes = 524_288),
                contact = ImageKindUsage(count = 7, bytes = 2_621_440)
            )
        )

        fun job(
            name: String,
            lastRunAt: String? = null,
            locked: Boolean = false,
            stuck: Boolean = false
        ) = BackgroundJobStatus(
            name = name,
            lastRunAt = lastRunAt,
            locked = locked,
            stuck = stuck
        )

        fun SystemStatusResponse.withHealth(change: DeepHealth.() -> DeepHealth) =
            copy(health = health.change())

        fun SystemStatusResponse.withJobs(vararg jobs: BackgroundJobStatus) = withHealth {
            copy(backgroundJobs = backgroundJobs.copy(jobs = jobs.toList()))
        }

        fun SystemStatusResponse.withStorage(
            change: SystemStatusStorage.() -> SystemStatusStorage
        ) = copy(storage = storage.change())

        fun noConnection(): ApiError = ApiError.Network(IOException("offline"))

        fun serverError(): ApiError = ApiError.Server(500, RAW_SERVER_TEXT)

        fun notAnAdmin(): ApiError = ApiError.Client(
            403,
            RAW_SERVER_TEXT,
            ErrorReason(ErrorReasonCode.ADMIN_ACCESS_REQUIRED, emptyMap())
        )
    }
}
