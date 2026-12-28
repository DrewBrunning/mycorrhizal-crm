package com.mycorrhizal.crm.feature.timeline

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnsentItemSheetTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val done = mutableListOf<String>()

    private fun show(item: UnsentItem, match: MatchResult? = null) = composeTestRule.setContent {
        MycorrhizalTheme {
            UnsentItemSheet(
                item = item,
                match = match,
                onDismiss = { done += "dismiss" },
                onEdit = { done += "edit" },
                onTryAgain = { done += "try" },
                onSendAgain = { done += "send" },
                onDiscard = { done += "discard" }
            )
        }
    }

    private val pending = unsentNote("a", ann, text = "Call her")
    private val maybeSent = pending.copy(neverSent = false)
    private val failed = pending.copy(state = UnsentState.FAILED, canRetryFailure = true)
    private val review = maybeSent.copy(state = UnsentState.NEEDS_REVIEW)

    private val labels = listOf("Edit", "Try again", "Send again", "Discard")

    private fun text(value: String) = composeTestRule.onNodeWithText(value)

    private fun press(value: String) = text(value).performScrollTo().performClick()

    /** The actions shown, top to bottom. */
    private fun offered(): List<String> = labels
        .mapNotNull { label ->
            composeTestRule.onAllNodesWithText(label).fetchSemanticsNodes()
                .firstOrNull()?.let { label to it.positionInRoot.y }
        }
        .sortedBy { it.second }
        .map { it.first }

    @Test
    fun `a never-sent item can be edited or discarded`() {
        show(pending)

        assertEquals(listOf("Edit", "Discard"), offered())
        text("Note").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        text("Call her").assertExists()
        text("Ann").assertExists()
        text("05.11.2026").assertExists()
        text("Waiting to send").assertExists()
        text("Edit").assertHasClickAction()
        press("Edit")
        assertEquals(listOf("edit"), done)
    }

    @Test
    fun `a maybe-sent item can be tried again or discarded`() {
        show(maybeSent)

        assertEquals(listOf("Try again", "Discard"), offered())
        press("Try again")
        assertEquals(listOf("try"), done)
    }

    @Test
    fun `a failed item can be tried again, edited or discarded`() {
        show(failed)

        assertEquals(listOf("Try again", "Edit", "Discard"), offered())
    }

    @Test
    fun `a refusal that cannot be retried offers no try again`() {
        show(failed.copy(canRetryFailure = false))

        assertEquals(listOf("Edit", "Discard"), offered())
    }

    @Test
    fun `an item under review says it is checking`() {
        show(review)

        text("Checking the server…").assertExists()
        assertEquals(listOf("Send again", "Discard"), offered())
    }

    @Test
    fun `a match puts discard first`() {
        show(review, MatchResult.MATCH)

        text("An entry with the same text and date is already saved.").assertExists()
        assertEquals(listOf("Discard", "Send again"), offered())
    }

    @Test
    fun `no match says so`() {
        show(review, MatchResult.NONE)

        text("No matching entry was found. It may have been changed or deleted since.")
            .assertExists()
    }

    @Test
    fun `a failed check says so`() {
        show(review, MatchResult.UNKNOWN)

        text("Could not check. Connect to the server and try again.").assertExists()
    }

    @Test
    fun `send again asks first`() {
        show(review, MatchResult.NONE)
        val warning = "This may already be saved. Sending again can create a duplicate."

        press("Send again")
        text(warning).assertExists()
        text("Cancel").performClick()
        text(warning).assertDoesNotExist()
        assertTrue(done.isEmpty())

        press("Send again")
        composeTestRule.onAllNodesWithText("Send again")[1].performClick()
        assertEquals(listOf("send"), done)
    }

    @Test
    fun `discard asks first`() {
        show(pending)

        press("Discard")
        text("Discard this note?").assertExists()
        text("You can still find it under Possible losses.").assertExists()
        text("Cancel").performClick()
        assertTrue(done.isEmpty())

        press("Discard")
        composeTestRule.onAllNodesWithText("Discard")[1].performClick()
        assertEquals(listOf("discard"), done)
    }

    @Test
    fun `discarding a maybe-sent activity warns that the server copy stays`() {
        show(unsentActivity("a", title = "Lunch").copy(neverSent = false))

        press("Discard")

        text("Discard this activity?").assertExists()
        text(
            "You can still find it under Possible losses. It may already be saved on the " +
                "server; that copy is not deleted."
        ).assertExists()
    }
}
