package com.mycorrhizal.crm.e2e

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

/**
 * Minimal API harness for the E2E suite's *seeding*, *cleanup*, and *contract*
 * calls (issue #238). Deliberately independent of the app's Hilt graph and
 * [com.mycorrhizal.crm.network.ApiClient]: the tests drive the real UI, and
 * this helper only covers the setup/teardown and a few server-side checks the
 * UI cannot reach cheaply (idempotent user registration, per-test contact
 * creation/cleanup, audit-log reads and the audit-undo 400-on-delete check).
 *
 * Requests are plain blocking OkHttp calls on the instrumentation thread. The
 * login call captures the JWT from the Set-Cookie header exactly the way the
 * app's own ApiClient does — the backend mints the token in an httpOnly
 * cookie, never in the JSON body.
 */
class E2eBackend(private val serverUrl: String = E2eConfig.serverUrl) {
    /** A contact as created by this suite. [uid] is the vCard UID used as the
     *  audit log's entity_id. */
    data class SeedContact(val id: Long, val uid: String)

    /** A confirmed TOTP enrollment minted by the API (issue #3470). */
    data class TwoFactorEnrollment(val secret: String, val recoveryCodes: List<String>)

    private val apiBase = "$serverUrl/api/v1"
    private val jsonType = "application/json".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private var authToken: String? = null

    // --- session ------------------------------------------------------------

    /** A lightweight reachability probe (the unauthenticated liveness check).
     *  Used by tests that target a backend instance that only exists in some
     *  CI legs (issue #528's force-update backend) so they skip cleanly when
     *  it is not running. */
    fun isReachable(): Boolean = try {
        val response = client.newCall(
            Request.Builder().url("$serverUrl/health/live").build()
        ).execute()
        response.use { it.isSuccessful }
    } catch (_: Exception) {
        false
    }

    /** Closes pooled connections, which do not survive the device's network going off and on. */
    fun dropConnections() = client.connectionPool.evictAll()

    /** Registers the seed account. 409 (already exists from a prior run) is
     *  treated as success. */
    fun registerSeedUser(
        username: String = E2eConfig.SEED_USERNAME,
        email: String = E2eConfig.SEED_EMAIL,
        password: String = E2eConfig.SEED_PASSWORD
    ) {
        val body = JSONObject()
            .put("username", username)
            .put("email", email)
            .put("password", password)
            .toString()
        post("/register", body).use {
            check(it.code == 201 || it.code == 409) {
                "seed-user registration failed: ${it.code} ${it.body.string().orEmpty()}"
            }
        }
    }

    /** Logs in as the seed user and keeps the bearer token for later calls. */
    fun login(
        identifier: String = E2eConfig.SEED_USERNAME,
        password: String = E2eConfig.SEED_PASSWORD
    ): String {
        val body = JSONObject()
            .put("identifier", identifier)
            .put("password", password)
            .toString()
        post("/login", body).use {
            check(
                it.code == 200
            ) { "seed-user login failed: ${it.code} ${it.body.string().orEmpty()}" }
            val token = Cookie.parseAll("$serverUrl/".toHttpUrl(), it.headers)
                .firstOrNull { cookie -> cookie.name == "auth_token" }
                ?.value
            check(!token.isNullOrBlank()) { "login succeeded but no auth_token cookie was set" }
            authToken = token
            return token
        }
    }

    /**
     * Enrols TOTP on the logged-in account (issue #3470) and returns the
     * secret plus the one-time recovery codes. Confirming bumps token_version
     * and revokes this client's bearer, so no further authenticated call is
     * made here — callers re-authenticate (or use [loginWithRecoveryCode]).
     */
    fun enableTwoFactor(): TwoFactorEnrollment {
        val secret = post("/users/2fa/setup", "{}", authenticated = true).use {
            check(
                it.code == 200
            ) { "2FA setup failed: ${it.code} ${it.body.string().orEmpty()}" }
            JSONObject(it.body.string().orEmpty()).optString("secret")
        }
        check(secret.isNotBlank()) { "2FA setup returned no secret" }
        val code = Totp.codeAt(secret)
        val recoveryCodes = post(
            "/users/2fa/confirm",
            JSONObject().put("code", code).toString(),
            authenticated = true
        ).use {
            check(
                it.code == 200
            ) { "2FA confirm failed: ${it.code} ${it.body.string().orEmpty()}" }
            val codes = JSONObject(it.body.string().orEmpty()).optJSONArray("recovery_codes")
                ?: JSONArray()
            (0 until codes.length()).map { index -> codes.getString(index) }
        }
        check(recoveryCodes.size >= 2) { "2FA confirm returned fewer than two recovery codes" }
        authToken = null
        return TwoFactorEnrollment(secret, recoveryCodes)
    }

    /**
     * Logs in as an account with 2FA using a recovery code, keeping the minted
     * bearer for teardown calls. The short-lived `2fa_pending` cookie from the
     * password step is carried explicitly (this harness has no CookieJar).
     */
    fun loginWithRecoveryCode(identifier: String, password: String, recoveryCode: String): String {
        var pending: String? = null
        post(
            "/login",
            JSONObject().put("identifier", identifier).put("password", password).toString()
        ).use {
            check(
                it.code == 200
            ) { "2FA-account login failed: ${it.code} ${it.body.string().orEmpty()}" }
            pending = cookieValue(it, "2fa_pending")
        }
        check(!pending.isNullOrBlank()) { "password step returned no 2fa_pending cookie" }
        post(
            "/login/2fa",
            JSONObject().put("code", recoveryCode).toString(),
            extraHeaders = mapOf("Cookie" to "2fa_pending=$pending")
        ).use {
            check(
                it.code == 200
            ) { "recovery-code login failed: ${it.code} ${it.body.string().orEmpty()}" }
            val token = cookieValue(it, "auth_token")
            check(!token.isNullOrBlank()) { "recovery-code login set no auth_token cookie" }
            authToken = token
            return token
        }
    }

    /** DELETE /account (issue #972 self-erasure); returns the HTTP status. */
    fun deleteAccount(currentPassword: String, secondFactorCode: String): Int = deleteWithBody(
        "/account",
        JSONObject()
            .put("current_password", currentPassword)
            .put("totp_code", secondFactorCode)
            .toString(),
        authenticated = true
    ).use { it.code }

    /** Ends every session except this client's — the app's session is revoked. */
    fun revokeOtherSessions(): Int = delete("/sessions", authenticated = true).use {
        check(
            it.code == 200
        ) { "session revoke failed: ${it.code} ${it.body.string().orEmpty()}" }
        JSONObject(it.body.string().orEmpty()).optInt("revoked")
    }

    // --- contacts ------------------------------------------------------------

    /** Creates a contact whose display name is "$givenName $surname". */
    fun createContact(givenName: String, surname: String): SeedContact {
        val components = JSONArray()
            .put(JSONObject().put("kind", "given").put("value", givenName))
            .put(JSONObject().put("kind", "surname").put("value", surname))
        val body = JSONObject()
            .put("card", JSONObject().put("name", JSONObject().put("components", components)))
            .toString()
        post("/contacts", body, authenticated = true).use {
            check(it.code == 200 || it.code == 201) {
                "create contact failed: ${it.code} ${it.body.string().orEmpty()}"
            }
            val json = JSONObject(it.body.string().orEmpty())
            val contact = json.optJSONObject("contact") ?: json
            val id = contact.optLong("id")
            val uid = contact.optString("uid").takeIf { uid -> uid.isNotBlank() }
            check(id > 0 && uid != null) { "create contact response lacked id/uid: $json" }
            return SeedContact(id, uid)
        }
    }

    fun deleteContact(id: Long) {
        delete("/contacts/$id", authenticated = true).use {
            check(it.code in 200..299 || it.code == 404) {
                "delete contact failed: ${it.code} ${it.body.string().orEmpty()}"
            }
        }
    }

    /** The caller's trash entries, newest first (issue #2002). */
    fun trashEntries(limit: Int = 200): List<JSONObject> =
        get("/trash/contacts?limit=$limit", authenticated = true).use {
            check(it.code == 200) { "trash list failed: ${it.code} ${it.body.string().orEmpty()}" }
            val contacts = JSONObject(
                it.body.string().orEmpty()
            ).optJSONArray("contacts") ?: JSONArray()
            (0 until contacts.length()).map { i -> contacts.getJSONObject(i) }
        }

    /** True when the contact is live (a 200 from the detail endpoint). */
    fun contactExists(id: Long): Boolean =
        get("/contacts/$id", authenticated = true).use { it.code == 200 }

    /** The detail endpoint's flat state, parsed as JSON — carries `archived`
     *  and `is_favorite` alongside the nested card. */
    fun contactState(id: Long): JSONObject {
        get("/contacts/$id", authenticated = true).use {
            check(
                it.code == 200
            ) { "get contact failed: ${it.code} ${it.body.string().orEmpty()}" }
            return JSONObject(it.body.string().orEmpty())
        }
    }

    /**
     * Renames a contact through the real PUT (issue #3470's conflict test).
     * Reads the current record first so the full Card/CRM round-trips unchanged
     * and the write carries the record's own revision in `If-Match` — a
     * subsequent stale save from the app must 412 instead of overwriting this.
     */
    fun updateContactName(id: Long, givenName: String, surname: String): JSONObject {
        val current = contactState(id)
        val revision = current.optInt("revision")
        check(revision > 0) { "contact $id carried no revision to update against: $current" }
        val card = current.optJSONObject("card") ?: JSONObject()
        card.put(
            "name",
            JSONObject().put(
                "components",
                JSONArray()
                    .put(JSONObject().put("kind", "given").put("value", givenName))
                    .put(JSONObject().put("kind", "surname").put("value", surname))
            )
        )
        val body = JSONObject().put("card", card)
        current.optJSONObject("crm")?.let { body.put("crm", it) }
        current.optJSONObject("passthrough")?.let { body.put("passthrough", it) }
        body.put("gender", current.optString("gender"))
        return put(
            "/contacts/$id",
            body.toString(),
            authenticated = true,
            ifMatch = revision
        ).use {
            check(
                it.code == 200
            ) { "contact update failed: ${it.code} ${it.body.string().orEmpty()}" }
            JSONObject(it.body.string().orEmpty())
        }
    }

    /** The contact's reminders as the detail read returns them. */
    fun reminders(contactId: Long): List<JSONObject> {
        val reminders = contactState(contactId).optJSONArray("reminders") ?: JSONArray()
        return (0 until reminders.length()).map { index -> reminders.getJSONObject(index) }
    }

    /** Deletes every contact whose firstname starts with
     *  [E2eConfig.TEST_CONTACT_PREFIX] — crashed-run leftovers. */
    fun cleanupTestContacts() {
        searchContacts(E2eConfig.TEST_CONTACT_PREFIX)
            .filter { (_, given) -> given.startsWith(E2eConfig.TEST_CONTACT_PREFIX) }
            .forEach { (id) -> deleteContact(id) }
    }

    /** Contacts matching [query], as (id, firstname, lastname). */
    private fun searchContacts(query: String): List<Triple<Long, String, String>> {
        val response = get("/contacts?search=${urlEncode(query)}&limit=200", authenticated = true)
        response.use {
            check(
                it.code == 200
            ) { "contact search failed: ${it.code} ${it.body.string().orEmpty()}" }
            val contacts = JSONObject(
                it.body.string().orEmpty()
            ).optJSONArray("contacts") ?: JSONArray()
            return (0 until contacts.length()).map { i ->
                val c = contacts.getJSONObject(i)
                Triple(c.optLong("id"), c.optString("firstname"), c.optString("lastname"))
            }
        }
    }

    /** The raw list JSON (`GET /contacts?limit=200`) — for tests asserting on what an account holds. */
    fun contactsJson(): String = get("/contacts?limit=200", authenticated = true).use {
        check(
            it.code == 200
        ) { "contact list failed: ${it.code} ${it.body.string().orEmpty()}" }
        it.body.string().orEmpty()
    }

    /** How many of the caller's contacts have [marker] in their name (search is by name). */
    fun countContactsWithMarker(marker: String): Int =
        if (marker.isBlank()) 0 else searchContacts(marker).size

    // --- custom fields (ADR 0046, issues #3375/#3377/#3360) ------------------

    /** A seeded FieldDefinition; [key] is the machine name the purge confirmation echoes. */
    data class SeedFieldDefinition(val id: String, val key: String, val label: String)

    /** Creates a definition through POST /field-definitions. */
    fun createFieldDefinition(
        label: String,
        key: String,
        type: String = "string",
        multi: Boolean = false,
        sensitivity: String = "normal"
    ): SeedFieldDefinition {
        val body = JSONObject()
            .put("label", label)
            .put("key", key)
            .put("type", type)
            .put("sensitivity", sensitivity)
            .put("constraints", JSONObject().put("multi", multi))
            .toString()
        post("/field-definitions", body, authenticated = true).use {
            check(it.code == 201) {
                "create field definition failed: ${it.code} ${it.body.string().orEmpty()}"
            }
            val json = JSONObject(it.body.string().orEmpty())
            val definition = json.optJSONObject("field_definition") ?: json
            val id = definition.optString("id")
            check(id.isNotBlank()) { "create field definition response lacked id: $json" }
            return SeedFieldDefinition(id, key, label)
        }
    }

    /**
     * The caller's definitions, in display order. [includeRetired] defaults to true so cleanup and
     * the retired/restore lifecycle can find rows the active list hides.
     */
    fun listFieldDefinitions(includeRetired: Boolean = true): List<JSONObject> = get(
        "/field-definitions?limit=100&include_retired=$includeRetired",
        authenticated = true
    ).use {
        check(it.code == 200) {
            "field definition list failed: ${it.code} ${it.body.string().orEmpty()}"
        }
        val definitions = JSONObject(
            it.body.string().orEmpty()
        ).optJSONArray("field_definitions") ?: JSONArray()
        (0 until definitions.length()).map { i -> definitions.getJSONObject(i) }
    }

    /** Full-replace of one contact's custom-field values (PUT /contacts/:id/field-values). */
    fun setContactFieldValues(contactId: Long, values: List<Pair<String, Any?>>) {
        val fieldValues = JSONArray()
        values.forEach { (definitionId, value) ->
            fieldValues.put(
                JSONObject()
                    .put("field_definition_id", definitionId)
                    .put("value", value)
            )
        }
        val body = JSONObject().put("field_values", fieldValues).toString()
        put("/contacts/$contactId/field-values", body, authenticated = true).use {
            check(it.code == 200) {
                "set field values failed: ${it.code} ${it.body.string().orEmpty()}"
            }
        }
    }

    /** DELETE /field-definitions/:id — retires the definition, keeping its values (ADR 0046). */
    fun retireFieldDefinition(id: String) {
        delete("/field-definitions/$id", authenticated = true).use {
            check(it.code == 200) {
                "retire field definition failed: ${it.code} ${it.body.string().orEmpty()}"
            }
        }
    }

    /** POST /field-definitions/:id/restore. */
    fun restoreFieldDefinition(id: String) {
        post("/field-definitions/$id/restore", "", authenticated = true).use {
            check(it.code == 200) {
                "restore field definition failed: ${it.code} ${it.body.string().orEmpty()}"
            }
        }
    }

    /** DELETE /field-definitions/:id/purge?confirm=<key> — permanent, values included. */
    fun purgeFieldDefinition(id: String, key: String) {
        delete("/field-definitions/$id/purge?confirm=${urlEncode(key)}", authenticated = true).use {
            check(it.code == 200) {
                "purge field definition failed: ${it.code} ${it.body.string().orEmpty()}"
            }
        }
    }

    /** Retires (when still active) then purges the definition with [key], if it still exists. */
    fun removeFieldDefinitionByKey(key: String) {
        val definition = listFieldDefinitions().firstOrNull { it.optString("key") == key } ?: return
        val id = definition.optString("id")
        if (definition.optString("retired_at").isBlank()) retireFieldDefinition(id)
        purgeFieldDefinition(id, key)
    }

    // --- MCP assistant activity (issues #3354/#3351) -------------------------

    /** A created API token; [token] is the one-time plaintext, [name] labels history rows. */
    data class SeedApiToken(val id: Long, val token: String, val name: String)

    /** POST /api-tokens with explicit [scopes] (MCP calls need the `mcp` scope). */
    fun createApiToken(name: String, scopes: List<String>): SeedApiToken {
        val body = JSONObject()
            .put("name", name)
            .put("scopes", JSONArray(scopes))
            .put("expires_in_days", 1)
            .toString()
        post("/api-tokens", body, authenticated = true).use {
            check(it.code == 201) {
                "create api token failed: ${it.code} ${it.body.string().orEmpty()}"
            }
            val json = JSONObject(it.body.string().orEmpty())
            val id = json.optLong("id")
            val plaintext = json.optString("token")
            check(id > 0 && plaintext.isNotBlank()) {
                "create api token response lacked id/token: $json"
            }
            return SeedApiToken(id, plaintext, name)
        }
    }

    /** DELETE /api-tokens/:id — revokes the token (history keeps naming it). */
    fun revokeApiToken(id: Long) {
        delete("/api-tokens/$id", authenticated = true).use {
            check(it.code in 200..299 || it.code == 404) {
                "revoke api token failed: ${it.code} ${it.body.string().orEmpty()}"
            }
        }
    }

    /**
     * One JSON-RPC `tools/call` against the stateless `/mcp` endpoint, authenticated with the
     * token (not the seeding session): that is what the owner's MCP call history records.
     * [argumentsJson] is raw JSON so a test can pass nested input without a builder.
     */
    fun callMcpTool(token: String, tool: String, argumentsJson: String = "{}"): JSONObject {
        val body = """
            {"jsonrpc":"2.0","id":1,"method":"tools/call",
             "params":{"name":"$tool","arguments":$argumentsJson}}
        """.trimIndent()
        val request = Request.Builder()
            .url("$serverUrl/mcp")
            .header("Authorization", "Bearer $token")
            // The streamable-HTTP transport negotiates JSON (the server sets JSONResponse).
            .header("Accept", "application/json, text/event-stream")
            .apply { clientVersion() }
            .post(body.toRequestBody(jsonType))
            .build()
        client.newCall(request).execute().use {
            check(it.code == 200) {
                "MCP tools/call failed: ${it.code} ${it.body.string().orEmpty()}"
            }
            val json = JSONObject(it.body.string().orEmpty())
            check(!json.has("error")) { "MCP tools/call returned an error: $json" }
            val result = json.optJSONObject("result")
            check(result != null && !result.optBoolean("isError")) {
                "MCP tools/call $tool was not successful: $json"
            }
            return json
        }
    }

    /** The caller's MCP call history (GET /mcp-calls), newest first. */
    fun listMcpCalls(limit: Int = 100): List<JSONObject> =
        get("/mcp-calls?limit=$limit", authenticated = true).use {
            check(it.code == 200) {
                "mcp call list failed: ${it.code} ${it.body.string().orEmpty()}"
            }
            val items = JSONObject(it.body.string().orEmpty()).optJSONArray("items") ?: JSONArray()
            (0 until items.length()).map { i -> items.getJSONObject(i) }
        }

    // --- audit ---------------------------------------------------------------

    /** The caller's audit events, newest first, filtered when supplied. */
    fun auditEvents(
        entityType: String? = null,
        entityId: String? = null,
        limit: Int = 100
    ): List<JSONObject> {
        val params = buildString {
            append("limit=").append(limit)
            entityType?.let { append("&entity_type=").append(urlEncode(it)) }
            entityId?.let { append("&entity_id=").append(urlEncode(it)) }
        }
        get("/audit?$params", authenticated = true).use {
            check(it.code == 200) { "audit list failed: ${it.code} ${it.body.string().orEmpty()}" }
            val events = JSONObject(
                it.body.string().orEmpty()
            ).optJSONArray("audit_events") ?: JSONArray()
            return (0 until events.length()).map { events.getJSONObject(it) }
        }
    }

    /** POST /audit/:id/undo — returns the HTTP status (200 on success, 400 on
     *  a delete/non-contact event, 410 past retention). */
    fun undoAuditEvent(id: Long): Int =
        post("/audit/$id/undo", "", authenticated = true).use { it.code }

    // --- activities ----------------------------------------------------------

    /**
     * Every one of the caller's activities, walking the `next_cursor` pages to
     * exhaustion. ANDROID-02 (issue #479) uses these to count exactly how many
     * server Activities an outbox sync produced (matched by `external_ref` +
     * `date`), which is the "one record per queued entry" assertion.
     */
    fun listAllActivities(includeContacts: Boolean = false): List<JSONObject> {
        val activities = mutableListOf<JSONObject>()
        var cursor: String? = null
        repeat(MAX_ACTIVITY_PAGES) {
            val params = buildString {
                append("limit=100")
                cursor?.let { append("&cursor=").append(urlEncode(it)) }
                if (includeContacts) append("&include=contacts")
            }
            get("/activities?$params", authenticated = true).use { response ->
                check(response.code == 200) {
                    "activity list failed: ${response.code} ${response.body.string().orEmpty()}"
                }
                val json = JSONObject(response.body.string().orEmpty())
                val page = json.optJSONArray("activities") ?: JSONArray()
                for (i in 0 until page.length()) activities += page.getJSONObject(i)
                cursor = json.optString("next_cursor").takeIf { it.isNotBlank() }
            }
            if (cursor == null) return activities
        }
        error("activity list did not converge after $MAX_ACTIVITY_PAGES pages")
    }

    /**
     * The contents of every note on [contactId], read straight from the API — the
     * ground truth for "nothing was saved" assertions (issue #1271).
     */
    fun noteContents(contactId: Long): List<String> =
        get("/contacts/$contactId/notes?limit=100", authenticated = true).use { response ->
            check(response.code == 200) {
                "note list failed: ${response.code} ${response.body.string().orEmpty()}"
            }
            val notes = JSONObject(
                response.body.string().orEmpty()
            ).optJSONArray("notes") ?: JSONArray()
            (0 until notes.length()).map { notes.getJSONObject(it).optString("content") }
        }

    /** Every note on [contactId] with its date, for the offline queue suite (issue #4331). */
    fun notes(contactId: Long): List<JSONObject> =
        get("/contacts/$contactId/notes?limit=100", authenticated = true).use { response ->
            check(response.code == 200) {
                "note list failed: ${response.code} ${response.body.string().orEmpty()}"
            }
            val notes = JSONObject(
                response.body.string().orEmpty()
            ).optJSONArray("notes") ?: JSONArray()
            (0 until notes.length()).map { notes.getJSONObject(it) }
        }

    /** Brings a contact back from the trash, so what it holds can be read again. */
    fun restoreContact(id: Long) {
        post("/trash/contacts/$id/restore", "", authenticated = true).use {
            check(it.code == 200) {
                "restore contact failed: ${it.code} ${it.body.string().orEmpty()}"
            }
        }
    }

    /** Deletes an activity by server id (used to clean up after an outbox test). */
    fun deleteActivity(id: Long) {
        delete("/activities/$id", authenticated = true).use {
            check(it.code in 200..299 || it.code == 404) {
                "delete activity failed: ${it.code} ${it.body.string().orEmpty()}"
            }
        }
    }

    // --- circles -------------------------------------------------------------

    /** Creates a circle (issue #3470) and returns its id. */
    fun createCircle(name: String): String =
        post("/circles", JSONObject().put("name", name).toString(), authenticated = true).use {
            check(
                it.code == 200
            ) { "create circle failed: ${it.code} ${it.body.string().orEmpty()}" }
            JSONObject(it.body.string().orEmpty())
                .optJSONObject("circle")
                ?.optString("id")
                .orEmpty()
                .also { id -> check(id.isNotBlank()) { "create circle returned no id" } }
        }

    fun deleteCircle(id: String) {
        delete("/circles/$id", authenticated = true).use {
            check(it.code in 200..299 || it.code == 404) {
                "delete circle failed: ${it.code} ${it.body.string().orEmpty()}"
            }
        }
    }

    /** The member VCardUIDs the server holds for [circleId]. */
    fun circleMemberUids(circleId: String): List<String> =
        get("/circles/$circleId", authenticated = true).use {
            check(it.code == 200) { "get circle failed: ${it.code} ${it.body.string().orEmpty()}" }
            val members = JSONObject(
                it.body.string().orEmpty()
            ).optJSONArray("members") ?: JSONArray()
            (0 until members.length()).map { index ->
                members.getJSONObject(index).optString("member_vcard_uid")
            }
        }

    // --- relationship edges --------------------------------------------------

    /**
     * `GET /relationship-edges` filtered server-side (issue #3470). [contactUid]
     * matches either endpoint of the edge, [status] is `confirmed|suggested`.
     */
    fun relationshipEdges(
        contactUid: String? = null,
        type: String? = null,
        status: String? = null
    ): List<JSONObject> {
        val query = buildString {
            append("limit=200")
            contactUid?.let { append("&contact_id=").append(urlEncode(it)) }
            type?.let { append("&type=").append(urlEncode(it)) }
            status?.let { append("&status=").append(urlEncode(it)) }
        }
        return get("/relationship-edges?$query", authenticated = true).use {
            check(
                it.code == 200
            ) { "relationship list failed: ${it.code} ${it.body.string().orEmpty()}" }
            val edges = JSONObject(it.body.string().orEmpty())
                .optJSONArray("relationship_edges") ?: JSONArray()
            (0 until edges.length()).map { index -> edges.getJSONObject(index) }
        }
    }

    private companion object {
        /** A full offline-sync test run creates tens of activities, never thousands. */
        const val MAX_ACTIVITY_PAGES = 50

        /** The version the E2E harness advertises on its own API calls. */
        const val HARNESS_CLIENT_VERSION = "0.9.0"

        /** ADR 0008: the concurrency token header, a quoted revision integer. */
        const val IF_MATCH_HEADER = "If-Match"
    }

    // --- transport -----------------------------------------------------------

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    // Issue #692: the harness acts as a current, supported client, so it
    // advertises a version at/above the compat backend's MIN_CLIENT_VERSION
    // floor (docker-compose.compat-test.yml sets 0.9.0). Without the header the
    // server would refuse the /register and /login seeding calls once a floor is
    // configured. The floor is only enforced on session-minting routes, so the
    // header is harmless against the no-floor suite backend.
    private fun Request.Builder.clientVersion() {
        header("X-Client-Version", HARNESS_CLIENT_VERSION)
    }

    /** The value of a Set-Cookie header on [response] (the backend's httpOnly auth cookie). */
    private fun cookieValue(response: Response, name: String): String? =
        Cookie.parseAll("$serverUrl/".toHttpUrl(), response.headers)
            .firstOrNull { cookie -> cookie.name == name }
            ?.value

    private fun get(path: String, authenticated: Boolean = false): Response = client.newCall(
        Request.Builder().url(apiBase + path)
            .apply { clientVersion() }
            .apply { if (authenticated) auth() }
            .build()
    ).execute()

    private fun post(
        path: String,
        body: String,
        authenticated: Boolean = false,
        extraHeaders: Map<String, String> = emptyMap()
    ): Response = client.newCall(
        Request.Builder().url(apiBase + path)
            .apply { clientVersion() }
            .apply { if (authenticated) auth() }
            .apply { extraHeaders.forEach { (name, value) -> header(name, value) } }
            .post(body.toRequestBody(jsonType))
            .build()
    ).execute()

    private fun put(
        path: String,
        body: String,
        authenticated: Boolean = false,
        ifMatch: Int? = null
    ): Response = client.newCall(
        Request.Builder().url(apiBase + path)
            .apply { clientVersion() }
            .apply { if (authenticated) auth() }
            .apply { if (ifMatch != null) header(IF_MATCH_HEADER, "\"$ifMatch\"") }
            .put(body.toRequestBody(jsonType))
            .build()
    ).execute()

    private fun put(path: String, body: String, authenticated: Boolean = false): Response =
        client.newCall(
            Request.Builder().url(apiBase + path)
                .apply { clientVersion() }
                .apply { if (authenticated) auth() }
                .put(body.toRequestBody(jsonType))
                .build()
        ).execute()

    private fun delete(path: String, authenticated: Boolean = false): Response = client.newCall(
        Request.Builder().url(apiBase + path)
            .apply { clientVersion() }
            .apply { if (authenticated) auth() }
            .delete()
            .build()
    ).execute()

    private fun deleteWithBody(
        path: String,
        body: String,
        authenticated: Boolean = false
    ): Response = client.newCall(
        Request.Builder().url(apiBase + path)
            .apply { clientVersion() }
            .apply { if (authenticated) auth() }
            .method("DELETE", body.toRequestBody(jsonType))
            .build()
    ).execute()

    private fun Request.Builder.auth() {
        header("Authorization", "Bearer ${authToken.orEmpty()}")
    }
}
