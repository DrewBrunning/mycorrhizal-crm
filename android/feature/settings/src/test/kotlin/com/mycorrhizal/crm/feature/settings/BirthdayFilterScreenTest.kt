package com.mycorrhizal.crm.feature.settings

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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescriptionExactly
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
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
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.exclude
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.family
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.friends
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.include
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.manyCircles
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.noConnection
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.serverError
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.BirthdayFilter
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
 * Issue #3899: the birthday filter screen over its real view model and a fake server, and its row
 * in Settings > Tracking & notifications. TC numbers are the ticket's. The mode selector may be a
 * drop-down or a list of options; a circle is a toggleable row. The window is tall, so only the
 * long list needs scrolling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BirthdayFilterScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var backs = 0

    private fun show(server: FakeBirthdayFilterServer) {
        val viewModel = server.viewModel()
        composeTestRule.setContent {
            MycorrhizalTheme {
                BirthdayFilterScreen(onBack = { backs++ }, viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()
    }

    private val isDropDown =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)

    private fun pickMode(label: String) {
        val closed = composeTestRule.onAllNodes(isDropDown)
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

    private fun circle(name: String): SemanticsNodeInteraction =
        composeTestRule.onNode(isToggleable() and hasText(name))

    /** The button may read "Saving…" while it is saving. */
    private val isSave = (hasText(SAVE) or hasText("Saving…")) and hasClickAction()

    private val save get() = composeTestRule.onNode(isSave)

    private fun assertShown(text: String) =
        composeTestRule.onNodeWithText(text, substring = true).assertIsDisplayed()

    private fun assertNotShown(text: String) =
        composeTestRule.onAllNodes(hasText(text, substring = true)).assertCountEquals(0)

    private fun assertNoCircles() {
        composeTestRule.onAllNodes(isToggleable()).assertCountEquals(0)
        listOf(INCLUDED, EXCLUDED, NO_CIRCLES, "Family", "Friends", "Work").forEach {
            assertNotShown(it)
        }
    }

    /** Neither a mode, a circle nor Save can be used. */
    private fun assertNothingToEdit() {
        val control = isDropDown or isToggleable() or isSave or
            ((hasText(ALL) or hasText(INCLUDE) or hasText(EXCLUDE)) and hasClickAction())
        composeTestRule.onAllNodes(control and isEnabled()).assertCountEquals(0)
    }

    // --- The screen ------------------------------------------------------------------------------

    @Test
    fun `TC5 all contacts has no circle list`() {
        show(FakeBirthdayFilterServer())

        assertMode(ALL)
        assertNoCircles()
        assertShown(TITLE)
        assertShown("Choose whose birthdays are listed on the dashboard")
        assertShown("Contacts that are left out keep their birthday and age on their card")
        save.assertIsDisplayed().assertIsNotEnabled()
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `TC5 the circle list appears for the other two modes and goes away again`() {
        show(FakeBirthdayFilterServer())

        listOf(INCLUDE to INCLUDED, EXCLUDE to EXCLUDED).forEach { (mode, listLabel) ->
            pickMode(mode)
            assertMode(mode)
            listOf("Family", "Friends", "Work").forEach {
                circle(it).assertIsDisplayed().assertIsEnabled().assertIsOff()
            }
            assertShown(listLabel)
            composeTestRule.assertAccessibleSemantics()

            pickMode(ALL)
            assertMode(ALL)
            assertNoCircles()
        }
    }

    @Test
    fun `a saved filter opens with its mode and circles ticked`() {
        show(FakeBirthdayFilterServer(exclude(family)))

        assertMode(EXCLUDE)
        assertShown(EXCLUDED)
        assertNotShown(INCLUDED)
        circle("Family").assertIsOn()
        circle("Friends").assertIsOff()
        circle("Work").assertIsOff()
        save.assertIsNotEnabled()
    }

    @Test
    fun `an unknown mode shows none selected and all contacts can still be chosen`() {
        val server = FakeBirthdayFilterServer(BirthdayFilter("favorites", listOf(family.id)))
        show(server)

        assertMode(null)
        save.assertIsNotEnabled()

        pickMode(ALL)
        assertMode(ALL)
        save.assertIsEnabled().performClick()
        assertEquals(FakeBirthdayFilterServer.ALL, server.filter)
    }

    @Test
    fun `TC2 two ticked circles are saved and are still there after reopening`() {
        val server = FakeBirthdayFilterServer()
        var viewModel by mutableStateOf(server.viewModel())
        composeTestRule.setContent {
            MycorrhizalTheme {
                key(viewModel) { BirthdayFilterScreen(onBack = {}, viewModel = viewModel) }
            }
        }

        pickMode(INCLUDE)
        circle("Family").performClick()
        circle("Friends").performClick()
        save.assertIsEnabled().performClick()

        assertEquals(1, server.saves.size)
        assertEquals(include(family, friends), server.filter)
        assertShown(SUCCESS)
        save.assertIsNotEnabled()

        composeTestRule.runOnIdle { viewModel = server.viewModel() }
        composeTestRule.waitForIdle()

        assertMode(INCLUDE)
        circle("Family").assertIsOn()
        circle("Friends").assertIsOn()
        circle("Work").assertIsOff()
        assertNotShown(SUCCESS)
    }

    @Test
    fun `TC3 Save is disabled and sends nothing while no circle is ticked`() {
        val server = FakeBirthdayFilterServer()
        show(server)

        listOf(INCLUDE, EXCLUDE).forEach { mode ->
            pickMode(mode)
            save.assertIsNotEnabled().performClick()
        }
        circle("Work").performClick()
        save.assertIsEnabled()
        circle("Work").performClick()
        save.assertIsNotEnabled().performClick()

        assertEquals(emptyList<BirthdayFilter>(), server.saves)
    }

    @Test
    fun `without any circles a circle mode shows none and cannot be saved`() {
        val server = FakeBirthdayFilterServer(circles = emptyList())
        show(server)

        pickMode(INCLUDE)
        composeTestRule.onAllNodes(isToggleable()).assertCountEquals(0)
        assertShown(NO_CIRCLES)
        save.assertIsNotEnabled().performClick()
        pickMode(EXCLUDE)
        assertShown(NO_CIRCLES)
        save.assertIsNotEnabled().performClick()
        assertEquals(emptyList<BirthdayFilter>(), server.saves)
    }

    @Test
    fun `the last of 150 circles and Save can both be reached`() {
        val server = FakeBirthdayFilterServer(include(manyCircles(1).single()), manyCircles(150))
        show(server)

        reach(isToggleable() and hasText("Circle 150")).performClick().assertIsOn()
        reach(isSave).assertIsDisplayed().performClick()

        assertEquals(listOf("id-1", "id-150"), server.filter.circleIds)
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
        show(FakeBirthdayFilterServer())

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, backs)
    }

    // --- Loading, saving and failures ------------------------------------------------------------

    @Test
    fun `nothing can be edited until the filter has loaded`() {
        val gate = CompletableDeferred<Unit>()
        show(FakeBirthdayFilterServer(include(family)).apply { filterGate = gate })

        assertNothingToEdit()

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        assertMode(INCLUDE)
        circle("Family").assertIsOn()
    }

    @Test
    fun `Save is disabled while a save is in flight`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeBirthdayFilterServer(include(family)).apply { saveGate = gate }
        show(server)
        circle("Work").performClick()

        save.performClick()
        composeTestRule.waitForIdle()
        save.assertIsNotEnabled().performClick()
        assertNotShown(SUCCESS)

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        assertEquals(1, server.saves.size)
        assertShown(SUCCESS)
    }

    @Test
    fun `the mode and circles are disabled while a save is in flight`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeBirthdayFilterServer(include(family)).apply { saveGate = gate }
        show(server)
        circle("Work").performClick()

        save.performClick()
        composeTestRule.waitForIdle()
        assertNothingToEdit()

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        assertEquals(1, server.saves.size)
        circle("Family").assertIsEnabled()
        circle("Work").assertIsOn().assertIsEnabled()
    }

    @Test
    fun `TC7 a failed save shows the error and keeps the ticks`() {
        val server = FakeBirthdayFilterServer(include(family)).apply { saveError = serverError() }
        show(server)
        circle("Friends").performClick()

        save.performClick()

        assertEquals(1, server.saves.size)
        assertShown("Server error (500)")
        assertNotShown(FakeBirthdayFilterServer.RAW_SERVER_TEXT)
        assertNotShown(SUCCESS)
        assertMode(INCLUDE)
        circle("Family").assertIsOn()
        circle("Friends").assertIsOn()
        circle("Work").assertIsOff()
        save.assertIsEnabled()
    }

    private fun assertFailedLoad(fail: FakeBirthdayFilterServer.(Boolean) -> Unit) {
        val server = FakeBirthdayFilterServer(include(family)).apply { fail(true) }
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
            filterError = if (failing) noConnection() else null
            circlesError = filterError
        }

    @Test
    fun `circles that do not load are an error, not an account without circles`() =
        assertFailedLoad { failing -> circlesError = if (failing) noConnection() else null }

    // --- The row in Tracking & notifications -----------------------------------------------------

    private var opened = 0

    private val settings = mockk<SettingsViewModel>(relaxed = true) {
        every { uiState } returns MutableStateFlow(SettingsUiState())
        every { events } returns MutableStateFlow(null)
    }

    private fun showTracking(
        version: AppVersion?,
        capabilities: ServerCapabilitiesInfo = ServerCapabilitiesInfo.Unknown
    ) {
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalServerVersion provides version,
                LocalServerCapabilities provides capabilities
            ) {
                MycorrhizalTheme {
                    TrackingSettingsScreen(
                        onBack = {},
                        onBirthdayFilter = { opened++ },
                        viewModel = settings
                    )
                }
            }
        }
        composeTestRule.onNodeWithText("Show notifications").assertIsDisplayed()
    }

    private fun assertRowOpensTheScreen() {
        composeTestRule.onNode(hasText(TITLE) and hasClickAction())
            .assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `TC9 a 1_8_0 server does not get the row`() {
        showTracking(AppVersion(1, 8, 0))
        assertNotShown(TITLE)
    }

    @Test
    fun `TC9 a 1_9_0 server gets the row, which opens the screen`() {
        showTracking(AppVersion(1, 9, 0))
        assertRowOpensTheScreen()
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `a server whose version is unknown gets the row`() {
        showTracking(version = null)
        assertRowOpensTheScreen()
    }

    @Test
    fun `the on-device server gets the row, because it has the filter too`() {
        // Backend: embedded_route_census_test.go lists both routes. It has no notification channels.
        showTracking(
            AppVersion(1, 10, 0),
            ServerCapabilitiesInfo(deployment = ServerCapabilitiesInfo.DEPLOYMENT_EMBEDDED)
        )
        assertRowOpensTheScreen()
    }

    @Test
    fun `TC9 the gate follows the server version`() {
        var version by mutableStateOf<AppVersion?>(AppVersion(1, 8, 99))
        var supported: Boolean? = null
        composeTestRule.setContent {
            CompositionLocalProvider(LocalServerVersion provides version) {
                supported = rememberSettingsGating().birthdayFilterSupported
            }
        }

        listOf(
            AppVersion(1, 8, 99) to false,
            AppVersion(1, 9, 0) to true,
            AppVersion(1, 10, 0) to true,
            null to true
        ).forEach { (candidate, expected) ->
            composeTestRule.runOnIdle { version = candidate }
            composeTestRule.runOnIdle { assertEquals("$candidate", expected, supported) }
        }
    }

    @Test
    fun `the route is the ticket's`() =
        assertEquals("settings/birthday-filter", SettingsRoutes.BIRTHDAY_FILTER)

    private companion object {
        const val TITLE = "Birthday reminders"
        const val MODE_LABEL = "Which birthdays to list"
        const val ALL = "All contacts"
        const val INCLUDE = "Only selected circles"
        const val EXCLUDE = "All contacts except selected circles"
        const val INCLUDED = "Included circles"
        const val EXCLUDED = "Excluded circles"
        const val NO_CIRCLES = "No circles yet"
        const val SAVE = "Save birthday filter"
        const val SUCCESS = "Birthday filter saved."
        const val NO_CONNECTION = "Couldn't reach the server"
    }
}
