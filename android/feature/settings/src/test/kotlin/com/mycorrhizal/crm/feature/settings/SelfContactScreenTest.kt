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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.feature.settings.FakeSelfContactServer.Companion.ALICE_NAME
import com.mycorrhizal.crm.feature.settings.FakeSelfContactServer.Companion.alice
import com.mycorrhizal.crm.feature.settings.FakeSelfContactServer.Companion.bob
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.LocalServerCapabilities
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3897: the "Your contact" row on the real Account screen, over its real view model and a
 * fake server. TC numbers are the ticket's. The window is tall, so no scrolling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SelfContactScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val settings = mockk<SettingsViewModel> {
        every { refreshHasPassword() } returns Unit
        every { uiState } returns MutableStateFlow(SettingsUiState())
        every { events } returns MutableStateFlow(null)
    }

    /** The contact ids the screen asked to open. */
    private val opened = mutableListOf<Int>()

    private fun show(
        server: FakeSelfContactServer,
        version: AppVersion? = AppVersion(1, 10, 0),
        capabilities: ServerCapabilitiesInfo = ServerCapabilitiesInfo.Unknown
    ) {
        val viewModel = server.viewModel()
        val davPassword = FakeDavPasswordServer().viewModel()
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalServerVersion provides version,
                LocalServerCapabilities provides capabilities
            ) {
                MycorrhizalTheme {
                    AccountSettingsScreen(
                        onBack = {},
                        onOpenContact = { opened += it },
                        viewModel = settings,
                        davPasswordViewModel = davPassword,
                        selfContactViewModel = viewModel
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    /** The row when it opens the contact; a screen reader reads its title and value together. */
    private fun link(name: String) =
        composeTestRule.onNode(hasClickAction() and hasText(TITLE) and hasText(name))

    private val clear get() = composeTestRule.onNode(hasClickAction() and hasText(CLEAR))

    private fun assertShown(text: String) =
        composeTestRule.onNodeWithText(text, substring = true).assertIsDisplayed()

    private fun assertNotShown(text: String) =
        composeTestRule.onAllNodes(hasText(text, substring = true)).assertCountEquals(0)

    private fun assertNoClear() = composeTestRule.onAllNodes(hasText(CLEAR)).assertCountEquals(0)

    /** Neither the row nor anything on it opens a contact. */
    private fun assertNotTappable(value: String) {
        listOf(TITLE, value).forEach {
            composeTestRule.onAllNodes(hasClickAction() and hasText(it)).assertCountEquals(0)
            composeTestRule.onNodeWithText(it).performClick()
        }
        assertEquals("opened a contact", emptyList<Int>(), opened)
    }

    private fun assertNothingSet() {
        assertShown(TITLE)
        assertShown(NOT_SET)
        assertShown(HINT)
        assertNoClear()
    }

    // --- What the row shows ----------------------------------------------------------------------

    @Test
    fun `TC1 the row shows the contact's display name and can be cleared`() {
        show(FakeSelfContactServer("uid-alice", alice))

        link(ALICE_NAME).assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        clear.assertIsDisplayed().assertIsEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertNotShown(NOT_SET)
        assertNotShown(HINT)
        assertNotShown(CLEARED)
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `TC2 tapping the row opens the contact`() {
        val server = FakeSelfContactServer("uid-alice", alice)
        show(server)

        link(ALICE_NAME).performClick()

        assertEquals(listOf(41), opened)
        assertEquals("opening must not clear", emptyList<String?>(), server.updates)
    }

    @Test
    fun `TC3 nothing set shows Not set and the hint, without a Clear button`() {
        show(FakeSelfContactServer(null, alice))

        assertNothingSet()
        assertNotTappable(NOT_SET)
        composeTestRule.assertAccessibleSemantics()
    }

    private fun assertUnknownContact(server: FakeSelfContactServer) {
        show(server)

        assertShown(NOT_SET)
        assertNotShown(HINT)
        clear.assertIsDisplayed().assertIsEnabled()
        assertNotTappable(NOT_SET)

        clear.performClick()

        assertEquals(listOf<String?>(null), server.updates)
        assertNothingSet()
    }

    @Test
    fun `TC6 a contact in the trash reads Not set but can be cleared`() =
        assertUnknownContact(FakeSelfContactServer("uid-alice", bob))

    @Test
    fun `TC6 a failed lookup reads Not set but can be cleared`() = assertUnknownContact(
        FakeSelfContactServer("uid-alice", alice)
            .apply { lookupError = FakeSelfContactServer.serverError() }
    )

    @Test
    fun `while the contact is looked up the row shows neither Not set nor the hint`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSelfContactServer("uid-alice", alice)
            .apply { lookupGates["uid-alice"] = gate }
        show(server)

        assertShown(TITLE)
        assertNotShown(NOT_SET)
        assertNotShown(HINT)

        composeTestRule.runOnIdle { gate.complete(Unit) }
        composeTestRule.waitForIdle()

        link(ALICE_NAME).assertIsDisplayed()
    }

    @Test
    fun `a contact without a name still opens and clears`() {
        // Only an email address: the app has no name to show, but it did find the contact.
        val nameless = ContactSummary(
            id = 63,
            uid = "uid-nameless",
            firstname = " ",
            lastname = "",
            fn = "",
            primaryEmail = "me@example.com"
        )
        show(FakeSelfContactServer("uid-nameless", nameless))

        clear.assertIsDisplayed().assertIsEnabled()
        assertNotShown(HINT)
        composeTestRule.onNode(hasClickAction() and hasText(TITLE)).performClick()
        assertEquals(listOf(63), opened)
    }

    // --- Where the row is ------------------------------------------------------------------------

    private fun top(text: String) =
        composeTestRule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    private fun assertFirstInSession() {
        val title = top(TITLE)
        assertTrue("not below the Session heading", title > top("Session"))
        assertTrue("not above the Server row", title < top("Server"))
    }

    @Test
    fun `the row is the first one under Session when a contact is set`() {
        show(FakeSelfContactServer("uid-alice", alice))
        assertFirstInSession()
    }

    @Test
    fun `the row is the first one under Session when nothing is set`() {
        show(FakeSelfContactServer(null))
        assertFirstInSession()
    }

    @Test
    fun `the on-device server gets the row, with Clear`() {
        val server = FakeSelfContactServer("uid-alice", alice)
        show(
            server,
            version = null,
            capabilities = ServerCapabilitiesInfo(
                deployment = ServerCapabilitiesInfo.DEPLOYMENT_EMBEDDED
            )
        )

        link(ALICE_NAME).assertIsDisplayed()
        clear.performClick()

        assertEquals(listOf<String?>(null), server.updates)
        assertNothingSet()
    }

    @Test
    fun `the oldest supported server gets the row, without Clear`() {
        show(FakeSelfContactServer("uid-alice", alice), version = AppVersion(1, 0, 0))
        link(ALICE_NAME).assertIsDisplayed()
        assertNoClear()
    }

    @Test
    fun `a server without the fix for a lasting clear offers none and is not re-read`() {
        val server = FakeSelfContactServer("uid-alice", alice)
        show(server, version = AppVersion(1, 9, 2))

        link(ALICE_NAME).assertIsDisplayed()
        assertNoClear()
        assertEquals("a read can create a contact there", 0, server.profileReads)
    }

    @Test
    fun `the first server release with the fix offers Clear`() {
        show(FakeSelfContactServer("uid-alice", alice), version = AppVersion(1, 10, 0))
        clear.assertIsDisplayed()
    }

    @Test
    fun `before the profile is read the row shows neither Not set nor the hint`() {
        val server = FakeSelfContactServer("uid-alice", alice, profileRead = false)
            .apply { profileError = FakeSelfContactServer.noConnection() }
        show(server)

        assertShown(TITLE)
        assertNotShown(NOT_SET)
        assertNotShown(HINT)
        assertNoClear()
    }

    // --- Clear -----------------------------------------------------------------------------------

    @Test
    fun `TC4 Clear shows Not set and says so, and does not open the contact`() {
        val server = FakeSelfContactServer("uid-alice", alice)
        show(server)

        clear.performClick()

        assertEquals(listOf<String?>(null), server.updates)
        assertNothingSet()
        assertNotShown(ALICE_NAME)
        assertShown(CLEARED)
        assertNotTappable(NOT_SET)
    }

    @Test
    fun `Clear is disabled while it is in flight`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSelfContactServer("uid-alice", alice).apply { updateGate = gate }
        show(server)

        clear.performClick()
        clear.assertIsNotEnabled().performClick()

        assertEquals(listOf<String?>(null), server.updates)
        assertEquals("a tap on the disabled button", emptyList<Int>(), opened)
        assertNotShown(CLEARED)

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        assertNothingSet()
    }

    /** A failed Clear shows the app's usual localized error, not web's saveError or raw text. */
    private fun assertClearFailed(usualText: String) {
        link(ALICE_NAME).assertIsDisplayed()
        clear.assertIsEnabled()
        assertShown(usualText)
        assertNotShown(FakeSelfContactServer.RAW_SERVER_TEXT)
        assertNotShown(CLEARED)
    }

    @Test
    fun `TC5 a failed Clear keeps the contact and shows an error`() {
        val server = FakeSelfContactServer("uid-alice", alice)
            .apply { updateError = FakeSelfContactServer.serverError() }
        show(server)

        clear.performClick()

        assertEquals(listOf<String?>(null), server.updates)
        assertClearFailed("Server error (500)")
        link(ALICE_NAME).performClick()
        assertEquals(listOf(41), opened)
    }

    @Test
    fun `Clear without a connection keeps the contact and shows an error`() {
        show(
            FakeSelfContactServer("uid-alice", alice)
                .apply { updateError = FakeSelfContactServer.noConnection() }
        )

        clear.performClick()

        assertClearFailed("Couldn't reach the server")
    }

    // --- Coming back to the screen ---------------------------------------------------------------

    /**
     * The Account screen stays on the back stack while a contact is open, so its view model
     * outlives the visit. [meanwhile] runs while the screen is away.
     */
    private fun leaveAndReturn(
        server: FakeSelfContactServer,
        before: () -> Unit,
        meanwhile: () -> Unit
    ) {
        val viewModel = server.viewModel()
        val davPassword = FakeDavPasswordServer().viewModel()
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
                            onOpenContact = { opened += it },
                            viewModel = settings,
                            davPasswordViewModel = davPassword,
                            selfContactViewModel = viewModel
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        before()

        composeTestRule.runOnIdle {
            account.lifecycle.currentState = Lifecycle.State.CREATED
            onAccount = false
        }
        composeTestRule.runOnIdle {
            meanwhile()
            onAccount = true
            account.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `TC7 marking a contact and coming back shows it`() {
        val server = FakeSelfContactServer(null, bob)
        leaveAndReturn(server, before = { assertNothingSet() }, meanwhile = {
            server.mark("uid-bob")
        })

        link("Bob Jones").assertIsDisplayed().performClick()
        assertEquals(listOf(52), opened)
    }

    @Test
    fun `coming back shows a contact marked on the web`() {
        val server = FakeSelfContactServer("uid-alice", alice, bob)
        leaveAndReturn(server, before = { link(ALICE_NAME).assertIsDisplayed() }, meanwhile = {
            server.serverUid = "uid-bob"
        })

        link("Bob Jones").assertIsDisplayed()
    }

    @Test
    fun `coming back after a failed lookup tries it again`() {
        val server = FakeSelfContactServer("uid-alice", alice)
            .apply { lookupError = FakeSelfContactServer.noConnection() }
        leaveAndReturn(server, before = { assertShown(NOT_SET) }, meanwhile = {
            server.lookupError = null
        })

        link(ALICE_NAME).assertIsDisplayed()
        assertNotShown(NOT_SET)
    }

    @Test
    fun `coming back after renaming the contact shows the new name`() {
        val server = FakeSelfContactServer("uid-alice", alice)
        leaveAndReturn(server, before = { link(ALICE_NAME).performClick() }, meanwhile = {
            server.contacts = listOf(alice.copy(nickname = null, lastname = "Miller"))
        })

        link("Alice Miller").assertIsDisplayed()
        assertNotShown(ALICE_NAME)
    }

    // --- Languages -------------------------------------------------------------------------------

    /**
     * The button reads what web's does in [locale]. The ticket names no string for it, so this
     * compares the screen instead of a resource. The other texts are SelfContactStringsTest's.
     */
    private fun assertClearReadsAsOnWeb(locale: String) {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val block = Regex(""""selfContact":\s*\{([\s\S]*?)\n\s*\}""").findAll(json).single()
        val webClear = Regex(""""clear":\s*"([^"]*)"""").find(block.groupValues[1])!!.groupValues[1]
        show(FakeSelfContactServer("uid-alice", alice))

        composeTestRule.onNode(hasClickAction() and hasText(webClear)).assertIsDisplayed()
    }

    @Test
    fun `Clear in English`() = assertClearReadsAsOnWeb("en")

    @Test
    @Config(qualifiers = "+de")
    fun `Clear in German`() = assertClearReadsAsOnWeb("de")

    @Test
    @Config(qualifiers = "+es")
    fun `Clear in Spanish`() = assertClearReadsAsOnWeb("es")

    @Test
    @Config(qualifiers = "+fr")
    fun `Clear in French`() = assertClearReadsAsOnWeb("fr")

    @Test
    @Config(qualifiers = "+it")
    fun `Clear in Italian`() = assertClearReadsAsOnWeb("it")

    @Test
    @Config(qualifiers = "+nl")
    fun `Clear in Dutch`() = assertClearReadsAsOnWeb("nl")

    private companion object {
        const val TITLE = "Your contact"
        const val NOT_SET = "Not set"
        const val HINT = "Open a contact and choose This is me."
        const val CLEAR = "Clear"
        const val CLEARED = "Self contact cleared."
    }
}
