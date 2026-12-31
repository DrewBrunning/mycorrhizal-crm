package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.BackgroundJobStatus
import com.mycorrhizal.crm.model.network.BackgroundJobsCheck
import com.mycorrhizal.crm.model.network.BuildInfo
import com.mycorrhizal.crm.model.network.DeepHealth
import com.mycorrhizal.crm.model.network.DirectoryUsage
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.HealthCheckDetail
import com.mycorrhizal.crm.model.network.ImageByKind
import com.mycorrhizal.crm.model.network.ImageKindUsage
import com.mycorrhizal.crm.model.network.ImageUsage
import com.mycorrhizal.crm.model.network.SystemStatusConfig
import com.mycorrhizal.crm.model.network.SystemStatusConfigValidation
import com.mycorrhizal.crm.model.network.SystemStatusDatabase
import com.mycorrhizal.crm.model.network.SystemStatusFilesystem
import com.mycorrhizal.crm.model.network.SystemStatusMigration
import com.mycorrhizal.crm.model.network.SystemStatusResponse
import com.mycorrhizal.crm.model.network.SystemStatusStorage
import com.mycorrhizal.crm.model.network.SystemStatusUpdate
import com.mycorrhizal.crm.model.network.SystemStatusUptime
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Issue #3903: the wire contract of GET /admin/system-status, against the real Moshi adapters.
 * Bodies and status codes are those of backend/controllers/system_status_controller.go and
 * backend/middleware/admin.go. TC numbers are the ticket's.
 */
class SystemStatusApiClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: ApiClient

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(
                BaseUrlInterceptor(BaseUrlProvider { server.url("/").toString().trimEnd('/') })
            )
            .build()
        client = ApiClient(okHttp, MoshiProvider.get())
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun answer(body: String, code: Int = 200) =
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    @Test
    fun `TC1 every field of a full response is parsed`() = runBlocking {
        answer(FULL_JSON)

        val status = client.getSystemStatus().getOrThrow()

        // One section at a time, so a failure names the field's section.
        assertEquals("degraded", status.overall)
        assertEquals(full.health, status.health)
        assertEquals(full.version, status.version)
        assertEquals(full.uptime, status.uptime)
        assertEquals(full.migration, status.migration)
        assertEquals(full.config, status.config)
        assertEquals(full.database, status.database)
        assertEquals(full.storage, status.storage)
        assertEquals(full.update, status.update)
        assertEquals(full, status)
    }

    @Test
    fun `TC1 it is one plain GET of the admin path`() = runBlocking {
        answer(FULL_JSON)

        client.getSystemStatus().getOrThrow()

        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/admin/system-status", request.path)
        assertEquals(0, request.bodySize)
    }

    @Test
    fun `TC2 a response without any optional field parses to nulls and an empty job list`() =
        runBlocking {
            answer(MINIMAL_JSON)

            assertEquals(minimal, client.getSystemStatus().getOrThrow())
        }

    @Test
    fun `TC2 the nulls of a server without storage history are the same as missing fields`() =
        runBlocking {
            // Go sends these five as null, not absent; the threshold is then a plain "ok".
            answer(
                MINIMAL_JSON.replace(
                    "\"directories\":[]",
                    """"directories":[],"growth_7d_bytes":null,"growth_30d_bytes":null,
                    "growth_90d_bytes":null,"projected_full_at":null,"usage_percent":null,
                    "threshold":"ok""""
                )
            )

            assertEquals(
                minimal.copy(storage = minimal.storage.copy(threshold = "ok")),
                client.getSystemStatus().getOrThrow()
            )
        }

    @Test
    fun `an update check that found nothing leaves the rest of the block null`() = runBlocking {
        // update_available has omitempty, so false is never sent.
        answer(
            MINIMAL_JSON.replace(
                "\"update\":{\"enabled\":false}",
                "\"update\":{\"enabled\":true,\"current\":\"v1.10.0\"}"
            )
        )

        assertEquals(
            SystemStatusUpdate(
                enabled = true,
                current = "v1.10.0",
                latest = null,
                updateAvailable = null,
                checkedAt = null
            ),
            client.getSystemStatus().getOrThrow().update
        )
    }

    @Test
    fun `TC3 values of a newer server are kept as they are`() = runBlocking {
        answer(
            MINIMAL_JSON
                .replace("\"overall\":\"healthy\"", "\"overall\":\"on_fire\",\"novel\":{\"a\":[1]}")
                .replace("\"database\":{\"status\":\"ok\"}", "\"database\":{\"status\":\"tired\"}")
                .replace(
                    "\"integrations\":{}",
                    "\"integrations\":{\"carrier_pigeon\":{\"status\":\"lost\",\"reason\":\"fog\"}}"
                )
                .replace("\"features\":{}", "\"features\":{\"time_travel\":true,\"oidc\":false}")
                .replace(
                    "\"directories\":[]",
                    "\"directories\":[],\"threshold\":\"overflowing\""
                )
        )

        val status = client.getSystemStatus().getOrThrow()

        assertEquals("on_fire", status.overall)
        assertEquals("tired", status.health.database.status)
        assertEquals(
            mapOf("carrier_pigeon" to HealthCheckDetail("lost", "fog")),
            status.health.integrations
        )
        assertEquals(mapOf("time_travel" to true, "oidc" to false), status.config.features)
        assertEquals("overflowing", status.storage.threshold)
    }

    @Test
    fun `the sixth data-integrity check is parsed when present and null when absent`() =
        runBlocking {
            // Issue #3903 decision: the server counts data_integrity in the overall roll-up, so
            // the client must carry the optional sixth facet without requiring older servers to send it.
            answer(FULL_JSON)
            assertEquals(
                HealthCheckDetail("ok", null),
                client.getSystemStatus().getOrThrow().health.dataIntegrity
            )
            answer(MINIMAL_JSON)
            assertNull(client.getSystemStatus().getOrThrow().health.dataIntegrity)
        }

    @Test
    fun `sizes above 2 to the 31 and a shrinking database keep their value`() = runBlocking {
        answer(
            MINIMAL_JSON
                .replace("\"wal_bytes\":0", "\"wal_bytes\":2147483648")
                .replace("\"database_bytes\":0", "\"database_bytes\":9007199254740993")
                .replace(
                    "\"directories\":[]",
                    "\"directories\":[],\"growth_30d_bytes\":-4294967296"
                )
        )

        val status = client.getSystemStatus().getOrThrow()

        assertEquals(2_147_483_648L, status.database.walBytes)
        // Not a value a double can hold, so a detour over one would show.
        assertEquals(9_007_199_254_740_993L, status.storage.databaseBytes)
        assertEquals(-4_294_967_296L, status.storage.growth30dBytes)
    }

    @Test
    fun `someone who is not an admin gets the refusal with its reason`() = runBlocking {
        answer(
            """{"error":{"code":"FORBIDDEN","message":"Admin access required",
                "reason_code":"admin_access_required"},"request_id":"req-1"}""",
            code = 403
        )

        val error = client.getSystemStatus().exceptionOrNull()

        assertTrue("was $error", error is ApiError.Client)
        error as ApiError.Client
        assertEquals(403, error.code)
        assertEquals(ErrorReasonCode.ADMIN_ACCESS_REQUIRED, error.reason?.code)
    }

    private companion object {
        /** Every field differs from its default and from its neighbours. */
        val FULL_JSON = """
            {
              "overall": "degraded",
              "health": {
                "status": "unhealthy",
                "database": {"status": "ok", "reason": "r-database"},
                "migrations": {"status": "degraded", "reason": "r-migrations"},
                "integrity_check": {"status": "unhealthy", "reason": "r-integrity"},
                "data_integrity": {"status": "ok"},
                "restore_drill": {"status": "not_configured", "reason": "r-restore"},
                "background_jobs": {
                  "status": "degraded",
                  "reason": "r-jobs",
                  "jobs": [
                    {"name": "reminders", "last_run_at": "2026-12-21T04:05:06Z",
                     "locked": true, "stuck": true},
                    {"name": "backup", "locked": true, "stuck": false}
                  ]
                },
                "integrations": {
                  "email": {"status": "ok"},
                  "oidc": {"status": "degraded", "reason": "unreachable"}
                }
              },
              "version": {"version": "v1.10.0", "commit": "abc123",
                "build_date": "2026-12-20T01:02:03Z"},
              "uptime": {"started_at": "2026-12-21T10:00:00Z", "uptime_seconds": 90061},
              "migration": {"applied": 42, "latest": 43, "pending": 1, "dirty": true},
              "config": {
                "validation": [{"field": "SMTP_HOST", "message": "SMTP_HOST is empty"}],
                "features": {"carddav": true, "caldav": false, "oidc": true, "email": false,
                  "metrics": true, "db_integrity_check": false, "db_restore_drill": true}
              },
              "database": {"sqlite_version": "3.45.1", "journal_mode": "wal", "wal_bytes": 4096},
              "storage": {
                "database_bytes": 1048576,
                "filesystem": {"free_bytes": 68719476736, "total_bytes": 107374182400},
                "directories": [
                  {"path": "/data/photos", "bytes": 2048, "file_count": 12, "truncated": false},
                  {"path": "/data/files", "bytes": 3221225472, "file_count": 300, "truncated": true}
                ],
                "images": {"count": 1, "bytes": 2, "by_kind": {"contact": {"count": 1, "bytes": 2}}},
                "growth_7d_bytes": 7340032,
                "growth_30d_bytes": 31457280,
                "growth_90d_bytes": 94371840,
                "projected_full_at": "2027-03-15T02:30:00Z",
                "usage_percent": 36,
                "threshold": "warning"
              },
              "update": {"enabled": true, "current": "v1.10.0", "latest": "v1.11.0",
                "update_available": true, "checked_at": "2026-12-22T08:09:10Z"}
            }
        """.trimIndent()

        val full = SystemStatusResponse(
            overall = "degraded",
            health = DeepHealth(
                status = "unhealthy",
                database = HealthCheckDetail("ok", "r-database"),
                migrations = HealthCheckDetail("degraded", "r-migrations"),
                integrityCheck = HealthCheckDetail("unhealthy", "r-integrity"),
                dataIntegrity = HealthCheckDetail("ok", null),
                restoreDrill = HealthCheckDetail("not_configured", "r-restore"),
                backgroundJobs = BackgroundJobsCheck(
                    status = "degraded",
                    reason = "r-jobs",
                    jobs = listOf(
                        BackgroundJobStatus(
                            name = "reminders",
                            lastRunAt = "2026-12-21T04:05:06Z",
                            locked = true,
                            stuck = true
                        ),
                        BackgroundJobStatus(
                            name = "backup",
                            lastRunAt = null,
                            locked = true,
                            stuck = false
                        )
                    )
                ),
                integrations = mapOf(
                    "email" to HealthCheckDetail("ok", null),
                    "oidc" to HealthCheckDetail("degraded", "unreachable")
                )
            ),
            version = BuildInfo("v1.10.0", "abc123", "2026-12-20T01:02:03Z"),
            uptime = SystemStatusUptime("2026-12-21T10:00:00Z", 90_061),
            migration = SystemStatusMigration(
                applied = 42,
                latest = 43,
                pending = 1,
                dirty = true
            ),
            config = SystemStatusConfig(
                validation = listOf(
                    SystemStatusConfigValidation("SMTP_HOST", "SMTP_HOST is empty")
                ),
                features = mapOf(
                    "carddav" to true,
                    "caldav" to false,
                    "oidc" to true,
                    "email" to false,
                    "metrics" to true,
                    "db_integrity_check" to false,
                    "db_restore_drill" to true
                )
            ),
            database = SystemStatusDatabase("3.45.1", "wal", 4096),
            storage = SystemStatusStorage(
                databaseBytes = 1_048_576,
                filesystem = SystemStatusFilesystem(
                    freeBytes = 68_719_476_736,
                    totalBytes = 107_374_182_400
                ),
                directories = listOf(
                    DirectoryUsage("/data/photos", 2048, 12, false),
                    DirectoryUsage("/data/files", 3_221_225_472, 300, true)
                ),
                images = ImageUsage(1, 2, ImageByKind(contact = ImageKindUsage(1, 2))),
                growth7dBytes = 7_340_032,
                growth30dBytes = 31_457_280,
                growth90dBytes = 94_371_840,
                projectedFullAt = "2027-03-15T02:30:00Z",
                usagePercent = 36,
                threshold = "warning"
            ),
            update = SystemStatusUpdate(
                enabled = true,
                current = "v1.10.0",
                latest = "v1.11.0",
                updateAvailable = true,
                checkedAt = "2026-12-22T08:09:10Z"
            )
        )

        const val MINIMAL_JSON =
            """{"overall":"healthy","health":{"status":"healthy","database":{"status":"ok"},""" +
                """"migrations":{"status":"ok"},"integrity_check":{"status":"ok"},""" +
                """"restore_drill":{"status":"ok"},"background_jobs":{"status":"ok"},""" +
                """"integrations":{}},"version":{"version":"dev"},""" +
                """"uptime":{"started_at":"2026-12-21T10:00:00Z","uptime_seconds":0},""" +
                """"migration":{"applied":43,"latest":43,"pending":0,"dirty":false},""" +
                """"config":{"validation":[],"features":{}},""" +
                """"database":{"sqlite_version":"","journal_mode":"","wal_bytes":0},""" +
                """"storage":{"database_bytes":0,""" +
                """"filesystem":{"free_bytes":0,"total_bytes":0},"directories":[]},""" +
                """"update":{"enabled":false}}"""

        val minimal = SystemStatusResponse(
            overall = "healthy",
            health = DeepHealth(
                status = "healthy",
                database = HealthCheckDetail("ok", null),
                migrations = HealthCheckDetail("ok", null),
                integrityCheck = HealthCheckDetail("ok", null),
                restoreDrill = HealthCheckDetail("ok", null),
                backgroundJobs = BackgroundJobsCheck("ok", null, emptyList()),
                integrations = emptyMap()
            ),
            version = BuildInfo("dev", null, null),
            uptime = SystemStatusUptime("2026-12-21T10:00:00Z", 0),
            migration = SystemStatusMigration(43, 43, 0, false),
            config = SystemStatusConfig(emptyList(), emptyMap()),
            database = SystemStatusDatabase("", "", 0),
            storage = SystemStatusStorage(
                databaseBytes = 0,
                filesystem = SystemStatusFilesystem(0, 0),
                directories = emptyList(),
                growth7dBytes = null,
                growth30dBytes = null,
                growth90dBytes = null,
                projectedFullAt = null,
                usagePercent = null,
                threshold = null
            ),
            update = SystemStatusUpdate(false, null, null, null, null)
        )
    }
}
