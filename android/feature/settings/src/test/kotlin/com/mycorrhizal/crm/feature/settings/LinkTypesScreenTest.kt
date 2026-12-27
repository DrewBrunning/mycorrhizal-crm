package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.LinkFieldTypeInput
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.testing.a11y.assertNoDuplicateContentDescriptions
import com.mycorrhizal.crm.ui.icons.MdiLinkIcons
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3876: the Link types screen over its real view model and a fake repository. TC numbers
 * are the ticket's. The window is tall so that every row is composed, and 320dp wide because a text
 * field in a dialog never becomes idle under Robolectric at 360dp and wider.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LinkTypesScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val signal = linkType(
        "signal",
        "Signal",
        "https://signal.me/#p/{value}",
        "messaging",
        "mdiMessageLock",
        isDefault = true,
        position = 0
    )
    private val pager = linkType("pager", "Pager", "", "messaging", null, position = 5)
    private val threads =
        linkType(
            "threads",
            "Threads",
            "https://threads.net/@{value}",
            "social",
            "mdiAt",
            position = 1
        )
    private val mastodon =
        linkType(
            "mastodon",
            "Mastodon",
            "https://m.example/@{value}",
            "social",
            "mdiAt",
            position = 3
        )
    private val forum =
        linkType(
            "forum",
            "Forum",
            "https://forum.example/{value}",
            "other",
            "mdiForum",
            position = 2
        )

    /** Positions interleave the categories, and the list order is neither of the two. */
    private val allCategories = listOf(mastodon, forum, pager, threads, signal)

    private fun show(
        vararg types: LinkFieldType,
        onBack: () -> Unit = {},
        configure: FakeLinkFieldTypeRepository.() -> Unit = {}
    ): FakeLinkFieldTypeRepository {
        val repository = FakeLinkFieldTypeRepository(types.toList()).apply(configure)
        val viewModel = LinkTypesViewModel(repository)
        composeTestRule.setContent {
            MycorrhizalTheme { LinkTypesScreen(onBack = onBack, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()
        return repository
    }

    private fun button(description: String) =
        composeTestRule.onNodeWithContentDescription(description)

    private fun text(text: String) = composeTestRule.onNodeWithText(text)

    private fun inDialog(matcher: SemanticsMatcher) =
        composeTestRule.onNode(hasAnyAncestor(isDialog()) and matcher)

    private fun dialogButton(label: String) = inDialog(hasText(label) and hasClickAction())

    private fun assertNoDialog() = composeTestRule.onAllNodes(isDialog()).assertCountEquals(0)

    private val nameField get() = inDialog(hasSetTextAction() and hasText("Name", substring = true))

    /** The dialog's other text field; category and icon are dropdowns. */
    private val templateField
        get() = inDialog(hasSetTextAction() and !hasText("Name", substring = true))

    private fun dropdown(label: String) = inDialog(
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList) and
            hasContentDescription(label, substring = true)
    )

    private val option = hasAnyAncestor(isPopup()) and hasClickAction()

    private fun choose(label: String, choice: String) {
        dropdown(label).performClick()
        composeTestRule.onNode(option and hasText(choice)).performScrollTo().performClick()
    }

    private fun optionTexts(label: String): List<String> {
        dropdown(label).performClick()
        return composeTestRule.onAllNodes(option).fetchSemanticsNodes()
            .sortedBy { it.positionInRoot.y }
            .map { it.config[SemanticsProperties.Text].joinToString("") { text -> text.text } }
    }

    private fun top(text: String) =
        composeTestRule.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y

    private fun assertOrder(vararg texts: String) =
        assertEquals(texts.toList(), texts.sortedBy { top(it) })

    // --- List ------------------------------------------------------------------------------------

    @Test
    fun `TC2 types are grouped by category and ordered by position`() {
        show(*allCategories.toTypedArray())

        text("Link types").assertIsDisplayed()
        assertOrder(
            "Messaging",
            "Signal",
            "Pager",
            "Social",
            "Threads",
            "Mastodon",
            "Other",
            "Forum"
        )
        text("https://signal.me/#p/{value}").assertIsDisplayed()
        text("https://forum.example/{value}").assertIsDisplayed()
    }

    @Test
    fun `TC2 only the default type has the Default chip`() {
        show(*allCategories.toTypedArray())

        composeTestRule.onAllNodesWithText("Default").assertCountEquals(1)
        // On the row of Signal: below its name and above the next one, or beside the name.
        val chip = composeTestRule.onNodeWithText("Default").fetchSemanticsNode().boundsInRoot
        val nextRow = composeTestRule.onNodeWithText("Pager").fetchSemanticsNode().boundsInRoot
        assertTrue(chip.bottom > top("Signal") && chip.bottom <= nextRow.top)
    }

    @Test
    fun `TC10 only a type without a template says so`() {
        show(*allCategories.toTypedArray())

        composeTestRule.onAllNodesWithText("No link template").assertCountEquals(1)
        assertOrder("Pager", "No link template", "Social")
    }

    @Test
    fun `back leaves the screen`() {
        var back = 0
        show(signal, onBack = { back++ })

        button("Back").performClick()

        assertEquals(1, back)
    }

    @Test
    fun `the list and the add dialog are accessible`() {
        show(*allCategories.toTypedArray())
        composeTestRule.assertAccessibleSemantics()
        composeTestRule.assertNoDuplicateContentDescriptions()

        button("Add link type").performClick()
        composeTestRule.assertAccessibleSemantics()
    }

    // --- Load states -----------------------------------------------------------------------------

    @Test
    fun `an empty registry says so, but not while it is loading`() {
        val gate = CompletableDeferred<Unit>()
        show { listGate = gate }

        button("Loading").assertIsDisplayed()
        text("No link types yet").assertDoesNotExist()

        gate.complete(Unit)
        composeTestRule.waitForIdle()

        text("No link types yet").assertIsDisplayed()
        button("Loading").assertDoesNotExist()
    }

    @Test
    fun `TC15 a failed load shows Retry, not the empty text, and Retry loads the list`() {
        val repository =
            show(signal) { listError = FakeLinkFieldTypeRepository.noConnection() }

        text(NO_CONNECTION).assertIsDisplayed()
        text("No link types yet").assertDoesNotExist()

        repository.listError = null
        text("Retry").performClick()

        text("Signal").assertIsDisplayed()
        text(NO_CONNECTION).assertDoesNotExist()
    }

    @Test
    fun `Add is disabled while loading and after a failed load, and enabled after Retry`() {
        val gate = CompletableDeferred<Unit>()
        val repository = show(signal) {
            listGate = gate
            listError = FakeLinkFieldTypeRepository.noConnection()
        }

        button("Add link type").assertIsNotEnabled()

        gate.complete(Unit)
        composeTestRule.waitForIdle()
        button("Add link type").assertIsNotEnabled()
        button("Add link type").performClick()
        assertNoDialog()
        text(NO_CONNECTION).assertIsDisplayed()

        repository.listError = null
        text("Retry").performClick()
        composeTestRule.waitForIdle()
        button("Add link type").assertIsEnabled()
    }

    @Test
    fun `Retry refused with a client error drops cached rows instead of making them editable`() {
        val repository = show(signal) { offline = true }

        repository.offline = false
        repository.listError = FakeLinkFieldTypeRepository.clientError(403)
        text("Retry").performClick()
        composeTestRule.waitForIdle()

        text("You don't have permission").assertIsDisplayed()
        text("Signal").assertDoesNotExist()
        button("Edit Signal").assertDoesNotExist()
        button("Add link type").assertExists()
    }

    // --- Reorder ---------------------------------------------------------------------------------

    @Test
    fun `TC4 the ends of the list cannot be moved further`() {
        show(linkType("A"), linkType("B", position = 1), linkType("C", position = 2))

        button("Move A up").assertIsNotEnabled()
        button("Move A down").assertIsEnabled()
        button("Move B up").assertIsEnabled()
        button("Move B down").assertIsEnabled()
        button("Move C up").assertIsEnabled()
        button("Move C down").assertIsNotEnabled()
    }

    @Test
    fun `a type at the edge of its category cannot be moved out of it`() {
        show(*allCategories.toTypedArray())

        button("Move Pager down").assertIsNotEnabled()
        button("Move Threads up").assertIsNotEnabled()
        button("Move Mastodon down").assertIsNotEnabled()
        button("Move Forum up").assertIsNotEnabled()
        button("Move Forum down").assertIsNotEnabled()
        button("Move Threads down").assertIsEnabled()
    }

    @Test
    fun `TC3 the move buttons reorder the rows`() {
        val repository = show(*allCategories.toTypedArray())

        button("Move Signal down").performClick()
        composeTestRule.waitForIdle()
        assertOrder("Pager", "Signal")

        button("Move Mastodon up").performClick()
        composeTestRule.waitForIdle()
        assertOrder("Mastodon", "Threads")

        assertEquals(
            listOf(
                listOf("pager", "signal", "threads", "mastodon", "forum"),
                listOf("pager", "signal", "mastodon", "threads", "forum")
            ),
            repository.reordered
        )
    }

    @Test
    fun `TC5 a failed reorder shows the old order and an error`() {
        show(signal, pager) { writeError = FakeLinkFieldTypeRepository.noConnection() }

        button("Move Signal down").performClick()
        composeTestRule.waitForIdle()

        assertOrder("Signal", "Pager")
        text(NO_CONNECTION).assertIsDisplayed()
    }

    @Test
    fun `the move buttons are disabled while a reorder runs`() {
        val gate = CompletableDeferred<Unit>()
        show(signal, pager) { writeGate = gate }

        button("Move Signal down").performClick()
        composeTestRule.waitForIdle()
        button("Move Signal up").assertIsNotEnabled()
        button("Move Pager up").assertIsNotEnabled()
        button("Move Signal down").assertIsNotEnabled()
        button("Delete Signal").assertIsNotEnabled()
        button("Delete Pager").assertIsNotEnabled()

        gate.complete(Unit)
        composeTestRule.waitForIdle()
        button("Move Signal up").assertIsEnabled()
        button("Delete Signal").assertIsEnabled()
    }

    @Test
    fun `an out of date list can be reloaded from the error`() {
        val repository = show(signal, pager) {
            writeError = FakeLinkFieldTypeRepository.incompleteOrder()
        }

        button("Move Signal down").performClick()
        composeTestRule.waitForIdle()
        repository.writeError = null
        repository.listError = null
        text("Retry").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(INCOMPLETE_ORDER, substring = true).assertDoesNotExist()
        text("Signal").assertIsDisplayed()
    }

    @Test
    fun `an action error can be dismissed`() {
        show(signal, pager) { writeError = FakeLinkFieldTypeRepository.noConnection() }

        button("Move Signal down").performClick()
        composeTestRule.waitForIdle()
        button("Close").performClick()
        composeTestRule.waitForIdle()

        text(NO_CONNECTION).assertDoesNotExist()
    }

    // --- Add and edit ----------------------------------------------------------------------------

    @Test
    fun `TC6 the add dialog creates the entered type`() {
        val repository = show(signal)

        button("Add link type").performClick()
        nameField.performTextReplacement("Mastodon")
        templateField.performTextReplacement("https://mastodon.social/@{value}")
        choose("Category", "Social")
        choose("Icon", "mdiAt")
        dialogButton("Save").performClick()
        composeTestRule.waitForIdle()

        assertEquals(
            listOf(
                LinkFieldTypeInput(
                    name = "Mastodon",
                    protocol = "https://mastodon.social/@{value}",
                    category = "social",
                    icon = "mdiAt",
                    position = null
                )
            ),
            repository.created
        )
        assertNoDialog()
        assertOrder("Signal", "Social", "Mastodon")
        text("https://mastodon.social/@{value}").assertIsDisplayed()
    }

    @Test
    fun `the template field explains the placeholder`() {
        show(signal)

        button("Add link type").performClick()

        inDialog(hasText(TEMPLATE_HELP, substring = true)).assertExists()
    }

    @Test
    fun `the category menu offers the three categories`() {
        show(signal)
        button("Add link type").performClick()

        assertEquals(listOf("Messaging", "Social", "Other"), optionTexts("Category"))
    }

    @Test
    fun `the icon menu offers exactly the shared set and the default icon`() {
        show(signal)
        button("Edit Signal").performClick()
        dropdown("Icon").assert(hasContentDescription("mdiMessageLock", substring = true))

        val options = optionTexts("Icon")

        assertEquals((MdiLinkIcons.names + "Default link icon").sorted(), options.sorted())
    }

    @Test
    fun `a type without an icon shows the default icon as selected`() {
        show(pager)

        button("Edit Pager").performClick()

        dropdown("Icon").assert(hasContentDescription("Default link icon", substring = true))
        composeTestRule.onAllNodesWithText(LEGACY_SUFFIX, substring = true).assertCountEquals(0)
    }

    @Test
    fun `TC12 an icon outside the set is the selected first option and is kept on save`() {
        val repository = show(pager.copy(icon = "mdiNotInTheSet"))

        button("Edit Pager").performClick()
        dropdown("Icon").assert(hasContentDescription(LEGACY_ICON, substring = true))
        val options = optionTexts("Icon")
        assertEquals(LEGACY_ICON, options.first())
        assertEquals(
            (MdiLinkIcons.names + "Default link icon").sorted(),
            options.drop(1).sorted()
        )
        // Choosing the selected option again closes the menu and changes nothing.
        composeTestRule.onNode(option and hasText(LEGACY_ICON)).performScrollTo().performClick()

        nameField.performTextReplacement("Beeper")
        dialogButton("Save").performClick()
        composeTestRule.waitForIdle()

        assertEquals(
            listOf(
                "pager" to
                    LinkFieldTypeInput("Beeper", "", "messaging", "mdiNotInTheSet", position = 5)
            ),
            repository.updated
        )
        text("Beeper").assertIsDisplayed()
    }

    @Test
    fun `TC12 choosing the default icon replaces an icon outside the set`() {
        val repository = show(pager.copy(icon = "mdiNotInTheSet"))

        button("Edit Pager").performClick()
        choose("Icon", "Default link icon")
        dialogButton("Save").performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf(""), repository.updated.map { it.second.icon.orEmpty() })
    }

    /** Every text in the dialog except what was typed. */
    private fun dialogTexts(): Set<String> =
        composeTestRule.onAllNodes(hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .map { it.text }
            .toSet()

    /** Enters [template], taps Save, and expects a message on the field and nothing sent. */
    private fun assertTemplateRefused(template: String) {
        val repository = show(signal)
        button("Add link type").performClick()
        nameField.performTextReplacement("Custom")
        templateField.assertHasNoError()
        val textsBefore = dialogTexts()

        templateField.performTextReplacement(template)
        dialogButton("Save").performClick()
        composeTestRule.waitForIdle()

        templateField.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        assertTrue("the dialog says what is wrong", (dialogTexts() - textsBefore).isNotEmpty())
        assertEquals(0, repository.writeCount)

        templateField.performTextReplacement("https://example.com/{value}")
        templateField.assertHasNoError()
        dialogButton("Save").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf("https://example.com/{value}"), repository.created.map { it.protocol })
    }

    private fun SemanticsNodeInteraction.assertHasNoError() =
        assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

    @Test
    fun `TC8 an unsafe template shows an error until it is corrected`() =
        assertTemplateRefused("javascript:{value}")

    @Test
    fun `TC9 a template without the placeholder shows an error until it is corrected`() =
        assertTemplateRefused("https://example.com/")

    @Test
    fun `Save and Cancel are disabled until the save ends`() {
        val gate = CompletableDeferred<Unit>()
        val repository = show(signal) { writeGate = gate }

        button("Edit Signal").performClick()
        dialogButton("Save").performClick()
        composeTestRule.waitForIdle()

        dialogButton("Cancel").assertIsNotEnabled()
        composeTestRule.onNode(
            hasAnyAncestor(isDialog()) and hasClickAction() and
                hasAnyDescendant(hasContentDescription("Saving")),
            useUnmergedTree = true
        ).assertIsNotEnabled()
        Espresso.pressBack()
        composeTestRule.waitForIdle()
        nameField.assertExists()

        gate.complete(Unit)
        composeTestRule.waitForIdle()
        assertNoDialog()
        assertEquals(1, repository.updated.size)
    }

    @Test
    fun `a blank name is not saved`() {
        val repository = show(signal)

        button("Add link type").performClick()
        dialogButton("Save").performClick()
        nameField.performTextReplacement("   ")
        dialogButton("Save").performClick()
        composeTestRule.waitForIdle()

        assertEquals(0, repository.writeCount)
        nameField.assertExists()
    }

    @Test
    fun `TC11 a duplicate name shows the translated error and keeps the values`() {
        show(signal) { writeError = FakeLinkFieldTypeRepository.duplicateName() }

        button("Add link type").performClick()
        nameField.performTextReplacement("Signal")
        templateField.performTextReplacement("https://example.com/{value}")
        dialogButton("Save").performClick()
        composeTestRule.waitForIdle()

        inDialog(hasText("Link field type already exists", substring = true)).assertIsDisplayed()
        composeTestRule
            .onAllNodesWithText(FakeLinkFieldTypeRepository.RAW_SERVER_TEXT, substring = true)
            .assertCountEquals(0)
        assertEquals("Signal", nameField.enteredText())
        assertEquals("https://example.com/{value}", templateField.enteredText())
    }

    @Test
    fun `cancelling a dialog sends nothing and forgets what was typed`() {
        val repository = show(signal)

        button("Edit Signal").performClick()
        nameField.performTextReplacement("Renamed")
        dialogButton("Cancel").performClick()
        assertNoDialog()
        text("Signal").assertIsDisplayed()

        button("Edit Signal").performClick()
        assertEquals("Signal", nameField.enteredText())
        dialogButton("Cancel").performClick()

        button("Add link type").performClick()
        assertEquals("", nameField.enteredText())
        assertEquals("", templateField.enteredText())
        assertEquals(0, repository.writeCount)
    }

    private fun SemanticsNodeInteraction.enteredText(): String =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    // --- Delete ----------------------------------------------------------------------------------

    @Test
    fun `TC13 any type is deleted only after the dialog is confirmed`() {
        val repository = show(signal, pager)

        // Signal is a default type, Pager is not.
        listOf("Signal" to "signal", "Pager" to "pager").forEach { (name, id) ->
            val before = repository.deleted.toList()
            button("Delete $name").performClick()
            composeTestRule.waitForIdle()
            assertEquals(before, repository.deleted)

            dialogButton("Delete").performClick()
            composeTestRule.waitForIdle()
            assertEquals(before + id, repository.deleted)
            assertNoDialog()
            button("Delete $name").assertDoesNotExist()
        }
        text("No link types yet").assertIsDisplayed()
    }

    @Test
    fun `cancelling the delete dialog keeps the type`() {
        val repository = show(signal, pager)

        button("Delete Signal").performClick()
        dialogButton("Cancel").performClick()
        composeTestRule.waitForIdle()

        assertNoDialog()
        assertEquals(0, repository.writeCount)
        text("Signal").assertIsDisplayed()
    }

    @Test
    fun `an action error stays visible while the list is scrolled`() {
        val many = (0 until 30).map { linkType("t$it", name = "Type $it", position = it) }
        composeTestRule.setContent {
            MycorrhizalTheme {
                LinkTypesScreenContent(
                    uiState = LinkTypesUiState(
                        types = many,
                        error = FakeLinkFieldTypeRepository.noConnection()
                    )
                )
            }
        }
        composeTestRule.waitForIdle()

        text(NO_CONNECTION).assertIsDisplayed()
        composeTestRule.onNode(hasScrollAction())
            .performScrollToNode(hasContentDescription("Delete Type 29"))
        composeTestRule.waitForIdle()

        text(NO_CONNECTION).assertIsDisplayed()
    }

    @Test
    fun `a failed delete keeps the row and shows an error`() {
        show(signal, pager) { writeError = FakeLinkFieldTypeRepository.noConnection() }

        button("Delete Signal").performClick()
        dialogButton("Delete").performClick()
        composeTestRule.waitForIdle()

        button("Delete Signal").assertExists()
        text(NO_CONNECTION).assertExists()
    }

    // --- Offline ---------------------------------------------------------------------------------

    private val editControls = listOf("Add link type") +
        listOf("Signal", "Pager", "Mastodon").flatMap {
            listOf("Edit $it", "Delete $it", "Move $it up", "Move $it down")
        }

    @Test
    fun `TC14 offline the saved list is read-only`() {
        val repository = show(signal, pager, mastodon) { offline = true }

        text(OFFLINE_HINT).assertIsDisplayed()
        listOf("Signal", "Pager", "Mastodon").forEach { text(it).assertIsDisplayed() }
        editControls.forEach { button(it).assertIsNotEnabled() }

        editControls.forEach { button(it).performClick() }
        composeTestRule.waitForIdle()
        assertNoDialog()
        assertEquals(0, repository.writeCount)
    }

    @Test
    fun `the delete icon stays red while editable`() {
        show(signal)

        assertTrue(
            "editable delete icon should paint in error colour",
            redPixels("Delete Signal") > 0
        )
    }

    @Test
    fun `the disabled delete icon is not red`() {
        show(signal) { offline = true }

        assertEquals(
            "offline delete icon should use the disabled colour",
            0,
            redPixels("Delete Signal")
        )
    }

    @Test
    fun `the delete icon is not red while a reorder runs`() {
        val gate = CompletableDeferred<Unit>()
        show(signal, pager) { writeGate = gate }

        button("Move Signal down").performClick()
        composeTestRule.waitForIdle()
        assertEquals(0, redPixels("Delete Signal"))

        gate.complete(Unit)
        composeTestRule.waitForIdle()
        assertTrue(redPixels("Delete Signal") > 0)
    }

    private fun redPixels(description: String): Int {
        val map = composeTestRule
            .onNodeWithContentDescription(description, useUnmergedTree = true)
            .captureToImage()
            .toPixelMap()
        var red = 0
        for (y in 0 until map.height) {
            for (x in 0 until map.width) {
                val color = map[x, y]
                if (color.alpha > 0.1f &&
                    color.red > color.green + 0.15f &&
                    color.red > color.blue + 0.15f
                ) {
                    red++
                }
            }
        }
        return red
    }

    @Test
    fun `TC14 Retry with a connection makes the list editable again`() {
        val repository = show(signal, pager, mastodon) { offline = true }

        repository.offline = false
        text("Retry").performClick()
        composeTestRule.waitForIdle()

        text(OFFLINE_HINT).assertDoesNotExist()
        listOf("Add link type", "Edit Signal", "Delete Signal", "Move Signal down")
            .forEach { button(it).assertIsEnabled() }
    }

    @Test
    fun `losing the connection while the screen is open reports a failed action`() {
        val repository = show(signal, pager)
        text(OFFLINE_HINT).assertDoesNotExist()

        repository.offline = true
        button("Move Signal down").performClick()
        composeTestRule.waitForIdle()

        text(NO_CONNECTION).assertIsDisplayed()
        assertOrder("Signal", "Pager")
    }

    private companion object {
        const val NO_CONNECTION =
            "Couldn't reach the server. Check your connection and try again."

        /** `SavedDataBanner`, the shared hint for a list served from the offline copy. */
        const val OFFLINE_HINT = "Showing saved data"
        const val INCOMPLETE_ORDER = "must include every one of the user's link field types"
        const val TEMPLATE_HELP =
            "Use {value} where the handle goes, e.g. https://example.com/{value}"
        const val LEGACY_SUFFIX = "shown as the default icon"
        const val LEGACY_ICON = "mdiNotInTheSet — $LEGACY_SUFFIX"
    }
}
