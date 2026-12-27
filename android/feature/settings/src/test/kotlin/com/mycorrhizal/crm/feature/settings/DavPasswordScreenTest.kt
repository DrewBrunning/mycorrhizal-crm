package com.mycorrhizal.crm.feature.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.LocalServerCapabilities
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3895: the CardDAV/CalDAV password switch on the real Account screen, over its real view
 * model and a fake server. TC numbers are the ticket's. The window is tall, so no scrolling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DavPasswordScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val settings = mockk<SettingsViewModel> {
        every { refreshHasPassword() } returns Unit
        every { uiState } returns MutableStateFlow(SettingsUiState())
        every { events } returns MutableStateFlow(null)
    }

    private val embedded =
        ServerCapabilitiesInfo(deployment = ServerCapabilitiesInfo.DEPLOYMENT_EMBEDDED)

    private fun show(
        server: FakeDavPasswordServer,
        version: AppVersion? = AppVersion(1, 5, 1),
        capabilities: ServerCapabilitiesInfo = ServerCapabilitiesInfo.Unknown
    ) {
        val viewModel = server.viewModel()
        val selfContact = FakeSelfContactServer(null).viewModel()
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalServerVersion provides version,
                LocalServerCapabilities provides capabilities
            ) {
                MycorrhizalTheme {
                    AccountSettingsScreen(
                        onBack = {},
                        viewModel = settings,
                        davPasswordViewModel = viewModel,
                        selfContactViewModel = selfContact
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    /** The row: its label belongs to the switch, so a screen reader announces them together. */
    private val switch get() = composeTestRule.onNode(isToggleable() and hasText(LABEL))

    private fun assertShown(text: String) =
        composeTestRule.onNodeWithText(text, substring = true).assertIsDisplayed()

    private fun assertNotShown(text: String) =
        composeTestRule.onAllNodes(hasText(text, substring = true)).assertCountEquals(0)

    // --- On and off ------------------------------------------------------------------------------

    @Test
    fun `the row is a labelled switch with the description, off for a new account`() {
        show(FakeDavPasswordServer())

        switch.assertIsDisplayed().assertIsEnabled().assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        assertShown(DESCRIPTION)
        assertNotShown(NOTICE)
        assertNotShown(SUCCESS)
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `TC3 switching on calls the server and shows on with the success text`() {
        val server = FakeDavPasswordServer(allowed = false)
        show(server)

        switch.performClick()

        assertEquals(listOf(true), server.updates)
        switch.assertIsOn().assertIsEnabled()
        assertShown(SUCCESS)
    }

    @Test
    fun `TC4 switching off calls the server and shows off`() {
        val server = FakeDavPasswordServer(allowed = true)
        show(server)
        switch.assertIsOn()

        switch.performClick()

        assertEquals(listOf(false), server.updates)
        switch.assertIsOff().assertIsEnabled()
    }

    @Test
    fun `the switch cannot be used until the policy has loaded`() {
        val gate = CompletableDeferred<Unit>()
        show(FakeDavPasswordServer(allowed = true).apply { loadGate = gate })

        // No switch yet: an "off" switch would state a value nothing has read.
        composeTestRule.onAllNodes(isToggleable()).assertCountEquals(0)
        composeTestRule.onNode(hasText(LABEL) and hasStateDescription("Loading")).assertIsDisplayed()
        composeTestRule.assertAccessibleSemantics()

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        switch.assertIsOn().assertIsEnabled()
    }

    @Test
    fun `the switch is disabled while a save is in flight`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeDavPasswordServer(allowed = false).apply { updateGate = gate }
        show(server)

        switch.performClick()
        switch.assertIsNotEnabled().performClick()
        assertEquals(listOf(true), server.updates)
        assertNotShown(SUCCESS)

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        switch.assertIsEnabled().assertIsOn()
        assertEquals(listOf(true), server.updates)
    }

    // --- Second factor ---------------------------------------------------------------------------

    private fun assertLockedByTwoFactor(server: FakeDavPasswordServer) {
        show(server)

        switch.assertIsDisplayed().assertIsOff().assertIsNotEnabled()
        assertShown(NOTICE)
        assertNotShown(DESCRIPTION)

        switch.performClick()
        assertEquals(emptyList<Boolean>(), server.updates)
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `TC5 an authenticator app shows the switch off and disabled with the notice`() =
        assertLockedByTwoFactor(FakeDavPasswordServer(allowed = true, authenticatorApp = true))

    @Test
    fun `TC6 a passkey alone shows the switch off and disabled with the notice`() =
        assertLockedByTwoFactor(FakeDavPasswordServer(allowed = true, passkeys = 1))

    @Test
    fun `coming back after enabling two-factor locks the switch`() {
        // The Account screen stays on the back stack while the Two-factor screen is open, so its
        // view model outlives the change. Web listens for the same event on its settings page.
        val server = FakeDavPasswordServer(allowed = true)
        val viewModel = server.viewModel()
        val selfContact = FakeSelfContactServer(null).viewModel()
        val account = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        account.lifecycle.currentState = Lifecycle.State.RESUMED
        var onAccount by mutableStateOf(true)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides account) {
                MycorrhizalTheme {
                    if (onAccount) {
                        AccountSettingsScreen(
                            onBack = {},
                            viewModel = settings,
                            davPasswordViewModel = viewModel,
                            selfContactViewModel = selfContact
                        )
                    }
                }
            }
        }
        switch.assertIsOn().assertIsEnabled()

        composeTestRule.runOnIdle {
            account.lifecycle.currentState = Lifecycle.State.CREATED
            onAccount = false
        }
        composeTestRule.runOnIdle {
            server.authenticatorApp = true
            onAccount = true
            account.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        composeTestRule.waitForIdle()

        switch.assertIsOff().assertIsNotEnabled()
        assertShown(NOTICE)
    }

    // --- Failures --------------------------------------------------------------------------------

    @Test
    fun `TC7 a server failure shows the error and the switch is off again`() {
        val server = FakeDavPasswordServer(allowed = false)
            .apply { updateError = FakeDavPasswordServer.serverError() }
        show(server)

        switch.performClick()

        assertEquals(listOf(true), server.updates)
        switch.assertIsOff().assertIsEnabled()
        assertShown("Server error (500)")
        assertNotShown("boom")
        assertNotShown(SUCCESS)
    }

    @Test
    fun `switching off without a connection stays on and says why`() {
        show(
            FakeDavPasswordServer(allowed = true)
                .apply { updateError = FakeDavPasswordServer.noConnection() }
        )

        switch.performClick()

        switch.assertIsOn().assertIsEnabled()
        assertShown(NO_CONNECTION)
    }

    @Test
    fun `the server's refusal for a second factor added elsewhere is translated`() {
        val server = FakeDavPasswordServer(allowed = false)
        show(server)
        server.authenticatorApp = true

        switch.performClick()

        switch.assertIsOff().assertIsNotEnabled()
        assertShown(NOTICE)
        assertShown("cannot be enabled while two-factor authentication is enrolled")
        assertNotShown(FakeDavPasswordServer.RAW_SERVER_TEXT)
    }

    @Test
    fun `opening the screen without a connection says so and does not claim two-factor`() {
        show(
            FakeDavPasswordServer(allowed = true)
                .apply { failLoads(FakeDavPasswordServer.noConnection()) }
        )

        assertShown(NO_CONNECTION)
        assertNotShown(NOTICE)
        // The value is unknown after a failed read, so the switch stays unusable until a read
        // succeeds (settled in the PR discussion for #3895).
        switch.assertIsOff().assertIsNotEnabled()
    }

    @Test
    fun `an API-token sign-in hides the row without an error`() {
        val server = FakeDavPasswordServer(allowed = true).apply {
            twoFactorError = FakeDavPasswordServer.interactiveSessionRequired()
            passkeyError = FakeDavPasswordServer.interactiveSessionRequired()
        }
        show(server)

        assertNoRow()
        assertNotShown("requires an interactive session")
    }

    // --- Which servers offer it ------------------------------------------------------------------

    /** Neither the row nor anything it would say: the requests behind it fail on such a server. */
    private fun assertNoRow() {
        assertShown("Change password")
        composeTestRule.onAllNodes(isToggleable()).assertCountEquals(0)
        listOf(LABEL, DESCRIPTION, NOTICE, NO_CONNECTION).forEach { assertNotShown(it) }
    }

    @Test
    fun `TC8 a 1_5_0 server does not get the row`() {
        show(FakeDavPasswordServer(authenticatorApp = true), version = AppVersion(1, 5, 0))
        assertNoRow()
    }

    @Test
    fun `TC8 a 1_5_0 server does not get an error for the missing row either`() {
        val server = FakeDavPasswordServer()
            .apply { failLoads(FakeDavPasswordServer.noConnection()) }
        show(server, version = AppVersion(1, 5, 0))
        assertNoRow()
    }

    @Test
    fun `a server whose version is unknown gets the row`() {
        show(FakeDavPasswordServer(), version = null)
        switch.assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun `TC9 the on-device server does not get the row, whatever its version`() {
        val server = FakeDavPasswordServer()
            .apply { failLoads(FakeDavPasswordServer.noConnection()) }
        show(server, version = AppVersion(1, 10, 0), capabilities = embedded)
        assertNoRow()
    }

    @Test
    fun `TC9 the on-device server does not get the row when its version is unknown`() {
        show(FakeDavPasswordServer(), version = null, capabilities = embedded)
        assertNoRow()
    }

    private companion object {
        const val LABEL = "Allow account password for CardDAV/CalDAV"
        const val DESCRIPTION =
            "Allow your account password to sign in to CardDAV and CalDAV clients when no second " +
                "factor is enrolled. App passwords are safer and recommended."
        const val NOTICE =
            "Two-factor authentication is enabled, so the account password is always rejected on " +
                "CardDAV/CalDAV. Create an app password below."
        const val SUCCESS = "CardDAV/CalDAV password policy updated."
        const val NO_CONNECTION = "Couldn't reach the server"
    }
}
