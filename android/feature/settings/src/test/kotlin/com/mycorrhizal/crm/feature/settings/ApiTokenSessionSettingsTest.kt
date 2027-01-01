package com.mycorrhizal.crm.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mycorrhizal.crm.domain.repository.BiometricEnrollmentStatus
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.ui.LocalIsApiTokenSession
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #4449: the server refuses its credential routes to an API token (403), so a session signed
 * in with one is not shown their rows. An interactive session, and one not known yet, sees them all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h2000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ApiTokenSessionSettingsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val davPassword = mockk<DavPasswordViewModel>(relaxed = true) {
        every { uiState } returns MutableStateFlow(DavPasswordUiState(hasLoaded = true))
    }

    private fun settings(isApiToken: Boolean, enrolled: Boolean = false) =
        mockk<SettingsViewModel>(relaxed = true) {
            every { uiState } returns MutableStateFlow(
                SettingsUiState(
                    session = SessionState(isLoggedIn = true, isApiToken = isApiToken),
                    passkeysAvailable = true,
                    localAuthSupported = true,
                    biometricEnrollmentStatus = if (enrolled) {
                        BiometricEnrollmentStatus.ENROLLED
                    } else {
                        BiometricEnrollmentStatus.UNASKED
                    }
                )
            )
            every { events } returns MutableStateFlow(null)
        }

    /** As the app root shows a screen in such a session. */
    private fun show(isApiToken: Boolean, content: @Composable () -> Unit) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalIsApiTokenSession provides isApiToken) {
                MycorrhizalTheme { content() }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun showAccount(isApiToken: Boolean) {
        val viewModel = settings(isApiToken)
        val selfContact = FakeSelfContactServer(null).viewModel()
        show(isApiToken) {
            AccountSettingsScreen(
                onBack = {},
                viewModel = viewModel,
                davPasswordViewModel = davPassword,
                selfContactViewModel = selfContact
            )
        }
    }

    private fun assertRows(shown: List<String>, hidden: List<String> = emptyList()) {
        shown.forEach { composeTestRule.onNodeWithText(it).assertExists("no row $it") }
        hidden.forEach { composeTestRule.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test
    fun `an API-token session has none of the credential rows on Account`() {
        showAccount(isApiToken = true)

        assertRows(shown = listOf("Servers"), hidden = ACCOUNT_CREDENTIAL_ROWS)
    }

    @Test
    fun `an API-token session does not ask the server for the DAV password policy`() {
        showAccount(isApiToken = true)

        verify(exactly = 0) { davPassword.load() }
    }

    @Test
    fun `an interactive session has every credential row on Account`() {
        showAccount(isApiToken = false)

        assertRows(shown = ACCOUNT_CREDENTIAL_ROWS + "Servers")
        verify(atLeast = 1) { davPassword.load() }
    }

    @Test
    fun `an API-token session has no enrolled devices, but keeps assistant activity`() {
        val viewModel = settings(isApiToken = true)
        show(isApiToken = true) { PrivacySettingsScreen(onBack = {}, viewModel = viewModel) }

        // The server lets an API token read /mcp-calls.
        assertRows(shown = listOf("Assistant Activity"), hidden = listOf("Enrolled Devices"))
    }

    @Test
    fun `an interactive session has enrolled devices`() {
        val viewModel = settings(isApiToken = false)
        show(isApiToken = false) { PrivacySettingsScreen(onBack = {}, viewModel = viewModel) }

        assertRows(shown = listOf("Enrolled Devices"))
    }

    // Revoking a grant is a credential route too. The row only exists with the app lock off.
    @Test
    fun `an API-token session is not offered to remove a biometric sign-in`() {
        val viewModel = settings(isApiToken = true, enrolled = true)
        show(isApiToken = true) { PrivacySettingsScreen(onBack = {}, viewModel = viewModel) }

        composeTestRule.onNodeWithTag("biometric-signin-remove").assertDoesNotExist()
    }

    @Test
    fun `an interactive session can remove a biometric sign-in`() {
        val viewModel = settings(isApiToken = false, enrolled = true)
        show(isApiToken = false) { PrivacySettingsScreen(onBack = {}, viewModel = viewModel) }

        composeTestRule.onNodeWithTag("biometric-signin-remove").assertExists()
    }

    private fun switchAppLockOn(isApiToken: Boolean): SettingsViewModel {
        val viewModel = settings(isApiToken)
        show(isApiToken) { PrivacySettingsScreen(onBack = {}, viewModel = viewModel) }
        composeTestRule.onNodeWithText("Require biometric or device PIN to open the app")
            .performScrollTo().performClick()
        composeTestRule.waitForIdle()
        return viewModel
    }

    @Test
    fun `an API-token session can lock the app without enrolling biometric sign-in`() {
        val viewModel = switchAppLockOn(isApiToken = true)

        verify(exactly = 1) { viewModel.setAppLock(true, false) }
    }

    @Test
    fun `an interactive session is offered biometric sign-in with the app lock`() {
        val viewModel = switchAppLockOn(isApiToken = false)

        verify(exactly = 1) { viewModel.setAppLock(true, true) }
    }

    @Test
    fun `an API-token session has no feeds, but every other integration`() {
        show(isApiToken = true) { IntegrationsSettingsScreen(onBack = {}) }

        assertRows(
            shown = listOf("Calendar Sync", "Webhooks", "Immich", "GeoPulse"),
            hidden = listOf("Feeds")
        )
    }

    @Test
    fun `an interactive session has feeds`() {
        show(isApiToken = false) { IntegrationsSettingsScreen(onBack = {}) }

        assertRows(shown = listOf("Feeds", "Webhooks"))
    }

    private companion object {
        val ACCOUNT_CREDENTIAL_ROWS = listOf(
            "Change Password",
            "Two-Factor Authentication",
            "Passkeys",
            "Active Sessions",
            "Allow account password for CardDAV/CalDAV",
            "API Tokens",
            "Delete Account"
        )
    }
}
