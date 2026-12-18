package com.mycorrhizal.crm.feature.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.FieldDefinitionRepository
import com.mycorrhizal.crm.model.network.FieldConstraints
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #830; row interaction reshaped by #1775. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class FieldDefinitionsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun str(@StringRes res: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(res, *args)

    private fun setScreen(
        result: Result<List<FieldDefinition>> = Result.success(
            listOf(
                FieldDefinition(
                    id = "d1",
                    label = "Coffee order",
                    key = "coffee_order",
                    type = "string",
                    sensitivity = "normal",
                    projection = "internal-only"
                )
            )
        ),
        onEdit: (String) -> Unit = {}
    ): FieldDefinitionRepository {
        val repository = mockk<FieldDefinitionRepository>()
        coEvery { repository.list(includeRetired = true) } returns result
        coEvery { repository.reorder(any()) } returns Result.success(emptyList())
        val viewModel = FieldDefinitionsViewModel(repository)

        composeTestRule.setContent {
            MycorrhizalTheme {
                FieldDefinitionsScreen(
                    onBack = {},
                    onCreate = {},
                    onEdit = onEdit,
                    viewModel = viewModel
                )
            }
        }
        composeTestRule.waitForIdle()
        return repository
    }

    private fun twoDefinitions() = Result.success(
        listOf(
            FieldDefinition(
                id = "d1",
                label = "Coffee order",
                type = "string",
                sensitivity = "normal",
                position = 0
            ),
            FieldDefinition(
                id = "d2",
                label = "Tea order",
                type = "string",
                sensitivity = "normal",
                position = 1
            )
        )
    )

    @Test
    fun `field definitions screen has no accessibility violations`() {
        setScreen()

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `an empty list renders the empty state`() {
        setScreen(Result.success(emptyList()))

        composeTestRule.onNodeWithText(
            str(R.string.settings_custom_fields_empty)
        ).assertIsDisplayed()
    }

    @Test
    fun `a definition row shows its label and readable metadata text`() {
        setScreen()

        composeTestRule.onNodeWithText("Coffee order").assertIsDisplayed()
        // Readable one-line metadata, not the old low-contrast disabled chips.
        composeTestRule.onNodeWithText(
            "${str(
                R.string.custom_field_type_string
            )} · ${str(R.string.relationships_sensitivity_normal)}"
        ).assertIsDisplayed()
    }

    @Test
    fun `an entity definition names what it applies to and a contact one does not`() {
        setScreen(
            Result.success(
                listOf(
                    FieldDefinition(
                        id = "d1",
                        label = "Wifi",
                        type = "string",
                        target = "place",
                        sensitivity = "normal"
                    ),
                    FieldDefinition(
                        id = "d2",
                        label = "Nickname",
                        type = "string",
                        target = "contact",
                        sensitivity = "normal"
                    )
                )
            )
        )

        composeTestRule.onNodeWithText(
            "${str(R.string.shared_entities_kind_one_place)} · " +
                "${str(R.string.custom_field_type_string)} · " +
                str(R.string.relationships_sensitivity_normal)
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "${str(R.string.custom_field_type_string)} · " +
                str(R.string.relationships_sensitivity_normal)
        ).assertIsDisplayed()
    }

    @Test
    fun `a multi-valued definition adds the multi metadata`() {
        setScreen(
            Result.success(
                listOf(
                    FieldDefinition(
                        id = "d1",
                        label = "Favorite drinks",
                        type = "string",
                        constraints = FieldConstraints(multi = true),
                        sensitivity = "normal"
                    )
                )
            )
        )

        composeTestRule.onNodeWithText(
            "${str(
                R.string.custom_field_type_string
            )} · ${str(R.string.settings_custom_fields_multi)} · " +
                str(R.string.relationships_sensitivity_normal)
        ).assertIsDisplayed()
    }

    @Test
    fun `the raw vCard property name is not shown in the list`() {
        setScreen(
            Result.success(
                listOf(
                    FieldDefinition(
                        id = "d1",
                        label = "Favourite coffee",
                        type = "string",
                        sensitivity = "normal",
                        projection = "vcard:X-FAVORITE-COFFEE"
                    )
                )
            )
        )

        composeTestRule.onNodeWithText("vcard:X-FAVORITE-COFFEE").assertDoesNotExist()
    }

    @Test
    fun `tapping the row invokes the onEdit callback with the definition id`() {
        var editedId: String? = null
        setScreen(onEdit = { editedId = it })

        composeTestRule.onNodeWithText("Coffee order").performClick()

        assertEquals("d1", editedId)
    }

    @Test
    fun `a row exposes visible move buttons and the drag handle but no edit or delete buttons`() {
        setScreen(twoDefinitions())

        // The old per-row edit/delete icon buttons stay gone (#1775).
        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_edit_named, "Coffee order")
        )
            .assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_delete_named, "Coffee order")
        )
            .assertDoesNotExist()

        // WCAG 2.5.7: a pointer user who cannot drag still has a visible control (#3213).
        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_move_down_named, "Coffee order")
        )
            .assertIsDisplayed()
            .assertIsEnabled()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_move_up_named, "Tea order")
        )
            .assertIsDisplayed()
            .assertIsEnabled()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_reorder_named, "Coffee order")
        )
            .assertIsDisplayed()
    }

    @Test
    fun `the first row's move up and the last row's move down are disabled`() {
        setScreen(twoDefinitions())

        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_move_up_named, "Coffee order")
        )
            .assertIsNotEnabled()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_move_down_named, "Tea order")
        )
            .assertIsNotEnabled()
    }

    @Test
    fun `clicking the visible move down button persists the swapped order without a drag`() {
        val repository = setScreen(twoDefinitions())

        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_move_down_named, "Coffee order")
        )
            .performClick()
        composeTestRule.waitForIdle()

        coVerify { repository.reorder(listOf("d2", "d1")) }
    }

    @Test
    fun `clicking the visible move up button persists the swapped order without a drag`() {
        val repository = setScreen(twoDefinitions())

        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_move_up_named, "Tea order")
        )
            .performClick()
        composeTestRule.waitForIdle()

        coVerify { repository.reorder(listOf("d2", "d1")) }
    }

    @Test
    fun `field definitions screen with several rows has no accessibility violations`() {
        setScreen(twoDefinitions())

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `the drag handle exposes move up and down as TalkBack custom actions`() {
        setScreen(twoDefinitions())

        val actions = composeTestRule
            .onNodeWithContentDescription(
                str(R.string.settings_custom_fields_reorder_named, "Coffee order")
            )
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.CustomActions)

        assertEquals(
            listOf(str(R.string.settings_custom_fields_move_down_named, "Coffee order")),
            actions?.map { it.label }
        )
    }

    @Test
    fun `performing the TalkBack move-down action persists the swapped order`() {
        val repository = setScreen(twoDefinitions())

        composeTestRule
            .onNodeWithContentDescription(
                str(R.string.settings_custom_fields_reorder_named, "Coffee order")
            )
            .performCustomAccessibilityActionWithLabel(
                str(R.string.settings_custom_fields_move_down_named, "Coffee order")
            )

        coVerify { repository.reorder(listOf("d2", "d1")) }
    }

    @Test
    fun `dragging the handle down reorders the definition`() {
        val repository = setScreen(twoDefinitions())

        composeTestRule
            .onNodeWithContentDescription(
                str(R.string.settings_custom_fields_reorder_named, "Coffee order")
            )
            .performTouchInput {
                down(center)
                advanceEventTime(700)
                moveBy(Offset(0f, 200f))
                advanceEventTime(100)
                up()
            }
        composeTestRule.waitForIdle()

        coVerify { repository.reorder(listOf("d2", "d1")) }
    }

    @Test
    fun `a failed load with an empty list renders the error text`() {
        setScreen(Result.failure(ApiError.Client(500, "boom")))

        // The error is both the body Text and the transient snackbar, so assert
        // on the collection rather than a single node (mirrors TagsScreenTest).
        assertTrue(composeTestRule.onAllNodesWithText("boom").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `a failed load shows the server message with Retry that reloads the definitions`() {
        val repository = setScreen(
            result = Result.failure(ApiError.Network(java.io.IOException("offline")))
        )
        coEvery { repository.list(includeRetired = true) } returns Result.success(
            listOf(
                FieldDefinition(
                    id = "d1",
                    label = "Coffee order",
                    key = "coffee_order",
                    type = "string",
                    sensitivity = "normal",
                    projection = "internal-only"
                )
            )
        )

        composeTestRule.onNodeWithText(
            "Couldn't reach the server. Check your connection and try again."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("No custom fields yet").assertDoesNotExist()

        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Coffee order").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
        coVerify(exactly = 2) { repository.list(includeRetired = true) }
    }

    @Test
    fun `an action error over a populated list is a toast and keeps the list`() {
        val repository = mockk<FieldDefinitionRepository>()
        coEvery { repository.list(includeRetired = true) } returns twoDefinitions()
        coEvery { repository.reorder(any()) } returns
            Result.failure(ApiError.Network(java.io.IOException("offline")))
        val viewModel = FieldDefinitionsViewModel(repository)
        composeTestRule.setContent {
            MycorrhizalTheme {
                FieldDefinitionsScreen(
                    onBack = {},
                    onCreate = {},
                    onEdit = {},
                    viewModel = viewModel
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.runOnIdle { viewModel.moveBy("d1", 1) }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(
            "Couldn't reach the server. Check your connection and try again."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Coffee order").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
    }

    // --- ADR 0046 / issue #3375: the retired section, Restore and Delete permanently ---

    private fun retiredRepo(purge: Result<Unit> = Result.success(Unit)): FieldDefinitionRepository {
        val repository = setScreen(
            Result.success(
                listOf(
                    FieldDefinition(
                        id = "d1",
                        label = "Coffee order",
                        key = "coffee_order",
                        type = "string"
                    ),
                    FieldDefinition(
                        id = "r1",
                        label = "Old field",
                        key = "old_field",
                        type = "string",
                        retiredAt = "2026-12-01T00:00:00Z"
                    )
                )
            )
        )
        coEvery { repository.restore("r1") } returns
            Result.success(FieldDefinition(id = "r1", label = "Old field", key = "old_field"))
        coEvery { repository.purge("r1", "old_field") } returns purge
        return repository
    }

    @Test
    fun `retired fields appear in their own section and not in the reorder list`() {
        retiredRepo()

        composeTestRule.onNodeWithText("Retired fields").assertIsDisplayed()
        composeTestRule.onNodeWithText("Old field").assertIsDisplayed()
        composeTestRule.onNodeWithText("Restore").assertIsDisplayed()
        composeTestRule.onNodeWithText("Delete permanently").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_move_down_named, "Old field")
        ).assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_reorder_named, "Old field")
        ).assertDoesNotExist()
    }

    @Test
    fun `no retired section is shown when nothing is retired`() {
        setScreen()

        composeTestRule.onNodeWithText("Retired fields").assertDoesNotExist()
    }

    @Test
    fun `only retired fields still shows the list rather than the empty state`() {
        setScreen(
            Result.success(
                listOf(FieldDefinition(id = "r1", label = "Old field", key = "k", retiredAt = "x"))
            )
        )

        composeTestRule.onNodeWithText("Old field").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            str(R.string.settings_custom_fields_empty)
        ).assertDoesNotExist()
    }

    @Test
    fun `the retired row is announced as retired and its buttons name the field`() {
        retiredRepo()

        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_restore_named, "Old field")
        ).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithContentDescription(
            str(R.string.settings_custom_fields_purge_named, "Old field")
        ).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNode(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                str(R.string.settings_custom_fields_retired_state)
            )
        ).assertExists()
    }

    @Test
    fun `retired section has no accessibility violations`() {
        retiredRepo()

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `restore calls the repository and announces it`() {
        val repository = retiredRepo()

        composeTestRule.onNodeWithText("Restore").performClick()
        composeTestRule.waitForIdle()

        coVerify { repository.restore("r1") }
        composeTestRule.onNodeWithText("Restored “Old field”").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retired fields").assertDoesNotExist()
    }

    @Test
    fun `purge dialog shows the irreversible warning and blocks until the key is typed`() {
        val repository = retiredRepo()

        composeTestRule.onNodeWithText("Delete permanently").performClick()

        composeTestRule.onNodeWithText("Delete field permanently?").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "This cannot be undone",
            substring = true
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Type old_field to confirm").assertIsDisplayed()
        composeTestRule.onNodeWithTag("purge-confirm").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("purge-confirm-input").performTextInput("old_fie")
        composeTestRule.onNodeWithTag("purge-confirm").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("purge-confirm").performClick()
        coVerify(exactly = 0) { repository.purge(any(), any()) }
    }

    @Test
    fun `typing the key enables purge, which deletes and announces it`() {
        val repository = retiredRepo()

        composeTestRule.onNodeWithText("Delete permanently").performClick()
        composeTestRule.onNodeWithTag("purge-confirm-input").performTextInput("old_field")
        composeTestRule.onNodeWithTag("purge-confirm").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        coVerify(exactly = 1) { repository.purge("r1", "old_field") }
        composeTestRule.onNodeWithText("Permanently deleted “Old field”").assertIsDisplayed()
    }

    @Test
    fun `cancelling the purge dialog changes nothing`() {
        val repository = retiredRepo()

        composeTestRule.onNodeWithText("Delete permanently").performClick()
        composeTestRule.onNodeWithText(str(R.string.action_cancel)).performClick()

        composeTestRule.onNodeWithText("Delete field permanently?").assertDoesNotExist()
        composeTestRule.onNodeWithText("Old field").assertIsDisplayed()
        coVerify(exactly = 0) { repository.purge(any(), any()) }
    }
}
