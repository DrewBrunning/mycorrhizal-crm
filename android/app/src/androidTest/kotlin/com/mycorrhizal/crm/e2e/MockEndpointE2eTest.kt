package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mycorrhizal.crm.MainActivity
import com.mycorrhizal.crm.testing.MockApiServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #4189: journeys that need only the app and predictable answers, run against
 * [MockApiServer] instead of the Go backend. Like [ServerTooOldGateE2ETest] it does not
 * extend [E2eBaseTest], so it never touches [E2eBackend] and needs no Docker.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class MockEndpointE2eTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private lateinit var server: MockApiServer

    @Before
    fun setUp() {
        server = MockApiServer()
        clearSession()
    }

    @After
    fun tearDown() {
        runCatching { clearSession() }
        runCatching { server.close() }
    }

    @Test
    fun signInListContactsAndOpenOne() {
        signIn()
        openContacts()

        waitFor(hasTestTag("contact-list") and hasAnyDescendant(hasText(LIST_NAME)))
        compose.onNodeWithText(LIST_NAME).performClick()

        waitFor(hasTestTag("contact-detail-list"))
        waitFor(hasText(DETAIL_NAME))
        assertRequested("GET", CONTACT_PATH)
    }

    @Test
    fun failingContactListShowsRetryAndRetryRecovers() {
        // Before signing in, so no earlier read can fill the offline cache the list falls back to.
        server.override("GET", CONTACTS_PATH, MockApiServer.Reply.Status(500))
        signIn()
        openContacts()

        waitFor(hasText("Retry"))
        compose.onNodeWithText(LIST_NAME).assertDoesNotExist()

        server.removeOverride("GET", CONTACTS_PATH)
        compose.onNodeWithText("Retry").performClick()

        waitFor(hasText(LIST_NAME))
    }

    @Test
    fun expiredSessionReturnsToSignIn() {
        signIn()
        server.override("GET", CONTACTS_PATH, MockApiServer.Reply.Status(401))

        openContacts()

        waitFor(hasText("Sign in"))
        assertRequested("GET", CONTACTS_PATH)
    }

    private fun signIn() {
        compose.loginViaUi(serverUrl = server.url, username = "mock", password = "mock-password")
    }

    private fun openContacts() {
        waitFor(hasContentDescription("Menu"))
        compose.onNodeWithContentDescription("Menu").performClick()
        waitFor(hasText("Contacts"))
        // The drawer renders on top, so its item is the last match.
        val item = compose.onAllNodes(hasText("Contacts")).onLast()
        item.performScrollTo()
        item.performClick()
        compose.waitForIdle()
    }

    private fun assertRequested(method: String, path: String) {
        assertTrue(
            "expected $method $path",
            server.requests.any { it.method == method && it.path == path }
        )
    }

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(TIMEOUT_MS) {
            // A frame with no compose root throws rather than matching nothing (see E2eBaseTest).
            try {
                compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
            } catch (_: IllegalStateException) {
                false
            }
        }
    }

    private fun clearSession() {
        val session = compose.activity.sessionManager
        runBlocking {
            session.awaitHydrated()
            session.clearSession(keepServerUrl = false)
        }
        waitFor(hasText("Sign in"))
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L

        /**
         * The contact of `contact-detail.json`, also a row of `contacts-list.json`. The list
         * row shows the nickname (from the summary), the detail title the card's name.
         */
        const val LIST_NAME = "Fixture \"Fix\" Primary"
        const val DETAIL_NAME = "Fixture Primary"
        const val CONTACTS_PATH = "/api/v1/contacts"
        const val CONTACT_PATH = "$CONTACTS_PATH/11"
    }
}
