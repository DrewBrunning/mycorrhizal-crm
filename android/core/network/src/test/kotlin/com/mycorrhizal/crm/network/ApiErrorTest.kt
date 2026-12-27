package com.mycorrhizal.crm.network

import com.squareup.moshi.JsonDataException
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiErrorTest {

    @Test
    fun `unknown host maps to Network error`() {
        val error = UnknownHostException("no such host").toApiError()
        assertTrue(error is ApiError.Network)
    }

    @Test
    fun `connect exception maps to Network error`() {
        val error = ConnectException("refused").toApiError()
        assertTrue(error is ApiError.Network)
    }

    @Test
    fun `any other IO failure reaching the server maps to Network, not Unknown (issue 2629)`() {
        // An unreachable server surfaces as a mix of IOException subclasses (no route, aborted
        // connection, call timeout, truncated stream); none may fall through to "Something
        // went wrong".
        listOf(
            NoRouteToHostException("no route"),
            SocketException("Software caused connection abort"),
            InterruptedIOException("timeout"),
            EOFException("unexpected end of stream"),
            IOException("generic")
        ).forEach { failure ->
            assertTrue("$failure", failure.toApiError() is ApiError.Network)
        }
    }

    @Test
    fun `a TLS failure is not reported as an unreachable server`() {
        assertTrue(SSLHandshakeException("bad cert").toApiError() is ApiError.Unknown)
    }

    @Test
    fun `a blocked write to a read-only archive stays an ArchivedProfile error`() {
        assertTrue(ArchivedProfileWriteException("POST").toApiError() is ApiError.ArchivedProfile)
    }

    @Test
    fun `socket timeout maps to Timeout error`() {
        val error = SocketTimeoutException("slow").toApiError()
        assertTrue(error is ApiError.Timeout)
    }

    @Test
    fun `json data exception maps to Parse error`() {
        val error = JsonDataException("bad json").toApiError()
        assertTrue(error is ApiError.Parse)
    }

    @Test
    fun `arbitrary exception maps to Unknown error`() {
        val error = IllegalStateException("boom").toApiError()
        assertTrue(error is ApiError.Unknown)
    }

    @Test
    fun `existing ApiError passes through unchanged`() {
        val original = ApiError.Client(404, "missing")
        val mapped = original.toApiError()
        assertTrue(mapped === original)
    }

    @Test
    fun `display message for 401 mentions session expiry`() {
        val error = ApiError.Client(401, "Invalid token")
        assertEquals("Session expired — please log in again", error.displayMessage)
    }

    @Test
    fun `display message for 409 uses the server message`() {
        val error = ApiError.Client(409, "A contact with this email already exists")
        assertEquals("A contact with this email already exists", error.displayMessage)
    }

    @Test
    fun `display message for server error includes code`() {
        val error = ApiError.Server(500, "boom")
        assertEquals("Server error (500)", error.displayMessage)
    }

    @Test
    fun `display message for 507 shows the server's actionable capacity message`() {
        val msg = "The account bundle is 70.0 MiB, which is over the 64 MiB limit the import accepts."
        assertEquals(msg, ApiError.Server(507, msg).displayMessage)
    }

    @Test
    fun `display message for 507 with an empty body falls back to the generic text`() {
        assertEquals("Server error (507)", ApiError.Server(507, "").displayMessage)
    }

    @Test
    fun `display message for the external-service code shows the server's message on any 5xx`() {
        val msg = "GeoPulse service error: Could not reach GeoPulse. Is the instance up?"
        assertEquals(
            msg,
            ApiError.Server(503, msg, errorCode = "EXTERNAL_SERVICE_ERROR").displayMessage
        )
        assertEquals(
            "Server error (503)",
            ApiError.Server(503, "", errorCode = "EXTERNAL_SERVICE_ERROR").displayMessage
        )
        assertEquals(
            "Server error (500)",
            ApiError.Server(500, "db detail", errorCode = "DATABASE_ERROR").displayMessage
        )
    }

    @Test
    fun `display message for other 5xx never leaks the body`() {
        assertEquals("Server error (503)", ApiError.Server(503, "internal detail").displayMessage)
    }

    @Test
    fun `network display message is generic`() {
        assertEquals(
            "Couldn't reach the server",
            ApiError.Network(ConnectException("x")).displayMessage
        )
    }

    @Test
    fun `precondition failed is a distinct type with its own message`() {
        val error = ApiError.PreconditionFailed("stale")
        assertEquals("Changed elsewhere — load the latest version", error.displayMessage)
        assertTrue(error.toApiError() === error)
    }

    @Test
    fun `client display messages word each status`() {
        assertEquals(
            "Session expired — please log in again",
            ApiError.Client(401, "x").displayMessage
        )
        assertEquals("You don't have permission", ApiError.Client(403, "x").displayMessage)
        assertEquals("Not found", ApiError.Client(404, "x").displayMessage)
        assertEquals("taken", ApiError.Client(409, "taken").displayMessage)
        assertEquals("bad", ApiError.Client(422, "bad").displayMessage)
    }

    @Test
    fun `the remaining subtypes have their own display message`() {
        assertEquals(
            "Request timed out",
            ApiError.Timeout(java.net.SocketTimeoutException()).displayMessage
        )
        assertEquals("Unexpected server response", ApiError.Parse("x").displayMessage)
        assertEquals(
            "Something went wrong",
            ApiError.Unknown(IllegalStateException()).displayMessage
        )
        assertEquals(
            "fixed",
            ApiError.Server(502, "fixed", "EXTERNAL_SERVICE_ERROR").displayMessage
        )
        assertEquals("room", ApiError.Server(507, "room").displayMessage)
        assertEquals(
            "You are the only admin; choose another user to promote to admin before deleting your account",
            ApiError.AccountDeletionRequiresPromotion(emptyList()).displayMessage
        )
    }

    @Test
    fun `explicit refusals are not treated as possibly applied`() {
        listOf(
            ApiError.Client(400, "bad"),
            ApiError.Client(404, "missing"),
            ApiError.Client(409, "conflict"),
            ApiError.ArchivedProfile(ArchivedProfileWriteException("POST")),
            ApiError.PreconditionFailed("stale"),
            ApiError.AccountDeletionRequiresPromotion(emptyList())
        ).forEach { assertFalse("$it", it.mayHaveBeenApplied()) }
    }

    @Test
    fun `a connection that was never made is not treated as possibly applied`() {
        listOf(UnknownHostException("x"), ConnectException("x")).forEach {
            assertFalse("$it", ApiError.Network(it).mayHaveBeenApplied())
        }
    }

    @Test
    fun `uncertain failures are treated as possibly applied`() {
        listOf(
            ApiError.Network(SocketException("reset")),
            ApiError.Timeout(SocketTimeoutException()),
            ApiError.Server(502, "bad gateway"),
            ApiError.Parse("bad json"),
            ApiError.Unknown(SSLHandshakeException("cut"))
        ).forEach { assertTrue("$it", it.mayHaveBeenApplied()) }
    }
}
