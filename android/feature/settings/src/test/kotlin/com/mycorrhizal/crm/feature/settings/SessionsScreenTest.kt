package com.mycorrhizal.crm.feature.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.feature.settings.FakeSessionsServer.Companion.desktop
import com.mycorrhizal.crm.feature.settings.FakeSessionsServer.Companion.laptop
import com.mycorrhizal.crm.feature.settings.FakeSessionsServer.Companion.thisDevice
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.SessionInfo
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.LocalIs24Hour
import com.mycorrhizal.crm.ui.LocalServerCapabilities
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.every
import io.mockk.mockk
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3896: Settings > Account > Active sessions, over its real view model and a fake server.
 * TC numbers are the ticket's. A row is found by its test tag, "session-row-<id>". The window is
 * tall, so no scrolling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SessionsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val originalZone = TimeZone.getDefault()

    /** Six hours behind UTC in winter, so a time shown in UTC is a different time and day. */
    @Before
    fun pinZone() = TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))

    @After
    fun restoreZone() = TimeZone.setDefault(originalZone)

    private var backs = 0
    private var logouts = 0

    private fun show(
        server: FakeSessionsServer,
        dateFormat: String = DateFormat.EU,
        is24Hour: Boolean = true,
        fontScale: Float = 1f,
        serverVersion: AppVersion? = null
    ) {
        val viewModel = server.viewModel()
        composeTestRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalServerVersion provides serverVersion,
                LocalDateFormat provides dateFormat,
                LocalIs24Hour provides is24Hour
            ) {
                MycorrhizalTheme {
                    SessionsScreen(
                        onBack = { backs++ },
                        onLoggedOut = { logouts++ },
                        viewModel = viewModel
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun inRow(id: String) = hasAnyAncestor(hasTestTag("session-row-$id"))

    /** Everything the row of session [id] shows, whichever way it is split into texts. */
    private fun rowText(id: String): String = composeTestRule
        .onAllNodes(inRow(id), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
        .joinToString(" | ") { it.text }

    private fun assertRowShows(id: String, vararg texts: String) {
        val row = rowText(id)
        texts.forEach { assertTrue("\"$it\" is not in the row: $row", it in row) }
    }

    private fun assertRow(id: String, shown: Boolean) = composeTestRule
        .onAllNodes(hasTestTag("session-row-$id"), useUnmergedTree = true)
        .assertCountEquals(if (shown) 1 else 0)

    private fun signOutButton(id: String) = composeTestRule.onNode(hasClickAction() and inRow(id))

    private val signOutOthers get() = composeTestRule.onNode(hasText(OTHERS) and hasClickAction())

    private fun assertShown(text: String) =
        composeTestRule.onNodeWithText(text, substring = true).assertIsDisplayed()

    private fun assertNotShown(text: String) =
        composeTestRule.onAllNodes(hasText(text, substring = true)).assertCountEquals(0)

    private val inDialog = hasAnyAncestor(isDialog())

    private fun assertDialog(open: Boolean) =
        composeTestRule.onAllNodes(isDialog()).assertCountEquals(if (open) 1 else 0)

    /** The dialog's other button: the ticket does not word it. */
    private fun confirm() {
        composeTestRule.onNode(inDialog and hasClickAction() and !hasText(CANCEL)).performClick()
        composeTestRule.waitForIdle()
    }

    private fun cancel() {
        composeTestRule.onNode(inDialog and hasText(CANCEL)).performClick()
        composeTestRule.waitForIdle()
    }

    private fun dialogFor(session: SessionInfo) {
        show(FakeSessionsServer(thisDevice, session))
        signOutButton(session.id).performClick()
    }

    private fun assertInDialog(text: String) = composeTestRule
        .onNode(inDialog and hasText(text, substring = true))
        .assertIsDisplayed()

    @Test
    fun `4049 TC5 a linked session says biometric sign-in is turned off`() {
        dialogFor(laptop.copy(deviceGrantLinked = true))

        assertInDialog("It will need to sign in again, and biometric sign-in on that device is")
        assertInDialog("an older session of this device, biometric sign-in stays on")
        assertNotShown("may still work")
    }

    @Test
    fun `4049 TC5 an unlinked or unreported session says biometric sign-in may still work`() {
        dialogFor(laptop.copy(deviceGrantLinked = false))

        assertInDialog("Biometric sign-in may still work on that device")
        assertInDialog("Privacy & Security > Enrolled Devices")
        assertNotShown("is turned off")
    }

    @Test
    fun `4049 log out all others says biometric sign-in is turned off there`() {
        show(FakeSessionsServer(thisDevice, laptop), serverVersion = AppVersion(1, 10, 0))

        signOutOthers.performClick()

        assertInDialog("biometric sign-in on them is turned off")
    }

    @Test
    fun `4049 an older server is not said to turn biometric sign-in off`() {
        show(FakeSessionsServer(thisDevice, laptop), serverVersion = AppVersion(1, 9, 2))

        signOutOthers.performClick()

        assertInDialog("may sign back in")
    }

    @Test
    fun `4049 an unknown server version is not said to turn biometric sign-in off`() {
        show(FakeSessionsServer(thisDevice, laptop))

        signOutOthers.performClick()

        assertInDialog("may sign back in")
    }

    // --- The list --------------------------------------------------------------------------------

    @Test
    fun `TC2 each row shows device, IP, last active and expiry, day first and 24-hour`() {
        show(FakeSessionsServer(thisDevice, laptop), DateFormat.EU, is24Hour = true)

        assertShown("Active Sessions")
        assertRowShows(
            "sid-this",
            "Android",
            "203.0.113.4",
            "Last active",
            "22.12.2026 13:05",
            "Expires",
            "04.01.2027 21:30"
        )
        assertRowShows(
            "sid-laptop",
            "Linux",
            "198.51.100.9",
            "Last active",
            "20.12.2026 04:07",
            "Expires",
            "09.01.2027 10:45"
        )
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `TC2 the dates follow a month-first and 12-hour preference`() {
        show(FakeSessionsServer(thisDevice, laptop), DateFormat.US, is24Hour = false)

        assertRowShows("sid-this", "12/22/2026 1:05 PM", "01/04/2027 9:30 PM")
        assertRowShows("sid-laptop", "12/20/2026 4:07 AM", "01/09/2027 10:45 AM")
    }

    @Test
    fun `TC2 only the current session has the This device chip`() {
        show(FakeSessionsServer(laptop, thisDevice, desktop))

        assertRowShows("sid-this", THIS_DEVICE)
        composeTestRule.onAllNodes(hasText(THIS_DEVICE), useUnmergedTree = true)
            .assertCountEquals(1)
    }

    @Test
    fun `a list without a current session has no chip and offers no sign out of this device`() {
        show(FakeSessionsServer(laptop, desktop))

        assertRow("sid-laptop", shown = true)
        assertNotShown(THIS_DEVICE)
        assertNotShown(SIGN_OUT)
    }

    @Test
    fun `a session without user agent, IP or last-seen time is an unknown device`() {
        val bare = laptop.copy(userAgent = "", ip = "", lastSeenAt = null)
        val server = FakeSessionsServer(thisDevice, bare)
        show(server)

        assertRowShows("sid-laptop", "Unknown device", "Expires", "09.01.2027 10:45")
        assertFalse(rowText("sid-laptop"), "null" in rowText("sid-laptop"))
        assertFalse(
            "a missing last-seen time leaves no line",
            "Last active" in rowText("sid-laptop")
        )

        signOutButton("sid-laptop").performClick()
        confirm()
        assertEquals(1, server.count("revoke sid-laptop"))
    }

    @Test
    fun `a user agent of only spaces is an unknown device`() {
        show(FakeSessionsServer(thisDevice, laptop.copy(userAgent = "  ")))

        assertRowShows("sid-laptop", "Unknown device")
    }

    @Test
    fun `an unrecognised user agent is shown under Unknown device`() {
        show(FakeSessionsServer(thisDevice.copy(userAgent = "okhttp/5.1.0"), laptop))

        assertRowShows("sid-this", "Unknown device", "okhttp/5.1.0")
    }

    @Test
    fun `a recognised user agent is not repeated raw`() {
        val agent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        show(FakeSessionsServer(thisDevice, laptop.copy(userAgent = agent)))

        assertFalse(rowText("sid-laptop"), "Mozilla" in rowText("sid-laptop"))
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h1600dp")
    fun `a long device name at large text leaves the This device chip on one line`() {
        val samsung = thisDevice.copy(
            userAgent = "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) SamsungBrowser/23.0 Chrome/115.0.0.0 Mobile Safari/537.36"
        )
        show(FakeSessionsServer(samsung), fontScale = 2f)

        val layouts = mutableListOf<TextLayoutResult>()
        composeTestRule.onNodeWithText(THIS_DEVICE, useUnmergedTree = true)
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
        val chip = layouts.single()
        assertTrue("the chip is narrowed", chip.size.width >= chip.multiParagraph.maxIntrinsicWidth)
    }

    @Test
    fun `a browser user agent is shown as web's short description`() {
        val browser = laptop.copy(
            id = "sid-browser",
            userAgent = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        )
        show(FakeSessionsServer(thisDevice, browser))

        assertRowShows("sid-browser", "Chrome 120 on Android")
    }

    @Test
    fun `with only this device there is nothing else to sign out`() {
        show(FakeSessionsServer(thisDevice))

        assertRow("sid-this", shown = true)
        assertNotShown(OTHERS)
    }

    @Test
    fun `an empty list says so`() {
        show(FakeSessionsServer())

        assertShown(EMPTY)
        assertNotShown(RETRY)
        assertNotShown(OTHERS)
    }

    @Test
    fun `while loading it claims neither an empty list nor an error`() {
        val gate = CompletableDeferred<Unit>()
        show(FakeSessionsServer(thisDevice).apply { listGate = gate })

        assertNotShown(EMPTY)
        assertNotShown(RETRY)

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        assertRow("sid-this", shown = true)
    }

    @Test
    fun `TC8 a failed load shows the error with Retry, not an empty list`() {
        val server = FakeSessionsServer(thisDevice, laptop)
            .apply { listError = FakeSessionsServer.serverError() }
        show(server)

        assertShown(SERVER_ERROR)
        assertNotShown(FakeSessionsServer.RAW_SERVER_TEXT)
        assertNotShown(EMPTY)

        server.listError = null
        composeTestRule.onNodeWithText(RETRY).performClick()
        composeTestRule.waitForIdle()

        assertRow("sid-this", shown = true)
        assertRow("sid-laptop", shown = true)
        assertNotShown(SERVER_ERROR)
    }

    @Test
    fun `opening the screen without a connection says so and offers Retry`() {
        show(
            FakeSessionsServer(thisDevice).apply { listError = FakeSessionsServer.noConnection() }
        )

        assertShown("Couldn't reach the server")
        assertShown(RETRY)
        assertNotShown(EMPTY)
    }

    @Test
    fun `the back button goes back`() {
        show(FakeSessionsServer(thisDevice))

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, backs)
        assertEquals(0, logouts)
    }

    // --- Button names (web's texts) --------------------------------------------------------------

    @Test
    fun `the current session's button says Sign out, the others name their session`() {
        show(FakeSessionsServer(thisDevice, laptop))

        signOutButton("sid-this").assertTextEquals(SIGN_OUT)
        signOutButton("sid-laptop").assertTextEquals("Revoke")
            .assertContentDescriptionEquals("Revoke Linux, last active 20.12.2026 04:07")
    }

    @Test
    fun `two sessions that look the same still have different button names`() {
        // Seconds are not shown, so these two are the same minute on the same kind of device.
        val twin = laptop.copy(id = "sid-twin", lastSeenAt = "2026-12-20T10:07:31Z")
        show(FakeSessionsServer(thisDevice, laptop, twin))

        val name = "Revoke Linux, last active 20.12.2026 04:07"
        signOutButton("sid-laptop").assertContentDescriptionEquals(name)
        signOutButton("sid-twin").assertContentDescriptionEquals("$name (session 2)")
    }

    // --- Signing out one session -----------------------------------------------------------------

    @Test
    fun `TC3 nothing is revoked until the dialog is confirmed, then the row disappears`() {
        val server = FakeSessionsServer(thisDevice, laptop, desktop)
        show(server)

        signOutButton("sid-laptop").performClick()
        assertDialog(open = true)
        assertEquals(listOf("list"), server.calls)

        confirm()

        assertDialog(open = false)
        assertEquals(1, server.count("revoke sid-laptop"))
        assertRow("sid-laptop", shown = false)
        assertRow("sid-desktop", shown = true)
        assertRow("sid-this", shown = true)
        assertShown("Session revoked")
        assertEquals(0, logouts)
    }

    @Test
    fun `TC3 a session already gone elsewhere disappears without an error`() {
        val server = FakeSessionsServer(thisDevice, laptop, desktop)
        show(server)
        server.sessions = listOf(thisDevice, desktop)

        signOutButton("sid-laptop").performClick()
        confirm()

        assertEquals(listOf("list", "revoke sid-laptop", "list"), server.calls)
        assertRow("sid-laptop", shown = false)
        assertRow("sid-desktop", shown = true)
        assertNotShown(SERVER_ERROR)
        assertShown("Session revoked")
    }

    @Test
    fun `a revoke whose reload fails removes the row and shows the error`() {
        val server = FakeSessionsServer(thisDevice, laptop)
        show(server)
        server.listError = FakeSessionsServer.noConnection()

        signOutButton("sid-laptop").performClick()
        confirm()

        assertEquals(listOf("list", "revoke sid-laptop", "list"), server.calls)
        assertRow("sid-laptop", shown = false)
        assertShown("Couldn't reach the server")
        assertShown("Session revoked")
    }

    @Test
    fun `TC4 cancelling revokes nothing and keeps the row, for any of the three actions`() {
        val server = FakeSessionsServer(thisDevice, laptop)
        show(server)

        listOf(signOutButton("sid-laptop"), signOutButton("sid-this"), signOutOthers).forEach {
            it.performClick()
            assertDialog(open = true)
            cancel()
            assertDialog(open = false)
        }

        assertEquals(listOf("list"), server.calls)
        assertRow("sid-laptop", shown = true)
        assertRow("sid-this", shown = true)
        assertEquals(0, logouts)
    }

    @Test
    fun `only the dialog for the current session says it signs this device out`() {
        show(FakeSessionsServer(thisDevice, laptop))
        val aboutThisDevice = inDialog and hasText(THIS_DEVICE, substring = true, ignoreCase = true)

        signOutButton("sid-laptop").performClick()
        composeTestRule.onAllNodes(aboutThisDevice).assertCountEquals(0)
        cancel()

        signOutButton("sid-this").performClick()
        composeTestRule.onNode(aboutThisDevice).assertIsDisplayed()
    }

    @Test
    fun `neither dialog about another device promises that it must sign in again`() {
        show(FakeSessionsServer(thisDevice, laptop))
        val biometric = inDialog and hasText("biometric", substring = true)

        signOutButton("sid-laptop").performClick()
        composeTestRule.onNode(biometric).assertIsDisplayed()
        cancel()

        signOutOthers.performClick()
        composeTestRule.onNode(biometric).assertIsDisplayed()
    }

    @Test
    fun `signing out this device shows progress until it is done`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSessionsServer(thisDevice, laptop).apply { logoutGate = gate }
        show(server)
        val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        composeTestRule.onAllNodes(progress).assertCountEquals(0)

        signOutButton("sid-this").performClick()
        confirm()

        composeTestRule.onAllNodes(progress).assertCountEquals(1)
        gate.complete(Unit)
        composeTestRule.waitForIdle()
    }

    @Test
    fun `TC6 signing out this device hands over to the login screen once`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSessionsServer(thisDevice, laptop).apply { logoutGate = gate }
        show(server)

        signOutButton("sid-this").performClick()
        confirm()
        assertEquals("before the session is cleared", 0, logouts)

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        assertEquals(1, logouts)
        assertEquals(listOf("list", "logout"), server.calls)
    }

    @Test
    fun `TC7 a failed revoke shows the error and keeps the row`() {
        val server = FakeSessionsServer(thisDevice, laptop)
            .apply { revokeError = FakeSessionsServer.serverError() }
        show(server)

        signOutButton("sid-laptop").performClick()
        confirm()

        assertEquals(1, server.count("revoke sid-laptop"))
        assertShown(SERVER_ERROR)
        assertNotShown(FakeSessionsServer.RAW_SERVER_TEXT)
        assertRow("sid-laptop", shown = true)
        assertEquals(0, logouts)
    }

    @Test
    fun `the button of a session being revoked is disabled until the answer`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSessionsServer(thisDevice, laptop).apply {
            revokeGate = gate
            revokeError = FakeSessionsServer.serverError()
        }
        show(server)
        signOutButton("sid-laptop").assertIsEnabled().performClick()
        confirm()

        signOutButton("sid-laptop").assertIsNotEnabled()

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        signOutButton("sid-laptop").assertIsEnabled()
    }

    // --- Signing out the others ------------------------------------------------------------------

    private fun signOutTheOthers(server: FakeSessionsServer) {
        show(server)
        signOutOthers.performClick()
        assertDialog(open = true)
        assertEquals("nothing before the confirmation", listOf("list"), server.calls)
        confirm()
    }

    @Test
    fun `TC5 signing out the others leaves only this device and says how many`() {
        val server = FakeSessionsServer(thisDevice, laptop, desktop)
        signOutTheOthers(server)

        assertEquals(1, server.count("revokeOthers"))
        assertRow("sid-this", shown = true)
        assertRow("sid-laptop", shown = false)
        assertRow("sid-desktop", shown = false)
        assertShown("2 other sessions revoked")
        assertNotShown(OTHERS)
        assertEquals(0, logouts)
    }

    @Test
    fun `one other session is singular`() {
        signOutTheOthers(FakeSessionsServer(thisDevice, laptop))

        assertShown("1 other session revoked")
    }

    @Test
    fun `no other session left is reported as 0`() {
        // The other device signed itself out after the list was loaded.
        signOutTheOthers(FakeSessionsServer(thisDevice, laptop).apply { revokedCount = 0 })

        assertShown("0 other sessions revoked")
    }

    @Test
    fun `failing to sign out the others shows the error and no count`() {
        val server = FakeSessionsServer(thisDevice, laptop)
            .apply { revokeOthersError = FakeSessionsServer.serverError() }
        signOutTheOthers(server)

        assertShown(SERVER_ERROR)
        assertNotShown("other session")
        assertRow("sid-laptop", shown = true)
        assertEquals(0, logouts)
    }

    @Test
    fun `sign out the others is disabled while it runs`() {
        val gate = CompletableDeferred<Unit>()
        signOutTheOthers(FakeSessionsServer(thisDevice, laptop).apply { revokeOthersGate = gate })

        signOutOthers.assertIsNotEnabled()

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        assertRow("sid-laptop", shown = false)
    }

    // --- The row on the Account screen -----------------------------------------------------------

    private fun showAccount(
        version: AppVersion? = AppVersion(1, 10, 0),
        capabilities: ServerCapabilitiesInfo = ServerCapabilitiesInfo.Unknown,
        session: SessionState = SessionState(),
        onSessions: () -> Unit = {}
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
                    AccountSettingsScreen(
                        onBack = {},
                        onSessions = onSessions,
                        viewModel = settings,
                        davPasswordViewModel = davPassword,
                        selfContactViewModel = selfContact
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun top(text: String) =
        composeTestRule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun `the Account screen has the row under Security and it opens the sessions`() {
        var opened = 0
        showAccount(onSessions = { opened++ })

        composeTestRule.onNodeWithText(TITLE).assertIsDisplayed()
        assertTrue("not in the Security section", top(TITLE) > top("Security"))
        composeTestRule.onNodeWithText(TITLE).performClick()

        assertEquals(1, opened)
        assertEquals("settings/sessions", SettingsRoutes.SESSIONS)
    }

    @Test
    fun `the oldest supported server gets the row`() {
        showAccount(version = AppVersion(1, 0, 0))

        assertShown(TITLE)
    }

    @Test
    fun `TC9 the on-device server does not get the row, whatever its version`() {
        showAccount(
            capabilities = ServerCapabilitiesInfo(
                deployment = ServerCapabilitiesInfo.DEPLOYMENT_EMBEDDED
            )
        )

        assertShown("Change Password")
        assertNotShown(TITLE)
    }

    @Test
    fun `an API-token sign-in does not get the row`() {
        showAccount(session = SessionState(isApiToken = true))

        assertShown("Change Password")
        assertNotShown(TITLE)
    }

    private companion object {
        const val TITLE = "Active Sessions"
        const val THIS_DEVICE = "This device"
        const val SIGN_OUT = "Sign out"
        const val OTHERS = "Log out all other devices"
        const val EMPTY = "No active sessions"
        const val RETRY = "Retry"
        const val CANCEL = "Cancel"
        const val SERVER_ERROR = "Server error (500)"
    }
}
