package com.mycorrhizal.crm.feature.timeline

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.network.ApiError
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
class UnsentItemsSectionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun show(
        vararg items: UnsentItem,
        showContacts: Boolean = false,
        onClick: (UnsentItem) -> Unit = {}
    ) = composeTestRule.setContent {
        MycorrhizalTheme {
            UnsentItemsSection(items.toList(), onClick, showContacts = showContacts)
        }
    }

    private fun row(description: String) =
        composeTestRule.onNodeWithContentDescription(description)

    private fun icon(tag: String) = composeTestRule.onNodeWithTag(tag, useUnmergedTree = true)

    @Test
    fun `a pending item waits to be sent`() {
        show(unsentNote("a", text = "Call her"))

        composeTestRule.onNodeWithText("Not sent yet")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        row("Note, Call her, 05.11.2026, Waiting to send").assertIsDisplayed()
        icon("unsent-icon-waiting").assertExists()
        composeTestRule.onNodeWithText("Waiting to send", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `a server that keeps failing is a warning`() {
        show(unsentNote("a", text = "x", date = null, serverKeepsFailing = true))

        row("Note, x, The server keeps failing. Still trying.").assertIsDisplayed()
        icon("unsent-icon-failing").assertExists()
    }

    @Test
    fun `a failed item gives the translated reason`() {
        show(
            unsentNote(
                "a",
                text = "x",
                date = null,
                state = UnsentState.FAILED,
                failure = ApiError.Client(404, "Request failed")
            )
        )

        row("Note, x, Not saved: Not found").assertIsDisplayed()
        icon("unsent-icon-failed").assertExists()
    }

    @Test
    fun `an item that may be saved asks to check`() {
        show(unsentNote("a", text = "x", date = null, state = UnsentState.NEEDS_REVIEW))

        row("Note, x, May already be saved. Please check.").assertIsDisplayed()
        icon("unsent-icon-review").assertExists()
    }

    @Test
    fun `an activity is read by its title`() {
        show(unsentActivity("a", title = "Lunch"))

        row("Activity, Lunch, 05.11.2026, Waiting to send").assertIsDisplayed()
    }

    @Test
    fun `contacts are named where the screen shows them`() {
        show(
            unsentActivity("a", ann, UnsentContact(9, null), title = "Lunch", date = null),
            showContacts = true
        )

        row("Activity, Lunch, Ann, Unknown contact, Waiting to send").assertIsDisplayed()
        composeTestRule.onNodeWithText("Ann, Unknown contact", useUnmergedTree = true)
            .assertExists()
    }

    @Test
    fun `newest entry date comes first then newest creation`() {
        show(
            unsentNote("a", text = "old", date = "2026-11-01T00:00:00Z", createdAt = 9),
            unsentNote("b", text = "first", date = "2026-11-03T00:00:00Z", createdAt = 1),
            unsentNote("c", text = "second", date = "2026-11-03T00:00:00Z", createdAt = 2)
        )
        fun top(text: String) = composeTestRule
            .onNodeWithContentDescription(text, substring = true)
            .fetchSemanticsNode().positionInRoot.y

        val tops = listOf(top("second"), top("first"), top("old"))

        assertEquals(tops.sorted(), tops)
        assertEquals(3, tops.toSet().size)
    }

    @Test
    fun `an empty group is not rendered`() {
        show()

        composeTestRule.onNodeWithText("Not sent yet").assertDoesNotExist()
    }

    @Test
    fun `a row is one clickable node of at least 48dp that announces changes politely`() {
        var clicked: String? = null
        show(unsentNote("a", text = "x", date = null)) { clicked = it.localId }

        row("Note, x, Waiting to send")
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
            )
            .performClick()

        assertEquals("a", clicked)
    }
}
