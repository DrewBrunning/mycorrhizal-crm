package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.domain.repository.CustomLinkAction
import com.mycorrhizal.crm.domain.repository.CustomLinkActionRepository
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CustomLinkActionsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun action(id: Long = 1) = CustomLinkAction(
        id = id,
        protocol = "matrix",
        label = "Open in Matrix",
        kind = "APP_OPEN",
        mimeType = "text/plain",
        intentUriTemplate = "matrix://open?value={handle}"
    )

    private fun setContent(
        uiState: CustomLinkActionsUiState = CustomLinkActionsUiState(),
        onAdd: (String, String, String, String) -> Unit = { _, _, _, _ -> },
        onDelete: (CustomLinkAction) -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CustomLinkActionsScreenContent(
                    uiState = uiState,
                    onBack = {},
                    onAdd = onAdd,
                    onDelete = onDelete
                )
            }
        }
    }

    @Test
    fun `an empty list shows the empty state`() {
        setContent()

        composeTestRule.onNodeWithText("Custom link actions").assertIsDisplayed()
        composeTestRule.onNodeWithText("No custom link actions yet").assertIsDisplayed()
        composeTestRule.onNodeWithText("New action").assertIsDisplayed()
    }

    @Test
    fun `a populated list renders each action and its delete label`() {
        var deleted: CustomLinkAction? = null
        val existing = action()
        setContent(
            CustomLinkActionsUiState(actions = listOf(existing)),
            onDelete = { deleted = it }
        )

        composeTestRule.onNodeWithText("matrix — Open in Matrix").assertIsDisplayed()
        composeTestRule.onNodeWithText("matrix://open?value={handle}").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Delete matrix — Open in Matrix")
            .performClick()
        assertEquals(existing, deleted)
    }

    @Test
    fun `the add dialog starts disabled and enables once every field is filled`() {
        var added: List<String>? = null
        setContent(onAdd = { p, l, m, t -> added = listOf(p, l, m, t) })

        composeTestRule.onNodeWithText("New action").performClick()
        composeTestRule.onNode(hasText("Add") and hasClickAction()).assertIsNotEnabled()

        composeTestRule.onNodeWithText("Protocol (e.g. matrix)").performTextInput("matrix")
        composeTestRule.onNodeWithText("Label").performTextInput("Open in Matrix")
        composeTestRule.onNodeWithText("MIMETYPE").performTextInput("text/plain")
        composeTestRule.onNodeWithText("Intent URI ({handle})")
            .performTextInput("matrix://open?value={handle}")

        composeTestRule.onNode(hasText("Add") and hasClickAction()).performClick()
        assertEquals(
            listOf("matrix", "Open in Matrix", "text/plain", "matrix://open?value={handle}"),
            added
        )
    }

    @Test
    fun `the empty-state action opens the add dialog`() {
        setContent()

        composeTestRule.onNodeWithText("New action").performClick()

        composeTestRule.onNodeWithText("Protocol (e.g. matrix)").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.onNodeWithText("Protocol (e.g. matrix)").assertDoesNotExist()
    }

    @Test
    fun `the stateful screen lists, adds and deletes through its view model`() {
        val repository = InMemoryCustomLinkActionRepository(mutableListOf(action()))
        val viewModel = CustomLinkActionsViewModel(repository)
        composeTestRule.setContent {
            MycorrhizalTheme {
                CustomLinkActionsScreen(
                    onBack = {},
                    viewModel = viewModel
                )
            }
        }

        composeTestRule.onNodeWithText("matrix — Open in Matrix").assertIsDisplayed()

        composeTestRule.onNodeWithContentDescription("New action").performClick()
        composeTestRule.onNodeWithText("Protocol (e.g. matrix)").performTextInput("signal")
        composeTestRule.onNodeWithText("Label").performTextInput("Open in Signal")
        composeTestRule.onNodeWithText("MIMETYPE").performTextInput("text/plain")
        composeTestRule.onNodeWithText("Intent URI ({handle})")
            .performTextInput("sgnl://open?value={handle}")
        composeTestRule.onNode(hasText("Add") and hasClickAction()).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("signal — Open in Signal").assertIsDisplayed()
        assertEquals(listOf("matrix", "signal"), repository.actions.map { it.protocol })

        composeTestRule.onNodeWithContentDescription("Delete matrix — Open in Matrix")
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("matrix — Open in Matrix").assertDoesNotExist()
        assertEquals(listOf("signal"), repository.actions.map { it.protocol })
    }

    private class InMemoryCustomLinkActionRepository(val actions: MutableList<CustomLinkAction>) :
        CustomLinkActionRepository {
        override suspend fun getForProtocol(protocol: String) =
            actions.filter { it.protocol == protocol }

        override suspend fun getAll(): List<CustomLinkAction> = actions.toList()

        override suspend fun upsert(action: CustomLinkAction) {
            actions += action
        }

        override suspend fun delete(action: CustomLinkAction) {
            actions.remove(action)
        }
    }
}
