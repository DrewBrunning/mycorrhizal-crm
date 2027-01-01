package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressInput
import com.mycorrhizal.crm.model.network.ApplyHouseholdAddressSensitiveSource
import com.mycorrhizal.crm.model.network.CardDavSyncScopeInput
import com.mycorrhizal.crm.model.network.ContactMergeCommitResponse
import com.mycorrhizal.crm.model.network.ContactMergeNotCarried
import com.mycorrhizal.crm.model.network.ContactMergeRequest
import com.mycorrhizal.crm.model.network.ContactRecordInput
import com.mycorrhizal.crm.model.network.DirectoryUsage
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.HealthCheckDetail
import com.mycorrhizal.crm.model.network.HouseholdApplyModes
import com.mycorrhizal.crm.model.network.HouseholdApplyOutcomes
import com.mycorrhizal.crm.model.network.ImageByKind
import com.mycorrhizal.crm.model.network.ImageKindUsage
import com.mycorrhizal.crm.model.network.ImageUsage
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Issues #257 + #266 — pins Android's real Moshi parsing against the backend's
 * documented response contract. Fixtures live in /testdata/contract-fixtures/
 * (repo root; see its README) and are wired onto this module's test classpath
 * by the `resources.srcDirs` entry in build.gradle.kts, so this is the same
 * file web's contractFixtures.test.ts reads, not a copy. The fixtures are
 * GENERATED from backend/openapi.yaml's response examples by
 * `go run ./cmd/gencontract` (the drift test backend/contract_fixtures_test.go
 * enforces regeneration when the spec changes), so these assertions pin the
 * spec-derived contract rather than a hand-captured server response.
 *
 * Deliberately uses [MoshiProvider.get] -- the production singleton with
 * codegen adapters -- rather than a locally rebuilt `Moshi.Builder()` (the
 * pattern [ApiClientTest] uses for its own hand-written response bodies).
 * A rebuilt Moshi never exercises the app's actual generated adapters; this
 * suite's whole point is pinning those, so it uses the real one.
 *
 * Scope: every list/response fixture an [ApiClient] method can exercise --
 * dashboard, contacts, contact counts, activities, notes, reminders, occasion
 * events, circles, tags, relationship edges, life events, both health
 * variants, system status, contact subscriptions, household apply-address
 * (#4460), and the error envelopes. `contact-detail.json` remains
 * web-only: [ApiClient] has no method for GET /contacts/:id/detail yet (only
 * [ApiClient.getContact] for the plain, non-composite ContactRecordResponse).
 * Add Android coverage for that fixture once Android grows a client method for
 * the composite endpoint.
 */
class ContractFixtureTest {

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

    @Test
    fun `getDashboard parses the spec-derived composite fixture`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(readFixture("dashboard.json")))

        val result = client.getDashboard()

        assertTrue("expected success, got $result", result.isSuccess)
        val dashboard = result.getOrThrow()

        // The fixture's one upcoming_reminders entry is the fixture contact's
        // reminder, with its contact_name enrichment embedded server-side.
        assertEquals(1, dashboard.upcomingReminders.size)
        assertEquals("Fix Primary", dashboard.upcomingReminders[0].contactName)
        // Empty blocks in the fixture must still parse to [], never null
        // (DashboardResponse's `= emptyList()` default only fires on an
        // *absent* key -- a real Moshi bug here would surface as this list
        // being null and the `List<...>` type crashing elsewhere).
        assertTrue(dashboard.birthdays.isEmpty())
        assertTrue(dashboard.favorites.isEmpty())
        // Issue #1824: the generated fixture carries every `*_total` (#1806);
        // they must land in the nullable DTO fields, not fall to the null default.
        assertEquals(0, dashboard.birthdaysTotal)
        assertEquals(1, dashboard.upcomingRemindersTotal)
        assertEquals(0, dashboard.overdueTotal)
        assertEquals(0, dashboard.reachOutSuggestionsTotal)
        assertEquals(0, dashboard.dataDecayOverdueTotal)
        // Issue #3257: the summary-strip counts must land in the nullable DTO fields.
        assertEquals(1, dashboard.contactsTotal)
        assertEquals(0, dashboard.favoritesTotal)
        assertEquals(1, dashboard.remindersDueWeekTotal)
    }

    @Test
    fun `listContacts parses the spec-derived list fixture`() = runBlocking {
        val raw = readFixture("contacts-list.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))

        val result = client.listContacts()

        assertTrue("expected success, got $result", result.isSuccess)
        val page = result.getOrThrow()

        assertTrue(page.contacts.isNotEmpty())
        // archived/is_favorite are documented never-omitempty: every row must
        // carry them as real booleans. A typed parse alone cannot prove this
        // (an absent key silently falls back to the `= false` default), so
        // pin presence on the RAW JSON -- the same trap-8 distinction web's
        // contractFixtures.test.ts asserts.
        val fixturePrimary = rawRoot(raw).let { root ->
            (root["contacts"] as List<*>).first { (it as Map<*, *>)["uid"] == FIXTURE_PRIMARY_UID }
        } as Map<*, *>
        assertTrue("archived must be present on the wire", fixturePrimary.containsKey("archived"))
        assertTrue(
            "is_favorite must be present on the wire",
            fixturePrimary.containsKey("is_favorite")
        )

        val primary = page.contacts.find { it.firstname == "Fixture" && it.lastname == "Primary" }
        assertNotNull("fixture contact should be in the fixture", primary)
        assertEquals("1990-06-15", primary!!.birthday)
        assertEquals("fixture.primary@example.com", primary.primaryEmail)
        // The list query doesn't select `circles` -- absent on the wire, and
        // this pins it stays null through Moshi rather than throwing.
        assertNull(primary.circles)

        // Issue #959: the `sync` block is the T17 mode contract, and its
        // `incremental`/`full_resync` arrays are COLLECTION NAMES — not deleted
        // ids. The old mirror wrongly parsed them as ids; pinning the real
        // payload here stops that type confusion from quietly returning.
        assertEquals("incremental", page.sync?.mode)
        assertTrue(
            "incremental must list collection names, not ids",
            page.sync?.incremental?.contains("contacts") == true
        )
        assertTrue(
            "full_resync must list collection names",
            page.sync?.fullResync?.contains("relationship_edges") == true
        )
    }

    // Issue #3469: every unchecked fixture gets the same shape of test —
    // enqueue the fixture, call the matching ApiClient method, and assert a
    // non-empty list, a real first id, the collection key's presence on the
    // RAW JSON (the DTO's `= emptyList()` default cannot distinguish an
    // absent key), and one representative field from the fixture.
    @Test
    fun `listActivities parses the spec-derived fixture`() = runBlocking {
        val raw = readFixture("activities-list.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))

        val result = client.listActivities()

        assertTrue("expected success, got $result", result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page.activities.isNotEmpty())
        assertEquals(rawItems(raw, "activities").size, page.activities.size)
        assertTrue("first activity id must be non-zero", page.activities.first().id != 0)
        assertEquals("Fixture activity", page.activities.first().title)
    }

    @Test
    fun `listContactNotes parses the spec-derived fixture`() = runBlocking {
        val raw = readFixture("contact-notes.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))

        val result = client.listContactNotes(CONTACT_ID)

        assertTrue("expected success, got $result", result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page.notes.isNotEmpty())
        assertEquals(rawItems(raw, "notes").size, page.notes.size)
        assertTrue("first note id must be non-zero", page.notes.first().id != 0)
        assertEquals("Contract fixture note", page.notes.first().content)
    }

    @Test
    fun `listContactReminders parses the spec-derived fixture`() = runBlocking {
        val raw = readFixture("contact-reminders.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))

        val result = client.listContactReminders(CONTACT_ID)

        assertTrue("expected success, got $result", result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page.reminders.isNotEmpty())
        assertEquals(rawItems(raw, "reminders").size, page.reminders.size)
        assertTrue("first reminder id must be non-zero", page.reminders.first().id != 0)
        assertEquals("Fixture reminder", page.reminders.first().message)
    }

    @Test
    fun `listOccasionEvents parses the spec-derived fixture`() = runBlocking {
        val raw = readFixture("occasion-events-list.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))

        val result = client.listOccasionEvents()

        assertTrue("expected success, got $result", result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page.occasionEvents.isNotEmpty())
        assertEquals(rawItems(raw, "occasion_events").size, page.occasionEvents.size)
        assertTrue(
            "first occasion event id must be non-blank",
            page.occasionEvents.first().id.isNotBlank()
        )
        assertEquals("Fixture dinner", page.occasionEvents.first().title)
    }

    @Test
    fun `listOccasionEvents include attendees sends the query and parses the expansion`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"occasion_events":[{"id":"e1","title":"BBQ","starts_at":"2026-07-04T15:00:00Z",
                    "sensitivity":"normal","attendees":[{"id":"a1","event_id":"e1",
                    "entity_id":"uid-1","contact_id":3,"contact_name":"Alice","rsvp":"accepted"}]}],
                    "total":1,"next_cursor":"","limit":25}"""
                )
            )

            val result = client.listOccasionEvents(includeAttendees = true)

            assertTrue("expected success, got $result", result.isSuccess)
            val event = result.getOrThrow().occasionEvents.single()
            val attendee = event.attendees!!.single()
            assertEquals("a1", attendee.id)
            assertEquals("Alice", attendee.contactName)
            assertEquals(3, attendee.contactId)
            assertEquals("accepted", attendee.rsvp)
            assertEquals("/api/v1/occasion-events?include=attendees", server.takeRequest().path)
        }

    @Test
    fun `listOccasionEvents default request has no include parameter`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"occasion_events":[]}"""))

        client.listOccasionEvents()

        assertEquals("/api/v1/occasion-events", server.takeRequest().path)
    }

    @Test
    fun `listCircles parses the spec-derived fixture`() = runBlocking {
        val raw = readFixture("circles-list.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))

        val result = client.listCircles()

        assertTrue("expected success, got $result", result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page.circles.isNotEmpty())
        assertEquals(rawItems(raw, "circles").size, page.circles.size)
        assertTrue("first circle id must be non-blank", page.circles.first().id.isNotBlank())
        assertEquals("contract-fixture-circle", page.circles.first().name)
    }

    @Test
    fun `listTags parses the spec-derived fixture`() = runBlocking {
        val raw = readFixture("tags-list.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))

        val result = client.listTags()

        assertTrue("expected success, got $result", result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page.tags.isNotEmpty())
        assertEquals(rawItems(raw, "tags").size, page.tags.size)
        assertTrue("first tag id must be non-blank", page.tags.first().id.isNotBlank())
        assertEquals("contract-fixture", page.tags.first().name)
    }

    @Test
    fun `listRelationshipEdges parses the spec-derived fixture`() = runBlocking {
        val raw = readFixture("relationship-edges-list.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))

        val result = client.listRelationshipEdges(CONTACT_UID)

        assertTrue("expected success, got $result", result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page.relationshipEdges.isNotEmpty())
        assertEquals(rawItems(raw, "relationship_edges").size, page.relationshipEdges.size)
        assertTrue(
            "first relationship edge id must be non-blank",
            page.relationshipEdges.first().id.isNotBlank()
        )
        assertEquals("friend_of", page.relationshipEdges.first().type)
    }

    @Test
    fun `listLifeEvents parses the spec-derived fixture`() = runBlocking {
        val raw = readFixture("life-events-list.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))

        val result = client.listLifeEvents(entityId = CONTACT_UID)

        assertTrue("expected success, got $result", result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page.lifeEvents.isNotEmpty())
        assertEquals(rawItems(raw, "life_events").size, page.lifeEvents.size)
        assertTrue("first life event id must be non-blank", page.lifeEvents.first().id.isNotBlank())
        assertEquals("graduated", page.lifeEvents.first().type)
    }

    @Test
    fun `getContactCounts parses the spec-derived counts fixture`() = runBlocking {
        val raw = readFixture("contact-counts.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))
        val root = rawRoot(raw)

        val result = client.getContactCounts()

        assertTrue("expected success, got $result", result.isSuccess)
        val counts = result.getOrThrow()
        assertEquals((root["all"] as Double).toInt(), counts.all)
        assertEquals((root["favorites"] as Double).toInt(), counts.favorites)
        assertEquals((root["has_contact_info"] as Double).toInt(), counts.hasContactInfo)
        // Issue #3258: counts are online-only and use the same owner-view
        // filter as listContacts -- no include_sensitive is sent.
        val request = server.takeRequest()
        assertEquals("/api/v1/contacts/counts", request.requestUrl?.encodedPath)
        assertNull(request.requestUrl?.queryParameter("include_sensitive"))
    }

    // MAINT-02 (issue #491): the Android client must tolerate unknown response
    // fields. Adding a response field is the canonical additive (non-breaking)
    // change, and a client that rejects unknown fields silently converts every
    // additive change into a breaking one -- so this property is a client-side
    // requirement, asserted here. Moshi's default is to ignore unknown fields
    // (no `failOnUnknown`), and these tests pin that: a fixture with a
    // not-yet-existent field injected at the top level and on a contact must
    // still parse, and the known fields must survive. It deliberately uses
    // [MoshiProvider.get], the same production singleton as the other tests in
    // this file, because a locally rebuilt Moshi could silently differ in
    // unknown-field handling (e.g. by setting failOnUnknown).
    @Test
    fun `listContacts tolerates unknown response fields`() = runBlocking {
        val raw = readFixture("contacts-list.json")
        val withUnknown = injectUnknownField(raw)
        server.enqueue(MockResponse().setResponseCode(200).setBody(withUnknown))

        val result = client.listContacts()

        assertTrue("unknown fields must not fail parsing, got $result", result.isSuccess)
        val page = result.getOrThrow()

        assertTrue(page.contacts.isNotEmpty())
        val primary = page.contacts.find { it.firstname == "Fixture" && it.lastname == "Primary" }
        assertNotNull("known contact must survive unknown fields", primary)
        assertEquals("1990-06-15", primary!!.birthday)
        assertEquals("fixture.primary@example.com", primary.primaryEmail)
    }

    @Test
    fun `getDashboard tolerates unknown response fields`() = runBlocking {
        val raw = readFixture("dashboard.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(injectUnknownField(raw)))

        val result = client.getDashboard()

        assertTrue("unknown fields must not fail parsing, got $result", result.isSuccess)
        val dashboard = result.getOrThrow()
        assertEquals(1, dashboard.upcomingReminders.size)
        assertEquals("Fix Primary", dashboard.upcomingReminders[0].contactName)
        assertTrue(dashboard.birthdays.isEmpty())
    }

    // ADR 0028 Decision 2 / issue #1263: the client must see the deployment
    // word and the capability list a server declares, so it can gate UI on
    // token presence rather than on "is this server local". Both fixtures are
    // generated from the same /health operation's two named examples.
    @Test
    fun `getHealth parses the full-server capability fixture`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(readFixture("health.json")))

        val result = client.getHealth()

        assertTrue("expected success, got $result", result.isSuccess)
        val health = result.getOrThrow()
        assertEquals("server", health.deployment)
        assertEquals(24, health.idempotencyRetentionHours)
        val capabilities = checkNotNull(health.capabilities) { "capabilities must parse" }
        assertTrue(capabilities.contains("contacts"))
        assertTrue(capabilities.contains("registration"))
        assertTrue(capabilities.contains("push"))
    }

    @Test
    fun `getHealth parses the embedded capability fixture`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(readFixture("health-embedded.json"))
        )

        val result = client.getHealth()

        assertTrue("expected success, got $result", result.isSuccess)
        val health = result.getOrThrow()
        assertEquals("embedded", health.deployment)
        assertEquals(24, health.idempotencyRetentionHours)
        val capabilities = checkNotNull(health.capabilities) { "capabilities must parse" }
        // Core product surfaces survive; the network-only ones are absent.
        assertTrue(capabilities.contains("contacts"))
        assertFalse(
            "calendar is not registered in embedded mode (storage only, #1367)",
            capabilities.contains("calendar")
        )
        assertFalse(
            "notifications is not registered in embedded mode (storage only, #1367)",
            capabilities.contains("notifications")
        )
        assertFalse("login is not registered in embedded mode", capabilities.contains("login"))
        assertFalse("push is not registered in embedded mode", capabilities.contains("push"))
        assertFalse("carddav is not registered in embedded mode", capabilities.contains("carddav"))
    }

    // Issue #3469: there were no error-envelope fixtures, so reason-code,
    // per-field-reason and lockout retry_after decoding were only pinned
    // against hand-written bodies in ApiErrorReasonTest. These parse the
    // spec-derived envelopes through the production Moshi singleton.
    @Test
    fun `updateContact parses the validation error fixture`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(readFixture("error-validation.json"))
        )

        val result = client.updateContact(1, ContactRecordInput())

        val error = result.exceptionOrNull() as ApiError.Client
        assertEquals(400, error.code)
        assertEquals(
            ErrorReason("validation_request_failed", emptyMap()),
            error.reason
        )
        assertEquals(
            mapOf("Name" to ErrorReason("validation_required", mapOf("field" to "Name"))),
            error.fieldReasons
        )
    }

    @Test
    fun `login parses the account-lockout 429 fixture`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(429).setBody(readFixture("error-lockout-429.json"))
        )

        val result = client.login("fixture", "wrong-password")

        val error = result.exceptionOrNull() as ApiError.Client
        assertEquals(429, error.code)
        // ApiClient folds the lockout's `retry_after` into the reason params
        // (it has no separate retryAfter property) — the value the lockout UI
        // counts down from. The flat body carries it both top-level and inside
        // reason_params; the fixture pins the reason-param shape.
        assertEquals(
            ErrorReason("auth_account_locked", mapOf("retry_after" to 90.0)),
            error.reason
        )
        assertEquals(90.0, error.reason?.params?.get("retry_after"))
    }

    @Test
    fun `updateContact parses the stale-precondition 412 fixture`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(412).setBody(readFixture("error-412.json"))
        )

        val result = client.updateContact(1, ContactRecordInput())

        val error = result.exceptionOrNull() as ApiError.PreconditionFailed
        assertEquals(
            "common_precondition_failed",
            error.reason?.code
        )
    }

    @Test
    fun `previewCardDavSyncScope parses the spec-derived preview fixture`() = runBlocking {
        val raw = readFixture("carddav-sync-scope-preview.json")
        assertEquals("removed_count on the wire", 12.0, rawRoot(raw)["removed_count"])
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))

        val preview = client.previewCardDavSyncScope(
            CardDavSyncScopeInput("include", listOf(CIRCLE_ID), CIRCLE_ID)
        ).getOrThrow()

        // A same-size swap: 12 contacts before and after, all of them different.
        assertEquals(12, preview.inScopeCount)
        assertEquals(12, preview.removedCount)
        assertEquals(80, preview.totalCount)
        assertEquals(listOf(CIRCLE_ID), preview.circleIds)
    }

    // Issue #4460: the v1.10 responses. Each assertion names a field the app reads, because an
    // unread field parses "successfully" to its default.

    @Test
    fun `getSystemStatus parses the image storage of every owner kind`() = runBlocking {
        server.enqueue(MockResponse().setBody(readFixture("system-status.json")))

        val storage = client.getSystemStatus().getOrThrow().storage

        assertEquals(
            ImageUsage(
                count = 12,
                bytes = 4_194_304,
                byKind = ImageByKind(
                    activity = ImageKindUsage(count = 3, bytes = 1_048_576),
                    note = ImageKindUsage(count = 2, bytes = 524_288),
                    contact = ImageKindUsage(count = 7, bytes = 2_621_440)
                )
            ),
            storage.images
        )
    }

    @Test
    fun `getSystemStatus parses the other fields of the spec-derived fixture`() = runBlocking {
        server.enqueue(MockResponse().setBody(readFixture("system-status.json")))

        val status = client.getSystemStatus().getOrThrow()

        assertEquals("degraded", status.overall)
        val storage = status.storage
        assertEquals(1_048_576L, storage.databaseBytes)
        assertEquals(68_719_476_736L, storage.filesystem.freeBytes)
        assertEquals(107_374_182_400L, storage.filesystem.totalBytes)
        assertEquals(
            DirectoryUsage("/app/data/images", 4_194_304, 24, truncated = true),
            storage.directories[1]
        )
        assertEquals(104_857L, storage.growth7dBytes)
        assertEquals(1_048_576L, storage.growth30dBytes)
        assertEquals(3_145_728L, storage.growth90dBytes)
        assertEquals("2028-03-15T00:00:00Z", storage.projectedFullAt)
        assertEquals(36, storage.usagePercent)
        assertEquals("ok", storage.threshold)
        assertEquals(HealthCheckDetail("ok"), status.health.dataIntegrity)
        assertEquals("not_configured", status.health.restoreDrill.status)
        assertEquals("image_sweep", status.health.backgroundJobs.jobs.single().name)
        assertEquals(
            HealthCheckDetail("degraded", "unreachable"),
            status.health.integrations["oidc"]
        )
        assertEquals(1, status.migration.pending)
        assertEquals(4096L, status.database.walBytes)
        assertEquals(90_061L, status.uptime.uptimeSeconds)
        assertEquals("2026-11-30T12:00:00Z", status.version.buildDate)
        assertEquals("SMTP_HOST", status.config.validation.single().field)
        assertEquals(false, status.config.features["metrics"])
        assertEquals("v1.10.1", status.update.latest)
        assertEquals(true, status.update.updateAvailable)
    }

    @Test
    fun `listContactSubscriptions parses sync health, conflicts and the terminal state`() =
        runBlocking {
            server.enqueue(MockResponse().setBody(readFixture("contact-subscriptions-list.json")))

            val subscriptions = client.listContactSubscriptions().getOrThrow()

            assertEquals(listOf(4, 5), subscriptions.map { it.id })
            val (healthy, moved) = subscriptions
            assertEquals("Work address book", healthy.name)
            assertEquals("alice", healthy.username)
            assertTrue(healthy.hasPassword)
            assertTrue(healthy.syncEnabled)
            assertEquals("success", healthy.lastSyncStatus)
            assertEquals("2026-12-01T06:00:00Z", healthy.lastSyncedAt)
            assertEquals("2026-12-01T06:00:00Z", healthy.lastSuccessAt)
            assertNull(healthy.lastFailureAt)
            assertEquals(900L, healthy.lastRunDurationMs)
            assertEquals(
                mapOf("created" to 1, "updated" to 2, "archived" to 0, "skipped" to 3),
                healthy.lastRunStats
            )
            assertNull(healthy.terminalFailureAt)
            assertEquals("", healthy.terminalReason)
            assertEquals(2, healthy.pendingConflicts)

            assertFalse(moved.hasPassword)
            assertFalse(moved.syncEnabled)
            assertNull(moved.lastSyncedAt)
            assertNull(moved.lastSuccessAt)
            assertEquals("error", moved.lastSyncStatus)
            assertEquals("The server moved this address book", moved.lastSyncError)
            assertEquals("2026-12-01T06:01:00Z", moved.lastAttemptAt)
            assertEquals("2026-12-01T06:01:00Z", moved.lastFailureAt)
            assertEquals(3, moved.consecutiveFailures)
            assertEquals("2026-11-29T06:01:00Z", moved.incidentFirstFailureAt)
            assertEquals("2026-12-01T06:01:00Z", moved.terminalFailureAt)
            assertEquals("redirected", moved.terminalReason)
            assertEquals(
                mapOf("url" to "https://new.example.com/addressbooks/alice/contacts/"),
                moved.terminalReasonParams
            )
        }

    @Test
    fun `applyHouseholdAddress parses the preview fixture`() = runBlocking {
        server.enqueue(
            MockResponse().setBody(readFixture("household-apply-address-preview.json"))
        )

        val preview =
            client.applyHouseholdAddress("hh-1", ApplyHouseholdAddressInput(dryRun = true))
                .getOrThrow()

        assertTrue(preview.dryRun)
        assertEquals(HouseholdApplyModes.REPLACE_HOME, preview.mode)
        assertEquals(
            ApplyHouseholdAddressSensitiveSource(
                triggered = true,
                memberVCardUids = listOf(SENSITIVE_MEMBER_UID)
            ),
            preview.sensitiveSource
        )
        assertEquals(SENSITIVE_MEMBER_UID, preview.members[0].memberVCardUid)
        assertEquals(
            listOf(
                HouseholdApplyOutcomes.UNCHANGED to "e-41-7",
                HouseholdApplyOutcomes.REPLACED to "e-42-3",
                HouseholdApplyOutcomes.ADDED to "e-43-1",
                HouseholdApplyOutcomes.SKIPPED_PET to "e-44-2"
            ),
            preview.members.map { it.outcome to it.revision }
        )
        assertEquals("Old Mill Lane, Springfield", preview.members[1].previousAddress?.full)
        assertEquals(
            listOf("Old Mill Lane", "Springfield"),
            preview.members[1].previousAddress?.components?.map { it.value }
        )
        assertNull(preview.members[0].previousAddress)
    }

    @Test
    fun `applyHouseholdAddress parses the applied fixture`() = runBlocking {
        server.enqueue(
            MockResponse().setBody(readFixture("household-apply-address-applied.json"))
        )

        val applied =
            client.applyHouseholdAddress("hh-1", ApplyHouseholdAddressInput()).getOrThrow()

        assertFalse(applied.dryRun)
        assertEquals(HouseholdApplyModes.FILL_EMPTY, applied.mode)
        assertEquals(ApplyHouseholdAddressSensitiveSource(), applied.sensitiveSource)
        assertEquals(
            listOf(
                HouseholdApplyOutcomes.ADDED to null,
                HouseholdApplyOutcomes.SKIPPED_HAS_HOME to null,
                HouseholdApplyOutcomes.SKIPPED_STALE to null,
                HouseholdApplyOutcomes.FAILED to "contact_not_found"
            ),
            applied.members.map { it.outcome to it.reasonCode }
        )
    }

    @Test
    fun `applyHouseholdAddress parses the sensitive-source 409 fixture`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(409)
                .setBody(readFixture("error-household-address-sensitive-source-409.json"))
        )

        val error = client.applyHouseholdAddress("hh-1", ApplyHouseholdAddressInput())
            .exceptionOrNull() as ApiError.Client

        assertEquals(409, error.code)
        assertEquals(
            ErrorReason("household_address_sensitive_source", emptyMap()),
            error.reason
        )
        assertEquals(listOf(SENSITIVE_MEMBER_UID), error.details?.get("member_vcard_uids"))
    }

    // Issue #4446: both clients used to drop the values a merge will not carry over.
    @Test
    fun `previewMerge parses the values that will not be carried over`() = runBlocking {
        val raw = readFixture("contact-merge-preview.json")
        rawItems(raw, "not_carried")
        server.enqueue(MockResponse().setResponseCode(200).setBody(raw))

        val preview = client.previewMerge(ContactMergeRequest(11, 12)).getOrThrow()

        assertEquals(
            listOf(
                ContactMergeNotCarried("pronouns", "she/her"),
                ContactMergeNotCarried("passthrough.vcard.X-CLUB", "gold"),
                ContactMergeNotCarried("card.language", "de")
            ),
            preview.notCarried
        )
        assertEquals("job_title", preview.resolution.allConflicts.single().field)
    }

    @Test
    fun `a merge preview from an older server has nothing to report as not carried`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"keep_id":11,"merge_id":12}""")
            )

            val preview = client.previewMerge(ContactMergeRequest(11, 12)).getOrThrow()

            assertTrue(preview.notCarried.isEmpty())
        }

    @Test
    fun `the merge commit response carries the values that were not carried over`() {
        val response = MoshiProvider.get().adapter(ContactMergeCommitResponse::class.java).fromJson(
            """{"message":"ok","not_carried":[{"field":"pronouns","value":"she/her"}]}"""
        )

        assertEquals(
            listOf(ContactMergeNotCarried("pronouns", "she/her")),
            response?.notCarried
        )
    }

    private fun readFixture(name: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(name)) {
            "missing test resource $name -- check build.gradle.kts's resources.srcDirs"
        }.bufferedReader().readText()

    /**
     * Parses a fixture's raw JSON into generic Map/List structures (not the
     * typed data classes), so a test can distinguish an *absent* key from one
     * whose value equals the typed default -- the trap-8 distinction.
     */
    private fun rawRoot(raw: String): Map<*, *> =
        MoshiProvider.get().adapter(Any::class.java).fromJson(raw) as Map<*, *>

    /** Asserts a collection key is on the wire and non-empty, then returns its raw rows. */
    private fun rawItems(raw: String, key: String): List<*> {
        val root = rawRoot(raw)
        assertTrue("$key must be present on the wire", root.containsKey(key))
        val items = root[key] as List<*>
        assertTrue("$key must be non-empty on the wire", items.isNotEmpty())
        return items
    }

    /**
     * Injects a not-yet-existent field into a fixture's top-level object (and
     * into every contact row) so the MAINT-02 unknown-field tolerance tests
     * exercise a response shape that is *newer* than this client. Re-serializes
     * through the same Moshi singleton so the injected payload is valid JSON.
     */
    private fun injectUnknownField(raw: String): String {
        val root = rawRoot(raw).toMutableMap()
        root["__maint02_unknown_field__"] = mapOf("nested" to listOf("a", 1, null))
        (root["contacts"] as? List<*>)?.let { contacts ->
            root["contacts"] = contacts.map { contact ->
                (contact as Map<*, *>).toMutableMap().apply {
                    this["__maint02_unknown_field__"] = listOf("x", "y")
                }
            }
        }
        @Suppress("UNCHECKED_CAST")
        val json = MoshiProvider.get().adapter<Any>(Any::class.java).toJson(root as Any)
        return json
    }

    companion object {
        private const val SENSITIVE_MEMBER_UID = "b3c1f6a2-5d4e-4f7a-8b9c-0d1e2f3a4b5c"
        private const val FIXTURE_PRIMARY_UID = "458bc9ba-b9a7-4853-a3f8-d9cd907bbc9f"

        /** The contact id the contact-scoped fixture examples embed (`contact_id: 11`). */
        private const val CONTACT_ID = 11
        private const val CONTACT_UID = FIXTURE_PRIMARY_UID
        private const val CIRCLE_ID = "3f2c1f9e-3b0c-4a41-8a43-0c2a3c9d9a11"
    }
}
