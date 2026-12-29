package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.UserDirectoryEntry
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Issue #3898: `DELETE /account`. The bodies are what `DeleteOwnAccount` in
 * backend/controllers/user_controller.go answers, and the 409 rules are those of
 * `parseDeletionCandidates` in frontend/src/api/auth.ts. TC numbers are the ticket's.
 */
class DeleteAccountApiClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: ApiClient

    private var expiries = 0

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        client = client()
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun client(configure: OkHttpClient.Builder.() -> Unit = {}): ApiClient {
        val baseUrl = BaseUrlProvider { server.url("/").toString().trimEnd('/') }
        val expiry = SessionExpiryNotifier().apply { register { expiries++ } }
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(BaseUrlInterceptor(baseUrl))
            .addInterceptor(SessionExpiryInterceptor(expiry, baseUrl))
            .apply(configure)
            .build()
        return ApiClient(okHttp, MoshiProvider.get())
    }

    private fun answer(status: Int, body: String) {
        server.enqueue(MockResponse().setResponseCode(status).setBody(body))
    }

    private fun answerDeleted() =
        answer(200, """{"message":"Your account and all its data have been deleted"}""")

    /** A 409 as the server words it, with [details] as the error's details. */
    private fun answerConflict(details: String) = answer(
        409,
        """{"error":{"code":"CONFLICT","message":"$CONFLICT_TEXT","details":$details,""" +
            """"reason_code":"account_sole_admin_promotion_required"},"request_id":"req-1"}"""
    )

    private fun delete(
        password: String? = PASSWORD,
        code: String? = null,
        promote: Long? = null,
        proof: String? = null,
        verifier: String? = null,
        using: ApiClient = client
    ): Result<Unit> = runBlocking {
        using.deleteAccount(password, code, promote, proof, verifier)
    }

    /** The failure, which must never carry the password. */
    private fun failure(result: Result<Unit> = delete()): Throwable {
        val error = result.exceptionOrNull() ?: throw AssertionError("the call succeeded")
        assertFalse("the error contains the password", PASSWORD in error.stackTraceToString())
        return error
    }

    private fun clientError(result: Result<Unit> = delete()): ApiError.Client {
        val error = failure(result)
        assertTrue("was $error", error is ApiError.Client)
        return error as ApiError.Client
    }

    /** The JSON of the next request, after checking everything around it. */
    private fun sentJson(): String {
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("nothing secret in the URL", "/api/v1/account", request.path)
        assertTrue(
            "was ${request.getHeader("Content-Type")}",
            request.getHeader("Content-Type").orEmpty().startsWith("application/json")
        )
        return request.body.readUtf8()
    }

    private fun parse(json: String): Any? =
        MoshiProvider.get().adapter(Any::class.java).fromJson(json)

    // --- The request -----------------------------------------------------------------------------

    @Test
    fun `TC1 only the password is sent when there is no code and no promoted user`() {
        answerDeleted()

        assertEquals(Unit, delete().getOrThrow())

        assertEquals(mapOf("current_password" to PASSWORD), parse(sentJson()))
        assertEquals("sent once", 1, server.requestCount)
    }

    @Test
    fun `TC1 the code and the promoted user are sent when given, each on its own or together`() {
        val password = "\"current_password\":\"$PASSWORD\""
        listOf(
            Triple("123456", null, """{$password,"totp_code":"123456"}"""),
            Triple(null, 7L, """{$password,"promote_user_id":7}"""),
            Triple("012345", 7L, """{$password,"totp_code":"012345","promote_user_id":7}""")
        ).forEach { (code, promote, expected) ->
            answerDeleted()

            delete(code = code, promote = promote).getOrThrow()

            val json = sentJson()
            assertEquals(parse(expected), parse(json))
            if (promote != null) {
                // The server decodes a uint: 7.0 or "7" would be a 400.
                assertTrue(json, Regex(""""promote_user_id":\s*7\s*[,}]""").containsMatchIn(json))
            }
        }
    }

    @Test
    fun `a passkey assertion is embedded as an object, with no totp_code`() {
        answerDeleted()
        val assertion = """{"id":"abc","type":"public-key","response":{"signature":"c2ln"}}"""

        client.let { runBlocking { it.deleteAccount(PASSWORD, null, 7L, assertionJson = assertion) } }
            .getOrThrow()

        val json = sentJson()
        assertTrue("not verbatim: $json", assertion in json)
        assertEquals(
            parse("""{"current_password":"$PASSWORD","promote_user_id":7,"assertion":$assertion}"""),
            parse(json)
        )
    }

    @Test
    fun `a malformed assertion is a parse error and nothing is sent`() {
        listOf("not json", "[1]", "\"text\"", "{\"id\":1} trailing", "").forEach { bad ->
            val result = runBlocking {
                client.deleteAccount(PASSWORD, null, null, assertionJson = bad)
            }
            assertTrue("$bad: $result", result.exceptionOrNull() is ApiError.Parse)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a password-less account sends the reauth proof and verifier and no current_password`() {
        answerDeleted()

        assertEquals(
            Unit,
            delete(password = null, proof = "reauth-proof", verifier = "pkce-verifier")
                .getOrThrow()
        )

        val json = sentJson()
        assertEquals(
            mapOf(
                "oidc_reauth_proof" to "reauth-proof",
                "oidc_reauth_code_verifier" to "pkce-verifier"
            ),
            parse(json)
        )
    }

    @Test
    fun `the reauth proof combines with the code and promoted user`() {
        answerDeleted()

        delete(
            password = null,
            code = "123456",
            promote = 7L,
            proof = "reauth-proof",
            verifier = "pkce-verifier"
        ).getOrThrow()

        assertEquals(
            mapOf(
                "oidc_reauth_proof" to "reauth-proof",
                "oidc_reauth_code_verifier" to "pkce-verifier",
                "totp_code" to "123456",
                "promote_user_id" to 7.0
            ),
            parse(sentJson())
        )
    }

    @Test
    fun `the reauth proof and verifier are sent exactly, like the password`() {
        listOf(" proof ", "f\u00e4ke-\uD83D\uDD11", "a\"b\\c\ttab").forEach { value ->
            answerDeleted()
            delete(password = null, proof = value, verifier = value).getOrThrow()
            assertEquals(
                mapOf(
                    "oidc_reauth_proof" to value,
                    "oidc_reauth_code_verifier" to value
                ),
                parse(sentJson())
            )
        }
    }

    @Test
    fun `a password-less 400 oidc_reauth_proof keeps the field for the caller`() {
        answer(
            400,
            """{"error":{"code":"VALIDATION_ERROR","message":"Required field 'oidc_reauth_proof' is missing",""" +
                """"details":{"field":"oidc_reauth_proof"},""" +
                """"reason_code":"validation_missing_field",""" +
                """"reason_params":{"field":"oidc_reauth_proof"}}}"""
        )

        val error = clientError(delete(password = null, proof = "stale", verifier = "verifier"))

        assertEquals(400, error.code)
        assertEquals("oidc_reauth_proof", error.details?.get("field"))
        assertEquals(ErrorReasonCode.VALIDATION_MISSING_FIELD, error.reason?.code)
        assertEquals(0, expiries)
    }

    @Test
    fun `the password is sent exactly as typed`() {
        listOf(
            " fake pass ",
            "   ",
            "f\u00e4ke-\u5bc6\u7801-\uD83D\uDD11",
            "fake\"quoted\"\\slash\ttab"
        ).forEach { typed ->
            answerDeleted()

            delete(password = typed).getOrThrow()

            assertEquals(mapOf("current_password" to typed), parse(sentJson()))
        }
    }

    // --- Success ---------------------------------------------------------------------------------

    @Test
    fun `any success status means deleted, whatever the body`() {
        // The account is gone. Reporting a failure would keep its data on the phone.
        listOf(200 to "{}", 200 to "", 200 to "not json", 204 to "").forEach { (status, body) ->
            server.enqueue(
                MockResponse().setResponseCode(status).apply { if (status != 204) setBody(body) }
            )
            val result = delete()
            assertTrue("$status '$body' was $result", result.isSuccess)
        }
        assertEquals("deleting is not an expired session", 0, expiries)
    }

    // --- 409: choose a new admin -----------------------------------------------------------------

    private fun candidates(result: Result<Unit> = delete()): List<UserDirectoryEntry> {
        val error = failure(result)
        assertTrue("was $error", error is ApiError.AccountDeletionRequiresPromotion)
        return (error as ApiError.AccountDeletionRequiresPromotion).candidates
    }

    @Test
    fun `TC2 a 409 with candidates asks for a new admin, in the server's order`() {
        answerConflict(
            """{"candidates":[{"id":12,"username":"robin"},{"id":3,"username":"alex"}]}"""
        )

        assertEquals(
            listOf(UserDirectoryEntry(12, "robin"), UserDirectoryEntry(3, "alex")),
            candidates()
        )
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `TC2 the candidates are read without a message or reason, as on web`() {
        answer(409, """{"error":{"details":{"candidates":[{"id":1,"username":"robin"}]}}}""")

        assertEquals(listOf(UserDirectoryEntry(1, "robin")), candidates())
    }

    @Test
    fun `malformed candidates are left out and the rest can still be chosen`() {
        answerConflict(
            """{"candidates":[{"id":"x","username":"bad id"},null,{"id":3},{"username":"no id"},""" +
                """{"id":4,"username":5},"text",7,[],{"id":null,"username":"null id"},""" +
                """{"id":2,"username":"robin","email":"ignored@example.com"}]}"""
        )

        assertEquals(listOf(UserDirectoryEntry(2, "robin")), candidates())
    }

    @Test
    fun `TC3 a 409 without a usable candidate is an ordinary error, not an empty choice`() {
        listOf(
            "{}",
            "null",
            """{"candidates":null}""",
            """{"candidates":[]}""",
            """{"candidates":"robin"}""",
            """{"candidates":{"id":2,"username":"robin"}}""",
            """{"candidates":[null,{"id":"2","username":"robin"},{"id":3}]}"""
        ).forEach { details ->
            answerConflict(details)

            val error = clientError()

            assertEquals(details, 409, error.code)
            assertEquals(details, CONFLICT_TEXT, error.body)
        }
    }

    @Test
    fun `TC3 a 409 that is not the server's envelope is an ordinary error`() {
        listOf("", "<html>Conflict</html>", """{"error":"conflict"}""", "[]").forEach { body ->
            answer(409, body)
            assertEquals(body, 409, clientError().code)
        }
    }

    @Test
    fun `candidates on any other status do not offer a choice`() {
        answer(
            400,
            """{"error":{"code":"INVALID_INPUT","message":"no",""" +
                """"details":{"candidates":[{"id":2,"username":"robin"}]}}}"""
        )

        assertEquals(400, clientError().code)
    }

    // --- Refusals --------------------------------------------------------------------------------

    @Test
    fun `TC6 a wrong password is a 400 with its reason, not an expired session`() {
        answer(
            400,
            """{"error":{"code":"INVALID_INPUT",""" +
                """"message":"Invalid value for field 'current_password'",""" +
                """"details":{"field":"current_password",""" +
                """"reason":"Current password is incorrect"},""" +
                """"reason_code":"account_current_password_incorrect"}}"""
        )

        val error = clientError()

        assertEquals(400, error.code)
        assertEquals(ErrorReasonCode.ACCOUNT_CURRENT_PASSWORD_INCORRECT, error.reason?.code)
        assertEquals("current_password", error.details?.get("field"))
        assertEquals("the session must survive", 0, expiries)
        assertEquals("a wrong password is not tried again", 1, server.requestCount)
    }

    @Test
    fun `TC7 a wrong code is a 400 with its reason, not an expired session`() {
        answer(
            400,
            """{"error":{"code":"INVALID_INPUT","message":"Invalid value for field 'totp_code'",""" +
                """"details":{"field":"totp_code","reason":"Invalid code. Please try again."},""" +
                """"reason_code":"auth_two_factor_code_invalid"}}"""
        )

        val error = clientError(delete(code = "000000"))

        assertEquals(400, error.code)
        assertEquals(ErrorReasonCode.AUTH_TWO_FACTOR_CODE_INVALID, error.reason?.code)
        assertEquals(0, expiries)
    }

    @Test
    fun `TC8 demo mode is a 403 with its reason, not an expired session`() {
        answer(
            403,
            """{"error":{"code":"FORBIDDEN",""" +
                """"message":"Account deletion is disabled in demo mode",""" +
                """"reason_code":"account_deletion_disabled_demo"}}"""
        )

        val error = clientError()

        assertEquals(403, error.code)
        assertEquals(ErrorReasonCode.ACCOUNT_DELETION_DISABLED_DEMO, error.reason?.code)
        assertEquals(0, expiries)
    }

    @Test
    fun `too many wrong codes is a 429 with the lockout reason`() {
        // abortLocked in backend/controllers/webauthn_controller.go: flat, without the envelope.
        answer(
            429,
            """{"error":"Account temporarily locked","message":"Too many failed attempts.",""" +
                """"retry_after":900,"reason_code":"auth_account_locked",""" +
                """"reason_params":{"retry_after":900}}"""
        )

        val error = clientError(delete(code = "000000"))

        assertEquals(429, error.code)
        assertEquals(ErrorReasonCode.AUTH_ACCOUNT_LOCKED, error.reason?.code)
        assertEquals(0, expiries)
    }

    @Test
    fun `a real 401 is reported as an expired session`() {
        answer(401, """{"error":{"code":"TOKEN_INVALID","message":"Token is invalid"}}""")

        assertEquals(401, clientError().code)
        assertEquals(1, expiries)
    }

    @Test
    fun `a server error is a failure`() {
        answer(500, """{"error":{"code":"DATABASE_ERROR","message":"boom"}}""")

        val error = failure()

        assertTrue("was $error", error is ApiError.Server)
        assertEquals(500, (error as ApiError.Server).code)
    }

    // --- No answer -------------------------------------------------------------------------------

    @Test
    fun `TC9 an unreachable server is a network failure`() {
        server.shutdown()

        val error = failure()

        assertTrue("was $error", error is ApiError.Network)
        assertEquals(0, expiries)
    }

    @Test
    fun `an answer that never arrives is a timeout, not a success`() {
        // The server has the request, and may have deleted the account.
        val lossy = client {
            addInterceptor { chain ->
                chain.proceed(chain.request()).close()
                throw SocketTimeoutException("timeout")
            }
        }
        answerDeleted()

        val error = failure(delete(using = lossy))

        assertEquals(1, server.requestCount)
        assertTrue("was $error", error is ApiError.Timeout)
        assertEquals(0, expiries)
    }

    /**
     * Issue #3898 decisions: the one destructive call is never replayed. A 5xx after a committed
     * delete could answer 401 on the repeat, and a 2FA account's first code is already consumed.
     */
    @Test
    fun `a 5xx answer is not retried, so a committed deletion is never repeated`() {
        val retrying = client {
            addInterceptor(RetryInterceptor(maxRetries = 3, baseDelayMs = 1))
        }
        server.enqueue(
            MockResponse().setResponseCode(500)
                .setBody("""{"error":{"code":"DATABASE_ERROR","message":"boom"}}""")
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        val error = failure(delete(using = retrying))

        assertTrue("was $error", error is ApiError.Server)
        assertEquals("the request was sent exactly once", 1, server.requestCount)
    }

    @Test
    fun `a lost connection is not retried either`() {
        val attempts = AtomicInteger()
        val retrying = client {
            addInterceptor(RetryInterceptor(maxRetries = 3, baseDelayMs = 1))
            addInterceptor(
                Interceptor { chain ->
                    attempts.incrementAndGet()
                    throw IOException("connection reset")
                }
            )
        }

        val error = failure(delete(using = retrying))

        assertTrue("was $error", error is ApiError.Network)
        assertEquals("the request was sent exactly once", 1, attempts.get())
    }

    /**
     * OkHttp's own recovery (`retryOnConnectionFailure`, below every interceptor) resends a
     * request when a reused connection drops without an answer. The status read before the
     * deletion leaves such a connection, so this is the usual case, not a rare one.
     */
    @Test
    fun `a reused connection that drops does not make OkHttp resend the deletion`() {
        answer(200, """{"enabled":false}""")
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        answer(401, """{"error":{"code":"TOKEN_INVALID","message":"Token is invalid"}}""")
        runBlocking { client.getTwoFactorStatus() }.getOrThrow()

        val error = failure()

        assertTrue("was $error", error is ApiError.Network)
        assertEquals("GET", server.takeRequest().method)
        val deletion = server.takeRequest()
        assertEquals("DELETE", deletion.method)
        assertEquals("on the connection the status read left open", 1, deletion.sequenceNumber)
        assertEquals("the deletion was sent exactly once", 2, server.requestCount)
        assertEquals("a lost answer is not an expired session", 0, expiries)
    }

    private companion object {
        const val PASSWORD = "fake-password"
        const val CONFLICT_TEXT = "You are the only admin"
    }
}
