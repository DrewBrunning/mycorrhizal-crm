package com.mycorrhizal.crm.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #4326. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class DataLossDialogTest {

    @get:Rule
    val rule = createComposeRule()

    private var prompt by mutableStateOf(DataLossPrompt(DataAtRisk(2, 0, 1)))
    private val choices = mutableListOf<DataLossChoice>()

    private fun show() = rule.setContent {
        DataLossDialog(
            prompt = prompt,
            confirmLabel = "Sign out",
            plainTitle = "Sign out?",
            onChoice = { choices += it },
            plainBody = "You will need to sign in again."
        )
    }

    private val box = "I understand that this cannot be undone"

    @Test
    fun `the destructive button is disabled until the box is ticked`() {
        show()

        rule.onNodeWithText("Delete unsent data?").assertIsDisplayed()
        rule.onNodeWithText("Sign out").assertIsNotEnabled()
        rule.onNodeWithText(box).assertIsOff().performClick()
        rule.onNodeWithText(box).assertIsOn()
        rule.onNodeWithText("Sign out").assertIsEnabled().performClick()

        assertEquals(listOf(DataLossChoice.Confirm), choices)
    }

    // The counts are plain text, which is what TalkBack reads.
    @Test
    fun `only the non-zero counts are listed`() {
        show()

        rule.onNodeWithText("2 unsent notes and activities").assertIsDisplayed()
        rule.onNodeWithText("1 possible loss").assertIsDisplayed()
        rule.onNodeWithText("synced", substring = true).assertDoesNotExist()
        rule.onNodeWithText("cannot be opened", substring = true).assertDoesNotExist()
    }

    @Test
    fun `calls and unreadable content have their own lines`() {
        prompt = DataLossPrompt(DataAtRisk(0, 1, 0, unreadable = true))
        show()

        rule.onNodeWithText("1 call or text not synced").assertIsDisplayed()
        rule.onNodeWithText("Unsent items that cannot be opened").assertIsDisplayed()
    }

    @Test
    fun `send now is offered only when it can work, and shows progress`() {
        show()
        rule.onNodeWithText("Send now").assertDoesNotExist()

        prompt = prompt.copy(canSend = true)
        rule.onNodeWithText("Send now").performClick()
        assertEquals(listOf(DataLossChoice.SendNow), choices)

        rule.onNodeWithText(box).performClick()
        prompt = prompt.copy(sending = true)
        rule.onNodeWithContentDescription("Sending").assertExists()
        rule.onNodeWithText("Send now").assertDoesNotExist()
        rule.onNodeWithText("Sign out").assertIsNotEnabled()
    }

    @Test
    fun `a recount unticks the box`() {
        show()
        rule.onNodeWithText(box).performClick()

        prompt = DataLossPrompt(DataAtRisk(1, 0, 1), round = 1)

        rule.onNodeWithText(box).assertIsOff()
        rule.onNodeWithText("Sign out").assertIsNotEnabled()
    }

    @Test
    fun `with nothing at risk it is a plain confirmation`() {
        prompt = DataLossPrompt(DataAtRisk(0, 0, 0))
        show()

        rule.onNodeWithText("Sign out?").assertIsDisplayed()
        rule.onNodeWithText("You will need to sign in again.").assertIsDisplayed()
        rule.onNodeWithText(box).assertDoesNotExist()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Sign out").assertIsEnabled().performClick()

        assertEquals(listOf(DataLossChoice.Cancel, DataLossChoice.Confirm), choices)
    }
}
