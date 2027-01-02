package com.mycorrhizal.crm.feature.settings

import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasContentDescriptionExactly
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.exclude
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.family
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.friends
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.include
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.manyCircles
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.noConnection
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.serverError
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.warning
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.work
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.CardDavSyncScopeInput
import com.mycorrhizal.crm.model.network.CardDavSyncScopeWarning
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.LocalServerCapabilities
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Issue #3900: the CardDAV sync scope screen over its real view model and a fake server, and its
 * row in Settings > Integrations. TC numbers are the ticket's. The mode selector may be a drop-down
 * or a list of options; a circle is a toggleable row; the default circle is a drop-down. The pause
 * before a preview runs on the test's clock. The window is tall, so only the long list scrolls.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h2000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardDavSyncScopeScreenTest {

    @get:Rule(order = 0)
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    @get:Rule(order = 1)
    val composeTestRule = createComposeRule()

    private var backs = 0

    private fun show(server: FakeCardDavScopeServer) {
        val viewModel = server.viewModel()
        composeTestRule.setContent {
            MycorrhizalTheme {
                CardDavSyncScopeScreen(onBack = { backs++ }, viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()
    }

    /** Lets the pause before a preview pass, however long it is. */
    private fun waitForPreview() {
        composeTestRule.runOnUiThread {
            mainDispatcherRule.testDispatcher.scheduler.advanceTimeBy(5_000)
        }
        composeTestRule.waitForIdle()
    }

    private val isDropDown =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)

    private val isDefault = isDropDown and hasContentDescription(DEFAULT_LABEL, substring = true)

    private fun pickMode(label: String) {
        val closed = composeTestRule.onAllNodes(isDropDown and !isDefault)
        if (closed.fetchSemanticsNodes().isNotEmpty()) closed[0].performClick()
        composeTestRule.onNode(hasText(label) and hasClickAction() and !isDropDown).performClick()
        composeTestRule.waitForIdle()
    }

    /** Of the three modes, only [label] is the chosen one; null means none is. */
    private fun assertMode(label: String?) = listOf(ALL, INCLUDE, EXCLUDE).forEach {
        val chosen = (isSelected() and hasText(it)) or
            (isDropDown and hasContentDescriptionExactly("$MODE_LABEL, $it"))
        composeTestRule.onAllNodes(chosen).assertCountEquals(if (it == label) 1 else 0)
    }

    private fun assertDefault(value: String) = composeTestRule
        .onNode(isDefault and hasContentDescriptionExactly("$DEFAULT_LABEL, $value"))
        .assertIsDisplayed()

    private fun defaultOption(name: String) = composeTestRule.onAllNodes(
        hasText(name) and hasClickAction() and !isToggleable() and !isDropDown
    )

    private fun pickDefault(name: String) {
        composeTestRule.onNode(isDefault).performClick()
        defaultOption(name).assertCountEquals(1)[0].performClick()
        composeTestRule.waitForIdle()
    }

    private fun circle(name: String): SemanticsNodeInteraction =
        composeTestRule.onNode(isToggleable() and hasText(name))

    /** The button may read "Saving…" while it is saving. */
    private val isSave = (hasText(SAVE) or hasText("Saving…")) and hasClickAction()

    private val save get() = composeTestRule.onNode(isSave)

    private fun assertShown(text: String) =
        composeTestRule.onNodeWithText(text, substring = true).assertIsDisplayed()

    private fun assertNotShown(text: String) =
        composeTestRule.onAllNodes(hasText(text, substring = true)).assertCountEquals(0)

    private val inDialog = hasAnyAncestor(isDialog())

    private fun assertNoDialog() = composeTestRule.onAllNodes(isDialog()).assertCountEquals(0)

    private fun assertAsks(server: FakeCardDavScopeServer, question: String) {
        composeTestRule.onNode(hasText(question, substring = true) and inDialog)
            .assertIsDisplayed()
        assertEquals("sent before the answer", emptyList<Any>(), server.saves)
    }

    private fun cancel() =
        composeTestRule.onNode(hasText("Cancel") and hasClickAction() and inDialog).performClick()

    /** The dialog's other button; neither the ticket nor web names it. */
    private fun confirm() {
        composeTestRule.onNode(hasClickAction() and hasText("Cancel").not() and inDialog)
            .performClick()
        composeTestRule.waitForIdle()
    }

    private fun assertNoCircles() {
        composeTestRule.onAllNodes(isToggleable()).assertCountEquals(0)
        composeTestRule.onAllNodes(isDefault).assertCountEquals(0)
        listOf(INCLUDED, EXCLUDED, DEFAULT_LABEL, "Family", "Friends", "Work")
            .forEach { assertNotShown(it) }
    }

    /** Neither a mode, a circle, the default nor Save can be used. */
    private fun assertNothingToEdit() {
        val control = isDropDown or isToggleable() or isSave or
            ((hasText(ALL) or hasText(INCLUDE) or hasText(EXCLUDE)) and hasClickAction())
        composeTestRule.onAllNodes(control and isEnabled()).assertCountEquals(0)
    }

    // --- The screen ------------------------------------------------------------------------------

    @Test
    fun `all contacts shows the counts and the warning about narrowing, but no circles`() {
        show(FakeCardDavScopeServer())

        assertMode(ALL)
        assertNoCircles()
        assertShown(TITLE)
        assertShown("Choose which contacts the single CardDAV address book serves")
        assertShown("Narrowing the scope deletes the removed contacts on the next device sync")
        assertShown("80 of 80 contacts will sync.")
        save.assertIsDisplayed().assertIsNotEnabled()
        assertNoDialog()
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `the circles and the default appear for the other two modes and go away again`() {
        show(FakeCardDavScopeServer())

        listOf(INCLUDE to INCLUDED, EXCLUDE to EXCLUDED).forEach { (mode, listLabel) ->
            pickMode(mode)
            assertMode(mode)
            listOf("Family", "Friends", "Work").forEach {
                circle(it).assertIsDisplayed().assertIsEnabled().assertIsOff()
            }
            assertShown(listLabel)
            composeTestRule.onNode(isDefault).assertIsDisplayed()
            composeTestRule.assertAccessibleSemantics()

            pickMode(ALL)
            assertMode(ALL)
            assertNoCircles()
        }
    }

    @Test
    fun `a saved scope opens with its mode, circles, default and counts`() {
        show(FakeCardDavScopeServer(exclude(family, default = work)))

        assertMode(EXCLUDE)
        assertShown(EXCLUDED)
        assertNotShown(INCLUDED)
        circle("Family").assertIsOn()
        circle("Friends").assertIsOff()
        circle("Work").assertIsOff()
        assertDefault("Work")
        assertShown("68 of 80 contacts will sync.")
        save.assertIsNotEnabled()
    }

    @Test
    fun `TC2 an include scope is saved and is still there after reopening`() {
        val server = FakeCardDavScopeServer()
        var viewModel by mutableStateOf(server.viewModel())
        composeTestRule.setContent {
            MycorrhizalTheme {
                key(viewModel) { CardDavSyncScopeScreen(onBack = {}, viewModel = viewModel) }
            }
        }

        pickMode(INCLUDE)
        circle("Work").performClick()
        assertDefault("Work")
        circle("Family").performClick()
        pickDefault("Family")
        save.assertIsEnabled().performClick()
        confirm()

        assertEquals(1, server.saves.size)
        assertEquals(include(family, work, default = family), server.scope)
        assertShown(SUCCESS)
        save.assertIsNotEnabled()

        composeTestRule.runOnIdle { viewModel = server.viewModel() }
        composeTestRule.waitForIdle()

        assertMode(INCLUDE)
        circle("Family").assertIsOn()
        circle("Friends").assertIsOff()
        circle("Work").assertIsOn()
        assertDefault("Family")
        assertShown("17 of 80 contacts will sync.")
        assertNotShown(SUCCESS)
    }

    @Test
    fun `TC3 the preview line follows the selection after a pause`() {
        val server = FakeCardDavScopeServer()
        show(server)

        pickMode(INCLUDE)
        circle("Family").performClick()
        assertNotShown("12 of 80")
        waitForPreview()

        assertShown("12 of 80 contacts will sync.")
        assertEquals(listOf(include(family, default = family)), server.previews)
        assertEquals(emptyList<Any>(), server.saves)
    }

    @Test
    fun `TC4 include with a circle but no default keeps Save disabled until one is chosen`() {
        val server = FakeCardDavScopeServer(exclude(work, default = family))
        show(server)

        // Family is not among the included circles, so it cannot stay the default.
        pickMode(INCLUDE)
        circle("Work").assertIsOn()
        save.assertIsNotEnabled().performClick()
        assertNoDialog()
        assertEquals(emptyList<Any>(), server.saves)

        pickDefault("Work")
        assertDefault("Work")
        save.assertIsEnabled()
    }

    @Test
    fun `TC4 a saved include scope whose default was deleted says so and can be repaired`() {
        val server = FakeCardDavScopeServer(include(family, default = null))
        show(server)

        assertShown("No default circle is set, so contacts created on a phone cannot be saved.")
        save.assertIsNotEnabled()

        pickDefault("Family")
        save.assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertNoDialog()
        assertEquals(include(family, default = family), server.scope)
        assertNotShown("No default circle is set")
    }

    @Test
    fun `include offers only the included circles as the default`() {
        show(FakeCardDavScopeServer(include(family, work, default = family)))

        composeTestRule.onNode(isDefault).performClick()

        defaultOption("Family").assertCountEquals(1)
        defaultOption("Work").assertCountEquals(1)
        defaultOption("Friends").assertCountEquals(0)
        defaultOption(NO_DEFAULT).assertCountEquals(0)
    }

    @Test
    fun `exclude offers only the other circles as the default, and none`() {
        val server = FakeCardDavScopeServer(exclude(family, default = work))
        show(server)

        composeTestRule.onNode(isDefault).performClick()
        defaultOption("Family").assertCountEquals(0)
        defaultOption("Friends").assertCountEquals(1)
        defaultOption("Work").assertCountEquals(1)
        defaultOption(NO_DEFAULT).assertCountEquals(1)[0].performClick()

        assertDefault(NO_DEFAULT)
        save.performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(exclude(family, default = null)), server.saves)
    }

    @Test
    fun `without any circles only all contacts can be saved, and a circle mode says no circles yet`() {
        val server = FakeCardDavScopeServer(circles = emptyList())
        show(server)

        assertMode(ALL)
        assertNoCircles()

        listOf(INCLUDE, EXCLUDE).forEach { mode ->
            pickMode(mode)
            assertMode(mode)
            assertShown(NO_CIRCLES)
            composeTestRule.onAllNodes(isToggleable()).assertCountEquals(0)
            save.assertIsNotEnabled().performClick()
        }
        assertEquals(emptyList<Any>(), server.saves)
        pickMode(ALL)
        assertMode(ALL)
        assertNoCircles()
    }

    @Test
    fun `an unknown mode shows none selected and all contacts can still be chosen and saved`() {
        val server = FakeCardDavScopeServer(CardDavSyncScopeInput("favorites", emptyList(), null))
        show(server)

        assertMode(null)
        save.assertIsNotEnabled()

        pickMode(ALL)
        assertMode(ALL)
        save.assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertEquals(FakeCardDavScopeServer.ALL, server.scope)
    }

    @Test
    fun `a failed live preview hides the stale count and shows no error`() {
        val server = FakeCardDavScopeServer()
        show(server)
        assertShown("80 of 80 contacts will sync.")

        server.previewError = noConnection()
        pickMode(INCLUDE)
        circle("Family").performClick()
        assertNotShown("80 of 80")
        assertNotShown("contacts will sync.")
        waitForPreview()

        assertNotShown("12 of 80")
        assertNotShown("80 of 80")
        assertNotShown("contacts will sync.")
        assertNotShown(NO_CONNECTION)

        server.previewError = null
        circle("Work").performClick()
        waitForPreview()
        assertShown("17 of 80 contacts will sync.")
    }

    @Test
    fun `the mode, circles, default and Save are disabled while a save is in flight`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeCardDavScopeServer(include(family, default = family))
            .apply { saveGate = gate }
        show(server)
        circle("Work").performClick()

        save.performClick()
        composeTestRule.waitForIdle()
        assertNothingToEdit()

        composeTestRule.runOnUiThread { gate.complete(Unit) }
        composeTestRule.waitForIdle()

        assertEquals(1, server.saves.size)
        circle("Family").assertIsEnabled()
        circle("Work").assertIsOn().assertIsEnabled()
        save.assertIsNotEnabled()
    }

    @Test
    fun `TC7 Save is disabled and sends nothing while no circle is ticked`() {
        val server = FakeCardDavScopeServer()
        show(server)

        listOf(INCLUDE, EXCLUDE).forEach { mode ->
            pickMode(mode)
            save.assertIsNotEnabled().performClick()
        }
        circle("Work").performClick()
        save.assertIsEnabled()
        circle("Work").performClick()
        save.assertIsNotEnabled().performClick()

        assertNoDialog()
        assertEquals(emptyList<CardDavSyncScopeInput>(), server.saves)
    }

    @Test
    fun `the last of 150 circles and Save can both be reached`() {
        val first = manyCircles(1).single()
        val server = FakeCardDavScopeServer(include(first, default = first), manyCircles(150))
        show(server)

        reach(isToggleable() and hasText("Circle 150")).performClick().assertIsOn()
        reach(isSave).assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("id-1", "id-150"), server.scope.circleIds)
    }

    /** Scrolls to a node of a lazy list, which has no node for a row that is far away, or a column. */
    private fun reach(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val lazyLists = composeTestRule.onAllNodes(hasScrollToNodeAction())
        val there = composeTestRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        if (!there) lazyLists[0].performScrollToNode(matcher)
        return composeTestRule.onNode(matcher).apply {
            // Fails only where the node is outside any scrolling container, so already in view.
            runCatching { performScrollTo() }
        }
    }

    @Test
    fun `Back leaves the screen`() {
        show(FakeCardDavScopeServer())

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, backs)
    }

    // --- The confirmation ------------------------------------------------------------------------

    /** Opens the dialog for a scope of 12 instead of 80 contacts. */
    private fun narrowToFamily(): FakeCardDavScopeServer {
        val server = FakeCardDavScopeServer()
        show(server)
        pickMode(INCLUDE)
        circle("Family").performClick()
        save.performClick()
        composeTestRule.waitForIdle()
        assertAsks(server, REMOVES_68)
        return server
    }

    @Test
    fun `TC8 the dialog says how many contacts will be removed, with Continue and Cancel, and confirming saves`() {
        val server = narrowToFamily()
        composeTestRule.onNode(hasText("Continue") and inDialog).assertIsDisplayed()
        cancel()
        assertNoDialog()
        assertEquals("Cancel sent something", emptyList<Any>(), server.saves)
        save.performClick()
        composeTestRule.waitForIdle()
        assertAsks(server, REMOVES_68)
        composeTestRule.assertAccessibleSemantics()

        confirm()

        assertNoDialog()
        assertEquals(listOf(include(family, default = family)), server.saves)
        assertShown(SUCCESS)
        assertShown("12 of 80 contacts will sync.")
    }

    private fun assertDismissed(server: FakeCardDavScopeServer) {
        waitForPreview()
        assertNoDialog()
        assertEquals("sent although the user did not agree", emptyList<Any>(), server.saves)
        assertEquals("the screen was left", 0, backs)
        assertNotShown(SUCCESS)
        assertMode(INCLUDE)
        circle("Family").assertIsOn()
        save.assertIsEnabled()
    }

    @Test
    fun `TC8 cancelling the dialog sends nothing and keeps the selection`() {
        val server = narrowToFamily()

        cancel()

        assertDismissed(server)
        save.performClick()
        composeTestRule.waitForIdle()
        assertAsks(server, REMOVES_68)
    }

    @Test
    fun `TC8 Back in the dialog is a cancel`() {
        val server = narrowToFamily()

        composeTestRule.runOnUiThread {
            (ShadowDialog.getLatestDialog() as ComponentDialog)
                .onBackPressedDispatcher.onBackPressed()
        }

        assertDismissed(server)
    }

    @Test
    fun `a single contact is asked about in the singular`() {
        val server = FakeCardDavScopeServer()
        show(server)
        pickMode(EXCLUDE)
        circle("Friends").performClick()

        save.performClick()
        composeTestRule.waitForIdle()

        assertAsks(
            server,
            "Saving will remove 1 contact from your devices on the next sync. " +
                "Mycorrhizal keeps the record. Continue?"
        )
    }

    @Test
    fun `TC9 more contacts are saved without a dialog`() {
        val server = FakeCardDavScopeServer(include(friends, default = friends))
        show(server)
        pickMode(ALL)

        save.performClick()
        composeTestRule.waitForIdle()

        assertNoDialog()
        assertEquals(FakeCardDavScopeServer.ALL, server.scope)
        assertShown(SUCCESS)
        assertShown("80 of 80 contacts will sync.")
    }

    @Test
    fun `offline on Save there is an error, not a dialog, and nothing is sent`() {
        val server = FakeCardDavScopeServer().apply { previewError = noConnection() }
        show(server)
        pickMode(INCLUDE)
        circle("Family").performClick()

        save.performClick()
        composeTestRule.waitForIdle()

        assertShown(NO_CONNECTION)
        assertNoDialog()
        assertEquals(emptyList<Any>(), server.saves)
        circle("Family").assertIsOn()
        save.assertIsEnabled()
    }

    // --- Warnings --------------------------------------------------------------------------------

    @Test
    fun `TC10 warnings are shown in this app's words, not the server's`() {
        val server = FakeCardDavScopeServer().apply {
            scopeWarnings = listOf("scope_empty", "default_circle_missing", "exclusion_empty")
                .map { warning(it) } + CardDavSyncScopeWarning("from_the_future", "Newer text")
        }
        show(server)

        assertShown("No circles are selected, so no contacts will sync to CardDAV clients.")
        assertShown("No default circle is set, so contacts created on a phone cannot be saved.")
        assertShown("No circles are excluded, so every contact will sync to CardDAV clients.")
        listOf(FakeCardDavScopeServer.RAW_SERVER_TEXT, "Newer text", "from_the_future")
            .forEach { assertNotShown(it) }
    }

    // --- Loading, saving and failures ------------------------------------------------------------

    @Test
    fun `nothing can be edited until the scope has loaded`() {
        val gate = CompletableDeferred<Unit>()
        show(
            FakeCardDavScopeServer(include(family, default = family)).apply { scopeGate = gate }
        )

        assertNothingToEdit()

        composeTestRule.runOnUiThread { gate.complete(Unit) }
        composeTestRule.waitForIdle()

        assertMode(INCLUDE)
        circle("Family").assertIsOn()
    }

    @Test
    fun `Save is disabled while a save is in flight`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeCardDavScopeServer(exclude(family)).apply { saveGate = gate }
        show(server)
        pickMode(ALL)

        save.performClick()
        composeTestRule.waitForIdle()
        save.assertIsNotEnabled().performClick()
        assertNotShown(SUCCESS)

        composeTestRule.runOnUiThread { gate.complete(Unit) }
        composeTestRule.waitForIdle()

        assertEquals(1, server.saves.size)
        assertShown(SUCCESS)
    }

    @Test
    fun `TC11 a failed save shows the error and keeps the selection`() {
        val server = FakeCardDavScopeServer().apply { saveError = serverError() }
        show(server)
        pickMode(EXCLUDE)
        circle("Family").performClick()
        pickDefault("Work")

        save.performClick()
        composeTestRule.waitForIdle()
        confirm()

        assertEquals(1, server.saves.size)
        assertNoDialog()
        assertShown("Server error (500)")
        assertNotShown(FakeCardDavScopeServer.RAW_SERVER_TEXT)
        assertNotShown(SUCCESS)
        assertMode(EXCLUDE)
        circle("Family").assertIsOn()
        circle("Work").assertIsOff()
        assertDefault("Work")
        save.assertIsEnabled()
    }

    private fun assertFailedLoad(fail: FakeCardDavScopeServer.(Boolean) -> Unit) {
        val server = FakeCardDavScopeServer(include(family, default = family)).apply { fail(true) }
        show(server)

        assertShown(NO_CONNECTION)
        assertNothingToEdit()

        server.fail(false)
        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        assertNotShown(NO_CONNECTION)
        assertMode(INCLUDE)
        circle("Family").assertIsOn()
    }

    @Test
    fun `offline the screen says so, offers nothing to edit and can be retried`() =
        assertFailedLoad { failing ->
            scopeError = if (failing) noConnection() else null
            circlesError = scopeError
        }

    @Test
    fun `circles that do not load are an error, not an account without circles`() =
        assertFailedLoad { failing -> circlesError = if (failing) noConnection() else null }

    // --- The row in Integrations -----------------------------------------------------------------

    private var opened = 0

    private fun showIntegrations(
        version: AppVersion?,
        capabilities: ServerCapabilitiesInfo = ServerCapabilitiesInfo.Unknown
    ) {
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalServerVersion provides version,
                LocalServerCapabilities provides capabilities
            ) {
                MycorrhizalTheme {
                    IntegrationsSettingsScreen(onBack = {}, onCardDavSyncScope = { opened++ })
                }
            }
        }
        composeTestRule.onNodeWithText("Integrations").assertIsDisplayed()
    }

    private fun assertRowOpensTheScreen() {
        composeTestRule.onNode(hasText(TITLE) and hasClickAction())
            .assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `TC12 a 1_5_1 server does not get the row`() {
        showIntegrations(AppVersion(1, 5, 1))
        composeTestRule.onNodeWithText("Webhooks").assertIsDisplayed()
        assertNotShown(TITLE)
    }

    @Test
    fun `TC12 a 1_6_0 server gets the row, which opens the screen`() {
        showIntegrations(AppVersion(1, 6, 0))
        assertRowOpensTheScreen()
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `a server whose version is unknown gets the row`() {
        showIntegrations(version = null)
        assertRowOpensTheScreen()
    }

    @Test
    fun `TC12 the on-device server does not get the row`() {
        showIntegrations(AppVersion(1, 10, 0), embedded)
        assertNotShown(TITLE)
    }

    @Test
    fun `a server that does not advertise the carddav capability does not get the row`() {
        showIntegrations(
            AppVersion(1, 10, 0),
            ServerCapabilitiesInfo(
                deployment = ServerCapabilitiesInfo.DEPLOYMENT_SERVER,
                capabilities = setOf("contacts", "webhooks")
            )
        )
        composeTestRule.onNodeWithText("Webhooks").assertIsDisplayed()
        assertNotShown(TITLE)
    }

    @Test
    fun `a server with unknown capabilities still gets the row`() {
        showIntegrations(AppVersion(1, 6, 0), ServerCapabilitiesInfo(capabilities = null))
        assertRowOpensTheScreen()
    }

    @Test
    fun `TC12 the gate follows the server version, deployment and carddav capability`() {
        var version by mutableStateOf<AppVersion?>(AppVersion(1, 5, 1))
        var capabilities by mutableStateOf(ServerCapabilitiesInfo.Unknown)
        var supported: Boolean? = null
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalServerVersion provides version,
                LocalServerCapabilities provides capabilities
            ) {
                supported = rememberSettingsGating().cardDavSyncScopeSupported
            }
        }

        listOf(
            Triple(AppVersion(1, 5, 1), ServerCapabilitiesInfo.Unknown, false),
            Triple(AppVersion(1, 6, 0), ServerCapabilitiesInfo.Unknown, true),
            Triple(AppVersion(1, 10, 0), ServerCapabilitiesInfo.Unknown, true),
            Triple(null, ServerCapabilitiesInfo.Unknown, true),
            Triple(AppVersion(1, 6, 0), embedded, false),
            Triple(null, embedded, false),
            Triple(
                AppVersion(1, 10, 0),
                ServerCapabilitiesInfo(capabilities = setOf("contacts")),
                false
            ),
            Triple(
                AppVersion(1, 10, 0),
                ServerCapabilitiesInfo(capabilities = setOf("contacts", "carddav")),
                true
            ),
            Triple(
                AppVersion(1, 10, 0),
                ServerCapabilitiesInfo(capabilities = null),
                true
            )
        ).forEach { (candidate, deployment, expected) ->
            composeTestRule.runOnIdle {
                version = candidate
                capabilities = deployment
            }
            composeTestRule.runOnIdle {
                assertEquals(
                    "$candidate $deployment ${deployment.capabilities}",
                    expected,
                    supported
                )
            }
        }
    }

    @Test
    fun `the route is the ticket's`() =
        assertEquals("settings/carddav-scope", SettingsRoutes.CARDDAV_SCOPE)

    private companion object {
        val embedded =
            ServerCapabilitiesInfo(deployment = ServerCapabilitiesInfo.DEPLOYMENT_EMBEDDED)

        const val TITLE = "CardDAV Sync Scope"
        const val MODE_LABEL = "Which contacts to sync"
        const val ALL = "All contacts"
        const val INCLUDE = "Only selected circles"
        const val EXCLUDE = "All contacts except selected circles"
        const val INCLUDED = "Included circles"
        const val EXCLUDED = "Excluded circles"
        const val DEFAULT_LABEL = "Default circle"
        const val NO_DEFAULT = "No default circle"
        const val SAVE = "Save sync scope"
        const val SUCCESS = "CardDAV sync scope saved."
        const val REMOVES_68 = "Saving will remove 68 contacts from your devices on the next " +
            "sync. Mycorrhizal keeps the records. Continue?"
        const val NO_CONNECTION = "Couldn't reach the server"
        const val NO_CIRCLES = "No circles yet"
    }

    // Issue #4602: a short label that fits the outline, with the detail as text above it.
    @Test
    fun `the default circle field has a short label and an explanation`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CardDavSyncScopeContent(
                    state = CardDavSyncScopeUiState(
                        isLoading = false,
                        mode = "include",
                        circles = listOf(
                            com.mycorrhizal.crm.model.network.Circle(id = "c1", name = "Work")
                        )
                    ),
                    onBack = {},
                    onRetry = {},
                    onModeSelected = {},
                    onToggleCircle = {},
                    onDefaultCircle = {},
                    onSave = {}
                )
            }
        }
        composeTestRule.onNodeWithText("Default circle for contacts created on a phone")
            .performScrollTo()
            .assertExists()
        composeTestRule.onNodeWithContentDescription(
            "Default circle for contacts",
            substring = true
        ).assertDoesNotExist()
    }
}
