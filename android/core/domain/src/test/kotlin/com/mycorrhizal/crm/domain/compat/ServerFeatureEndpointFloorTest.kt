package com.mycorrhizal.crm.domain.compat

import com.mycorrhizal.crm.model.AppVersion
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The endpoint-floor completeness guard (issue #3714). The bug class it closes: a new Android
 * screen calls an endpoint a v1.8.x server does not have (or, worse, one that exists with
 * different semantics), and nothing forces the author to add a [ServerFeature] floor — PR #3712
 * found a "Retire custom field" that a v1.8 server ran as a hard delete.
 *
 * Every endpoint `ApiClient.kt` calls must be one of:
 * 1. in `endpoint-floors/baseline-v1.8.0.txt` — already called by the v1.8.0 app, so any server
 *    this app supports (>= [ServerCapabilities.MIN_SUPPORTED_SERVER_VERSION]) has it; or
 * 2. in `endpoint-floors/classified-since-v1.8.0.txt` as `KEY | FEATURE <ServerFeature name>`
 *    (that feature's floor must be above the supported baseline), or
 *    `KEY | ALLOW <written reason>` (e.g. the call's result is already optional in the UI).
 *
 * To extend: run this test after adding an endpoint; the failure prints the exact line(s) to
 * paste into `classified-since-v1.8.0.txt`. Do not add to the baseline file — it is the frozen
 * v1.8.0 snapshot (regenerate it only when the supported floor itself is raised).
 *
 * Scope: the key is `VERB /path` (see [ApiEndpointScanner]); a new query parameter on an
 * existing path is not detected and needs a hand-written gate and a KDoc note.
 */
class ServerFeatureEndpointFloorTest {

    private val current: Set<String> by lazy { ApiEndpointScanner.scan(apiClientSource()) }

    private val baseline: Set<String> by lazy { keysOf(resource("baseline-v1.8.0.txt")) }

    private val classified: Map<String, String> by lazy {
        resource("classified-since-v1.8.0.txt").lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .associate { line ->
                val parts = line.split(" | ", limit = 2)
                assertEquals(
                    "malformed line (want 'KEY | FEATURE X' or 'KEY | ALLOW why'): $line",
                    2,
                    parts.size
                )
                parts[0].trim() to parts[1].trim()
            }
    }

    @Test
    fun `the scanner reads a plausible route set from ApiClient`() {
        // Guards the guard: a scanner that silently found nothing would pass everything.
        assertTrue("only ${current.size} endpoints found", current.size > MIN_PLAUSIBLE_ENDPOINTS)
        assertTrue(current.contains("GET /contacts/{}"))
        assertTrue(current.contains("POST /field-definitions/{}/restore"))
        assertTrue(current.contains("GET /contacts/{}/export.md"))
    }

    @Test
    fun `every endpoint added since v1_8_0 maps to a server floor or an explained allowance`() {
        val unclassified = (current - baseline - classified.keys).sorted()
        if (unclassified.isNotEmpty()) {
            fail(
                "ApiClient calls ${unclassified.size} endpoint(s) added since v1.8.0 with no server " +
                    "floor. Gate each behind a ServerFeature (floor above " +
                    "${ServerCapabilities.MIN_SUPPORTED_SERVER_VERSION}) or explain why none is " +
                    "needed, then add the line to endpoint-floors/classified-since-v1.8.0.txt:\n" +
                    unclassified.joinToString(
                        "\n"
                    ) { "$it | FEATURE <NAME>   (or: ALLOW <reason>)" }
            )
        }
    }

    @Test
    fun `a FEATURE classification names a real feature whose floor is above the supported baseline`() {
        for ((key, decision) in classified) {
            if (!decision.startsWith("FEATURE ")) continue
            val name = decision.removePrefix("FEATURE ").trim()
            val feature = ServerFeature.entries.firstOrNull { it.name == name }
            assertTrue("$key: no ServerFeature named '$name'", feature != null)
            assertTrue(
                "$key: $name has floor ${feature!!.minServerVersion}, not above " +
                    "${ServerCapabilities.MIN_SUPPORTED_SERVER_VERSION}, so it gates nothing",
                feature.minServerVersion > ServerCapabilities.MIN_SUPPORTED_SERVER_VERSION
            )
        }
    }

    @Test
    fun `every classification is FEATURE or an ALLOW with a written reason`() {
        for ((key, decision) in classified) {
            val ok = decision.startsWith("FEATURE ") ||
                (
                    decision.startsWith(
                        "ALLOW "
                    ) && decision.removePrefix("ALLOW ").trim().length >= MIN_REASON
                    )
            assertTrue("$key: '$decision' is neither FEATURE <name> nor ALLOW <reason>", ok)
        }
    }

    @Test
    fun `the classification list holds no stale or baseline entries`() {
        val stale = classified.keys.filter { it !in current }
        assertTrue("classified but no longer called (delete the line): $stale", stale.isEmpty())
        val inBaseline = classified.keys.filter { it in baseline }
        assertTrue(
            "already in the v1.8.0 baseline (delete the line): $inBaseline",
            inBaseline.isEmpty()
        )
    }

    @Test
    fun `the DAV password policy endpoint is classified behind its feature`() {
        // Issue #3895: a server before v1.5.1 answers 404, so an ALLOW would not do.
        val key = "PATCH /users/dav-password-policy"
        assertTrue("ApiClient does not call $key", key in current)
        assertEquals("FEATURE DAV_PASSWORD_POLICY", classified[key])
    }

    @Test
    fun `the revoke-other-sessions endpoint is allowed on every supported server`() {
        // Issue #3896: only the Android call is new, so there is no floor to gate it on.
        val key = "DELETE /sessions"
        assertTrue("ApiClient does not call $key", key in current)
        assertEquals(
            "ALLOW exists since v0.6.12, below the supported server floor v1.0.0",
            classified[key]
        )
    }

    @Test
    fun `the delete-account endpoint is allowed on every supported server`() {
        // Issue #3898: only the Android call is new, so there is no floor to gate it on.
        val key = "DELETE /account"
        assertTrue("ApiClient does not call $key", key in current)
        assertEquals(
            "ALLOW exists since v1.0.0 (ADR 0020, #972), the supported server floor",
            classified[key]
        )
    }

    @Test
    fun `the OIDC reauth endpoint is allowed because older servers never trigger it`() {
        // Issues #4028/#4051: GET /users/me's has_password (absent -> treated as true) is the
        // only way a password-less account is detected; a server without that field never calls it.
        val key = "POST /account/reauth/oidc"
        assertTrue("ApiClient does not call $key", key in current)
        assertEquals(
            "ALLOW only reachable when has_password is false, a field added with this route",
            classified[key]
        )
    }

    @Test
    fun `both birthday filter endpoints are classified behind their feature`() {
        // Issue #3899: a server before v1.9.0 answers 404, so an ALLOW would not do.
        listOf("GET /users/me/birthday-filter", "PUT /users/me/birthday-filter").forEach { key ->
            assertTrue("ApiClient does not call $key", key in current)
            assertEquals(key, "FEATURE BIRTHDAY_FILTER", classified[key])
        }
    }

    @Test
    fun `the time format endpoint is classified behind its feature`() {
        // Issue #4442: a server before v1.5.0 (#1830) answers 404, so an ALLOW would not do.
        val key = "PATCH /users/time-format"
        assertTrue("ApiClient does not call $key", key in current)
        assertEquals("FEATURE TIME_FORMAT", classified[key])
        assertEquals(
            AppVersion(1, 5, 0),
            ServerFeature.entries.single { it.name == "TIME_FORMAT" }.minServerVersion
        )
    }

    @Test
    fun `all three CardDAV sync scope endpoints are classified behind their feature`() {
        // Issue #3900: a server before v1.6.0 answers 404, so an ALLOW would not do.
        listOf(
            "GET /users/me/carddav-sync-scope",
            "PUT /users/me/carddav-sync-scope",
            "POST /users/me/carddav-sync-scope/preview"
        ).forEach { key ->
            assertTrue("ApiClient does not call $key", key in current)
            assertEquals(key, "FEATURE CARDDAV_SYNC_SCOPE", classified[key])
        }
    }

    @Test
    fun `the four contact subscription endpoints are allowed on every supported server`() {
        // Issue #3901: only the Android calls are new, so there is no floor to gate them on.
        listOf(
            "POST /contact-subscriptions",
            "PUT /contact-subscriptions/{}",
            "DELETE /contact-subscriptions/{}",
            "POST /contact-subscriptions/{}/sync"
        ).forEach { key ->
            assertTrue("ApiClient does not call $key", key in current)
            assertEquals(
                key,
                "ALLOW exists since v1.0.0 " +
                    "(contact subscriptions predate the supported server floor)",
                classified[key]
            )
        }
    }

    @Test
    fun `all five feed endpoints are classified behind their feature`() {
        // Issue #3902: a server before v1.3.0 answers 404, so an ALLOW would not do.
        listOf(
            "GET /feeds",
            "POST /feeds",
            "POST /feeds/{}/rotate",
            "DELETE /feeds/{}",
            "POST /feeds/revoke-all"
        ).forEach { key ->
            assertTrue("ApiClient does not call $key", key in current)
            assertEquals(key, "FEATURE FEEDS", classified[key])
        }
    }

    @Test
    fun `the system status endpoint is allowed on every supported server`() {
        // Issue #3903: only the Android call is new, so there is no floor to gate it on.
        val key = "GET /admin/system-status"
        assertTrue("ApiClient does not call $key", key in current)
        assertEquals(
            "ALLOW exists since v0.6.2, below the supported server floor v1.0.0; " +
                "admin-only and the screen is hidden unless the multi-user admin gate holds",
            classified[key]
        )
    }

    // --- the scanner itself, on synthetic source ---------------------------------------------

    @Test
    fun `a new path constant with a new call is reported as a new key`() {
        val source = """
            class ApiClient {
                suspend fun listThings(): Result<Unit> =
                    executeGet("${'$'}PLACEHOLDER_ORIGIN${'$'}THINGS_PATH") { _, _ -> Unit }

                suspend fun fixThing(id: Int): Result<Unit> =
                    executePostEmpty("${'$'}THINGS_PATH/${'$'}id/fix") { _, _ -> Unit }

                companion object {
                    private const val API_V1 = "/api/v1"
                    private const val THINGS_PATH = "${'$'}API_V1/things"
                }
            }
        """.trimIndent()
        assertEquals(setOf("GET /things", "POST /things/{}/fix"), ApiEndpointScanner.scan(source))
    }

    @Test
    fun `an endpoint absent from both lists fails the completeness check`() {
        val withFake = current + "GET /fake-endpoint-added-for-the-proof"
        val unclassified = withFake - baseline - classified.keys
        assertTrue("GET /fake-endpoint-added-for-the-proof" in unclassified)
    }

    private fun keysOf(text: String): Set<String> =
        text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()

    private fun resource(name: String): String {
        val url = javaClass.classLoader!!.getResource("endpoint-floors/$name")
        return requireNotNull(url) { "missing test resource endpoint-floors/$name" }.readText()
    }

    /** Path comes from the build (declared as a task input so a change re-runs the test). */
    private fun apiClientSource(): String {
        val path = requireNotNull(System.getProperty("apiClient.source")) {
            "apiClient.source is set by core/domain/build.gradle.kts"
        }
        return File(path).readText()
    }

    private companion object {
        const val MIN_PLAUSIBLE_ENDPOINTS = 150
        const val MIN_REASON = 12
    }
}
