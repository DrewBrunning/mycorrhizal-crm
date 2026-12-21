package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mycorrhizal.crm.domain.profile.defaultProfileLabel
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #3470: a session revoked server-side mid-use must end at the login
 * screen on the next refresh, with the server profile still pre-filled so the
 * user does not retype the URL. (The outbox half of the decision is #3453,
 * intentionally not implemented here.)
 */
@RunWith(AndroidJUnit4::class)
class MidSessionExpiryE2eTest : E2eBaseTest() {

    private val givenName = uniqueName("Expiry")
    private val surname = "Session"
    private val displayName = "$givenName $surname"

    @Before
    fun seedContact() {
        createTestContact(givenName, surname)
    }

    @Test
    fun revokedSessionOnRefreshReturnsToLoginKeepingTheServerUrl() {
        waitForText("Dashboard")
        navigateViaDrawer("Contacts")
        waitForText("Search contacts")
        searchFor(givenName)
        waitForText(displayName)

        // The harness keeps its own session; revoking "other" sessions ends
        // exactly the session the app is using.
        val revoked = backend.revokeOtherSessions()
        assertTrue("expected the app's session to be revoked", revoked >= 1)

        // Pull-to-refresh issues the authenticated list call that now 401s; the
        // app-level expiry wiring clears the session and flips to auth.
        runCatching {
            compose.onNodeWithTag("contact-list").performTouchInput { swipeDown() }
        }

        waitForText("Sign in")
        // The login ViewModel hydrates the remembered server asynchronously, so
        // wait for the server row (not just the screen) to show its host. Issue
        // #3866: the remembered server is the single drill-in row, not an inline
        // editable URL field.
        val host = defaultProfileLabel(E2eConfig.serverUrl)
        compose.waitUntil(30_000L) {
            runCatching {
                compose.onNodeWithTag("login_server_row").assert(hasText(host))
            }.isSuccess
        }
        compose.onNodeWithTag("login_server_row").assert(hasText(host))
    }
}
