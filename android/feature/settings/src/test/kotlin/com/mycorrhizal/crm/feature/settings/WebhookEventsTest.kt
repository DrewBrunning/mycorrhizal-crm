package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.model.network.Webhook
import com.mycorrhizal.crm.model.network.WebhookInput
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #4210: the event picker mirrors the backend's `WebhookInput.Events` validator. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WebhookEventsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val accepted = listOf(
        "contact.created",
        "contact.updated",
        "contact.deleted",
        "contact.restored",
        "note.created",
        "note.updated",
        "note.deleted",
        "activity.created",
        "activity.updated",
        "activity.deleted",
        "reminder.triggered",
        "birthday.occurred",
        "reach_out_suggested",
        "db.integrity_check_failed",
        "db.restore_drill_failed",
        "alert.raised",
        "alert.cleared"
    )

    private var confirmed: WebhookInput? = null

    private fun setEditor(initial: Webhook?) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhookEditorDialog(
                    initial = initial,
                    isSaving = false,
                    onConfirm = { confirmed = it },
                    onDismiss = {}
                )
            }
        }
    }

    private fun webhook(vararg events: String) = Webhook(
        id = 1,
        name = "Hook",
        url = "https://example.com/hook",
        events = events.toList(),
        isActive = true
    )

    private fun chip(label: String) = composeTestRule.onNodeWithText(label).performScrollTo()

    private fun save() = composeTestRule.onNodeWithText("Save").performClick()

    @Test
    fun `webhook event picker includes every event the server accepts`() {
        assertEquals(accepted, WEBHOOK_EVENTS)
    }

    @Test
    fun `the five operator and reach-out events have labels and can be selected`() {
        setEditor(null)
        composeTestRule.onNodeWithText("Name").performTextInput("Hook")
        composeTestRule.onNodeWithText("URL").performTextInput("https://example.com/hook")

        chip("Reach-out suggested").performClick()
        chip("Database integrity check failed").performClick()
        chip("Restore drill failed").performClick()
        chip("Alert raised").performClick()
        chip("Alert cleared").performClick()
        save()

        assertEquals(accepted.takeLast(5), confirmed?.events)
    }

    @Test
    fun `editing keeps an operator event set on another client`() {
        setEditor(webhook("db.integrity_check_failed"))

        chip("Database integrity check failed").assertIsSelected()
        save()

        assertEquals(listOf("db.integrity_check_failed"), confirmed?.events)
    }

    @Test
    fun `an event this app does not know is shown selected and kept`() {
        setEditor(webhook("contact.created", "future.event"))

        chip("future.event").assertIsSelected()
        save()

        assertEquals(listOf("contact.created", "future.event"), confirmed?.events)
    }

    @Test
    fun `an unknown event can be removed and selected again`() {
        setEditor(webhook("contact.created", "future.event"))

        chip("future.event").performClick()
        save()
        assertEquals(listOf("contact.created"), confirmed?.events)

        chip("future.event").performClick()
        save()
        assertEquals(listOf("contact.created", "future.event"), confirmed?.events)
    }
}
