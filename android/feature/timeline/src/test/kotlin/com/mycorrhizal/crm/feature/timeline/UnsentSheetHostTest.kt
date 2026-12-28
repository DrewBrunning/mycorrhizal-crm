package com.mycorrhizal.crm.feature.timeline

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mycorrhizal.crm.domain.repository.MatchResult
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnsentSheetHostTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val item = unsentNote("a", text = "Call her")
    private val repository = FakeUnsentRepository(item)
    private val edited = mutableListOf<UnsentItem>()
    private var models = 0

    private fun show(shown: UnsentItem = item) {
        val viewModel = UnsentSheetViewModel(repository)
        composeTestRule.setContent {
            MycorrhizalTheme {
                UnsentSheetHost(
                    onEdit = { edited += it },
                    viewModel = {
                        models++
                        viewModel
                    }
                ) { onUnsentClick ->
                    TextButton(onClick = { onUnsentClick(shown) }) { Text("row") }
                }
            }
        }
    }

    private fun press(text: String) {
        composeTestRule.onNodeWithText(text).performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun `nothing is made until a row is tapped`() {
        show()

        composeTestRule.waitForIdle()

        assertEquals(0, models)
        composeTestRule.onNodeWithText("Edit").assertDoesNotExist()
    }

    @Test
    fun `edit holds the item and opens the form`() {
        show()
        press("row")

        press("Edit")

        assertEquals(listOf("beginEdit:a"), repository.calls)
        assertEquals(listOf(item), edited)
        composeTestRule.onNodeWithText("Edit").assertDoesNotExist()
    }

    @Test
    fun `an action on a changed item closes the sheet and says so`() {
        repository.accepts = false
        show()
        press("row")

        press("Edit")

        composeTestRule.onNodeWithText("This item was just updated.").assertExists()
        composeTestRule.onNodeWithText("Edit").assertDoesNotExist()
        assertEquals(emptyList<UnsentItem>(), edited)
    }

    @Test
    fun `discard closes the sheet quietly`() {
        show()
        press("row")

        press("Discard")
        composeTestRule.onAllNodesWithText("Discard")[1].performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("discard:a"), repository.calls)
        composeTestRule.onNodeWithText("Edit").assertDoesNotExist()
        composeTestRule.onNodeWithText("This item was just updated.").assertDoesNotExist()
    }

    @Test
    fun `try again is passed on`() {
        show(item.copy(neverSent = false))
        press("row")

        press("Try again")

        assertEquals(listOf("tryAgain:a"), repository.calls)
    }

    @Test
    fun `a review item is looked up and can be sent again`() {
        repository.match = MatchResult.MATCH
        show(item.copy(state = UnsentState.NEEDS_REVIEW, neverSent = false))
        press("row")

        composeTestRule.onNodeWithText("An entry with the same text and date is already saved.")
            .assertExists()
        composeTestRule.onNodeWithText("Send again").performScrollTo().performClick()
        composeTestRule.onAllNodesWithText("Send again")[1].performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("findMatch:a", "sendAgain:a"), repository.calls)
    }
}
