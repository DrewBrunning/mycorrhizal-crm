package com.mycorrhizal.crm.feature.timeline

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import com.mycorrhizal.crm.model.network.ReminderRecurrence
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.ui.LocalToday
import com.mycorrhizal.crm.ui.components.FormScaffold
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Text fields scroll too, so the form is the scrollable node that is not one of them.
private val formScroll =
    hasScrollAction() and SemanticsMatcher.keyNotDefined(SemanticsProperties.EditableText)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h2000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReminderFormScreenTest {

    private val fixedToday: LocalDate = LocalDate.of(2026, 3, 7)

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        state: ReminderFormState,
        onRemindAtChange: (String) -> Unit = {},
        onRecurrenceChange: (String) -> Unit = {},
        onReoccurFromCompletionChange: (Boolean) -> Unit = {},
        onSave: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalToday provides fixedToday) {
                MycorrhizalTheme {
                    FormScaffold(
                        title = "Form",
                        onBack = {},
                        saveLabel = if (state.isEdit) "Save changes" else "Create reminder",
                        isSaving = state.isSaving,
                        onSave = onSave,
                        snackbarHostState = remember { SnackbarHostState() }
                    ) { padding ->
                        ReminderFormContent(
                            state = state,
                            onMessageChange = {},
                            onRemindAtChange = onRemindAtChange,
                            onRecurrenceChange = onRecurrenceChange,
                            onByMailChange = {},
                            onReoccurFromCompletionChange = onReoccurFromCompletionChange,
                            modifier = Modifier.padding(padding)
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `shows the prefilled date`() {
        val today = fixedToday.toString()
        setContent(ReminderFormState(contactId = 5, remindAt = "${today}T00:00:00Z"))
        // #1726: the date is rendered through the user's date-format
        // preference (EU by default), not as the raw stored ISO prefix.
        composeTestRule.onNodeWithText(
            DateFormat.formatTimestamp("${today}T00:00:00Z", DateFormat.EU)
        )
            .assertIsDisplayed()
    }

    @Test
    fun `picking a reminder date emits UTC midnight`() {
        val today = fixedToday
        var picked: String? = null
        setContent(
            ReminderFormState(contactId = 5, remindAt = "${today}T00:00:00Z"),
            onRemindAtChange = { picked = it }
        )

        composeTestRule.onNodeWithTag("reminder-date-picker-open").performClick()
        composeTestRule.onNodeWithTag("date-picker-confirm").performClick()

        assertEquals("${today}T00:00:00Z", picked)
    }

    @Test
    fun `reoccur from completion switch is shown for recurring reminders`() {
        setContent(
            ReminderFormState(
                contactId = 5,
                recurrence = ReminderRecurrence.WEEKLY,
                remindAt = "${fixedToday}T00:00:00Z"
            )
        )
        composeTestRule.onNodeWithText(
            "Reschedule from completion date"
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `reoccur from completion switch is hidden for once reminders`() {
        setContent(
            ReminderFormState(
                contactId = 5,
                recurrence = ReminderRecurrence.ONCE,
                remindAt = "${fixedToday}T00:00:00Z"
            )
        )
        composeTestRule.onNodeWithText("Reschedule from completion date").assertIsNotDisplayed()
    }

    @Test
    fun `reoccur from completion switch toggles the callback`() {
        var value: Boolean? = null
        setContent(
            ReminderFormState(
                contactId = 5,
                recurrence = ReminderRecurrence.WEEKLY,
                remindAt = "${fixedToday}T00:00:00Z"
            ),
            onReoccurFromCompletionChange = { value = it }
        )
        // #199: Modifier.toggleable on the ListItem merges the "Reschedule from
        // completion date" headline into the same node as the toggle state, so
        // it's reachable directly by its label — no more scoping through an
        // ancestor to disambiguate it from the by-mail switch.
        composeTestRule.onNodeWithText("Reschedule from completion date")
            .assertIsToggleable()
            .performScrollTo()
            .performClick()
        assertEquals(false, value)
    }

    @Test
    fun `save button invokes the save callback`() {
        var saved = false
        setContent(
            ReminderFormState(
                contactId = 5,
                remindAt = "${fixedToday}T00:00:00Z"
            ),
            onSave = { saved = true }
        )
        composeTestRule.onNodeWithText("Create reminder").performClick()
        assertEquals(true, saved)
    }

    // Issue #1404: the primary action is pinned in the Scaffold's bottomBar, so it
    // is on screen without scrolling and stays there as the form scrolls.
    @Test
    @Config(qualifiers = "w360dp-h400dp")
    fun `save button stays displayed without scrolling and while the form scrolls`() {
        var saved = false
        setContent(
            ReminderFormState(contactId = 5, remindAt = "${fixedToday}T00:00:00Z"),
            onSave = { saved = true }
        )

        composeTestRule.onNodeWithText("Create reminder").assertIsDisplayed()
        composeTestRule.onNode(formScroll).performTouchInput { swipeUp() }
        composeTestRule.onNodeWithText("Create reminder").assertIsDisplayed()
        composeTestRule.onNode(formScroll).performTouchInput {
            swipeDown()
            swipeDown()
        }
        composeTestRule.onNodeWithText("Create reminder").assertIsDisplayed()
        composeTestRule.onNodeWithText("Create reminder").performClick()
        assertEquals(true, saved)
    }
}
