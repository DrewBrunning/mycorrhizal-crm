package com.mycorrhizal.crm.feature.timeline

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.ReminderRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.Reminder
import com.mycorrhizal.crm.model.network.ReminderRecurrence
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.ui.LocalToday
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemindersScreenTest {

    private val fixedToday: LocalDate = LocalDate.of(2026, 3, 7)
    private val clock = Clock.fixed(
        Instant.parse("2026-03-08T07:30:00Z"),
        ZoneId.of("America/Los_Angeles")
    )

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        state: RemindersUiState,
        onBack: () -> Unit = {},
        onCreateReminder: () -> Unit = {},
        onEditReminder: (Int) -> Unit = {},
        onCompleteReminder: (Int) -> Unit = {},
        onDeleteReminder: (Int) -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                RemindersScreenContent(
                    uiState = state,
                    today = fixedToday,
                    onBack = onBack,
                    onCreateReminder = onCreateReminder,
                    onEditReminder = onEditReminder,
                    onComplete = onCompleteReminder,
                    onDelete = onDeleteReminder
                )
            }
        }
    }

    @Test
    fun `shows empty state when no reminders`() {
        setContent(RemindersUiState(contactId = 5, reminders = emptyList()))
        composeTestRule.onNodeWithText("No reminders yet").assertIsDisplayed()
    }

    @Test
    fun `shows the missing-id message when the contact id did not resolve`() {
        // Regression: the missing-contact-id state sets errorRes with
        // error == null. If the generic empty branch is ordered first it wins
        // and hides the real cause behind "No reminders yet".
        setContent(
            RemindersUiState(
                contactId = 0,
                reminders = emptyList(),
                errorRes = R.string.reminder_error_missing_id
            )
        )
        composeTestRule.onNodeWithText("Missing contact id").assertIsDisplayed()
        composeTestRule.onNodeWithText("No reminders yet").assertDoesNotExist()
    }

    @Test
    fun `shows reminder list items with recurrence`() {
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(
                    Reminder(id = 1, message = "Call Dana", recurrence = ReminderRecurrence.WEEKLY),
                    Reminder(id = 2, message = "Gift", recurrence = ReminderRecurrence.ONCE)
                )
            )
        )
        composeTestRule.onNodeWithText("Call Dana").assertIsDisplayed()
        composeTestRule.onNodeWithText("Gift").assertIsDisplayed()
        composeTestRule.onNodeWithText("Weekly").assertIsDisplayed()
    }

    @Test
    fun `tapping a reminder invokes the edit callback`() {
        var editedId: Int? = null
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(Reminder(id = 1, message = "Call Dana"))
            ),
            onEditReminder = { editedId = it }
        )
        composeTestRule.onNodeWithText("Call Dana").performClick()
        assertEquals(1, editedId)
    }

    @Test
    fun `complete button invokes the complete callback`() {
        var completedId: Int? = null
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(Reminder(id = 1, message = "Call Dana"))
            ),
            onCompleteReminder = { completedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Complete reminder").performClick()
        assertEquals(1, completedId)
    }

    @Test
    fun `delete asks first -- tapping delete shows a confirmation and does not call onDelete`() {
        var deletedId: Int? = null
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(Reminder(id = 7, message = "Call Dana"))
            ),
            onDeleteReminder = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete reminder").performClick()

        composeTestRule.onNodeWithText("Delete reminder?").assertIsDisplayed()
        assertNull(deletedId)
    }

    @Test
    fun `cancel is inert -- dismissing the confirmation issues no call and leaves the item present`() {
        var deletedId: Int? = null
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(Reminder(id = 7, message = "Call Dana"))
            ),
            onDeleteReminder = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete reminder").performClick()
        composeTestRule.onNodeWithText("Cancel").performClick()

        assertNull(deletedId)
        composeTestRule.onNodeWithText("Call Dana").assertIsDisplayed()
    }

    @Test
    fun `confirming the dialog calls onDelete with the right id`() {
        var deletedId: Int? = null
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(Reminder(id = 7, message = "Call Dana"))
            ),
            onDeleteReminder = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete reminder").performClick()
        composeTestRule.onNodeWithText("Delete").performClick()

        assertEquals(7, deletedId)
    }

    @Test
    fun `a reminder due before today is overdue and shows the overdue chip`() {
        val yesterday = fixedToday.minusDays(1).toString()
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(
                    Reminder(id = 1, message = "Call Dana", remindAt = "${yesterday}T00:00:00Z")
                )
            )
        )
        // The group heading and the row's overdue chip.
        assertEquals(2, composeTestRule.onAllNodesWithText("Overdue").fetchSemanticsNodes().size)
    }

    @Test
    fun `a reminder due today is not overdue`() {
        // M20 test case 2: due today is NOT styled overdue — the off-by-one worth pinning.
        val today = fixedToday.toString()
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(
                    Reminder(id = 1, message = "Call Dana", remindAt = "${today}T00:00:00Z")
                )
            )
        )
        assertTrue(composeTestRule.onAllNodesWithText("Overdue").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `by-mail reminder shows the email chip`() {
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(
                    Reminder(
                        id = 1,
                        message = "Call Dana",
                        byMail = true,
                        recurrence = ReminderRecurrence.ONCE
                    )
                )
            )
        )
        composeTestRule.onNodeWithText("Email").assertIsDisplayed()
    }

    @Test
    fun `reoccur-from-completion recurring reminder shows the flexible chip`() {
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(
                    Reminder(
                        id = 1,
                        message = "Call Dana",
                        recurrence = ReminderRecurrence.WEEKLY,
                        reoccurFromCompletion = true
                    )
                )
            )
        )
        composeTestRule.onNodeWithText("Flexible").assertIsDisplayed()
    }

    @Test
    fun `once reminder with reoccur-from-completion does not show the flexible chip`() {
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(
                    Reminder(
                        id = 1,
                        message = "Call Dana",
                        recurrence = ReminderRecurrence.ONCE,
                        reoccurFromCompletion = true
                    )
                )
            )
        )
        assertTrue(composeTestRule.onAllNodesWithText("Flexible").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `shows the formatted due date chip`() {
        setContent(
            RemindersUiState(
                contactId = 5,
                reminders = listOf(
                    Reminder(id = 1, message = "Call Dana", remindAt = "2026-08-10T00:00:00Z")
                )
            )
            // Default EU format renders "10.08.2026".
        )
        // The chip reads relative; the absolute date stays in its accessible name.
        composeTestRule.onNode(
            hasContentDescription("10.08.2026", substring = true)
        ).assertIsDisplayed()
    }

    // --- #3256: Overdue / Upcoming groups with relative dates ---------------

    private fun dueIn(days: Long) = "${fixedToday.plusDays(days)}T00:00:00Z"

    private fun mixed(vararg offsets: Long) = RemindersUiState(
        contactId = 5,
        reminders = offsets.mapIndexed { i, d ->
            Reminder(id = i + 1, message = "Item $i", remindAt = dueIn(d))
        }
    )

    private fun headings() = composeTestRule.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    ).fetchSemanticsNodes()

    @Test
    fun `mixed overdue and upcoming render two headed sections in order`() {
        setContent(mixed(-3, 28))
        composeTestRule.onNode(
            hasText("Overdue") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        )
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Upcoming").assertIsDisplayed()
        assertEquals(2, headings().size)
        composeTestRule.onNodeWithText("3 days ago").assertIsDisplayed()
        composeTestRule.onNodeWithText("in 4 weeks").assertIsDisplayed()
    }

    @Test
    fun `only upcoming reminders render one heading`() {
        setContent(mixed(5))
        composeTestRule.onNodeWithText("Upcoming").assertIsDisplayed()
        assertEquals(1, headings().size)
        assertTrue(composeTestRule.onAllNodesWithText("Overdue").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `only overdue reminders render one heading`() {
        setContent(mixed(-1))
        assertEquals(1, headings().size)
        assertTrue(composeTestRule.onAllNodesWithText("Upcoming").fetchSemanticsNodes().isEmpty())
        composeTestRule.onNodeWithText("yesterday").assertIsDisplayed()
    }

    @Test
    fun `a reminder due today is under Upcoming`() {
        setContent(mixed(0))
        composeTestRule.onNodeWithText("Upcoming").assertIsDisplayed()
        composeTestRule.onNodeWithText("today").assertIsDisplayed()
        assertTrue(composeTestRule.onAllNodesWithText("Overdue").fetchSemanticsNodes().isEmpty())
    }

    @Test
    @Config(qualifiers = "de")
    fun `headings and relative dates are localized in German`() {
        setContent(mixed(-3, 28))
        composeTestRule.onNodeWithText("Anstehend").assertIsDisplayed()
        composeTestRule.onNodeWithText("vor 3 Tagen").assertIsDisplayed()
        composeTestRule.onNodeWithText("in 4 Wochen").assertIsDisplayed()
    }

    @Test
    fun `date chip carries the absolute date in its accessible name`() {
        val due = fixedToday.plusDays(28)
        setContent(mixed(28))
        val absolute = DateFormat.formatTimestamp("${due}T00:00:00Z", DateFormat.EU)
        composeTestRule.onNode(hasContentDescription("$absolute, in 4 weeks, ${due}T00:00:00Z"))
            .assertIsDisplayed()
    }

    @Test
    fun `complete and delete stay inline with 48dp targets at 200 percent font scale`() {
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)
            ) {
                MycorrhizalTheme {
                    RemindersScreenContent(
                        uiState = mixed(-3, 28),
                        today = fixedToday
                    )
                }
            }
        }
        composeTestRule.onAllNodesWithContentDescription("Complete reminder")[0]
            .assertIsDisplayed()
            .assertTouchWidthIsEqualTo(48.dp)
            .assertTouchHeightIsEqualTo(48.dp)
        composeTestRule.onAllNodesWithContentDescription("Delete reminder")[1].assertIsDisplayed()
        composeTestRule.onNodeWithText("in 4 weeks").assertIsDisplayed()
    }

    // --- Top-level RemindersScreen against a real ViewModel ------------------
    //
    // `onRefresh = viewModel::load` (line 83) is only evaluated when the real
    // top-level screen wires a real ViewModel; the content tests above pass
    // their own callbacks. Construct the VM directly (mockk repositories, no
    // Hilt container) as RemindersViewModelTest does.
    @Test
    fun `top-level screen renders the view model's reminders`() {
        val reminderRepository = mockk<ReminderRepository>()
        coEvery { reminderRepository.listForContact(1) } returns Result.success(
            listOf(Reminder(id = 1, message = "Call Dana"))
        )
        val authRepository = mockk<AuthRepository>()
        every { authRepository.observeSession() } returns flowOf(SessionState())
        val viewModel = RemindersViewModel(
            reminderRepository,
            authRepository,
            SavedStateHandle(mapOf("contactId" to 1)),
            clock
        )

        composeTestRule.setContent {
            MycorrhizalTheme {
                RemindersScreen(
                    onBack = {},
                    onCreateReminder = {},
                    onEditReminder = {},
                    viewModel = viewModel
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Call Dana").assertIsDisplayed()
    }

    @Test
    fun `a list item without an explicit today counts from the provided LocalToday`() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalToday provides fixedToday) {
                MycorrhizalTheme {
                    ReminderListItem(
                        reminder = Reminder(id = 1, message = "Call Dana", remindAt = dueIn(-1)),
                        onClick = {},
                        onComplete = {},
                        onDelete = {},
                        isCompleting = false
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("yesterday").assertIsDisplayed()
    }
}
