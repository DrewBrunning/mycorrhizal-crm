package com.mycorrhizal.crm.data.attach

import com.mycorrhizal.crm.data.repository.PendingInteractionFlusher
import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.FakeSessionPrefsStorage
import com.mycorrhizal.crm.data.session.FakeTokenStorage
import com.mycorrhizal.crm.data.session.NoopOutboxDrainer
import com.mycorrhizal.crm.data.session.OutboxDrainer
import com.mycorrhizal.crm.data.session.OutboxHold
import com.mycorrhizal.crm.data.session.SessionTransitionGate
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.PendingInteraction
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.model.LeftBehind
import com.mycorrhizal.crm.model.network.RowImportAction
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.BaseUrlProvider
import com.mycorrhizal.crm.network.NetworkFactory
import com.mycorrhizal.crm.network.TokenProvider
import com.mycorrhizal.crm.network.toApiError
import io.mockk.coEvery
import io.mockk.mockk
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * ADR 0028 Decision 3 / issue #1265: the attach wizard's orchestration, exercised
 * over real HTTP against two servers — one standing in for the on-device `Local`
 * server (only ever asked to export) and one for the chosen remote. What is pinned
 * here is what the ticket promises: an interruption at any step leaves `Local`
 * active and writable; the upload carries an `Idempotency-Key`; only the final
 * step switches and archives.
 */
class AttachToRemoteCoordinatorTest {

    private lateinit var local: MockWebServer
    private lateinit var remote: MockWebServer
    private lateinit var tokens: FakeTokenStorage
    private lateinit var manager: DefaultSessionManager
    private lateinit var remoteLog: CopyOnWriteArrayList<RecordedRequest>

    private val bundleJson = """{"format":"mycorrhizal-account","version":1,"plan":{"contacts":[{"id":"c1"}]}}"""

    // Scripted remote behaviour, mutated per test.
    private var loginBody = """{"language":"en"}"""
    private var loginStatus = 200
    private var twoFactorRequired = false
    private var loginMethodsJson = ""
    private var healthBody = """{"version":"1.3.0"}"""
    private var uploadStatuses = ArrayDeque<Int>()
    private var fetchStatuses = ArrayDeque<Int>()
    private var preparePhases = ArrayDeque<String>()
    private var importPhases = ArrayDeque<String>()
    private var confirmed = false
    private val uploadCount = AtomicInteger()
    private var exportStatus = 200
    private var exportBody: String? = null
    private var exportHeaders = emptyMap<String, String>()

    private var pending: PendingInteractionRepository? = null
    private var drainer: OutboxDrainer = NoopOutboxDrainer
    private var acceptActivities = false
    private val hold = OutboxHold()

    @Before
    fun setUp() = runTest {
        local = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.path == "/api/v1/export/account" && request.method == "GET") {
                        MockResponse().setResponseCode(
                            exportStatus
                        ).setBody(exportBody ?: if (exportStatus == 200) bundleJson else "{}")
                            .apply { exportHeaders.forEach { (n, v) -> setHeader(n, v) } }
                    } else if (request.path == "/health") {
                        // The outbox asks how long keys are kept before it sends (#4330).
                        MockResponse().setResponseCode(200).setBody("""{"version":"1.3.0"}""")
                    } else if (acceptActivities && request.path == "/api/v1/activities") {
                        MockResponse().setResponseCode(201).setBody("""{"activity":{"ID":9}}""")
                    } else {
                        // Apart from waiting calls (#4340), Local is ONLY ever asked to export.
                        MockResponse().setResponseCode(599)
                    }
            }
            start()
        }
        remoteLog = CopyOnWriteArrayList()
        remote = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    remoteLog.add(request)
                    val path = request.requestUrl?.encodedPath.orEmpty()
                    return when {
                        path == "/api/v1/login" && twoFactorRequired ->
                            MockResponse().setResponseCode(200)
                                .setHeader("Set-Cookie", "2fa_pending=PENDING; Path=/")
                                .setBody("{\"two_factor_required\":true$loginMethodsJson}")

                        path == "/api/v1/login" ->
                            MockResponse().setResponseCode(loginStatus)
                                .setHeader("Set-Cookie", "auth_token=REMOTE-JWT; Path=/; HttpOnly")
                                .setBody(loginBody)

                        path == "/health" -> MockResponse().setResponseCode(200).setBody(healthBody)

                        path == "/api/v1/webauthn/login/begin" ->
                            MockResponse().setResponseCode(
                                200
                            ).setBody("""{"publicKey":{"challenge":"c"}}""")

                        path == "/api/v1/webauthn/login/finish" ->
                            MockResponse().setResponseCode(200)
                                .setHeader(
                                    "Set-Cookie",
                                    "auth_token=REMOTE-JWT-PASSKEY; Path=/; HttpOnly"
                                )
                                .setBody("""{"language":"en"}""")

                        path == "/api/v1/login/2fa" ->
                            MockResponse().setResponseCode(200)
                                .setHeader(
                                    "Set-Cookie",
                                    "auth_token=REMOTE-JWT-2FA; Path=/; HttpOnly"
                                )
                                .setBody("""{"language":"en"}""")

                        path == "/api/v1/import/mycorrhizal/upload" -> {
                            uploadCount.incrementAndGet()
                            val status = uploadStatuses.removeFirstOrNull() ?: 200
                            MockResponse().setResponseCode(status).setBody(
                                if (status ==
                                    200
                                ) {
                                    """{"session_id":"s-${uploadCount.get()}","version":1,"totals":{"contacts":1,"notes":4,"activities":2}}"""
                                } else {
                                    "{}"
                                }
                            )
                        }

                        path == "/api/v1/import/mycorrhizal/fetch" ->
                            MockResponse().setResponseCode(
                                fetchStatuses.removeFirstOrNull() ?: 202
                            ).setBody("{}")

                        path == "/api/v1/import/mycorrhizal/status" -> {
                            val queue = if (confirmed) importPhases else preparePhases
                            val phase = queue.firstOrNull() ?: if (confirmed) "done" else "ready"
                            if (queue.size > 1) queue.removeFirst()
                            MockResponse().setResponseCode(200).setBody(
                                """{"session_id":"s","phase":"$phase","phase_done":1,"phase_total":3,
                                   "error":"${if (phase == "failed") "boom" else ""}",
                                   "result":{"total_processed":1,"created":1,"updated":0,"skipped":0}}"""
                            )
                        }

                        path == "/api/v1/import/mycorrhizal/preview" ->
                            MockResponse().setResponseCode(200).setBody(
                                """{"session_id":"s","rows":[{"row_index":0,"suggested_action":"add"}],
                                   "total_rows":1,"valid_rows":1,"duplicate_count":0,"error_count":0,"loss_report":[]}"""
                            )

                        path == "/api/v1/import/mycorrhizal/confirm" -> {
                            confirmed = true
                            MockResponse().setResponseCode(202).setBody("{}")
                        }

                        path == "/api/v1/import/mycorrhizal/cancel" -> MockResponse().setResponseCode(
                            200
                        ).setBody("{}")

                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            start()
        }
        tokens = FakeTokenStorage()
        pending = null
        manager = newManager()
        manager.init()
        manager.activateLocalProfile("LOCAL-JWT")
    }

    @After
    fun tearDown() {
        local.shutdown()
        remote.shutdown()
    }

    private fun newManager(): DefaultSessionManager {
        var n = 0
        return DefaultSessionManager(
            tokenStorage = tokens,
            prefsStorage = FakeSessionPrefsStorage(),
            pendingInteractions = pending,
            outboxDrainer = drainer,
            newProfileId = { "profile-${++n}" }
        )
    }

    private fun apiFor(
        server: MockWebServer,
        token: TokenProvider = TokenProvider {
            null
        }
    ): ApiClient = ApiClient(
        NetworkFactory.okHttpClient(
            token,
            BaseUrlProvider { server.url("/").toString().trimEnd('/') }
        ),
        NetworkFactory.moshi()
    )

    private fun coordinator(): AttachToRemoteCoordinator {
        var keys = 0
        return AttachToRemoteCoordinator(
            sessionManager = manager,
            localApi = apiFor(local),
            remoteApiFactory = AttachRemoteApiFactory { _, tp -> apiFor(remote, tp) },
            outboxHold = hold
        ).apply {
            pollIntervalMs = 0
            maxPolls = 5
            newKey = { "key-${++keys}" }
        }
    }

    private val remoteUrl get() = remote.url("/").toString().trimEnd('/')

    private suspend fun AttachToRemoteCoordinator.signInNew() =
        signIn(null, "Home", remoteUrl, "alice", "pw")

    private fun remoteRequests(path: String) = remoteLog.filter {
        it.requestUrl?.encodedPath == path
    }

    private suspend fun assertLocalStillActiveAndWritable() {
        assertEquals(ServerProfileKind.Local, manager.activeProfile()?.kind)
        assertFalse(
            "Local must not be archived before the final step",
            manager.isActiveProfileArchived()
        )
        assertEquals("LOCAL-JWT", manager.bearerToken())
    }

    // --- happy path -------------------------------------------------------------

    @Test
    fun `end to end - export upload review confirm then switch and archive Local`() = runTest {
        val c = coordinator()
        val localId = c.begin().getOrThrow().id
        val stages = mutableListOf<AttachStage>()

        assertEquals(AttachSignInResult.SignedIn, c.signInNew().getOrThrow())
        assertLocalStillActiveAndWritable() // signing in does NOT switch

        val prepared = c.prepare { stages += it.stage }.getOrThrow()
        assertLocalStillActiveAndWritable() // reviewing does NOT switch
        assertEquals(1, prepared.totals.contacts)
        assertEquals(4, prepared.totals.notes)
        assertEquals(1, prepared.preview.rows.size)
        assertEquals(
            listOf(AttachStage.Exporting, AttachStage.Uploading),
            stages.distinct().take(2)
        )

        val result = c.confirm(listOf(RowImportAction(0, "add"))).getOrThrow()
        assertEquals(1, result.created)
        assertLocalStillActiveAndWritable() // even a finished import has not switched yet

        assertEquals(AttachFinishResult.Done, c.finish())

        val remoteProfile = manager.activeProfile()
        assertEquals(ServerProfileKind.Remote(remoteUrl), remoteProfile?.kind)
        assertEquals("REMOTE-JWT", tokens.tokens[remoteProfile?.id])
        assertEquals("REMOTE-JWT", manager.bearerToken())
        val archivedLocal = manager.profiles().single { it.id == localId }
        assertTrue("the Local profile is now a read-only archive", archivedLocal.archived)
        assertEquals(
            "the Local token is kept so the archive stays browsable",
            "LOCAL-JWT",
            tokens.tokens[localId]
        )
    }

    @Test
    fun `the exact exported bytes are uploaded with an Idempotency-Key and the remote bearer`() =
        runTest {
            val c = coordinator()
            c.begin().getOrThrow()
            c.signInNew().getOrThrow()
            c.prepare().getOrThrow()

            val upload = remoteRequests("/api/v1/import/mycorrhizal/upload").single()
            assertEquals("key-1", upload.getHeader("Idempotency-Key"))
            assertEquals("Bearer REMOTE-JWT", upload.getHeader("Authorization"))
            assertTrue(upload.body.readUtf8().contains(bundleJson))
            // The Local server saw only the export, and never the remote credential.
            val localRequests = generateSequence {
                local.takeRequest(
                    0,
                    java.util.concurrent.TimeUnit.MILLISECONDS
                )
            }.toList()
            assertEquals(
                listOf("GET /api/v1/export/account"),
                localRequests.map { "${it.method} ${it.path}" }
            )
        }

    @Test
    fun `nothing is sent to the Local server except the export - no remote to local flow`() =
        runTest {
            val c = coordinator()
            c.begin().getOrThrow()
            c.signInNew().getOrThrow()
            c.prepare().getOrThrow()
            c.confirm(listOf(RowImportAction(0, "add"))).getOrThrow()
            c.finish()

            assertEquals(1, local.requestCount)
        }

    @Test
    fun `confirm forwards the reviewed per-row actions and session`() = runTest {
        val c = coordinator()
        c.begin().getOrThrow()
        c.signInNew().getOrThrow()
        c.prepare().getOrThrow()

        c.confirm(listOf(RowImportAction(0, "update"), RowImportAction(1, "skip"))).getOrThrow()

        val body = remoteRequests("/api/v1/import/mycorrhizal/confirm").single().body.readUtf8()
        assertTrue(body, body.contains(""""session_id":"s-1""""))
        assertTrue(body, body.contains(""""row_index":0"""))
        assertTrue(body, body.contains(""""action":"update""""))
        assertTrue(body, body.contains(""""action":"skip""""))
    }

    // --- begin ------------------------------------------------------------------

    @Test
    fun `begin refuses when the active profile is a Remote one`() = runTest {
        val remoteProfile = manager.addRemoteProfile("Home", remoteUrl)
        manager.saveProfileToken(remoteProfile.id, "t")
        manager.switchProfile(remoteProfile.id)

        val result = coordinator().begin()

        assertTrue(result.exceptionOrNull() is AttachException)
    }

    @Test
    fun `begin refuses an already archived Local profile`() = runTest {
        manager.setProfileArchived(manager.activeProfile()!!.id, true)

        assertTrue(coordinator().begin().exceptionOrNull() is AttachException)
    }

    @Test
    fun `begin refuses when there is no profile at all`() = runTest {
        tokens = FakeTokenStorage()
        manager = newManager().also { it.init() }

        assertTrue(coordinator().begin().isFailure)
    }

    // --- sign in ----------------------------------------------------------------

    @Test
    fun `a wrong password fails sign-in and leaves Local active with nothing stored`() = runTest {
        loginStatus = 401
        loginBody = """{"error":{"code":"UNAUTHORIZED","message":"bad credentials"}}"""
        val c = coordinator()
        c.begin().getOrThrow()

        val result = c.signInNew()

        assertTrue(result.exceptionOrNull() is ApiError.Client)
        assertLocalStillActiveAndWritable()
        assertTrue(tokens.tokens.keys.none { it != manager.activeProfileId() })
    }

    @Test
    fun `retrying a failed sign-in reuses the profile instead of stacking one per attempt`() =
        runTest {
            loginStatus = 401
            val c = coordinator()
            c.begin().getOrThrow()
            c.signInNew()
            c.signInNew()
            loginStatus = 200
            c.signInNew().getOrThrow()

            assertEquals(1, manager.profiles().count { it.kind is ServerProfileKind.Remote })
        }

    @Test
    fun `an existing Remote profile can be chosen and is not duplicated`() = runTest {
        val existing = manager.addRemoteProfile("Home", remoteUrl)
        val c = coordinator()
        c.begin().getOrThrow()

        c.signIn(existing.id, "", "", "alice", "pw").getOrThrow()

        assertEquals(1, manager.profiles().count { it.kind is ServerProfileKind.Remote })
        assertEquals("REMOTE-JWT", tokens.tokens[existing.id])
    }

    @Test
    fun `choosing a Local or unknown profile as the target fails`() = runTest {
        val c = coordinator()
        val localId = c.begin().getOrThrow().id

        assertTrue(c.signIn(localId, "", "", "a", "b").isFailure)
        assertTrue(c.signIn("missing", "", "", "a", "b").isFailure)
    }

    @Test
    fun `a login that returns no session token is a failure`() = runTest {
        // Same server, but without a Set-Cookie: the remote said 200 yet issued nothing.
        remote.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(
                200
            ).setBody("{}")
        }
        val c = coordinator()
        c.begin().getOrThrow()

        assertTrue(c.signInNew().exceptionOrNull() is AttachException)
    }

    @Test
    fun `two-factor accounts complete the challenge before anything is exported`() = runTest {
        twoFactorRequired = true
        val c = coordinator()
        c.begin().getOrThrow()

        assertEquals(AttachSignInResult.TwoFactorRequired(), c.signInNew().getOrThrow())
        assertEquals("no bundle may be exported before the login completes", 0, local.requestCount)

        assertEquals(AttachSignInResult.SignedIn, c.completeTwoFactor("123456").getOrThrow())
        val profile = manager.profiles().single { it.kind is ServerProfileKind.Remote }
        assertEquals("REMOTE-JWT-2FA", tokens.tokens[profile.id])
        val twoFa = remoteRequests("/api/v1/login/2fa").single()
        assertEquals("2fa_pending=PENDING", twoFa.getHeader("Cookie"))
        assertLocalStillActiveAndWritable()
    }

    // --- Issue #1293: `methods` and the passkey route ----------------------------

    @Test
    fun `two-factor sign-in reports the enrolled methods and whether the remote offers passkeys`() =
        runTest {
            twoFactorRequired = true
            loginMethodsJson = ""","methods":["webauthn"]"""
            healthBody = """{"version":"1.3.0","capabilities":["contacts","webauthn_android"]}"""
            val c = coordinator()
            c.begin().getOrThrow()

            val result = c.signInNew().getOrThrow()

            assertEquals(
                AttachSignInResult.TwoFactorRequired(
                    listOf("webauthn"),
                    serverOffersPasskeys = true
                ),
                result
            )
        }

    @Test
    fun `a remote that does not declare the capability does not offer passkeys`() = runTest {
        twoFactorRequired = true
        loginMethodsJson = ""","methods":["totp","webauthn"]"""
        healthBody = """{"version":"1.3.0","capabilities":["contacts"]}"""
        val c = coordinator()
        c.begin().getOrThrow()

        assertEquals(
            AttachSignInResult.TwoFactorRequired(
                listOf("totp", "webauthn"),
                serverOffersPasskeys = false
            ),
            c.signInNew().getOrThrow()
        )
    }

    @Test
    fun `an absent capability list or unreachable health fails closed`() = runTest {
        twoFactorRequired = true
        loginMethodsJson = ""","methods":["webauthn"]"""
        for (body in listOf("""{"version":"1.3.0"}""", "not json")) {
            healthBody = body
            val c = coordinator()
            c.begin().getOrThrow()
            assertEquals(
                false,
                (c.signInNew().getOrThrow() as AttachSignInResult.TwoFactorRequired).serverOffersPasskeys
            )
        }
    }

    @Test
    fun `health is not consulted for an account without a passkey`() = runTest {
        twoFactorRequired = true
        loginMethodsJson = ""","methods":["totp"]"""
        val c = coordinator()
        c.begin().getOrThrow()

        assertEquals(
            AttachSignInResult.TwoFactorRequired(listOf("totp"), false),
            c.signInNew().getOrThrow()
        )
        assertEquals(0, remoteRequests("/health").size)
    }

    @Test
    fun `the passkey route completes the challenge with the private pending cookie`() = runTest {
        twoFactorRequired = true
        loginMethodsJson = ""","methods":["webauthn"]"""
        val c = coordinator()
        c.begin().getOrThrow()
        c.signInNew().getOrThrow()

        assertEquals("""{"publicKey":{"challenge":"c"}}""", c.beginPasskey().getOrThrow())
        assertEquals(AttachSignInResult.SignedIn, c.completePasskey("""{"id":"x"}""").getOrThrow())

        val begin = remoteRequests("/api/v1/webauthn/login/begin").single()
        assertEquals("2fa_pending=PENDING", begin.getHeader("Cookie"))
        val finish = remoteRequests("/api/v1/webauthn/login/finish").single()
        assertEquals("2fa_pending=PENDING", finish.getHeader("Cookie"))
        assertEquals("""{"id":"x"}""", finish.body.readUtf8())
        val profile = manager.profiles().single { it.kind is ServerProfileKind.Remote }
        assertEquals("REMOTE-JWT-PASSKEY", tokens.tokens[profile.id])
        assertLocalStillActiveAndWritable()
    }

    @Test
    fun `the passkey route fails without a pending challenge`() = runTest {
        val c = coordinator()
        c.begin().getOrThrow()

        assertTrue(c.beginPasskey().exceptionOrNull() is AttachException)
        assertTrue(c.completePasskey("{}").exceptionOrNull() is AttachException)
    }

    @Test
    fun `completeTwoFactor without a pending challenge or sign-in fails`() = runTest {
        val c = coordinator()
        c.begin().getOrThrow()

        assertTrue(c.completeTwoFactor("1").exceptionOrNull() is AttachException)
    }

    // --- prepare ----------------------------------------------------------------

    @Test
    fun `prepare before sign-in fails`() = runTest {
        val c = coordinator()
        c.begin().getOrThrow()

        assertTrue(c.prepare().exceptionOrNull() is AttachException)
    }

    @Test
    fun `a failed export leaves Local active and nothing uploaded`() = runTest {
        exportStatus = 500
        val c = coordinator()
        c.begin().getOrThrow()
        c.signInNew().getOrThrow()

        assertTrue(c.prepare().isFailure)

        assertEquals(0, uploadCount.get())
        assertLocalStillActiveAndWritable()
    }

    @Test
    fun `an over-limit export surfaces the server's actionable message on the export step and uploads nothing`() =
        runTest {
            val msg = "The account bundle is 70.0 MiB, which is over the 64 MiB limit the import accepts."
            exportStatus = 507
            exportBody = """{"error":{"code":"INSUFFICIENT_STORAGE","message":"$msg"}}"""
            val c = coordinator()
            c.begin().getOrThrow()
            c.signInNew().getOrThrow()
            val stages = mutableListOf<AttachStage>()

            val failure = c.prepare { stages += it.stage }.exceptionOrNull()

            assertEquals(msg, failure?.toApiError()?.displayMessage)
            assertEquals(listOf(AttachStage.Exporting), stages)
            assertEquals(0, uploadCount.get())
            assertLocalStillActiveAndWritable()
        }

    @Test
    fun `a failed upload retries with the SAME Idempotency-Key and reuses the exported bundle`() =
        runTest {
            uploadStatuses += 500
            val c = coordinator()
            c.begin().getOrThrow()
            c.signInNew().getOrThrow()

            assertTrue(c.prepare().isFailure)
            assertLocalStillActiveAndWritable()
            c.prepare().getOrThrow()

            val uploads = remoteRequests("/api/v1/import/mycorrhizal/upload")
            assertEquals(2, uploads.size)
            assertEquals("key-1", uploads[0].getHeader("Idempotency-Key"))
            assertEquals("key-1", uploads[1].getHeader("Idempotency-Key"))
            assertEquals("the bundle is exported once and held in memory", 1, local.requestCount)
        }

    @Test
    fun `a failed fetch resumes without exporting or uploading again`() = runTest {
        fetchStatuses += 500
        val c = coordinator()
        c.begin().getOrThrow()
        c.signInNew().getOrThrow()

        assertTrue(c.prepare().isFailure)
        c.prepare().getOrThrow()

        assertEquals(1, local.requestCount)
        assertEquals(1, uploadCount.get())
        assertEquals(2, remoteRequests("/api/v1/import/mycorrhizal/fetch").size)
    }

    @Test
    fun `progress is reported while the server prepares the preview`() = runTest {
        preparePhases += listOf("fetching_contacts", "building_preview", "ready")
        val c = coordinator()
        c.begin().getOrThrow()
        c.signInNew().getOrThrow()
        val seen = mutableListOf<AttachProgress>()

        c.prepare { seen += it }.getOrThrow()

        assertTrue(seen.any { it.stage == AttachStage.Preparing && it.total == 3 })
    }

    @Test
    fun `a server-side failed phase is surfaced and the next attempt re-uploads under a fresh key`() =
        runTest {
            preparePhases += "failed"
            val c = coordinator()
            c.begin().getOrThrow()
            c.signInNew().getOrThrow()

            val failure = c.prepare().exceptionOrNull()
            assertTrue(failure is AttachException)
            assertEquals(AttachFailure.ImportFailed, (failure as AttachException).failure)
            // The server's text is kept for logs only; the UI shows the translated line.
            assertEquals("boom", failure.message)
            assertLocalStillActiveAndWritable()

            preparePhases.clear()
            c.prepare().getOrThrow()

            val keys = remoteRequests(
                "/api/v1/import/mycorrhizal/upload"
            ).map { it.getHeader("Idempotency-Key") }
            assertEquals(listOf("key-1", "key-2"), keys)
            assertNotEquals(keys[0], keys[1])
        }

    @Test
    fun `the dead session is dropped on the server so it does not count against the per-user cap`() =
        runTest {
            preparePhases += "failed"
            val c = coordinator()
            c.begin().getOrThrow()
            c.signInNew().getOrThrow()

            assertTrue(c.prepare().isFailure)

            val cancels = remoteRequests("/api/v1/import/mycorrhizal/cancel")
            assertEquals(1, cancels.size)
            assertEquals("session_id=s-1", cancels.single().requestUrl?.query)
        }

    @Test
    fun `a cancelled phase is a failure too`() = runTest {
        preparePhases += "cancelled"
        val c = coordinator()
        c.begin().getOrThrow()
        c.signInNew().getOrThrow()

        assertTrue(c.prepare().exceptionOrNull() is AttachException)
    }

    @Test
    fun `a server that never becomes ready times out instead of hanging`() = runTest {
        preparePhases += "building_preview"
        val c = coordinator().apply { maxPolls = 3 }
        c.begin().getOrThrow()
        c.signInNew().getOrThrow()

        val failure = c.prepare().exceptionOrNull()

        assertTrue(failure is AttachException)
        assertEquals(AttachFailure.TimedOut, (failure as AttachException).failure)
        assertLocalStillActiveAndWritable()
    }

    // --- confirm ----------------------------------------------------------------

    @Test
    fun `confirm without a prepared session fails`() = runTest {
        val c = coordinator()
        c.begin().getOrThrow()

        assertTrue(c.confirm(emptyList()).exceptionOrNull() is AttachException)

        c.signInNew().getOrThrow()
        assertTrue(c.confirm(emptyList()).exceptionOrNull() is AttachException)
    }

    @Test
    fun `an import that fails on the remote leaves Local active and unarchived`() = runTest {
        importPhases += "failed"
        val c = coordinator()
        c.begin().getOrThrow()
        c.signInNew().getOrThrow()
        c.prepare().getOrThrow()

        val failure = c.confirm(listOf(RowImportAction(0, "add"))).exceptionOrNull()

        assertTrue(failure is AttachException)
        assertLocalStillActiveAndWritable()
    }

    @Test
    fun `a finished import drops its remote session so a re-run is not refused by the session cap`() =
        runTest {
            val c = coordinator()
            c.begin().getOrThrow()
            c.signInNew().getOrThrow()
            c.prepare().getOrThrow()
            assertTrue(remoteRequests("/api/v1/import/mycorrhizal/cancel").isEmpty())

            c.confirm(listOf(RowImportAction(0, "add"))).getOrThrow()

            val cancels = remoteRequests("/api/v1/import/mycorrhizal/cancel")
            assertEquals(1, cancels.size)
            assertEquals("session_id=s-1", cancels.single().requestUrl?.query)
            // ...and the wizard's own later cancel() has nothing left to drop.
            c.cancel()
            assertEquals(1, remoteRequests("/api/v1/import/mycorrhizal/cancel").size)
        }

    @Test
    fun `a failed import does not drop the session - the user may retry the confirm`() = runTest {
        importPhases += "importing"
        importPhases += "importing"
        val c = coordinator().apply { maxPolls = 2 }
        c.begin().getOrThrow()
        c.signInNew().getOrThrow()
        c.prepare().getOrThrow()

        assertTrue(c.confirm(listOf(RowImportAction(0, "add"))).isFailure) // timed out, not "failed"

        assertTrue(remoteRequests("/api/v1/import/mycorrhizal/cancel").isEmpty())
    }

    @Test
    fun `importing progress is reported until the remote is done`() = runTest {
        importPhases += listOf("importing", "importing_photos", "done")
        val c = coordinator()
        c.begin().getOrThrow()
        c.signInNew().getOrThrow()
        c.prepare().getOrThrow()
        val seen = mutableListOf<AttachStage>()

        c.confirm(listOf(RowImportAction(0, "add"))) { seen += it.stage }.getOrThrow()

        assertTrue(seen.contains(AttachStage.Importing))
    }

    // --- finish -----------------------------------------------------------------

    @Test
    fun `finish asks for confirmation when unsent Local interactions would be dropped and changes nothing`() =
        runTest {
            val repo = mockk<PendingInteractionRepository>()
            coEvery { repo.unsynced() } returns listOf(mockk<PendingInteraction>(), mockk())
            pending = repo
            manager = newManager().also {
                it.init()
                it.activateLocalProfile("LOCAL-JWT")
            }
            val c = coordinator()
            c.begin().getOrThrow()
            c.signInNew().getOrThrow()
            c.prepare().getOrThrow()
            c.confirm(listOf(RowImportAction(0, "add"))).getOrThrow()

            val outcome = c.finish()

            assertEquals(
                AttachFinishResult.NeedsConfirmation(DataAtRisk(0, 2, 0, sendable = 2)),
                outcome
            )
            assertLocalStillActiveAndWritable()

            assertEquals(AttachFinishResult.Done, c.finish(discardPending = true))
            assertTrue(manager.profiles().single { it.kind is ServerProfileKind.Local }.archived)
            assertEquals(ServerProfileKind.Remote(remoteUrl), manager.activeProfile()?.kind)
        }

    @Test
    fun `finish before sign-in or begin fails`() = runTest {
        val c = coordinator()
        val noRemote = runCatching { c.finish() }.exceptionOrNull()
        assertTrue(noRemote is AttachException)

        c.begin().getOrThrow()
        c.signInNew().getOrThrow()
        // Local id is known after begin(); simulate a coordinator that never began.
        val fresh = coordinator()
        val notBegun = runCatching { fresh.finish() }.exceptionOrNull()
        assertTrue(notBegun is AttachException)
    }

    // --- cancel / close ---------------------------------------------------------

    @Test
    fun `cancel drops the remote session and forgets the bundle and credentials`() = runTest {
        val c = coordinator()
        c.begin().getOrThrow()
        c.signInNew().getOrThrow()
        c.prepare().getOrThrow()

        c.cancel()

        assertEquals(1, remoteRequests("/api/v1/import/mycorrhizal/cancel").size)
        assertTrue(c.prepare().exceptionOrNull() is AttachException)
        assertLocalStillActiveAndWritable()
    }

    @Test
    fun `cancel with no session makes no cancel request`() = runTest {
        val c = coordinator()
        c.begin().getOrThrow()

        c.cancel()

        assertTrue(remoteRequests("/api/v1/import/mycorrhizal/cancel").isEmpty())
        assertNull(c.prepare().exceptionOrNull()?.cause)
    }

    @Test
    fun `an interrupted run can simply be re-run from the start`() = runTest {
        val first = coordinator()
        first.begin().getOrThrow()
        first.signInNew().getOrThrow()
        first.prepare().getOrThrow()
        first.close() // the app was killed / the user backed out

        assertLocalStillActiveAndWritable()

        val second = coordinator()
        second.begin().getOrThrow()
        second.signInNew().getOrThrow()
        second.prepare().getOrThrow()
        second.confirm(listOf(RowImportAction(0, "add"))).getOrThrow()
        assertEquals(AttachFinishResult.Done, second.finish())
        assertEquals(1, manager.profiles().count { it.kind is ServerProfileKind.Remote })
        assertNotNull(
            manager.profiles().single { it.kind is ServerProfileKind.Local }.takeIf { it.archived }
        )
    }

    // --- Issue #4339: what the move leaves behind ---

    @Test
    fun `what the source left out reaches the review and stays with the archive`() = runTest {
        exportHeaders = mapOf(
            "X-Mycorrhizal-Bundle-Attachments-Omitted" to "12",
            "X-Mycorrhizal-Bundle-Photos-Omitted" to "0",
            "X-Mycorrhizal-Bundle-Images-Omitted" to "3"
        )
        val c = coordinator()
        val localId = c.begin().getOrThrow().id
        c.signInNew().getOrThrow()

        val left = LeftBehind(attachments = 12, photos = 0, images = 3)
        assertEquals(left, c.prepare().getOrThrow().leftBehind)
        // A retry resumes from the bundle in memory; the counts must survive it.
        assertEquals(left, c.prepare().getOrThrow().leftBehind)
        c.confirm(listOf(RowImportAction(0, "add"))).getOrThrow()
        assertEquals(AttachFinishResult.Done, c.finish())

        val archived = manager.profiles().single { it.id == localId }
        assertTrue(archived.archived)
        assertEquals(left, archived.leftBehind)
    }

    @Test
    fun `a source that does not say leaves the counts unknown`() = runTest {
        val c = coordinator()
        val localId = c.begin().getOrThrow().id
        c.signInNew().getOrThrow()
        c.prepare().getOrThrow()
        c.confirm(listOf(RowImportAction(0, "add"))).getOrThrow()
        c.finish()

        assertEquals(LeftBehind(), manager.profiles().single { it.id == localId }.leftBehind)
    }

    // --- Issue #4340: calls and texts captured around the move ---

    /** An outbox the real flusher drains into the "local" server. */
    private inner class Outbox(vararg ids: Long) {
        val waiting = ids.map { captured(it) }.toMutableList()
        val repository = mockk<PendingInteractionRepository>(relaxed = true) {
            coEvery { unsynced() } answers { waiting.toList() }
            coEvery { markSynced(any(), any()) } answers {
                val id = firstArg<Long>()
                waiting.removeAll { it.id == id }
            }
        }
        val flusher = PendingInteractionFlusher(
            repository,
            apiFor(local),
            SessionTransitionGate(),
            hold,
            com.squareup.moshi.Moshi.Builder().build(),
            java.time.Clock.fixed(
                java.time.Instant.parse("2026-12-20T12:00:00Z"),
                java.time.ZoneOffset.UTC
            )
        )

        fun captured(id: Long) = PendingInteraction(
            id = id,
            timestampMillis = 1_700_000_000_000,
            kind = "call",
            direction = "incoming",
            phoneNumber = "+15550100",
            matchedContactId = 7,
            idempotencyKey = "key-$id"
        )
    }

    private suspend fun startWith(outbox: Outbox): AttachToRemoteCoordinator {
        pending = outbox.repository
        drainer = outbox.flusher
        manager = newManager().also {
            it.init()
            it.activateLocalProfile("LOCAL-JWT")
        }
        return coordinator().also {
            it.begin().getOrThrow()
            it.signInNew().getOrThrow()
        }
    }

    private fun localPaths(): List<String> = generateSequence {
        local.takeRequest(0, java.util.concurrent.TimeUnit.MILLISECONDS)
    }.map { "${it.method} ${it.path}" }.toList()

    @Test
    fun `waiting calls are sent to the source before the export`() = runTest {
        acceptActivities = true
        val c = startWith(Outbox(1, 2))

        assertEquals(0, c.sendUnsent())
        c.prepare().getOrThrow()

        assertEquals(
            listOf(
                "GET /health",
                "POST /api/v1/activities",
                "POST /api/v1/activities",
                "GET /api/v1/export/account"
            ),
            localPaths()
        )
    }

    @Test
    fun `calls the source refuses are counted`() = runTest {
        val c = startWith(Outbox(1, 2))

        assertEquals(2, c.sendUnsent())
    }

    @Test
    fun `a call captured after the export is never sent to the source and is asked about`() =
        runTest {
            acceptActivities = true
            val outbox = Outbox()
            val c = startWith(outbox)
            c.sendUnsent()
            c.prepare().getOrThrow()
            localPaths()

            outbox.waiting += outbox.captured(3)
            assertEquals("the periodic sync is paused", 1, outbox.flusher.flush())
            assertEquals("a retry does not send it either", 0, c.sendUnsent())
            c.prepare().getOrThrow()
            c.confirm(listOf(RowImportAction(0, "add"))).getOrThrow()
            assertEquals(
                AttachFinishResult.NeedsConfirmation(DataAtRisk(0, 1, 0, sendable = 1)),
                c.finish()
            )
            assertEquals(AttachFinishResult.Done, c.finish(discardPending = true))

            assertTrue(localPaths().isEmpty())
            assertFalse("the pause ends with the move", hold.isHeld)
        }

    @Test
    fun `leaving the wizard resumes the periodic sync`() = runTest {
        acceptActivities = true
        val outbox = Outbox()
        val c = startWith(outbox)
        c.sendUnsent()
        outbox.waiting += outbox.captured(3)
        assertTrue(hold.isHeld)

        c.cancel()

        assertFalse(hold.isHeld)
        assertEquals(0, outbox.flusher.flush())
        assertEquals(
            listOf("GET /health", "POST /api/v1/activities"),
            localPaths()
        )
    }
}
