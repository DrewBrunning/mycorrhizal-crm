package com.mycorrhizal.crm

import com.mycorrhizal.crm.domain.repository.OidcReauthCallback
import com.mycorrhizal.crm.domain.repository.OidcReauthCallbackOutcome
import com.mycorrhizal.crm.domain.repository.OidcReauthRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issues #4028/#4051: an OIDC callback is routed to exactly one flow — the
 * account-deletion re-authentication never touches sign-in state, and sign-in
 * still reports its failures through the same callback.
 */
class OidcReturnRouterTest {

    private val login = mockk<OidcLoginCoordinator>()
    private val reauth = mockk<OidcReauthRepository>()
    private val failures = mutableListOf<OidcReturn?>()

    @Test
    fun `a reauth success goes only to the reauth coordinator`() = runTest {
        val parsed = OidcReturn.ReauthSuccess("state-a", "proof-1")
        coEvery {
            reauth.onCallback(OidcReauthCallback.Success("state-a", "proof-1"))
        } returns OidcReauthCallbackOutcome.Confirmed

        routeOidcReturn(parsed, login, reauth) { failures += it }

        coVerify(exactly = 1) {
            reauth.onCallback(OidcReauthCallback.Success("state-a", "proof-1"))
        }
        coVerify(exactly = 0) { login.onCallback(any()) }
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `a reauth failure goes only to the reauth coordinator`() = runTest {
        val parsed = OidcReturn.ReauthFailure("state-a", "oidc_reauth_failed")
        coEvery {
            reauth.onCallback(OidcReauthCallback.Failure("state-a", "oidc_reauth_failed"))
        } returns OidcReauthCallbackOutcome.Failed

        routeOidcReturn(parsed, login, reauth) { failures += it }

        coVerify(exactly = 1) {
            reauth.onCallback(OidcReauthCallback.Failure("state-a", "oidc_reauth_failed"))
        }
        coVerify(exactly = 0) { login.onCallback(any()) }
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `a sign-in success stays with the sign-in coordinator`() = runTest {
        val parsed = OidcReturn.Success("s", "code", null, null)
        coEvery { login.onCallback(parsed) } returns OidcCallbackOutcome.Succeeded

        routeOidcReturn(parsed, login, reauth) { failures += it }

        coVerify(exactly = 1) { login.onCallback(parsed) }
        coVerify(exactly = 0) { reauth.onCallback(any()) }
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `a sign-in failure reports through the same callback`() = runTest {
        val parsed = OidcReturn.Failure("access_denied")
        coEvery { login.onCallback(parsed) } returns OidcCallbackOutcome.Failed

        routeOidcReturn(parsed, login, reauth) { failures += it }

        assertEquals(listOf(parsed), failures)
        coVerify(exactly = 0) { reauth.onCallback(any()) }
    }

    @Test
    fun `a non-OIDC uri is ignored`() = runTest {
        coEvery { login.onCallback(null) } returns OidcCallbackOutcome.Ignored

        routeOidcReturn(null, login, reauth) { failures += it }

        coVerify(exactly = 1) { login.onCallback(null) }
        coVerify(exactly = 0) { reauth.onCallback(any()) }
        assertTrue(failures.isEmpty())
    }
}
