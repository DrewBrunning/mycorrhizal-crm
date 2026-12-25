package com.mycorrhizal.crm.data.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Issue #965: the pending-request stale-window is pure logic, tested without a
// Keystore host (which the encrypted store itself needs).
class OidcPendingRequestTest {

    private val created = 1_000L

    @Test
    fun `a request within the TTL is not expired`() {
        val request = OidcPendingRequest("state", "verifier", created)
        assertFalse(request.isExpired(created + OIDC_PENDING_REQUEST_TTL_MILLIS))
        assertFalse(request.isExpired(created))
    }

    @Test
    fun `a reauth pending request uses its own TTL`() {
        val request = OidcReauthPendingRequest("state", "verifier", "binding", created)
        assertFalse(request.isExpired(created + OIDC_REAUTH_PENDING_TTL_MILLIS))
        assertTrue(request.isExpired(created + OIDC_REAUTH_PENDING_TTL_MILLIS + 1))
    }

    @Test
    fun `a request past the TTL is expired`() {
        val request = OidcPendingRequest("state", "verifier", created)
        assertTrue(request.isExpired(created + OIDC_PENDING_REQUEST_TTL_MILLIS + 1))
    }
}
