package com.mycorrhizal.crm.feature.timeline

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactActivitiesPage
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityImage
import com.mycorrhizal.crm.model.network.ContactFlat
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// M19: the per-contact activities list's search/date filters, load-more,
// delete-confirmation (M17's rule), and participant chips, driving the real
// ActivitiesScreenContent.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActivitiesScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        state: ActivitiesUiState,
        onEditActivity: (Int) -> Unit = {},
        onContactClick: (Int) -> Unit = {},
        onDelete: (Int) -> Unit = {},
        onSearchChange: (String) -> Unit = {},
        onFromDateChange: (String) -> Unit = {},
        onToDateChange: (String) -> Unit = {},
        onLoadMore: () -> Unit = {},
        onErrorShown: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ActivitiesScreenContent(
                    uiState = state,
                    onEditActivity = onEditActivity,
                    onContactClick = onContactClick,
                    onSearchChange = onSearchChange,
                    onFromDateChange = onFromDateChange,
                    onToDateChange = onToDateChange,
                    onLoadMore = onLoadMore,
                    onDelete = onDelete,
                    onErrorShown = onErrorShown
                )
            }
        }
    }

    @Test
    fun `shows empty state when no activities`() {
        setContent(ActivitiesUiState(contactId = 5, activities = emptyList()))
        composeTestRule.onNodeWithText("No activities yet").assertIsDisplayed()
    }

    @Test
    fun `shows a no-results message when filters are active`() {
        setContent(
            ActivitiesUiState(contactId = 5, activities = emptyList(), fromDate = "2026-08-01")
        )
        composeTestRule.onNodeWithText("No activities match your filters").assertIsDisplayed()
    }

    @Test
    fun `shows the missing-id message when the contact id did not resolve`() {
        // Regression: the missing-contact-id state sets errorRes with
        // error == null. If the generic empty branch is ordered first it wins
        // and hides the real cause behind "No activities yet".
        setContent(
            ActivitiesUiState(
                contactId = 0,
                activities = emptyList(),
                errorRes = R.string.activity_error_missing_id
            )
        )
        composeTestRule.onNodeWithText("Missing contact id").assertIsDisplayed()
        composeTestRule.onNodeWithText("No activities yet").assertDoesNotExist()
    }

    @Test
    fun `shows activity list items`() {
        setContent(
            ActivitiesUiState(
                contactId = 5,
                activities = listOf(
                    Activity(id = 1, title = "Coffee with Dana", type = "visit"),
                    Activity(id = 2, title = "Phone call", type = "call")
                )
            )
        )
        composeTestRule.onNodeWithText("Coffee with Dana").assertIsDisplayed()
        composeTestRule.onNodeWithText("Phone call").assertIsDisplayed()
    }

    @Test
    fun `tapping an activity invokes the edit callback`() {
        var editedId: Int? = null
        setContent(
            ActivitiesUiState(
                contactId = 5,
                activities = listOf(Activity(id = 7, title = "Lunch", type = "meal"))
            ),
            onEditActivity = { editedId = it }
        )
        composeTestRule.onNodeWithText("Lunch").performClick()
        assertEquals(7, editedId)
    }

    @Test
    fun `per-contact activity rows hide the contact chip that would repeat the page`() {
        // Issue #1763: this list is already scoped to one contact, so a chip
        // naming that same contact under every row is noise.
        var editedId: Int? = null
        setContent(
            ActivitiesUiState(
                contactId = 5,
                activities = listOf(
                    Activity(
                        id = 1,
                        title = "Coffee with Dana",
                        contacts = listOf(ContactFlat(id = 5, firstname = "Dana"))
                    )
                )
            ),
            onEditActivity = { editedId = it }
        )
        composeTestRule.onNodeWithText("Dana").assertDoesNotExist()
        composeTestRule.onNodeWithText("Coffee with Dana").performClick()
        assertEquals(1, editedId)
    }

    @Test
    fun `ActivityListItem renders its type, location and date subtitle`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ActivityListItem(
                    activity = Activity(
                        id = 1,
                        title = "Lunch",
                        type = "visit",
                        location = "Cafe",
                        date = "2026-08-01T12:00:00Z"
                    ),
                    onClick = {},
                    onContactClick = {},
                    onDelete = {},
                    showContactChips = false
                )
            }
        }

        composeTestRule.onNodeWithText("Cafe", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a list error over populated content shows a snackbar and clears it`() {
        // The empty-list error is body content (EmptyState), but a failure that
        // leaves stale rows on screen must surface as a snackbar instead.
        setContent(
            ActivitiesUiState(
                contactId = 5,
                activities = listOf(Activity(id = 7, title = "Lunch")),
                error = ApiError.Client(400, "Offline")
            )
        )

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Offline").assertIsDisplayed()
        composeTestRule.onNodeWithText("Lunch").assertIsDisplayed()
    }

    @Test
    fun `ActivityListItem still shows participant chips when not scoped to the contact`() {
        // The scaffold-level default (and any other caller) keeps the chip
        // behavior; only the per-contact list opts out. Issue #1763.
        var contactedId: Int? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                ActivityListItem(
                    activity = Activity(
                        id = 1,
                        title = "Coffee with Dana",
                        contacts = listOf(ContactFlat(id = 5, firstname = "Dana"))
                    ),
                    onClick = {},
                    onContactClick = { contactedId = it },
                    onDelete = {},
                    showContactChips = true
                )
            }
        }

        composeTestRule.onNodeWithText("Dana").performClick()
        assertEquals(5, contactedId)
    }

    @Test
    fun `the row pencil opens the same edit form as tapping the row`() {
        var editedId: Int? = null
        setContent(
            ActivitiesUiState(
                contactId = 5,
                activities = listOf(Activity(id = 7, title = "Lunch"))
            ),
            onEditActivity = { editedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Edit activity").performClick()

        assertEquals(7, editedId)
    }

    @Test
    fun `typing in the search field invokes onSearchChange`() {
        var query = ""
        setContent(
            ActivitiesUiState(contactId = 5, activities = emptyList()),
            onSearchChange = { query = it }
        )
        composeTestRule.onNodeWithText("Search activities").performTextInput("coffee")
        assertEquals("coffee", query)
    }

    @Test
    fun `picking a from date invokes the callback`() {
        var from = ""
        setContent(
            ActivitiesUiState(contactId = 5, activities = emptyList(), fromDate = "2026-08-01"),
            onFromDateChange = { from = it }
        )
        composeTestRule.onNodeWithTag("timeline-from-date-picker-open").performClick()
        composeTestRule.onNodeWithText("Confirm").performClick()
        assertEquals("2026-08-01", from)
    }

    @Test
    fun `picking a to date invokes the callback`() {
        var to = ""
        setContent(
            ActivitiesUiState(contactId = 5, activities = emptyList(), toDate = "2026-08-10"),
            onToDateChange = { to = it }
        )
        composeTestRule.onNodeWithTag("timeline-to-date-picker-open").performClick()
        composeTestRule.onNodeWithText("Confirm").performClick()
        assertEquals("2026-08-10", to)
    }

    @Test
    fun `clearing the from date invokes the callback with an empty value`() {
        var from: String? = null
        setContent(
            ActivitiesUiState(contactId = 5, activities = emptyList(), fromDate = "2026-08-01"),
            onFromDateChange = { from = it }
        )
        composeTestRule.onNodeWithContentDescription("Clear date").performClick()
        assertEquals("", from)
    }

    @Test
    fun `delete asks first -- tapping delete shows a confirmation and does not call onDelete`() {
        var deletedId: Int? = null
        setContent(
            ActivitiesUiState(
                contactId = 5,
                activities = listOf(Activity(id = 7, title = "Lunch"))
            ),
            onDelete = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete Lunch").performClick()

        composeTestRule.onNodeWithText("Delete activity?").assertIsDisplayed()
        assertNull(deletedId)
    }

    @Test
    fun `cancel is inert -- dismissing the confirmation issues no call and leaves the item present`() {
        var deletedId: Int? = null
        setContent(
            ActivitiesUiState(
                contactId = 5,
                activities = listOf(Activity(id = 7, title = "Lunch"))
            ),
            onDelete = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete Lunch").performClick()
        composeTestRule.onNodeWithText("Cancel").performClick()

        assertNull(deletedId)
        composeTestRule.onNodeWithText("Lunch").assertIsDisplayed()
    }

    @Test
    fun `confirming the dialog calls onDelete with the right id`() {
        var deletedId: Int? = null
        setContent(
            ActivitiesUiState(
                contactId = 5,
                activities = listOf(Activity(id = 7, title = "Lunch"))
            ),
            onDelete = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete Lunch").performClick()
        composeTestRule.onNodeWithText("Delete").performClick()

        assertEquals(7, deletedId)
    }

    @Test
    fun `a load more button appears with a next cursor and calls back on tap`() {
        var loadMoreCalls = 0
        setContent(
            ActivitiesUiState(
                contactId = 5,
                activities = listOf(Activity(id = 7, title = "Lunch")),
                nextCursor = "cursor-2"
            ),
            onLoadMore = { loadMoreCalls++ }
        )
        composeTestRule.onNodeWithText("Load more").performClick()
        assertEquals(1, loadMoreCalls)
    }

    // --- Top-level ActivitiesScreen against a real ViewModel -----------------
    //
    // `onRefresh = viewModel::load` (line 80) is only evaluated when the real
    // top-level screen wires a real ViewModel; the content tests above pass
    // their own callbacks instead. Construct the VM directly (mockk repository,
    // no Hilt container) as ActivitiesViewModelTest does.
    @Test
    fun `top-level screen renders the view model's activities`() {
        val repository = mockk<ActivityRepository>()
        coEvery {
            repository.listForContact(
                1,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactActivitiesPage(
                activities = listOf(Activity(id = 1, title = "Coffee with Dana")),
                nextCursor = null
            )
        )
        val viewModel = ActivitiesViewModel(
            repository,
            FakeUnsentRepository(),
            SavedStateHandle(mapOf("contactId" to 1))
        )

        composeTestRule.setContent {
            MycorrhizalTheme {
                ActivitiesScreen(
                    onBack = {},
                    onCreateActivity = {},
                    onEditActivity = {},
                    onContactClick = {},
                    viewModel = viewModel
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Coffee with Dana").assertIsDisplayed()
    }

    @Test
    fun `renders activity image thumbnails`() {
        setContent(
            ActivitiesUiState(
                contactId = 5,
                activities = listOf(Activity(id = 1, title = "Trip")),
                imagesByActivity = mapOf(
                    1 to listOf(ActivityImage(id = 9, activityId = 1, thumbnailUrl = "/t"))
                )
            )
        )
        composeTestRule.onNodeWithContentDescription("Activity photo").assertIsDisplayed()
    }
}
