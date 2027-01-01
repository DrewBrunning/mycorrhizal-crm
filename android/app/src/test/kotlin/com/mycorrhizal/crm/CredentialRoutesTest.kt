package com.mycorrhizal.crm

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.ui.LocalIsApiTokenSession
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Issue #4449: the screens behind the server's credential routes cannot be opened in a session
 * signed in with an API token, which gets a 403 from every one of those routes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CredentialRoutesTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /**
     * The credential routes in api_scope.go, and the navigation destination that calls each one, as
     * it is written in MycorrhizalApp.kt; null when no screen of its own does.
     */
    private val destinations = mapOf(
        "/api/v1/account" to "SettingsRoutes.DELETE_ACCOUNT",
        "/api/v1/users/change-password" to "SettingsRoutes.CHANGE_PASSWORD",
        // A switch on the Account screen.
        "/api/v1/users/dav-password-policy" to null,
        "/api/v1/feeds" to "SettingsRoutes.FEEDS",
        "/api/v1/feeds/" to "SettingsRoutes.FEEDS",
        // Approving another device's sign-in is only on the web.
        "/api/v1/device-auth/approve" to null,
        "/api/v1/device-auth/verify" to null,
        "/api/v1/users/2fa/" to "\"two-factor\"",
        "/api/v1/api-tokens" to "\"api-tokens\"",
        "/api/v1/sessions" to "SettingsRoutes.SESSIONS",
        "/api/v1/webauthn/register" to "\"passkeys\"",
        "/api/v1/webauthn/assert" to "\"passkeys\"",
        "/api/v1/webauthn/credentials" to "\"passkeys\"",
        "/api/v1/auth/device/grants" to "SettingsRoutes.DEVICE_GRANTS"
    )

    private val app by lazy {
        File("src/main/kotlin/com/mycorrhizal/crm/MycorrhizalApp.kt").readText()
    }

    @Test
    fun `every credential route of the server is listed here`() {
        val root = File("../..")
        val source = File(root, "backend/middleware/api_scope.go").readText()
        val lists = Regex("""credentialManagement(?:ExactPaths|PathPrefixes)\s*=[^{]*\{([^}]*)\}""")
            .findAll(source).map { it.groupValues[1] }.toList()
        assertEquals("the exact paths and the prefixes", 2, lists.size)
        val routes = lists.flatMap { list ->
            Regex(""""(/api/v1/[^"]+)"""").findAll(list).map { it.groupValues[1] }
        }

        assertEquals(
            "map a new credential route to its screen, and hide its row in ApiTokenSessionSettingsTest",
            destinations.keys.sorted(),
            routes.sorted()
        )
    }

    /** [MycorrhizalApp] needs Hilt and cannot be composed here, so its graph is read. */
    @Test
    fun `every credential screen is behind the guard`() {
        val unguarded = destinations.values.filterNotNull().distinct().filterNot { route ->
            Regex("""composable\(${Regex.escape(route)}\)\s*\{\s*CredentialDestination\(""")
                .containsMatchIn(app)
        }

        assertEquals("not in a CredentialDestination", emptyList<String>(), unguarded)
    }

    @Test
    fun `the app root says whether the session is an API token's`() {
        assertTrue(Regex("""LocalIsApiTokenSession provides \w""").containsMatchIn(app))
        assertTrue(Regex("""\bisApiToken = session\.isApiToken\b""").containsMatchIn(app))
    }

    private var composed = 0
    private var backs = 0

    private fun open(isApiToken: Boolean) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalIsApiTokenSession provides isApiToken) {
                CredentialDestination(onBack = { backs++ }) {
                    SideEffect { composed++ }
                    Text("credentials")
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `in an API-token session the screen is never composed and the app goes back once`() {
        open(isApiToken = true)

        assertEquals("composed, so it calls the server", 0, composed)
        assertEquals(1, backs)
    }

    @Test
    fun `in an interactive session the screen opens`() {
        open(isApiToken = false)

        composeTestRule.onNodeWithText("credentials").assertExists()
        assertEquals(0, backs)
    }

    @Test
    fun `biometric sign-in is not offered after signing in with an API token`() {
        listOf(null, AppVersion(1, 10, 0)).forEach { version ->
            assertFalse("$version", offersBiometricEnrollment(isApiToken = true, version))
            assertTrue("$version", offersBiometricEnrollment(isApiToken = false, version))
        }
        assertFalse(offersBiometricEnrollment(isApiToken = false, AppVersion(0, 6, 9)))
        assertTrue(
            "the root does not ask offersBiometricEnrollment",
            Regex("""showEnrollmentPrompt &&\s*offersBiometricEnrollment\(""").containsMatchIn(app)
        )
    }
}
