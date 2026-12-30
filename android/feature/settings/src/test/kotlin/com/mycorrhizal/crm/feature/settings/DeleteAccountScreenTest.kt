package com.mycorrhizal.crm.feature.settings

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import com.mycorrhizal.crm.data.passkey.PasskeyResult
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.ASSERTION
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.CODE
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.NEXT_CODE
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.PASSWORD
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.RAW_SERVER_TEXT
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.WRONG_PASSWORD
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.alex
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.passkey
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.robin
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Request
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog

/**
 * Issue #3898: the "Delete account" row on the Account screen, and the confirmation screen it opens
 * over its real view model and a fake server. TC numbers are the ticket's. The window is tall, so no
 * scrolling, and 320dp wide because a text field in a dialog hangs Robolectric in a wider one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeleteAccountScreenTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private var backs = 0
    private var logouts = 0

    /** How often the Account screen asked to open the confirmation. */
    private var opened = 0

    /** The theme's colour for something dangerous. */
    private var danger = Color.Unspecified

    /** URLs the screen asked to open in the browser. */
    private val openedUrls = mutableListOf<String>()

    private val uriHandler = object : UriHandler {
        override fun openUri(uri: String) {
            openedUrls += uri
        }
    }

    private fun show(server: FakeAccountServer) {
        val viewModel = server.viewModel()
        composeTestRule.setContent {
            CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                MycorrhizalTheme {
                    DeleteAccountScreen(
                        onBack = { backs++ },
                        onLoggedOut = { logouts++ },
                        viewModel = viewModel
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun showAccount(
        version: AppVersion? = AppVersion(1, 10, 0),
        capabilities: ServerCapabilitiesInfo = ServerCapabilitiesInfo.Unknown,
        session: SessionState = SessionState()
    ) {
        val settings = mockk<SettingsViewModel> {
            every { refreshHasPassword() } returns Unit
            every { uiState } returns MutableStateFlow(SettingsUiState(session = session))
            every { events } returns MutableStateFlow(null)
        }
        val davPassword = FakeDavPasswordServer().viewModel()
        val selfContact = FakeSelfContactServer(null).viewModel()
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalServerVersion provides version,
                LocalServerCapabilities provides capabilities
            ) {
                MycorrhizalTheme {
                    danger = MaterialTheme.colorScheme.error
                    AccountSettingsScreen(
                        onBack = {},
                        onDeleteAccount = { opened++ },
                        viewModel = settings,
                        davPasswordViewModel = davPassword,
                        selfContactViewModel = selfContact
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private val passwordField
        get() = composeTestRule.onNode(hasSetTextAction() and hasText("Current password"))

    private val isCodeField = hasSetTextAction() and hasText("Verification or recovery code")

    private val codeField get() = composeTestRule.onNode(isCodeField)

    /** The button may change its text while it works. */
    private val confirm
        get() = composeTestRule.onNode(
            hasClickAction() and (hasText(CONFIRM) or hasText("Deleting", substring = true))
        )

    private fun type(password: String, code: String? = null) {
        passwordField.performTextClearance()
        passwordField.performTextInput(password)
        if (code != null) {
            codeField.performTextClearance()
            codeField.performTextInput(code)
        }
        composeTestRule.waitForIdle()
    }

    private fun tapDelete() {
        confirm.assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
    }

    /** Chooses a user, whether the candidates are listed openly or behind a drop-down. */
    private fun choose(name: String) {
        val option = hasClickAction() and hasText(name)
        if (composeTestRule.onAllNodes(option).fetchSemanticsNodes().isEmpty()) {
            composeTestRule.onNode(
                hasClickAction() and (
                    hasText(PROMOTE, substring = true) or
                        hasContentDescription(PROMOTE, substring = true)
                    )
            ).performClick()
            composeTestRule.waitForIdle()
        }
        composeTestRule.onNode(option).performClick()
        composeTestRule.waitForIdle()
    }

    private fun assertShown(text: String) =
        composeTestRule.onNodeWithText(text, substring = true).assertIsDisplayed()

    private fun assertNotShown(text: String) =
        composeTestRule.onAllNodes(hasText(text, substring = true)).assertCountEquals(0)

    private fun assertStillHere(server: FakeAccountServer) {
        assertEquals("logged out", 0, server.count("logout"))
        assertEquals("left for the login screen", 0, logouts)
        assertNotShown(RAW_SERVER_TEXT)
    }

    private fun assertLoginShown(server: FakeAccountServer) {
        assertTrue("not deleted", server.deleted)
        assertEquals(1, server.count("logout"))
        assertEquals(1, logouts)
        assertEquals("Back would return to the Account screen", 0, backs)
    }

    private fun tapBack() {
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.waitForIdle()
    }

    // --- The row on the Account screen -----------------------------------------------------------

    private val row get() = composeTestRule.onNode(hasClickAction() and hasText(TITLE))

    @Test
    fun `deleting with unsent data on the phone asks before anything is sent`() {
        val server = FakeAccountServer().apply { risk = DataAtRisk(2, 0, 0) }
        show(server)
        type(PASSWORD)
        tapDelete()

        composeTestRule.onNodeWithText("2 unsent notes and activities").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Delete unsent data?").assertDoesNotExist()
        assertStillHere(server)
    }

    @Test
    fun `the row is the last one, in the danger colour, and opens the confirmation`() {
        showAccount()

        row.assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val top = row.fetchSemanticsNode().boundsInRoot.top
        val others = composeTestRule.onAllNodes(hasClickAction() and !hasText(TITLE))
            .fetchSemanticsNodes()
        assertTrue("the Account screen has other rows", others.size > 1)
        assertTrue("not the last row", others.all { it.boundsInRoot.top < top })
        assertEquals(danger, textColor(TITLE))
        composeTestRule.assertAccessibleSemantics()

        row.performClick()

        assertEquals(1, opened)
    }

    private fun textColor(text: String): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        composeTestRule.onNode(hasText(text), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().layoutInput.style.color
    }

    @Test
    fun `TC11 the on-device server has no row`() {
        showAccount(
            version = null,
            capabilities = ServerCapabilitiesInfo(
                deployment = ServerCapabilitiesInfo.DEPLOYMENT_EMBEDDED
            )
        )

        assertShown("Security")
        assertNotShown(TITLE)
    }

    @Test
    fun `the oldest supported server has the row`() {
        showAccount(version = AppVersion(1, 0, 0))
        row.assertIsDisplayed()
    }

    @Test
    fun `a server that did not say what it is has the row`() {
        showAccount(version = null)
        row.assertIsDisplayed()
    }

    @Test
    fun `the route is settings-delete-account`() {
        assertEquals("settings/delete-account", SettingsRoutes.DELETE_ACCOUNT)
    }

    // --- The confirmation ------------------------------------------------------------------------

    @Test
    fun `TC10 Delete says it is permanent and is disabled while the password is empty`() {
        val server = FakeAccountServer()
        show(server)

        assertTrue(
            "no explanation",
            composeTestRule.onAllNodes(
                hasText("Permanently delete your account and all your data", substring = true) or
                    hasText("permanently deletes your account and all your data", substring = true)
            ).fetchSemanticsNodes().isNotEmpty()
        )
        confirm.assertIsDisplayed().assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeTestRule.onAllNodes(isCodeField).assertCountEquals(0)
        assertNotShown(PROMOTE)
        composeTestRule.assertAccessibleSemantics()

        type("x")
        confirm.assertIsEnabled()

        passwordField.performTextClearance()
        confirm.assertIsNotEnabled().performClick()
        composeTestRule.waitForIdle()

        assertEquals(emptyList<Request>(), server.requests)
        assertStillHere(server)
    }

    @Test
    fun `the password is hidden while typing and sent exactly as typed`() {
        val server = FakeAccountServer()
        show(server)
        val typed = " f\u00e4ke pass "

        type(typed)

        passwordField.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        assertFalse("shown as typed", typed.trim() in passwordField.editableText())

        tapDelete()
        assertEquals(listOf(Request(typed, null, null)), server.requests)
    }

    @Test
    fun `TC4 confirming deletes the account and shows the login screen`() {
        val server = FakeAccountServer()
        show(server)

        type(PASSWORD)
        assertEquals("typing alone sends nothing", emptyList<Request>(), server.requests)
        tapDelete()

        assertEquals(listOf(Request(PASSWORD, null, null)), server.requests)
        assertLoginShown(server)
    }

    @Test
    fun `while deleting, Delete is disabled and neither Back leaves`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeAccountServer().apply { deleteGate = gate }
        show(server)
        type(PASSWORD)
        tapDelete()

        confirm.assertIsNotEnabled().performClick()
        // Leaving would drop the answer, and with it the log out of an account that is gone.
        tapBack()
        composeTestRule.runOnUiThread {
            composeTestRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeTestRule.waitForIdle()

        assertEquals(0, backs)
        assertFalse("the system Back left", composeTestRule.activity.isFinishing)
        assertEquals(1, server.requests.size)
        assertEquals(0, logouts)

        gate.complete(Unit)
        composeTestRule.waitForIdle()
        assertLoginShown(server)
    }

    @Test
    fun `Back leaves without deleting`() {
        val server = FakeAccountServer()
        show(server)
        type(PASSWORD)

        tapBack()

        assertEquals(1, backs)
        assertEquals(listOf("status"), server.calls)
        assertStillHere(server)
    }

    // --- Two-factor ------------------------------------------------------------------------------

    @Test
    fun `TC7 with an authenticator app Delete also needs a code, which is sent`() {
        val server = FakeAccountServer(authenticatorApp = true)
        show(server)
        codeField.assertIsDisplayed()

        type(PASSWORD)
        confirm.assertIsNotEnabled()
        codeField.performTextInput("  ")
        confirm.assertIsNotEnabled()
        composeTestRule.assertAccessibleSemantics()

        type(PASSWORD, CODE)
        passwordField.performTextClearance()
        confirm.assertIsNotEnabled()

        type(PASSWORD)
        tapDelete()

        assertEquals(listOf(Request(PASSWORD, CODE, null)), server.requests)
        assertLoginShown(server)
    }

    @Test
    fun `TC7 Delete waits until the app knows whether a code is needed`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeAccountServer(authenticatorApp = true).apply { statusGate = gate }
        show(server)

        // The form may only appear once the status is known.
        val button = hasClickAction() and hasText(CONFIRM)
        if (composeTestRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()) {
            type(PASSWORD)
        }
        composeTestRule.onAllNodes(button).fetchSemanticsNodes().forEach {
            assertTrue("enabled", it.config.getOrNull(SemanticsProperties.Disabled) != null)
        }

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        codeField.assertIsDisplayed()
        type(PASSWORD)
        confirm.assertIsNotEnabled()
    }

    // --- Passkeys (issue #4377) ------------------------------------------------------------------

    private val recoveryField
        get() = composeTestRule.onNode(hasSetTextAction() and hasText("Recovery code"))

    private val passkeyButton
        get() = composeTestRule.onNode(hasClickAction() and hasText(USE_PASSKEY))

    private fun passkeyOnly() = FakeAccountServer(passkeys = listOf(passkey))

    @Test
    fun `a passkey-only account deletes with a passkey`() {
        val server = passkeyOnly()
        show(server)
        recoveryField.assertIsDisplayed()
        composeTestRule.onAllNodes(isCodeField).assertCountEquals(0)
        passkeyButton.assertIsNotEnabled()

        type(PASSWORD)
        confirm.assertIsNotEnabled()
        composeTestRule.assertAccessibleSemantics()
        passkeyButton.assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf(Request(PASSWORD, null, null, assertion = ASSERTION)), server.requests)
        assertLoginShown(server)
    }

    @Test
    fun `a passkey-only account deletes with a recovery code`() {
        val server = passkeyOnly()
        show(server)
        type(PASSWORD)
        recoveryField.performTextInput(CODE)
        composeTestRule.waitForIdle()
        tapDelete()

        assertEquals(listOf(Request(PASSWORD, CODE, null)), server.requests)
        assertLoginShown(server)
    }

    @Test
    fun `a cancelled passkey prompt sends nothing and the screen stays usable`() {
        val server = passkeyOnly().apply { passkeyClient.getResult = PasskeyResult.Cancelled }
        show(server)
        type(PASSWORD)

        passkeyButton.performClick()
        composeTestRule.waitForIdle()

        assertEquals(emptyList<Request>(), server.requests)
        passkeyButton.assertIsEnabled()
        passwordField.assertIsEnabled()
        assertStillHere(server)
    }

    @Test
    fun `an account without a second factor asks for the password only`() {
        val server = FakeAccountServer()
        show(server)

        composeTestRule.onAllNodes(hasSetTextAction()).assertCountEquals(1)
        assertNotShown(USE_PASSKEY)
    }

    @Test
    fun `an authenticator app with a passkey keeps the code field and offers the passkey`() {
        val server = FakeAccountServer(authenticatorApp = true, passkeys = listOf(passkey))
        show(server)

        codeField.assertIsDisplayed()
        passkeyButton.assertIsDisplayed()
    }

    @Test
    fun `a passkey failure says so, with the password kept`() {
        val server = passkeyOnly().apply { passkeyClient.getResult = PasskeyResult.NoProvider }
        show(server)
        type(PASSWORD)

        passkeyButton.performClick()
        composeTestRule.waitForIdle()

        assertShown("no passkey provider set up")
        composeTestRule.assertAccessibleSemantics()
        assertStillHere(server)
    }

    @Test
    fun `a failed passkey list shows Retry and keeps Delete disabled`() {
        val server = passkeyOnly().apply { passkeyListError = FakeAccountServer.noConnection() }
        show(server)

        assertShown("Couldn't reach the server")
        confirm.assertIsNotEnabled()

        server.passkeyListError = null
        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        recoveryField.assertIsDisplayed()
        passkeyButton.assertIsDisplayed()
    }

    @Test
    fun `a passkey-only account is told to enter another recovery code after a promotion`() {
        val server = FakeAccountServer(
            passkeys = listOf(passkey),
            soleAdminOver = listOf(robin, alex)
        )
        show(server)
        type(PASSWORD)
        recoveryField.performTextInput(CODE)
        composeTestRule.waitForIdle()
        tapDelete()

        assertShown("Your last recovery code has been used")
        assertNotShown(CODE_USED)
    }

    // --- Another admin is needed -----------------------------------------------------------------

    private fun soleAdmin(authenticatorApp: Boolean = false) =
        FakeAccountServer(authenticatorApp, soleAdminOver = listOf(robin, alex))

    @Test
    fun `TC5 the only admin has to choose a new one before Delete works again`() {
        val server = soleAdmin()
        show(server)
        type(PASSWORD)
        tapDelete()

        assertShown("You are the only admin on this instance")
        confirm.assertIsNotEnabled()
        assertStillHere(server)
        composeTestRule.assertAccessibleSemantics()

        choose("robin")
        choose("alex")
        assertEquals("choosing alone sends nothing", 1, server.requests.size)

        // The password is still there: the question was about something else.
        tapDelete()

        assertEquals(
            listOf(Request(PASSWORD, null, null), Request(PASSWORD, null, alex.id)),
            server.requests
        )
        assertLoginShown(server)
    }

    @Test
    fun `Back after being asked for a new admin leaves without deleting`() {
        val server = soleAdmin()
        show(server)
        type(PASSWORD)
        tapDelete()
        choose("alex")

        tapBack()

        assertEquals(1, backs)
        assertEquals(1, server.requests.size)
        assertFalse(server.deleted)
        assertStillHere(server)
    }

    @Test
    fun `TC5 TC7 the retry with an authenticator app takes the next code`() {
        val server = soleAdmin(authenticatorApp = true)
        show(server)
        type(PASSWORD, CODE)
        tapDelete()

        choose("alex")
        // The server has used the first code up.
        type(PASSWORD, NEXT_CODE)
        tapDelete()

        assertEquals(Request(PASSWORD, NEXT_CODE, alex.id), server.requests.last())
        assertLoginShown(server)
    }

    @Test
    fun `being asked for a new admin clears the used code but keeps the password`() {
        val server = soleAdmin(authenticatorApp = true)
        show(server)
        type(PASSWORD, CODE)
        tapDelete()

        assertShown("You are the only admin on this instance")
        assertEquals("the consumed code is cleared", "", codeField.editableText())
        confirm.assertIsNotEnabled()

        choose("alex")
        codeField.performTextInput(NEXT_CODE)
        composeTestRule.waitForIdle()
        confirm.assertIsEnabled()
        tapDelete()

        assertEquals(Request(PASSWORD, NEXT_CODE, alex.id), server.requests.last())
        assertLoginShown(server)
    }

    @Test
    fun `when the two-factor status cannot be read, Retry reloads it and Delete stays disabled`() {
        val server = FakeAccountServer(authenticatorApp = true).apply {
            statusError = FakeAccountServer.noConnection()
        }
        show(server)

        assertShown("Couldn't reach the server")
        confirm.assertIsNotEnabled()

        server.statusError = null
        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()
        codeField.assertIsDisplayed()
        type(PASSWORD, CODE)
        tapDelete()

        assertEquals(Request(PASSWORD, CODE, null), server.requests.last())
        assertLoginShown(server)
    }

    // --- Failures --------------------------------------------------------------------------------

    private fun assertFailure(
        text: String,
        password: String = PASSWORD,
        configure: FakeAccountServer.() -> Unit = {}
    ) {
        val server = FakeAccountServer().apply(configure)
        show(server)
        type(password)
        tapDelete()

        assertShown(text)
        assertStillHere(server)
        composeTestRule.assertAccessibleSemantics()

        // It can be tried again, with nothing left over from the failure.
        server.demoMode = false
        server.deleteError = null
        type(PASSWORD)
        tapDelete()
        assertLoginShown(server)
    }

    @Test
    fun `TC6 a wrong password says so and stays`() =
        assertFailure("Current password is incorrect", password = WRONG_PASSWORD)

    @Test
    fun `TC8 demo mode shows the server's reason`() =
        assertFailure("Account deletion is disabled in demo mode") { demoMode = true }

    @Test
    fun `TC9 an unreachable server shows an error and stays`() =
        assertFailure("Couldn't reach the server") {
            deleteError = FakeAccountServer.noConnection()
        }

    // --- The used code and accessibility ---------------------------------------------------------

    private val isPoliteLiveRegion =
        SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    @Test
    fun `being asked for a new admin says and announces that the code was used`() {
        val server = soleAdmin(authenticatorApp = true)
        show(server)
        assertNotShown(CODE_USED)
        type(PASSWORD, CODE)
        tapDelete()

        assertShown(CODE_USED)
        composeTestRule.onNode(hasText(CODE_USED, substring = true), useUnmergedTree = true)
            .assert(isPoliteLiveRegion)
        composeTestRule.onNode(hasText(NOTICE, substring = true), useUnmergedTree = true)
            .assert(isPoliteLiveRegion)
    }

    @Test
    fun `the candidates are one group of choices`() {
        val server = soleAdmin()
        show(server)
        type(PASSWORD)
        tapDelete()

        val group = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        listOf(robin, alex).forEach {
            composeTestRule.onNode(hasClickAction() and hasText(it.username))
                .assert(hasAnyAncestor(group))
        }
    }

    @Test
    fun `a server error clears the code, which may have been used`() {
        val server = FakeAccountServer(authenticatorApp = true).apply {
            deleteError = FakeAccountServer.serverError()
        }
        show(server)
        type(PASSWORD, CODE)

        tapDelete()

        assertEquals("", codeField.editableText())
        assertNotShown(CODE_USED)
        confirm.assertIsNotEnabled()
    }

    @Test
    fun `the code field takes letters, for recovery codes`() {
        val server = FakeAccountServer(authenticatorApp = true)
        show(server)
        codeField.performClick()
        composeTestRule.waitForIdle()

        val info = EditorInfo()
        composeTestRule.runOnUiThread {
            checkNotNull(composeTestRule.activity.window.decorView.findFocus())
                .onCreateInputConnection(info)
        }

        assertEquals(InputType.TYPE_CLASS_TEXT, info.inputType and InputType.TYPE_MASK_CLASS)
    }

    @Test
    fun `an API token sign-in has no row, because the server refuses it`() {
        showAccount(session = SessionState(isApiToken = true))

        assertShown("Security")
        assertNotShown(TITLE)
    }

    @Test
    fun `after a switch to another server the screen leaves and shows nothing of the old one`() {
        val server = soleAdmin()
        show(server)
        type(PASSWORD)
        tapDelete()
        assertShown(robin.username)

        composeTestRule.runOnUiThread { server.switchServer() }
        composeTestRule.waitForIdle()

        assertEquals(1, backs)
        assertNotShown(robin.username)
        confirm.assertIsNotEnabled()
        assertEquals(0, logouts)
    }

    // --- Secrets ---------------------------------------------------------------------------------

    @Test
    fun `the password and the code are not kept in the saved instance state`() {
        val viewModel = FakeAccountServer(authenticatorApp = true).viewModel()
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent {
            MycorrhizalTheme {
                DeleteAccountScreen(onBack = {}, onLoggedOut = {}, viewModel = viewModel)
            }
        }
        type(PASSWORD, CODE)
        assertEquals(CODE, codeField.editableText())
        confirm.assertIsEnabled()

        restoration.emulateSavedInstanceStateRestore()
        composeTestRule.waitForIdle()

        assertEquals("", passwordField.editableText())
        assertEquals("", codeField.editableText())
        confirm.assertIsNotEnabled()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.editableText() =
        fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `the password and the code are never logged`() {
        ShadowLog.clear()
        val server = soleAdmin(authenticatorApp = true)
        show(server)
        type(WRONG_PASSWORD, CODE)
        tapDelete()
        type(PASSWORD, CODE)
        tapDelete()
        choose("alex")
        type(PASSWORD, NEXT_CODE)
        tapDelete()
        assertLoginShown(server)

        val secrets = listOf(PASSWORD, WRONG_PASSWORD, CODE, NEXT_CODE)
        val leaks = ShadowLog.getLogs().filter { log ->
            val line = "${log.msg} ${log.throwable?.stackTraceToString()}"
            secrets.any { it in line }
        }
        assertEquals(emptyList<Any>(), leaks.map { "${it.tag}: ${it.msg}" })
    }

    private companion object {
        const val TITLE = "Delete Account"
        const val CONFIRM = "Permanently delete my account"
        const val PROMOTE = "Promote to admin"
        const val USE_PASSKEY = "Verify with a passkey instead"
        const val CODE_USED = "Your last code has been used"
        const val NOTICE = "You are the only admin on this instance"
    }

    // --- Password-less accounts (issues #4028/#4051) ---------------------------------------------

    private val reauthButton
        get() = composeTestRule.onNode(
            hasClickAction() and hasText("Sign in again with", substring = true)
        )

    @Test
    fun `a password-less account replaces the password field with provider sign-in`() {
        val server = FakeAccountServer(passwordless = true, providerName = "Pocket ID")
        show(server)

        assertNotShown("Current password")
        composeTestRule.onAllNodes(hasSetTextAction() and hasText("Current password"))
            .assertCountEquals(0)
        assertShown("This account signs in with Pocket ID and has no password")
        reauthButton.assertIsDisplayed()
        confirm.assertIsNotEnabled()

        reauthButton.performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf(FakeOidcReauthRepository.AUTHORIZATION_URL), openedUrls)
        assertEquals(1, server.reauth.startCount)

        server.reauth.confirm()
        composeTestRule.waitForIdle()
        assertShown("Your identity is confirmed")
        confirm.assertIsEnabled()
        composeTestRule.assertAccessibleSemantics()

        tapDelete()
        assertEquals(
            listOf(
                Request(
                    password = null,
                    code = null,
                    promoteUserId = null,
                    proof = FakeOidcReauthRepository.PROOF,
                    verifier = FakeOidcReauthRepository.VERIFIER
                )
            ),
            server.requests
        )
        assertLoginShown(server)
    }

    @Test
    fun `a failed reauth says so and keeps Delete disabled`() {
        val server = FakeAccountServer(passwordless = true, providerName = "Pocket ID")
        show(server)

        server.reauth.fail()
        composeTestRule.waitForIdle()

        assertShown("Your sign-in could not be confirmed")
        confirm.assertIsNotEnabled()
        reauthButton.assertIsDisplayed()
    }

    @Test
    fun `an expired reauth asks to sign in again instead of deleting`() {
        val server = FakeAccountServer(passwordless = true)
        server.reauth.confirm()
        server.reauthCode = "changed-on-server"
        show(server)

        confirm.assertIsEnabled()
        tapDelete()

        assertShown("Your confirmation has expired")
        confirm.assertIsNotEnabled()
        reauthButton.assertIsDisplayed()
        assertStillHere(server)
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `a password-less account with 2FA shows both provider sign-in and the code field`() {
        val server = FakeAccountServer(authenticatorApp = true, passwordless = true)
        show(server)

        codeField.assertIsDisplayed()
        assertNotShown("Current password")
        server.reauth.confirm()
        composeTestRule.waitForIdle()
        confirm.assertIsNotEnabled()
        codeField.performTextInput(CODE)
        composeTestRule.waitForIdle()
        confirm.assertIsEnabled()
    }
}
