package com.mycorrhizal.crm.feature.timeline

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ExternalActivity
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.Reminder
import com.mycorrhizal.crm.model.network.ReminderCompletion
import com.mycorrhizal.crm.model.network.ReminderRecurrence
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
class TimelineSectionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `shows empty message when no items`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = emptyList(),
                    onEditActivity = {},
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = {}
                )
            }
        }
        composeTestRule.onNodeWithText("No timeline entries yet").assertIsDisplayed()
    }

    @Test
    fun `renders activities notes and reminders`() {
        val items = listOf(
            TimelineItem.ActivityItem(Activity(id = 1, title = "Coffee with Dana", type = "visit")),
            TimelineItem.NoteItem(Note(id = 2, content = "Loves climbing")),
            TimelineItem.ReminderItem(
                Reminder(id = 3, message = "Call Dana", recurrence = ReminderRecurrence.WEEKLY)
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = items,
                    onEditActivity = {},
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = {}
                )
            }
        }
        composeTestRule.onNodeWithText("Coffee with Dana").assertIsDisplayed()
        composeTestRule.onNodeWithText("Loves climbing").assertIsDisplayed()
        composeTestRule.onNodeWithText("Call Dana").assertIsDisplayed()
    }

    @Test
    fun `tapping an activity routes to edit`() {
        var edited: Int? = null
        val items = listOf(TimelineItem.ActivityItem(Activity(id = 7, title = "Coffee")))
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = items,
                    onEditActivity = { edited = it },
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = {}
                )
            }
        }
        composeTestRule.onNodeWithText("Coffee").performClick()
        assertEquals(7, edited)
    }

    @Test
    fun `reminder complete button invokes the callback`() {
        var completed: Int? = null
        val items = listOf(
            TimelineItem.ReminderItem(
                Reminder(id = 3, message = "Call Dana", recurrence = ReminderRecurrence.ONCE)
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = items,
                    onEditActivity = {},
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = { completed = it }
                )
            }
        }
        composeTestRule.onNodeWithContentDescription("Complete reminder").performClick()
        assertEquals(3, completed)
    }

    @Test
    fun `completion row renders the completed message`() {
        val items = listOf(
            TimelineItem.CompletionItem(
                ReminderCompletion(
                    id = 5,
                    contactId = 5,
                    message = "Done with gift",
                    completedAt = "2026-08-05T10:00:00Z"
                )
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = items,
                    onEditActivity = {},
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = {}
                )
            }
        }
        composeTestRule.onNodeWithText("Reminder completed").assertIsDisplayed()
        composeTestRule.onNodeWithText("Done with gift").assertIsDisplayed()
    }

    @Test
    fun `completion undo button invokes the undo callback`() {
        var undone: Int? = null
        val items = listOf(
            TimelineItem.CompletionItem(
                ReminderCompletion(
                    id = 5,
                    contactId = 5,
                    message = "Done",
                    completedAt = "2026-08-05T10:00:00Z"
                )
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = items,
                    onEditActivity = {},
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = {},
                    onUndoCompletion = { undone = it }
                )
            }
        }
        composeTestRule.onNodeWithContentDescription("Undo completion").performClick()
        assertEquals(5, undone)
    }

    // --- Issue #836: external activities ---

    @Test
    fun `a photo-appearance external activity renders its title and from-system subtitle`() {
        val items = listOf(
            TimelineItem.ExternalActivityItem(
                ExternalActivity(
                    id = "a1",
                    entityId = "u5",
                    sourceSystem = "immich",
                    type = "photo-appearance",
                    payload = mapOf("person_name" to "Alice")
                )
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = items,
                    onEditActivity = {},
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = {}
                )
            }
        }
        composeTestRule.onNodeWithText("Photo appearance").assertIsDisplayed()
        composeTestRule.onNodeWithText("Alice (via immich)").assertIsDisplayed()
    }

    @Test
    fun `an unrecognized external activity type falls back to a generic title`() {
        val items = listOf(
            TimelineItem.ExternalActivityItem(
                ExternalActivity(
                    id = "a1",
                    entityId = "u5",
                    sourceSystem = "immich",
                    type = "media-watched"
                )
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = items,
                    onEditActivity = {},
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = {}
                )
            }
        }
        composeTestRule.onNodeWithText("External event: media-watched").assertIsDisplayed()
    }

    // --- Issue #1401: bounded preview ---

    @Test
    fun `the preview renders only the five most recent items`() {
        val items = (1..8).map { TimelineItem.NoteItem(Note(id = it, content = "note $it")) }
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = items,
                    onEditActivity = {},
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = {}
                )
            }
        }
        // The list arrives newest-first, so the first five are the preview; the rest sit behind "View all".
        (1..5).forEach { composeTestRule.onNodeWithText("note $it").assertIsDisplayed() }
        (6..8).forEach { composeTestRule.onNodeWithText("note $it").assertDoesNotExist() }
    }

    @Test
    fun `a custom preview limit is honored`() {
        val items = (1..4).map { TimelineItem.NoteItem(Note(id = it, content = "note $it")) }
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = items,
                    onEditActivity = {},
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = {},
                    previewLimit = 2
                )
            }
        }
        composeTestRule.onNodeWithText("note 2").assertIsDisplayed()
        composeTestRule.onNodeWithText("note 3").assertDoesNotExist()
    }

    @Test
    fun `shows three unsent items and then a row that opens the rest`() {
        var opened = 0
        val unsent = (1..5).map { unsentNote("$it", text = "queued $it", createdAt = it.toLong()) }
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = emptyList(),
                    onEditActivity = {},
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = {},
                    unsent = unsent,
                    onShowAllUnsent = { opened++ }
                )
            }
        }

        listOf("queued 5", "queued 4", "queued 3").forEach {
            composeTestRule.onNodeWithContentDescription(it, substring = true).assertIsDisplayed()
        }
        composeTestRule.onNodeWithContentDescription("queued 2", substring = true)
            .assertDoesNotExist()
        composeTestRule.onNodeWithText("No timeline entries yet").assertDoesNotExist()
        composeTestRule.onNodeWithText("Show all unsent (5)").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `three unsent items need no show all row`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                TimelineSection(
                    items = emptyList(),
                    onEditActivity = {},
                    onEditNote = {},
                    onEditReminder = {},
                    onCompleteReminder = {},
                    unsent = (1..3).map { unsentNote("$it") }
                )
            }
        }

        composeTestRule.onNodeWithText("Not sent yet").assertIsDisplayed()
        composeTestRule.onNodeWithText("Show all unsent", substring = true).assertDoesNotExist()
    }
}
